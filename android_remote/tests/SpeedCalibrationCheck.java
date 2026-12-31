package cn.makerbot.remote;

final class SpeedCalibrationCheck {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static boolean receive(SpeedSync sync, String line, long now) {
        int value = SpeedSync.parse(line);
        return value >= 0 && sync.accept(line, value, now);
    }

    public static void main(String[] args) {
        SpeedSync sync = new SpeedSync(5);
        sync.probe();
        check(!sync.ready() && sync.next(0,true) == null, "overwrote initial speed");
        check(receive(sync,"SPEED_PWM=0",1) && sync.ready() && !sync.legacyFallback(),"startup zero");
        for (int raw = 0; raw <= 255; raw++) {
            check(receive(sync,"manual_speed=" + raw,10), "invalid button response");
            check(sync.manualPwm()==raw && sync.next(11,false)==null, "feedback loop");
            check(SpeedSync.gear(raw)==(raw==0 ? 0 : Math.max(1, Math.round(raw*9/255f))), "wrong gear");
            sync.temporary(4);
            check("4".equals(sync.next(12,false)), "automatic speed");
            sync.restore();
            int gear = SpeedSync.gear(raw);
            String expected = raw==SpeedSync.pwm(gear) ? Integer.toString(gear) : "@V=" + raw + "\n";
            check(expected.equals(sync.next(13,false)), "rounded restoration");
        }
        sync.select(2);
        sync.next(200,false);
        sync.select(8);
        check(!receive(sync,"speed=56",210) && "8".equals(sync.next(211,false)), "stale slider echo");
        check(!receive(sync,"SPEED_PWM=56",230) && sync.manualPwm()==226, "late poll");
        check(!receive(sync,"speed=226",240) && sync.next(241,false)==null, "echo generated traffic");
        check("@V?\n".equals(sync.next(5000,true)) && sync.next(5001,true)==null, "query pacing");
        sync.select(3);
        check(receive(sync,"manual_speed=0",5100) && sync.next(5101,false)==null, "manual stop lost");
        for (String bad:new String[]{"speed=-1","manual_speed=256","SPEED_PWM=12x","speed=","speed=+5"})
            check(!receive(sync,bad,6000), "invalid reply");
        SpeedSync old = new SpeedSync(4);
        old.probe();
        check(old.legacyFallback() && "4".equals(old.next(2000,true)) &&
                old.next(5000,true)==null,"legacy fallback");

        ChassisSettings.Reply reply = new ChassisSettings.Reply();
        for(String line:new String[]{"MIN_PWM=100","LEFT_TRIM=3","RIGHT_TRIM=-4","TURN_OFFSET_DEG=3"})
            reply.accept(line);
        check(!reply.result().split(),"legacy calibration");
        reply.accept("TURN_LEFT_DEG=3");
        check(reply.result()==null,"half updated");
        reply.accept("TURN_RIGHT_DEG=-2");
        check(reply.result().applyCommand().equals("@P=100\n@L=3\n@R=-4\n@I=3\n@N=-2\n@?\n"),"split write");
        reply.accept("TURN_RIGHT_DEG=-16");
        check(reply.result()==null,"invalid turn");
        System.out.println("Speed handshakes, 256 PWM values, echo races and independent offsets: PASS");
    }
}
