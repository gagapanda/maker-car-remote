package cn.makerbot.remote;

final class TiltInputCheck {
    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    public static void main(String[] args) {
        float[][] forward = {{0,-5},{-5,0},{0,5},{5,0}};
        float[][] right = {{-5,0},{0,5},{5,0},{0,-5}};
        for (int i = 0; i < 4; i++) {
            TiltInput tilt = new TiltInput();
            check(!tilt.begin(0), "missing sample");
            tilt.sample(0,0,9.8f,i,10,10);
            check(tilt.begin(11), "arming");
            tilt.sample(0.4f,0,9.8f,i,100,100);
            check(tilt.x()==0 && tilt.y()==0,"dead zone");
            tilt.sample(forward[i][0],forward[i][1],8.5f,i,300,300);
            check(tilt.y() < -0.95 && Math.abs(tilt.x()) < 0.02, "forward " + i);
            tilt.sample(right[i][0],right[i][1],8.5f,i,535,535);
            check(tilt.x() > 0.95 && Math.abs(tilt.y()) < 0.03, "right " + i);
            check(!tilt.active(785), "stale");
            tilt.sample(0,0,9.8f,i,820,820);
            check(!tilt.active(820) && tilt.x()==0,"stale resumed");
            tilt.sample(2,0,9.5f,i,1150,1150);
            check(tilt.begin(1150), "neutral");
            tilt.sample(2,0,9.5f,i,1200,1200);
            check(tilt.x()==0 && tilt.y()==0, "recenter");
            tilt.sample(0,0,-9.8f,i,1220,1220);
            check(!tilt.active(1220), "inverted");
            tilt.sample(0,0,9.8f,i,1300,1300);
            tilt.begin(1300);
            tilt.release();
            tilt.sample(4,0,9,i,1320,1320);
            check(!tilt.active(1320) && tilt.x()==0, "released");
        }
        System.out.println("Tilt directions, calibration, release and stale samples: PASS");
    }
}
