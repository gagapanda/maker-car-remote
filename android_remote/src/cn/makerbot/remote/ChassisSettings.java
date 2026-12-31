package cn.makerbot.remote;

import java.util.Arrays;

final class ChassisSettings {
    enum Field {
        MIN_PWM('P', "MIN_PWM", "最低起步 PWM", 80, 150, 100),
        LEFT_TRIM('L', "LEFT_TRIM", "左履带补偿", -40, 40, 0),
        RIGHT_TRIM('R', "RIGHT_TRIM", "右履带补偿", -40, 40, 0),
        TURN_OFFSET('T', "TURN_OFFSET_DEG", "90° 共用补偿", -15, 15, 0),
        LEFT_ANGLE('I', "TURN_LEFT_DEG", "左转 90° 补偿", -15, 15, 0),
        RIGHT_ANGLE('N', "TURN_RIGHT_DEG", "右转 90° 补偿", -15, 15, 0);

        boolean visible(boolean split) {
            if (this == TURN_OFFSET) return !split;
            return split || (this != LEFT_ANGLE && this != RIGHT_ANGLE);
        }

        final char command;
        final String prefix, label;
        final int min, max, defaultValue;

        Field(char command, String key, String label, int min, int max, int defaultValue) {
            this.command = command;
            this.prefix = key + "=";
            this.label = label;
            this.min = min;
            this.max = max;
            this.defaultValue = defaultValue;
        }

        int parse(String text) {
            int value = Integer.parseInt(text.trim());
            if (value < min || value > max) throw new IllegalArgumentException(label);
            return value;
        }
    }

    private final int[] values;

    ChassisSettings(int[] values) {
        if (values.length != 4 && values.length != Field.values().length)
            throw new IllegalArgumentException("底盘参数数量不正确");
        this.values = values.clone();
        if (split()) this.values[Field.TURN_OFFSET.ordinal()] = this.values[Field.LEFT_ANGLE.ordinal()];
    }

    boolean split() { return values.length == Field.values().length; }

    int get(Field field) { return values[field.ordinal()]; }

    boolean sameAs(ChassisSettings other) {
        return other != null && Arrays.equals(values, other.values);
    }

    String applyCommand() {
        StringBuilder command = new StringBuilder();
        for (Field field : Field.values()) {
            if (!field.visible(split())) continue;
            command.append('@').append(field.command).append('=').append(get(field)).append('\n');
        }
        return command.append("@?\n").toString();
    }

    static final class Reply {
        private final int[] values = new int[Field.values().length];
        private int received;
        private boolean sawSplit;

        boolean accept(String message) {
            for (Field field : Field.values()) {
                if (!message.startsWith(field.prefix)) continue;
                if (field == Field.LEFT_ANGLE || field == Field.RIGHT_ANGLE) sawSplit = true;
                try {
                    values[field.ordinal()] = field.parse(message.substring(field.prefix.length()));
                    received |= 1 << field.ordinal();
                } catch (IllegalArgumentException ignored) {
                    received &= ~(1 << field.ordinal());
                }
                return true;
            }
            return false;
        }

        ChassisSettings result() {
            if (!sawSplit) return received == 15 ? new ChassisSettings(Arrays.copyOf(values, 4)) : null;
            if (received != (1 << values.length) - 1 ||
                    values[Field.TURN_OFFSET.ordinal()] != values[Field.LEFT_ANGLE.ordinal()]) return null;
            return new ChassisSettings(values);
        }
    }
}
