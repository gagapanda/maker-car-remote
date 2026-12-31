package cn.makerbot.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Date;
import java.text.SimpleDateFormat;

import cn.makerbot.remote.ActionProgram.Kind;
import cn.makerbot.remote.ActionProgram.Step;

/** Edits local plans only. The activity confirms and supervises execution after dismissal. */
final class BlockEditor {
    interface Listener {
        void run(ActionProgram program);
        default void drawRoute() {}
        default void recordDrive() {}
        default void share(ActionProgram plan) {}
        default void importPlan() {}
    }
    private static final int BG = DriveStyle.BACKGROUND, PANEL = DriveStyle.PANEL, TEXT = DriveStyle.TEXT,
            MUTED = DriveStyle.MUTED, MINT = DriveStyle.ACCENT, RED = 0xffff98a6;
    private static final String DRAFT = "draft", PREFIX = "plan/";
    private static final String[] EXAMPLES = {
            "1;SPEED:2;FORWARD:1000;STOP:0;WAIT:500;HORN:0",
            "1;SPEED:2;WAIT_CLEAR:30;FORWARD:800;LEFT:0;STOP:0;HORN:0",
            "1;SPEED:2;LOOP:2;IF_NEAR:30;HORN:0;ELSE:0;FORWARD:800;RIGHT:45;END_IF:0;END_LOOP:0;STOP:0",
            "1;SET_VAR:0,0;LOOP:3;ADD_VAR:1,0;IF_VAR:3,0;HORN:0;ELSE:0;LIGHT:0;END_IF:0;END_LOOP:0",
            "1;TEMPO:120;MUSIC_PLAY:0;LOOP:4;BEAT_MOVE:1,-60,0,2;BEAT_MOVE:1,60,0,2;END_LOOP:0;BEATS:1;MUSIC_STOP:0"
    };
    private static final Kind[] BASIC = {Kind.SPEED, Kind.FORWARD, Kind.BACKWARD, Kind.LEFT,
            Kind.RIGHT, Kind.HORN, Kind.WAIT, Kind.WAIT_CLEAR, Kind.STOP};
    private static final Kind[] ADVANCED = {Kind.LOOP, Kind.IF_NEAR, Kind.LIGHT,
            Kind.MUSIC_PLAY, Kind.MUSIC_STOP, Kind.OLED_RESTORE};
    private static final Kind[] COMPOSE = {Kind.SET_VAR, Kind.ADD_VAR, Kind.IF_VAR, Kind.TEMPO,
            Kind.BEATS, Kind.BEAT_MOVE, Kind.VECTOR, Kind.MUSIC_PLAY, Kind.MUSIC_STOP};
    private final Activity context;
    private final Listener listener;
    private final SharedPreferences store;
    private final List<Step> steps = new ArrayList<>();
    private int repeats = 1;
    private Dialog window;
    private AlertDialog popup;
    private LinearLayout sequence;
    private ScrollView scroller;
    private TextView count, repeat, run, save, preview;
    private BlockPreview simulation;
    private ProgramFlow flow;
    private String currentName = "";
    private boolean dragging;

    BlockEditor(Activity context, Listener listener) {
        this.context = context;
        this.listener = listener;
        store = context.getSharedPreferences("block_programs", Activity.MODE_PRIVATE);
    }

