package cn.makerbot.remote;

import java.io.IOException;

// Uploads a Melody to the car in @MA packets of 8 notes, then starts playback.
// Mirrors PhotoTransfer: one outstanding line at a time, waiting for the reply.
final class MusicTransfer {
    static final int NOTES_PER_PACKET = 8;
    private static final int MAX_NOTES = 256;

    private final byte[] notes;
    private final int count;
    private int offset;
    private int stage;      // 0 clear, 1 append, 2 play
    private int inFlight = -1;
    private boolean awaiting;
    private long deadline;

    MusicTransfer(byte[] notes) {
        if (notes == null || notes.length == 0 || (notes.length & 1) != 0 || notes.length > MAX_NOTES * 2) {
            throw new IllegalArgumentException("Invalid melody");
        }
        this.notes = notes;
        this.count = notes.length / 2;
    }

    synchronized String packet(long now) throws IOException {
        if (awaiting) {
            if (now >= deadline) throw new IOException("Music reply timeout");
            return null;
        }
        awaiting = true;
        deadline = now + 2000;
        if (stage == 0) {
            inFlight = -1;
            return "@MC\n";
        }
        if (stage == 1) {
            int chunk = Math.min(NOTES_PER_PACKET, count - offset);
            StringBuilder out = new StringBuilder(38);
            out.append("@MA");
            for (int i = 0; i < chunk; i++) {
                appendByte(out, notes[(offset + i) * 2] & 0xFF);
                appendByte(out, notes[(offset + i) * 2 + 1] & 0xFF);
            }
            inFlight = chunk;
            return out.append('\n').toString();
        }
        inFlight = -1;
        return "@M1\n";
    }

    synchronized boolean accept(String message) throws IOException {
        if (!awaiting) throw new IOException("Unexpected music reply");
        awaiting = false;
        if (stage == 0) {
            if (!message.equals("MUSIC=CLEARED")) throw new IOException(message);
            stage = 1;
            return false;
        }
        if (stage == 1) {
            if (!message.equals("MUSIC=ACK " + (offset + inFlight))) throw new IOException(message);
            offset += inFlight;
            inFlight = -1;
            if (offset >= count) stage = 2;
            return false;
        }
        if (!message.startsWith("MUSIC=PLAY ")) throw new IOException(message);
        return true;
    }

    synchronized int percent() { return offset * 100 / count; }

    private static void appendByte(StringBuilder out, int value) {
        String digits = "0123456789ABCDEF";
        out.append(digits.charAt(value >> 4)).append(digits.charAt(value & 15));
    }
}
