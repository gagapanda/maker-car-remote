package cn.makerbot.remote;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

// A monophonic buzzer score: pairs of (MIDI note, duration in 20 ms ticks).
// Note 0 is a rest; notes must stay within the firmware table C1..B7.
final class Melody {
    static final int TICK_MS = 20;
    static final int MAX_NOTES = 256;
    static final String PHONE_AUDIO_NAME = "手机音频";

    final String name;
    final byte[] notes;

    Melody(String name, byte[] notes) {
        if (notes == null || notes.length == 0 || (notes.length & 1) != 0 || notes.length > MAX_NOTES * 2) {
            throw new IllegalArgumentException("Invalid melody length");
        }
        for (int i = 0; i < notes.length; i += 2) {
            int note = notes[i] & 0xFF;
            int ticks = notes[i + 1] & 0xFF;
            if (ticks == 0 || (note != 0 && (note < 24 || note > 107))) {
                throw new IllegalArgumentException("Invalid note");
            }
        }
        this.name = name;
        this.notes = notes.clone();
    }

    int count() { return notes.length / 2; }

    int durationMs() {
        int total = 0;
        for (int i = 1; i < notes.length; i += 2) total += (notes[i] & 0xFF) * TICK_MS;
        return total;
    }

    // Parses "C4:16 D#4:8 R:16" style text; lengths are in 20 ms ticks.
    static Melody parse(String name, String text) {
        byte[] buffer = new byte[MAX_NOTES * 2];
        int count = 0;
        for (String token : text.trim().split("\\s+")) {
            if (token.isEmpty()) continue;
            int colon = token.indexOf(':');
            if (colon <= 0 || colon == token.length() - 1) {
                throw new IllegalArgumentException("Bad note: " + token);
            }
            int note = parsePitch(token.substring(0, colon));
            int ticks = Integer.parseInt(token.substring(colon + 1));
            if (ticks < 1 || ticks > 255) throw new IllegalArgumentException("Bad length: " + token);
            if (count >= MAX_NOTES) break;
            buffer[count * 2] = (byte) note;
            buffer[count * 2 + 1] = (byte) ticks;
            count++;
        }
        if (count == 0) throw new IllegalArgumentException("Empty melody");
        return new Melody(name, Arrays.copyOf(buffer, count * 2));
    }

    private static int parsePitch(String pitch) {
        if (pitch.equalsIgnoreCase("R")) return 0;
        char letter = Character.toUpperCase(pitch.charAt(0));
        int semitone;
        switch (letter) {
            case 'C': semitone = 0; break;
            case 'D': semitone = 2; break;
            case 'E': semitone = 4; break;
            case 'F': semitone = 5; break;
            case 'G': semitone = 7; break;
            case 'A': semitone = 9; break;
            case 'B': semitone = 11; break;
            default: throw new IllegalArgumentException("Bad pitch: " + pitch);
        }
        int index = 1;
        if (index < pitch.length() && (pitch.charAt(index) == '#' || pitch.charAt(index) == 'b')) {
            semitone += pitch.charAt(index) == '#' ? 1 : -1;
            index++;
        }
        if (index >= pitch.length()) throw new IllegalArgumentException("Missing octave: " + pitch);
        int octave = Integer.parseInt(pitch.substring(index));
        int note = 12 * (octave + 1) + semitone;
        if (note < 24 || note > 107) throw new IllegalArgumentException("Out of range: " + pitch);
        return note;
    }

    static final Melody[] PRESETS = {
        parse("小星星",
                "C4:16 C4:16 G4:16 G4:16 A4:16 A4:16 G4:32 "
              + "F4:16 F4:16 E4:16 E4:16 D4:16 D4:16 C4:32 "
              + "G4:16 G4:16 F4:16 F4:16 E4:16 E4:16 D4:32 "
              + "G4:16 G4:16 F4:16 F4:16 E4:16 E4:16 D4:32 "
              + "C4:16 C4:16 G4:16 G4:16 A4:16 A4:16 G4:32 "
              + "F4:16 F4:16 E4:16 E4:16 D4:16 D4:16 C4:32"),
        parse("欢乐颂",
                "E4:16 E4:16 F4:16 G4:16 G4:16 F4:16 E4:16 D4:16 "
              + "C4:16 C4:16 D4:16 E4:16 E4:24 D4:8 D4:32 "
              + "E4:16 E4:16 F4:16 G4:16 G4:16 F4:16 E4:16 D4:16 "
              + "C4:16 C4:16 D4:16 E4:16 D4:24 C4:8 C4:32"),
        parse("生日快乐",
                "G4:12 G4:4 A4:16 G4:16 C5:16 B4:32 "
              + "G4:12 G4:4 A4:16 G4:16 D5:16 C5:32 "
              + "G4:12 G4:4 G5:16 E5:16 C5:16 B4:16 A4:32 "
              + "F5:12 F5:4 E5:16 C5:16 D5:16 C5:32"),
    };
}