    void show() {
        if (window != null && window.isShowing()) return;
        window = new Dialog(context, context.getApplicationInfo().theme);
        int width = context.getResources().getConfiguration().screenWidthDp;
        int height = context.getResources().getConfiguration().screenHeightDp;
        boolean wide = width > height && width >= 520;
        int margin = dp(Math.max(10, (width - (wide ? 960 : 550)) / 2));
        LinearLayout root = column();
        root.setMotionEventSplittingEnabled(false);
        root.setBackgroundColor(BG);
        root.setPadding(margin, dp(10), margin, dp(10));
        LinearLayout header = row();
        TextView title = text("动作编程", wide ? 24 : 23, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        if (wide) header.addView(title, flex());
        else root.addView(title);
        preview = button("预演", MINT, () -> {
            if (dragging || steps.isEmpty()) return;
            simulation = new BlockPreview(context, new ActionProgram(steps, repeats));
            simulation.show();
        });
        header.addView(preview, wide ? gap(6) : flex());
        header.addView(button("方案", TEXT, this::plans), wide ? gap(6) : flexGap());
        save = button("保存", TEXT, this::savePlan);
        header.addView(save, wide ? gap(6) : flexGap());
        root.addView(header);

        LinearLayout body = wide ? row() : column();
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout workspace = column();
        workspace.setBackground(DriveStyle.surface(DriveStyle.INSET, DriveStyle.BORDER, dp(12), dp(1)));
        workspace.setPadding(dp(8), dp(3), dp(8), dp(5));
        count = text("", 13, MUTED);
        count.setPadding(dp(4), dp(6), 0, dp(6));
        workspace.addView(count);
        scroller = new ScrollView(context);
        sequence = column();
        scroller.addView(sequence);
        workspace.addView(scroller, new LinearLayout.LayoutParams(-1, 0, 1));
        ScrollView palette = palette(wide && height < 380);
        if (wide) {
            body.addView(palette, new LinearLayout.LayoutParams(0, -1, 43));
            LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, -1, 57);
            right.leftMargin = dp(12);
            body.addView(workspace, right);
        } else {
            body.addView(workspace, new LinearLayout.LayoutParams(-1, 0, 1));
            body.addView(palette, new LinearLayout.LayoutParams(-1, dp(Math.min(210, height * 2 / 5))));
        }

        LinearLayout footer = row();
        footer.setPadding(0, dp(9), 0, 0);
        footer.addView(button("返回", TEXT, this::dismiss));
        repeat = button("", MINT, this::chooseRepeat);
        footer.addView(repeat, flexGap());
        run = button("运行", BG, () -> {
            if (dragging || steps.isEmpty()) return;
            ActionProgram snapshot = new ActionProgram(steps, repeats);
            dismiss();
            listener.run(snapshot);
        });
        run.setBackground(surface(MINT));
        footer.addView(run, flexGap());
        root.addView(footer);
        window.setContentView(root);
        window.setOnDismissListener(d -> {
            if (window == d) {
                dragging = false;
                if (popup != null) popup.dismiss();
                if (simulation != null) simulation.dismiss();
            }
        });
        String draft = store.getString(DRAFT, null);
        if (draft != null) {
            try { replace(ActionProgram.decode(draft)); }
            catch (IllegalArgumentException bad) {
                store.edit().remove(DRAFT).apply();
                steps.clear();
                repeats = 1;
                toast("上次的草稿无法读取，请重新选择方案");
            }
        }
        drawSequence();
        window.show();
    }

    void dismiss() {
        if (simulation != null) simulation.dismiss();
        if (popup != null) popup.dismiss();
        if (window != null) window.dismiss();
    }

    /** A shared route is only loaded into the editor. Running still needs separate confirmation. */
    void showPlan(ActionProgram plan) {
        if (context.isFinishing() || context.isDestroyed()) return;
        if (window == null || !window.isShowing()) show();
        confirmLoad("", plan.encode());
    }

    void saveRecording(ActionProgram plan) {
        String stamp = new SimpleDateFormat("MMdd-HHmmss", Locale.ROOT).format(new Date());
        String name = "录制 " + stamp;
        for (int n = 2; store.contains(PREFIX + name); n++) name = "录制 " + stamp + "-" + n;
        store.edit().putString(PREFIX + name, plan.encode()).apply();
        toast("已保存「" + name + "」，可在方案中载入");
    }

    private ScrollView palette(boolean compact) {
        LinearLayout box = column();
        LinearLayout tabs = row();
        LinearLayout tiles = column();
        TextView basic = button("常用动作", MINT, () -> fill(tabs, tiles, BASIC, compact));
        TextView more = button("逻辑与设备", MUTED, () -> fill(tabs, tiles, ADVANCED, compact));
        TextView compose = button("变量节拍", MUTED, () -> fill(tabs, tiles, COMPOSE, compact));
        for (TextView tab : new TextView[]{basic, more, compose}) {
            tab.setTextSize(13);
            tab.setMinHeight(dp(48));
            tab.setPadding(dp(2), 0, dp(2), 0);
            tabs.addView(tab, tabs.getChildCount() == 0 ? flex() : flexGap());
        }
        box.addView(tabs);
        box.addView(tiles);
        fill(tabs, tiles, BASIC, compact);
        ScrollView scroll = new ScrollView(context);
        scroll.addView(box);
        return scroll;
    }

