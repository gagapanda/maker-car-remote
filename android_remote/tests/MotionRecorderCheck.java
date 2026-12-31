package cn.makerbot.remote;

final class MotionRecorderCheck {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    public static void main(String[] args) {
        MotionRecorder r = new MotionRecorder(0);
        r.sample(100,0,0,5);
        check(r.finish(120)==null,"empty recording");
        r.sample(1000,.4f,-.7f,3);
        r.sample(1300,.44f,-.69f,3);
        r.sample(1500,0,0,3);
        r.sample(1800,-.45f,.65f,4);
        r.sample(2200,0,0,4);
        ActionProgram plan = r.finish(3000);
        check(plan.encode().equals("1;VECTOR:500,40,-70,3;WAIT:300;VECTOR:400,-45,65,4"),"recording round trip");
        check(ActionProgram.decode(plan.encode()).steps.size()==3,"cannot replay");
        r = new MotionRecorder(0);
        for(int i=0;i<24;i++)check(r.sample(i*200,i%2==0?.6f:-.6f,0,2),"short take");
        check(!r.sample(4800,.6f,0,2) && r.finish(4800).steps.size()==24,"step cap");
        r = new MotionRecorder(0);
        for(int i=0;i<45000;i+=100)r.sample(i,0,-1,1);
        check(!r.sample(45000,0,-1,1) && r.finish(45000).steps.size()==9,"duration cap");
        System.out.println("Recording, jitter, pauses, serialization, step and duration limits: PASS");
    }
}
