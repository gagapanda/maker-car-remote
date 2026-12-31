package cn.makerbot.remote;

import java.io.IOException;
import java.util.Locale;

final class PhotoTransfer {
    static final int BLOCKS = 64;
    private final byte[] pixels;
    private final int crc;
    private int next = -1;
    private long deadline;
    private boolean awaiting;

    PhotoTransfer(byte[] pixels) {
        if (pixels.length != BLOCKS * 16) throw new IllegalArgumentException("Invalid OLED frame");
        this.pixels = pixels;
        int value = 0xFFFF;
        for (byte b : pixels) {
            value ^= (b & 0xFF) << 8;
            for (int bit = 0; bit < 8; bit++) {
                value = ((value << 1) ^ ((value & 0x8000) != 0 ? 0x1021 : 0)) & 0xFFFF;
            }
        }
        crc = value;
    }

    synchronized String packet(long now) throws IOException {
        if (awaiting) {
            if (now >= deadline) throw new IOException("Photo ACK timeout");
            return null;
        }
        awaiting = true;
        deadline = now + 1300;
        if (next == -1) return "@PB\n";
        if (next == BLOCKS) return String.format(Locale.ROOT, "@PE%04X\n", crc);
        StringBuilder out = new StringBuilder(37);
        out.append("@PX");
        appendByte(out, next);
        for (int i = 0; i < 16; i++) appendByte(out, pixels[next * 16 + i] & 0xFF);
        return out.append('\n').toString();
    }

    synchronized boolean accept(String message) throws IOException {
        if (!awaiting) throw new IOException("Unexpected photo reply");
        if (next == -1 && message.equals("PIC=BEGIN")) {
            next = 0;
        } else if (next >= 0 && next < BLOCKS && message.equals("PIC=ACK " + (next + 1))) {
            next++;
        } else if (next == BLOCKS && message.equals("PIC=SHOWN")) {
            return true;
        } else {
            throw new IOException("Unexpected photo reply: " + message);
        }
        awaiting = false;
        return false;
    }

    synchronized int sentBlocks() { return Math.max(0, next); }

    private static void appendByte(StringBuilder out, int value) {
        String digits = "0123456789ABCDEF";
        out.append(digits.charAt(value >> 4)).append(digits.charAt(value & 15));
    }
}