    private void fill(LinearLayout tabs, LinearLayout tiles, Kind[] kinds, boolean compact) {
        for (int i = 0; i < tabs.getChildCount(); i++) {
            TextView tab = (TextView) tabs.getChildAt(i);
            boolean selected = kinds == (i == 0 ? BASIC : i == 1 ? ADVANCED : COMPOSE);
            tab.setSelected(selected);
            tab.setBackground(surface(selected ? DriveStyle.SELECTED : PANEL));
            tab.setTextColor(selected ? MINT : MUTED);
        }
        tiles.removeAllViews();
        LinearLayout line = null;
        for (Kind kind : kinds) {
            if (line == null || line.getChildCount() == 3) {
                line = row();
                line.setPadding(0, dp(compact ? 3 : 5), 0, 0);
                tiles.addView(line);
            }
            TextView tile = button(kind.title, color(kind), () -> insert(steps.size(), kind));
            tile.setPadding(dp(2), 0, dp(2), 0);
            tile.setTextSize(compact ? 13 : 14);
            tile.setBackground(surface(tint(kind)));
            line.addView(tile, line.getChildCount() == 0 ? flex() : flexGap());
        }
    }

    private void insert(int at, Kind kind) {
        if (dragging) return;
        List<Step> next = new ArrayList<>(steps);
        next.add(at, new Step(kind, kind.initial));
        // Insert balanced, stationary examples so the draft is always runnable.
        if (kind == Kind.LOOP) {
            next.add(at + 1, new Step(Kind.WAIT, 500));
            next.add(at + 2, new Step(Kind.END_LOOP, 0));
        } else if (kind.branch()) {
            next.add(at + 1, new Step(Kind.HORN, 0));
            next.add(at + 2, new Step(Kind.ELSE, 0));
            next.add(at + 3, new Step(Kind.WAIT, 500));
            next.add(at + 4, new Step(Kind.END_IF, 0));
        }
        if (change(next, repeats)) scroller.post(() -> {
            View added = sequence.getChildAt(at);
            if (added != null) scroller.scrollTo(0, added.getTop());
        });
    }

    private void chooseInsert(int index) {
        if (dragging) return;
        List<Kind> kinds = new ArrayList<>();
        for (Kind kind : Kind.values()) if (!kind.marker()) kinds.add(kind);
        String[] titles = new String[kinds.size()];
        for (int i = 0; i < titles.length; i++) titles[i] = kinds.get(i).title;
        popup = new AlertDialog.Builder(context).setTitle("插入到第 " + (index + 1) + " 块前")
                .setItems(titles, (d, i) -> insert(index, kinds.get(i))).setNegativeButton("取消", null).show();
    }

    private boolean change(List<Step> next, int rounds) {
        try {
            ActionProgram plan = new ActionProgram(next, rounds);
            replace(plan);
            store.edit().putString(DRAFT, plan.encode()).apply();
            drawSequence();
            return true;
        } catch (IllegalArgumentException bad) {
            toast(bad.getMessage());
            return false;
        }
    }

    private void replace(ActionProgram plan) {
        steps.clear();
        steps.addAll(plan.steps);
        flow = plan.flow;
        repeats = plan.repeats;
    }

    private void clear() {
        steps.clear();
        repeats = 1;
        currentName = "";
        store.edit().remove(DRAFT).apply();
        drawSequence();
    }

    private void drawSequence() {
        sequence.removeAllViews();
        count.setText(steps.isEmpty() ? "我的动作" : steps.size() + " 块  ·  拖动 ≡ 排序，点动作改参数");
        repeat.setText("执行 " + repeats + " 轮 ▾");
        for (TextView control : new TextView[]{repeat, save, run, preview}) {
            control.setEnabled(!steps.isEmpty());
            control.setAlpha(steps.isEmpty() ? .45f : 1f);
        }
        if (steps.isEmpty()) {
            TextView hint = button("从示例开始", MINT, this::plans);
            sequence.addView(hint, new LinearLayout.LayoutParams(-1, dp(56)));
            TextView note = text("从上到下执行，结束后自动停车。\n编辑不会驱动车辆。", 14, MUTED);
            note.setGravity(Gravity.CENTER);
            note.setPadding(0, dp(10), 0, 0);
            sequence.addView(note);
        }
        for (int i = 0; i < steps.size(); i++) addCard(i);
    }

