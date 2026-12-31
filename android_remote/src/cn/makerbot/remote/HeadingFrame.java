package cn.makerbot.remote;

/** Phone azimuth is clockwise. The vehicle reports counterclockwise yaw. */
final class HeadingFrame {
    private final double phoneZero;
    private int previousCarYaw;
    private long carDeltaTenths;

    HeadingFrame(double phoneAzimuth, int carYawTenths) {
        phoneZero = phoneAzimuth;
        previousCarYaw = carYawTenths;
    }

    double clockwiseDegrees(double phoneAzimuth, int carYawTenths) {
        // The Mega reports a signed 16-bit int. Unwrap across its counter boundary.
        carDeltaTenths += (short) (carYawTenths - previousCarYaw);
        previousCarYaw = carYawTenths;
        double angle = (phoneZero - phoneAzimuth - carDeltaTenths / 10.0) % 360.0;
        return angle < -180 ? angle + 360 : angle > 180 ? angle - 360 : angle;
    }
}
