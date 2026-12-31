package cn.makerbot.remote;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;

// Persists the melody extracted from the last phone audio file so the app can
// replay it after a restart without opening the system picker again.
final class MelodyStore {
    private static final byte[] MAGIC = {'M', 'E', 'L', '1'};
    private static final int MAX_NAME_BYTES = 200;
    private final File file;

    MelodyStore(File file) {
        this.file = file;
    }

    Melody load() {
        if (file == null || !file.isFile() || file.length() < 12 || file.length() > 2048) return null;
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            byte[] magic = new byte[MAGIC.length];
            in.readFully(magic);
            if (!Arrays.equals(magic, MAGIC)) return null;
            String name = in.readUTF();
            int count = in.readUnsignedShort();
            if (count <= 0 || count > Melody.MAX_NOTES) return null;
            byte[] notes = new byte[count * 2];
            in.readFully(notes);
            if (in.read() != -1) return null;
            if (name.trim().isEmpty() || name.length() > 60) name = Melody.PHONE_AUDIO_NAME;
            return new Melody(name, notes);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    boolean save(Melody melody) {
        if (melody == null || file == null) return false;
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return false;
        String name = melody.name == null || melody.name.trim().isEmpty() ? Melody.PHONE_AUDIO_NAME : melody.name.trim();
        if (name.length() > 60) name = name.substring(0, 60);
        while (name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_NAME_BYTES && name.length() > 1) {
            name = name.substring(0, name.length() - 1);
        }
        File temp = new File(parent, file.getName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream(temp))) {
            out.write(MAGIC);
            out.writeUTF(name);
            out.writeShort(melody.count());
            out.write(melody.notes);
            out.flush();
        } catch (IOException e) {
            temp.delete();
            return false;
        }
        if (!temp.renameTo(file)) {
            file.delete();
            if (!temp.renameTo(file)) {
                temp.delete();
                return false;
            }
        }
        return true;
    }
}