    private void addCard(int index) {
        Step step = steps.get(index);
        LinearLayout card = row();
        card.setBackground(surface(tint(step.kind)));
        int indent = dp(flow.depth(index) * 7);
        card.setPadding(indent, 0, 0, 0);
        if (step.kind.marker() || step.kind.opens()) {
            TextView label = text("   " + (index + 1) + "   " + step.label(), 14, color(step.kind));
            label.setMinHeight(dp(48));
            if (step.kind.opens()) label.setOnClickListener(v -> edit(index));
            card.addView(label, flex());
            if (step.kind.marker()) {
                card.addView(button("＋插入", MINT, () -> chooseInsert(index)));
            } else {
                card.addView(button("删组", RED, () -> {
                    if (!dragging) confirm("删除整组和其中所有动作？", () -> remove(index, flow.groupEnd(index)));
                }));
            }
        } else {
            addAction(index, step, card);
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(6);
        sequence.addView(card, params);
    }

    private void addAction(int index, Step step, LinearLayout card) {
        TextView handle = text("≡", 24, color(step.kind));
        handle.setGravity(Gravity.CENTER);
        handle.setContentDescription("拖动第 " + (index + 1) + " 步排序");
        handle.setOnTouchListener(new Drag(index, card));
        card.addView(handle, new LinearLayout.LayoutParams(dp(48), dp(52)));
        TextView caption = text((index + 1) + "   " + step.label(), 14, color(step.kind));
        caption.setMinHeight(dp(48));
        if (step.kind.max != 0) {
            caption.setOnClickListener(v -> edit(index));
            caption.setContentDescription("编辑第 " + (index + 1) + " 步，" + step.label());
        }
        card.addView(caption, flex());
        arrow(card, "↑", "上移", index, -1);
        arrow(card, "↓", "下移", index, 1);
        TextView delete = button("×", RED, () -> {
            if (dragging) return;
            remove(index, index);
        });
        delete.setContentDescription("删除第 " + (index + 1) + " 步");
        delete.setTextSize(22);
        delete.setBackground(surface(0));
        card.addView(delete, new LinearLayout.LayoutParams(dp(48), dp(48)));
    }

    private void remove(int first, int last) {
        List<Step> next = new ArrayList<>(steps);
        next.subList(first, last + 1).clear();
        if (next.isEmpty()) clear();
        else change(next, repeats);
    }

    private void arrow(LinearLayout card, String icon, String verb, int index, int delta) {
        int to = index + delta;
        TextView arrow = button(icon, TEXT, () -> { if (!dragging) move(index, to); });
        arrow.setBackground(surface(0));
        arrow.setTextSize(19);
        arrow.setContentDescription(verb + "第 " + (index + 1) + " 步");
        arrow.setEnabled(to >= 0 && to < steps.size());
        arrow.setAlpha(arrow.isEnabled() ? 1f : .24f);
        card.addView(arrow, new LinearLayout.LayoutParams(dp(48), dp(48)));
    }

    private void move(int from, int to) {
        if (from == to || from >= steps.size() || to < 0 || to >= steps.size()) return;
        List<Step> next = new ArrayList<>(steps);
        next.add(to, next.remove(from));
        if (!change(next, repeats)) return;
        scroller.post(() -> {
            View card = sequence.getChildAt(to);
            if (card == null) return;
            int bottom = card.getBottom() - scroller.getHeight();
            scroller.scrollTo(0, Math.max(bottom, Math.min(card.getTop(), scroller.getScrollY())));
        });
    }

    /** Translate the grabbed card without detaching its touch target mid-gesture. */
    private final class Drag implements View.OnTouchListener {
        private final int index;
        private final View card;
        private int to;
        private float downY;
        private int scrollAtStart;

        Drag(int index, View card) { this.index = index; this.card = card; }

        @Override public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (dragging) return false;
                    dragging = true;
                    to = index;
                    downY = event.getRawY();
                    scrollAtStart = scroller.getScrollY();
                    view.getParent().requestDisallowInterceptTouchEvent(true);
                    card.setElevation(dp(8));
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float delta = event.getRawY() - downY + scroller.getScrollY() - scrollAtStart;
                    card.setTranslationY(delta);
                    float center = card.getY() + card.getHeight() / 2f;
                    if (center < scroller.getScrollY() + dp(18)) scroller.scrollBy(0, -dp(6));
                    if (center > scroller.getScrollY() + scroller.getHeight() - dp(18)) scroller.scrollBy(0, dp(6));
                    to = 0;
                    for (int i = 0; i < steps.size(); i++) {
                        View other = sequence.getChildAt(i);
                        if (i != index && center > other.getTop() + other.getHeight() / 2f) to++;
                    }
                    int shift = card.getHeight() + dp(6);
                    for (int i = 0; i < steps.size(); i++) {
                        if (i != index) sequence.getChildAt(i).setTranslationY(
                                i > index && i <= to ? -shift : i < index && i >= to ? shift : 0);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    view.getParent().requestDisallowInterceptTouchEvent(false);
                    card.setElevation(0);
                    for (int i = 0; i < sequence.getChildCount(); i++) sequence.getChildAt(i).setTranslationY(0);
                    if (event.getActionMasked() == MotionEvent.ACTION_UP) move(index, to);
                    return true;
                default: return true;
            }
        }
    }

