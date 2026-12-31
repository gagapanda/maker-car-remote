package cn.makerbot.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.text.InputFilter;
import android.widget.EditText;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** File/text exchange only creates editable drafts. It has no access to the car. */
final class PlanExchange {
    private static final String PREFIX = "MakerCar/1:";
    private static final int LIMIT = 2048;
    static final int SAVE = 81, OPEN = 82;
    private final Activity host;
    private final BlockEditor editor;
    private final Runnable beforePicker;
    String pending;

    PlanExchange(Activity host, BlockEditor editor, Runnable beforePicker) {
        this.host = host;
        this.editor = editor;
        this.beforePicker = beforePicker;
    }

    void share(ActionProgram plan) {
        String text = PREFIX + plan.encode();
        new AlertDialog.Builder(host).setTitle("分享方案 · " + plan.summary())
                .setItems(new String[]{"导出方案文件 (.txt)", "分享方案码"}, (d, i) -> {
                    if (i == 0) {
                        pending = text;
                        pick(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                .putExtra(Intent.EXTRA_TITLE, "MakerCar-" + System.currentTimeMillis() + ".txt"), SAVE);
                    } else {
                        try {
                            host.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND)
                                    .setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "分享方案码"));
                        } catch (ActivityNotFoundException e) { toast("没有可用的分享应用"); }
                    }
                }).setNegativeButton("取消", null).show();
    }

    void open() {
        EditText code = new EditText(host);
        code.setHint("粘贴 MakerCar 方案码，或选文件");
        code.setMaxLines(4);
        code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(LIMIT)});
        new AlertDialog.Builder(host).setTitle("导入至编辑器").setView(code)
                .setPositiveButton("读方案码", (d,w) -> load(code.getText().toString()))
                .setNeutralButton("选文件", (d,w) -> pick(new Intent(Intent.ACTION_OPEN_DOCUMENT), OPEN))
                .setNegativeButton("取消", null).show();
    }

    private void pick(Intent intent, int request) {
        try {
            host.startActivityForResult(intent.addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain"), request);
            beforePicker.run();
        } catch (ActivityNotFoundException | SecurityException e) {
            pending = null;
            toast("无法打开文件选择器");
        }
    }

    private void load(String text) {
        if (host.isFinishing() || host.isDestroyed()) return;
        try {
            text = text.trim();
            if (!text.startsWith(PREFIX)) throw new IllegalArgumentException();
            editor.showPlan(ActionProgram.decode(text.substring(PREFIX.length())));
        } catch (IllegalArgumentException e) {
            toast("方案格式或参数无效，已保留原方案");
        }
    }

    void result(int request, Uri uri) {
        String snapshot = pending;
        pending = null;
        if (uri == null) return;
        if (request == SAVE && snapshot == null) { toast("请重新导出方案"); return; }
        new Thread(() -> {
            try {
                if (request == SAVE) {
                    try (OutputStream out = host.getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new IOException();
                        out.write(snapshot.getBytes(StandardCharsets.UTF_8));
                    }
                    host.runOnUiThread(() -> toast("方案文件已保存"));
                } else {
                    try (InputStream in = host.getContentResolver().openInputStream(uri)) {
                        if (in == null) throw new IOException();
                        ByteArrayOutputStream data = new ByteArrayOutputStream();
                        byte[] buffer = new byte[512];
                        int n;
                        while ((n = in.read(buffer)) != -1) {
                            if (data.size() + n > LIMIT) throw new IOException();
                            data.write(buffer, 0, n);
                        }
                        String text = data.toString("UTF-8");
                        host.runOnUiThread(() -> load(text));
                    }
                }
            } catch (IOException | RuntimeException e) {
                host.runOnUiThread(() -> toast("文件读写失败，请选择有效的方案文件"));
            }
        }, "plan-file").start();
    }

    private void toast(String text) {
        Toast.makeText(host.getApplicationContext(), text, Toast.LENGTH_SHORT).show();
    }
}
