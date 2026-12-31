package cn.makerbot.remote;

import java.util.Locale;

final class LabSeriesCheck {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    public static void main(String[] args) {
        for (String line : new String[] {null, "LAB=1", "TEL=0,1,2,3,4,5,6", "TEL=0,1,2,3,4,5,6,7,",
                "TEL=4294967296,0,0,0,0,0,0,0", "TEL=1,0,0,0,-4,0,0,0", "TEL=123,2,a,1,2,3,4,0",
                "TEL=0,0,0,0,0,-256,0,0", "TEL=1,0,0,0,0,0,256,0", "TEL=0,1,2,3,4,5,6,128"})
            check(LabSample.parse(line, 0, 0) == null, "invalid packet accepted " + line);

        LabSeries data = new LabSeries();
        LabSample a = LabSample.parse("TEL=4294967295,90001,-215,-5,34,-255,254,26", 3500, 67);
        LabSample b = LabSample.parse("TEL=209,12,0,0,-1,0,0,7", 3710, -1);
        check(a != null && a.millis == 0xffffffffL && a.yaw10 == 90001, "integer overflow");
        check(a.has(LabSample.IMU | LabSample.HEADING) && !a.has(LabSample.LOCKED), "flags");
        check(LabSeries.Metric.ERROR.value(a) == -0.5, "tenths");
        check(Double.isNaN(LabSeries.Metric.ERROR.value(b)), "no heading lock");
        check(Double.isNaN(LabSeries.Metric.RANGE.value(b)), "invalid distance");
        data.start();
        data.add(a);
        data.add(b);
        data.add(a);
        data.stop();
        check(data.replay && data.end() == 1 && data.duration() == 210, "wrap / timestamps");
        data.cursor = 0;
        check(data.shown().get(data.end()) == a, "replay selection");
        check(data.summary(LabSeries.Metric.RANGE).contains("均值 34cm"), "invalid range diluted mean");
        check(data.summary(LabSeries.Metric.PWM).contains("-255 至 254"), "unsigned PWM");
        Locale.setDefault(Locale.GERMANY);
        String[] csv = data.csv().split("\r\n");
        check(csv.length == 3 && csv[0].split(",").length == 17, "CSV shape");
        check(csv[1].equals("0,4294967295,9000.1,-21.5,-0.5,34,OK,-255,254,67,0,1,0,1,1,0,0"), csv[1]);
        check(csv[2].equals("210,209,,,,,NO_ECHO,0,0,,1,1,1,0,0,0,0"), csv[2]);
        data.start();
        check(!data.replay && data.saved.isEmpty(), "new run");
        for (int i = 0; i < 4000; i++)
            data.add(LabSample.parse("TEL=10,0,0,0,0,0,0,0", 4000 + i * 200L, 60));
        check(!data.recording && data.replay && data.saved.size() == 3000, "cap");
        check(data.end() == 2999 && data.duration() == 599800, "kept earliest and latest recorded point");
        check(data.live.size() <= 76, "bounded live view");
        System.out.println("Telemetry parsing, stale data gaps, replay, bounded capture and CSV: PASS");
    }
}