    private void edit(int index) {
        if (!dragging) new Parameters(index).show();
    }

    private interface Change { void set(int value); }

    /** Changes stay in this dialog until the entire replacement plan passes validation. */
    private final class Parameters {
        final int index;
        final Kind kind;
        final LinearLayout panel = column();
        final TextView summary = text("", 17, MINT);
        int value, slot, x, y, gear;

        Parameters(int index) {
            this.index = index;
            Step step = steps.get(index);
            kind = step.kind;
            value = step.value;
            slot = step.slot;
            x = step.x;
            y = step.y;
            gear = step.gear;
        }

        Step result() { return new Step(kind, value, slot, x, y, gear); }

        void refresh() {
            try {
                summary.setText(result().label());
                summary.setTextColor(MINT);
            } catch (IllegalArgumentException e) {
                summary.setText(e.getMessage());
                summary.setTextColor(RED);
            }
        }

        void slider(String title, int min, int max, int initial, int increment, Change change) {
            TextView caption = text(title + "  " + initial, 13, MUTED);
            if (!title.isEmpty()) panel.addView(caption);
            SeekBar slider = new SeekBar(context);
            slider.setMax((max - min) / increment);
            slider.setProgress((initial - min) / increment);
            slider.setContentDescription(title.isEmpty() ? kind.title : title);
            slider.setProgressTintList(ColorStateList.valueOf(MINT));
            slider.setThumbTintList(ColorStateList.valueOf(MINT));
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onStartTrackingTouch(SeekBar bar) {}
                public void onStopTrackingTouch(SeekBar bar) {}
                public void onProgressChanged(SeekBar bar, int n, boolean user) {
                    int newValue = min + n * increment;
                    change.set(newValue);
                    caption.setText(title + "  " + newValue);
                    refresh();
                }
            });
            LinearLayout controls = row();
            TextView minus = button("−", TEXT, () -> slider.setProgress(slider.getProgress() - 1));
            TextView plus = button("＋", TEXT, () -> slider.setProgress(slider.getProgress() + 1));
            minus.setContentDescription("减少" + slider.getContentDescription());
            plus.setContentDescription("增加" + slider.getContentDescription());
            controls.addView(minus, new LinearLayout.LayoutParams(dp(48), dp(48)));
            controls.addView(slider, new LinearLayout.LayoutParams(0, dp(48), 1));
            controls.addView(plus, new LinearLayout.LayoutParams(dp(48), dp(48)));
            panel.addView(controls);
        }

        void show() {
            panel.setPadding(dp(16), dp(8), dp(16), dp(8));
            panel.addView(summary);
            refresh();
            if (kind.variable()) {
                LinearLayout variables = row();
                for (int i = 0; i < 2; i++) {
                    final int choice = i;
                    TextView variable = button(i == 0 ? "变量 A" : "变量 B", TEXT, () -> {
                        slot = choice;
                        for (int n = 0; n < 2; n++) variables.getChildAt(n)
                                .setBackground(surface(slot == n ? 0xff18625c : PANEL));
                        refresh();
                    });
                    if (choice == slot) variable.setBackground(surface(0xff18625c));
                    variables.addView(variable, i == 0 ? flex() : flexGap());
                }
                variables.setPadding(0, dp(6), 0, dp(6));
                panel.addView(variables);
            }
            slider("", kind.min, kind.max, value, kind.timed() ? 100 : 1, n -> value = n);
            if (kind.vector()) {
                slider("档位", 1, 9, gear, 1, n -> gear = n);
                slider("水平 · 负左正右", -100, 100, x, 1, n -> x = n);
                slider("纵向 · 负前正后", -100, 100, y, 1, n -> y = n);
                note("按车头方向回放摇杆输入。预演为示意，实车轨迹会受地面与电量影响。");
            }
            if (kind == Kind.WAIT_CLEAR) note("停车等候前方距离超过设定值，10 秒超时终止。");
            if (kind == Kind.IF_NEAR) note("停车后测距。小于或等于阈值执行上半段，大于时执行「否则」段。测距异常或遇障中止。");
            if (kind == Kind.LOOP) note("只重复本段动作。用「＋插入」在循环结束前添加动作。");
            if (kind.turn()) note("15° 至 180°。非 90° 的转向需新版车端固件。");
            if (kind == Kind.BACKWARD) note("后方无测距保护，请确认车后留有空间。");
            if (kind.variable()) note("每次运行 A、B 从 0 开始，跨轮次保留。负数可递减，计数范围 −999 至 999。");
            if (kind == Kind.IF_VAR) note("选定变量达到阈值时执行上半段，否则执行下半段。");
            if (kind.musical()) note("默认每分钟 120 拍。动作按拍长计时，不与音乐精确同步。");
            ScrollView scroll = new ScrollView(context);
            scroll.addView(panel);
            popup = new AlertDialog.Builder(context).setTitle("第 " + (index + 1) + " 块 · " + kind.title).setView(scroll)
                    .setPositiveButton("应用", null).setNegativeButton("取消", null).show();
            popup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                List<Step> next = new ArrayList<>(steps);
                try {
                    next.set(index, result());
                    if (change(next, repeats)) popup.dismiss();
                } catch (IllegalArgumentException bad) { toast(bad.getMessage()); }
            });
        }

        private void note(String value) {
            TextView hint = text(value, 14, MUTED);
            hint.setPadding(0, dp(8), 0, 0);
            panel.addView(hint);
        }
    }

    private void chooseRepeat() {
        if (dragging) return;
        String[] choices = new String[ActionProgram.MAX_REPEATS];
        for (int i = 0; i < choices.length; i++) choices[i] = "执行 " + (i + 1) + " 轮";
        popup = new AlertDialog.Builder(context).setTitle("整段执行次数")
                .setSingleChoiceItems(choices, repeats - 1, (d, i) -> {
                    if (change(steps, i + 1)) d.dismiss();
                }).setNegativeButton("取消", null).show();
    }

    private void plans() {
        if (dragging) return;
        List<String> names = new ArrayList<>();
        for (String key : store.getAll().keySet()) if (key.startsWith(PREFIX)) names.add(key.substring(PREFIX.length()));
        Collections.sort(names);
        List<String> choices = new ArrayList<>();
        choices.add("绘制路线");
        choices.add("录制驾驶");
        choices.add("分享当前方案");
        choices.add("导入方案");
        choices.add("新建空白方案");
        int firstExample = choices.size();
        choices.add("示例 · 直行停车鸣笛");
        choices.add("示例 · 等待净空再出发");
        choices.add("示例 · 循环测距与分支");
        choices.add("示例 · 计数三次后鸣笛");
        choices.add("示例 · 重播音乐与按拍摆动");
        for (String name : names) choices.add("已保存 · " + name);
        popup = new AlertDialog.Builder(context).setTitle("动作方案")
                .setItems(choices.toArray(new String[0]), (d, i) -> {
                    if (i == 0) { dismiss(); listener.drawRoute(); }
                    else if (i == 1) { dismiss(); listener.recordDrive(); }
                    else if (i == 2) {
                        if (steps.isEmpty()) toast("请先添加动作");
                        else listener.share(new ActionProgram(steps, repeats));
                    }
                    else if (i == 3) listener.importPlan();
                    else if (i == 4) confirmLoad("", null);
                    else if (i < firstExample + EXAMPLES.length) confirmLoad("", EXAMPLES[i - firstExample]);
                    else {
                        String name = names.get(i - EXAMPLES.length - firstExample);
                        String key = PREFIX + name;
                        popup = new AlertDialog.Builder(context).setTitle(name)
                                .setPositiveButton("载入", (x, w) -> confirmLoad(name, store.getString(key, null)))
                                .setNeutralButton("删除", (x, w) -> confirm("删除已保存的「" + name + "」？",
                                        () -> store.edit().remove(key).apply()))
                                .setNegativeButton("取消", null).show();
                    }
                }).setNegativeButton("返回", null).show();
    }

    private void confirmLoad(String name, String encoded) {
        Runnable load = () -> {
            if (encoded == null) { clear(); return; }
            try {
                ActionProgram program = ActionProgram.decode(encoded);
                currentName = name;
                change(program.steps, program.repeats);
                scroller.scrollTo(0, 0);
            } catch (IllegalArgumentException bad) { toast("方案数据有误，未载入"); }
        };
        if (steps.isEmpty()) load.run();
        else confirm("替换当前积木？未保存的修改会丢失。", load);
    }

    private void savePlan() {
        if (dragging || steps.isEmpty()) return;
        EditText name = new EditText(context);
        name.setHint("方案名称");
        name.setSingleLine(true);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(20)});
        name.setText(currentName);
        name.selectAll();
        popup = new AlertDialog.Builder(context).setTitle("保存到本机").setView(name)
                .setPositiveButton("保存", null).setNegativeButton("取消", null).show();
        popup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty()) { name.setError("请输入名称"); return; }
            popup.dismiss();
            Runnable save = () -> {
                store.edit().putString(PREFIX + title, new ActionProgram(steps, repeats).encode()).apply();
                currentName = title;
                toast("已保存「" + title + "」");
            };
            if (store.contains(PREFIX + title)) confirm("覆盖已保存的「" + title + "」？", save);
            else save.run();
        });
    }

    private void confirm(String prompt, Runnable yes) {
        popup = new AlertDialog.Builder(context).setMessage(prompt)
                .setPositiveButton("确认", (d, w) -> yes.run()).setNegativeButton("取消", null).show();
    }

    private int color(Kind kind) {
        switch (kind) {
            case LEFT: case RIGHT: return 0xff94caff;
            case WAIT: case WAIT_CLEAR: return 0xffffcd83;
            case LOOP: case END_LOOP: return 0xff96ddff;
            case IF_NEAR: case IF_VAR: case ELSE: case END_IF: return 0xffffcd83;
            case SET_VAR: case ADD_VAR: return 0xff95dbff;
            case TEMPO: case BEATS: case BEAT_MOVE: return 0xffffa7d8;
            case HORN: case SPEED: return 0xffd2b3ff;
            case STOP: return RED;
            default: return MINT;
        }
    }

    private int tint(Kind kind) { return (color(kind) & 0xffffff) | 0x28000000; }
    private int dp(int n) { return Math.round(n * context.getResources().getDisplayMetrics().density); }
    private void toast(String value) { Toast.makeText(context, value, Toast.LENGTH_SHORT).show(); }
    private LinearLayout column() {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        return box;
    }
    private LinearLayout row() {
        LinearLayout line = new LinearLayout(context);
        line.setGravity(Gravity.CENTER_VERTICAL);
        return line;
    }
    private LinearLayout.LayoutParams flex() { return new LinearLayout.LayoutParams(0, -2, 1); }
    private LinearLayout.LayoutParams flexGap() {
        LinearLayout.LayoutParams p = flex();
        p.leftMargin = dp(6);
        return p;
    }
    private LinearLayout.LayoutParams gap(int margin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.leftMargin = dp(margin);
        return p;
    }
    private TextView text(String title, int size, int color) {
        TextView view = new TextView(context);
        view.setText(title);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }
    private RippleDrawable surface(int color) {
        int border = color == PANEL || color == DriveStyle.SELECTED ? DriveStyle.BORDER : 0;
        return DriveStyle.button(color, border, dp(10), dp(1));
    }
    private TextView button(String title, int color, Runnable action) {
        TextView view = text(title, 15, color);
        view.setMinHeight(dp(48));
        view.setMinWidth(dp(56));
        view.setPadding(dp(10), 0, dp(10), 0);
        view.setGravity(Gravity.CENTER);
        view.setBackground(surface(PANEL));
        view.setOnClickListener(v -> action.run());
        view.setFocusable(true);
        return view;
    }
}
