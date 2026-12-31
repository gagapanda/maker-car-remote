package cn.makerbot.remote;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

// Keeps the last few 128x64 OLED photos in the app's private directory so a
// photo picked once can be previewed and sent again after the app restarts.
final class OledPhotoStore {
    static final int MAX_PHOTOS = 5;
    static final int PIXEL_BYTES = 128 * 64 / 8;
    private static final byte[] MAGIC = {'O', 'P', 'S', '1'};
    private static final String PREFIX = "photo-";
    private static final String SUFFIX = ".bin";

    static final class Saved {
        final String name;
        final byte[] pixels;
        final long savedAt;
        final File file;

        Saved(String name, byte[] pixels, long savedAt, File file) {
            this.name = name;
            this.pixels = pixels;
            this.savedAt = savedAt;
            this.file = file;
        }
    }

    private final File dir;

    OledPhotoStore(File dir) {
        this.dir = dir;
    }

    // Newest first; unreadable or foreign files are skipped.
    List<Saved> list() {
        List<Saved> entries = entries();
        return new ArrayList<>(entries);
    }

    Saved add(String name, byte[] pixels) throws IOException {
        if (dir == null || pixels == null || pixels.length != PIXEL_BYTES) throw new IOException("bad photo");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create photo directory");
        String clean = cleanName(name);
        List<Saved> existing = entries();
        long now = System.currentTimeMillis();
        for (Saved old : existing) if (old.savedAt >= now) now = old.savedAt + 1;
        // Selecting the same picture again refreshes its entry instead of duplicating it.
        for (Saved old : existing) {
            if (Arrays.equals(old.pixels, pixels)) old.file.delete();
        }
        File target = new File(dir, PREFIX + now + SUFFIX);
        for (int n = 1; target.exists(); n++) target = new File(dir, PREFIX + now + "-" + n + SUFFIX);
        byte[] nameBytes = clean.getBytes(StandardCharsets.UTF_8);
        File temp = new File(dir, target.getName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream(temp))) {
            out.write(MAGIC);
            out.writeByte(nameBytes.length);
            out.write(nameBytes);
            out.write(pixels);
            out.flush();
        } catch (IOException e) {
            temp.delete();
            throw e;
        }
        if (!temp.renameTo(target)) {
            target.delete();
            if (!temp.renameTo(target)) {
                temp.delete();
                throw new IOException("cannot store photo");
            }
        }
        target.setLastModified(now);
        List<Saved> all = entries();
        for (int i = MAX_PHOTOS; i < all.size(); i++) all.get(i).file.delete();
        for (Saved saved : all) {
            if (saved.file.getName().equals(target.getName())) {
                return new Saved(saved.name, saved.pixels, saved.savedAt, saved.file);
            }
        }
        return new Saved(clean, pixels.clone(), now, target);
    }

    private List<Saved> entries() {
        List<Saved> result = new ArrayList<>();
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return result;
        for (File file : files) {
            if (!file.isFile() || !file.getName().startsWith(PREFIX) || !file.getName().endsWith(SUFFIX)) continue;
            Saved saved = read(file);
            if (saved != null) result.add(saved);
        }
        Collections.sort(result, new Comparator<Saved>() {
            @Override public int compare(Saved a, Saved b) {
                int byTime = Long.compare(b.savedAt, a.savedAt);
                return byTime != 0 ? byTime : a.file.getName().compareTo(b.file.getName());
            }
        });
        return result;
    }

    private Saved read(File file) {
        if (file.length() < MAGIC.length + 1 + PIXEL_BYTES || file.length() > 2048) return null;
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            byte[] magic = new byte[MAGIC.length];
            in.readFully(magic);
            if (!Arrays.equals(magic, MAGIC)) return null;
            int nameLength = in.readUnsignedByte();
            if (nameLength == 0 || nameLength > 200) return null;
            byte[] nameBytes = new byte[nameLength];
            in.readFully(nameBytes);
            byte[] pixels = new byte[PIXEL_BYTES];
            in.readFully(pixels);
            if (in.read() != -1) return null;
            return new Saved(new String(nameBytes, StandardCharsets.UTF_8), pixels, file.lastModified(), file);
        } catch (IOException e) {
            return null;
        }
    }

    private static String cleanName(String name) {
        String text = name == null ? "" : name.trim();
        StringBuilder kept = new StringBuilder();
        for (int i = 0; i < text.length() && kept.length() < 32; i++) {
            char c = text.charAt(i);
            if (c >= ' ') kept.append(c);
        }
        if (kept.length() == 0) return "照片";
        String result = kept.toString();
        while (result.getBytes(StandardCharsets.UTF_8).length > 200) result = result.substring(0, result.length() - 1);
        return result;
    }
}
