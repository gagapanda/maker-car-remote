// Bluetooth control, obstacle stop, OLED status, and light/horn for this ATmega2560 car.
// Left motor: M3 (D11/D10). Right motor: M1 (D7/D6).
// Keep the tracks off the ground for the first direction check.

#include <Arduino.h>
#include <Wire.h>
#include <avr/interrupt.h>
#ifdef __AVR__
#include <avr/pgmspace.h>
#else
#define PROGMEM
#define pgm_read_word(address) (*(const uint16_t *)(address))
#endif
#include <math.h>
#include <stdio.h>
#include <string.h>
#include "DriveTuning.h"

namespace {

constexpr uint8_t LEFT_FORWARD_PIN = 11;
constexpr uint8_t LEFT_REVERSE_PIN = 10;
constexpr uint8_t RIGHT_FORWARD_PIN = 7;
constexpr uint8_t RIGHT_REVERSE_PIN = 6;

// Change these after checking which way each track moves on an F command.
constexpr bool LEFT_INVERTED = true;
constexpr bool RIGHT_INVERTED = true;

constexpr unsigned long BAUD_RATE = 9600;
constexpr unsigned long COMMAND_TIMEOUT_MS = 1500;
constexpr unsigned long JOYSTICK_TIMEOUT_MS = 500;
constexpr unsigned long MOTOR_STEP_MS = 10;
constexpr int16_t MOTOR_RISE_STEP = 10;
constexpr int16_t MOTOR_FALL_STEP = 20;
constexpr unsigned long MOTOR_REVERSE_PAUSE_MS = 20;
// Start blending toward a pivot when steering exceeds three times the throttle.
constexpr int PIVOT_STEERING_RATIO = 3;
constexpr uint16_t ALARM_DEFAULT_DISTANCE_CM = 10;
constexpr uint16_t ALARM_MIN_DISTANCE_CM = 5;
constexpr uint16_t ALARM_MAX_DISTANCE_CM = 100;
constexpr int ALARM_EEPROM_ADDR = 32;
constexpr uint8_t ALARM_EEPROM_MAGIC = 0xB7;
constexpr unsigned long ALARM_BEEP_INTERVAL_MS = 1000;
constexpr uint16_t ALARM_BEEP_HZ = 2000;
constexpr uint16_t ALARM_BEEP_MS = 120;
// Buzzer music: each note is two bytes (MIDI note, duration in 20 ms ticks).
// Note 0 is a rest; notes outside the table range are clamped when played.
constexpr uint8_t MUSIC_MIN_NOTE = 24;  // C1
constexpr uint8_t MUSIC_MAX_NOTE = 107; // B7
constexpr uint8_t MUSIC_TICK_MS = 20;
constexpr uint16_t MUSIC_MAX_NOTES = 256;
constexpr uint16_t MUSIC_ARTICULATION_MS = 20;
// C1 .. B7, equal temperament, rounded to Hz.
const uint16_t MUSIC_NOTE_FREQS[] PROGMEM = {
    33,   35,   37,   39,   41,   44,   46,   49,   52,   55,   58,   62,   // C1
    65,   69,   73,   78,   82,   87,   92,   98,   104,  110,  117,  123,  // C2
    131,  139,  147,  156,  165,  175,  185,  196,  208,  220,  233,  247,  // C3
    262,  277,  294,  311,  330,  349,  370,  392,  415,  440,  466,  494,  // C4
    523,  554,  587,  622,  659,  698,  740,  784,  831,  880,  932,  988,  // C5
    1047, 1109, 1175, 1245, 1319, 1397, 1480, 1568, 1661, 1760, 1865, 1976, // C6
    2093, 2217, 2349, 2489, 2637, 2794, 2960, 3136, 3322, 3520, 3729, 3951, // C7
};
constexpr unsigned long RANGE_INTERVAL_MS = 70;
constexpr unsigned long ECHO_TIMEOUT_US = 25000;
constexpr uint16_t RANGE_TICK_US = 50;
constexpr uint16_t RANGE_COUNTS_PER_US = F_CPU / 8UL / 1000000UL;
constexpr uint16_t RANGE_SAMPLE_COUNTS = RANGE_TICK_US * RANGE_COUNTS_PER_US;
constexpr uint16_t RANGE_TIMEOUT_COUNTS = ECHO_TIMEOUT_US * RANGE_COUNTS_PER_US;
constexpr unsigned long RANGE_RESULT_DEADLINE_MS = ECHO_TIMEOUT_US / 1000UL + 5;
static_assert(RANGE_COUNTS_PER_US > 0 && ECHO_TIMEOUT_US * RANGE_COUNTS_PER_US < 65536UL,
              "Timer5 echo timeout must fit a 16-bit counter");
constexpr uint16_t STOP_DISTANCE_CM = 10;
constexpr uint16_t CLEAR_DISTANCE_CM = 13;
constexpr uint8_t DEFAULT_SPEED = 140;
constexpr uint8_t ULTRASONIC_TRIG_PIN = 30;
constexpr uint8_t ULTRASONIC_ECHO_PIN = 31;
constexpr uint8_t BUZZER_PIN = 4;
constexpr uint8_t RGB_RED_PIN = 3;
constexpr uint8_t RGB_GREEN_PIN = 2;
constexpr uint8_t RGB_BLUE_PIN = 5;
constexpr bool RGB_ACTIVE_LOW = true;
constexpr uint8_t OLED_SDA_PIN = 25;
constexpr uint8_t OLED_SCL_PIN = 26;
constexpr uint8_t OLED_COLUMN_OFFSET = 0;  // Try 2 if a SH1106 display is shifted.
constexpr unsigned long OLED_FRAME_INTERVAL_MS = 120;
constexpr unsigned long OLED_CHUNK_INTERVAL_MS = 2;
constexpr uint8_t OLED_WIDTH = 128;
constexpr uint8_t OLED_PAGES = 8;
constexpr uint8_t OLED_CHUNK = 16;
constexpr uint8_t PHOTO_BLOCKS = OLED_WIDTH * OLED_PAGES / OLED_CHUNK;
constexpr unsigned long PHOTO_TIMEOUT_MS = 2000;
constexpr uint8_t AUTO_PWM = 105;
constexpr unsigned long AUTO_REVERSE_MS = 280;
constexpr unsigned long AUTO_SETTLE_MS = 150;
constexpr unsigned long AUTO_SENSOR_GRACE_MS = 700;
constexpr unsigned long AUTO_CLEAR_RUN_MS = 1500;
constexpr unsigned long AUTO_MAX_RUN_MS = 15000;
constexpr uint8_t AUTO_MAX_ATTEMPTS = 3;
constexpr uint8_t BUTTON_PINS[4] = {36, 35, 34, 33};  // K1 through K4.
constexpr unsigned long BUTTON_DEBOUNCE_MS = 35;
constexpr unsigned long BUTTON_UNLOCK_HOLD_MS = 2000;
constexpr uint8_t BUTTON_SPEED_STEP = 20;
constexpr unsigned long IMU_SAMPLE_US = 10000;
constexpr unsigned long IMU_I2C_CLOCK_HZ = 100000;
constexpr uint8_t MPU6050_ID = 0x68;
constexpr uint8_t MPU6500_ID = 0x70;
constexpr unsigned long IMU_MAX_GAP_US = 100000;
constexpr uint16_t IMU_CAL_SAMPLES = 200;
constexpr unsigned long IMU_CAL_TIMEOUT_MS = 8000;
constexpr float GYRO_Z_SIGN = 1.0f;  // Positive yaw must mean physical left/CCW.
constexpr float HEADING_KP = 3.0f;
constexpr float HEADING_KD = 0.8f;
constexpr int MAX_HEADING_CORRECTION = 55;
constexpr float MAX_STRAIGHT_ERROR_DEG = 25.0f;
constexpr int TURN_MIN_PWM = 95;
constexpr int TURN_MAX_PWM = 140;
constexpr uint8_t TURN_ANGLE_DEG = 90;
constexpr unsigned long TURN_TIMEOUT_MS = 4000;
constexpr unsigned long TURN_HEARTBEAT_TIMEOUT_MS = 500;

enum Motion : uint8_t { STOP, FORWARD, BACKWARD, LEFT, RIGHT, JOYSTICK };
enum AutoPhase : uint8_t { AUTO_OFF, AUTO_WAIT_CLEAR, AUTO_FORWARD,
                           AUTO_REVERSE, AUTO_TURN };
enum RangePhase : uint8_t { RANGE_IDLE, RANGE_WAIT_RISE, RANGE_WAIT_FALL, RANGE_READY };
enum ImuState : uint8_t { IMU_MISSING, IMU_CALIBRATING, IMU_READY, IMU_FAULT, IMU_CAL_FAILED };

struct Motor {
  uint8_t forwardPin;
  uint8_t reversePin;
  bool inverted;
  int16_t targetPwm;
  int16_t appliedPwm;
  int8_t lastDirection;
  unsigned long stoppedAt;
};

struct ButtonState {
  uint8_t pin;
  uint8_t idleLevel;
  uint8_t lastSample;
  uint8_t stableLevel;
  unsigned long changedMs;
  unsigned long pressedMs;
};

Motor leftMotor{LEFT_FORWARD_PIN, LEFT_REVERSE_PIN, LEFT_INVERTED, 0, 0, 0, 0};
Motor rightMotor{RIGHT_FORWARD_PIN, RIGHT_REVERSE_PIN, RIGHT_INVERTED, 0, 0, 0, 0};
Motion motion = STOP;
int8_t joystickThrottle = 0;
int8_t joystickSteering = 0;
uint8_t speedValue = DEFAULT_SPEED;
unsigned long lastMotionCommandMs = 0;
unsigned long lastRangeMs = 0;
volatile RangePhase rangePhase = RANGE_IDLE;
volatile uint16_t rangeStartTicks = 0;
volatile uint16_t rangeRiseTicks = 0;
volatile uint16_t rangePulseTicks = 0;
volatile uint16_t buzzerHalfPeriodTicks = 0;
volatile uint16_t buzzerHalfCycles = 0;
volatile bool buzzerHigh = false;
uint16_t lastDistanceCm = 0;
unsigned long lastEchoDurationUs = 0;
unsigned long lastRangeResultMs = 0;
bool rangeHasResult = false;
bool rangeFault = false;
uint8_t clearReadings = 0;
bool distanceValid = false;
bool frontBlocked = true;  // Wait for two clear measurement cycles before driving forward.
bool avoidanceEnabled = true;
bool lightsEnabled = true;
bool lightsInitialized = false;
uint8_t shownRed = 0;
uint8_t shownGreen = 0;
uint8_t shownBlue = 0;
bool oledReady = false;
uint8_t oledAddress = 0;
unsigned long lastOledFrameMs = 0;
unsigned long lastOledChunkMs = 0;
uint8_t oledFrame[OLED_PAGES][OLED_WIDTH] = {};
uint8_t oledDirty[OLED_PAGES] = {};
uint8_t photoPixels[OLED_WIDTH * OLED_PAGES] = {};
bool oledPhotoVisible = false;
uint8_t photoNextBlock = 0;
uint16_t photoCrc = 0xFFFF;
unsigned long photoLastPacketMs = 0;
bool autoMode = false;
bool alarmEnabled = false;
bool alarmBeeped = false;
uint16_t alarmDistanceCm = ALARM_DEFAULT_DISTANCE_CM;
unsigned long lastAlarmBeepMs = 0;
uint8_t musicNotes[MUSIC_MAX_NOTES * 2] = {};
uint16_t musicNoteCount = 0;
uint16_t musicCursor = 0;
bool musicPlaying = false;
unsigned long musicNoteStartedMs = 0;
unsigned long musicNoteDurationMs = 0;
HardwareSerial *musicPort = nullptr;
HardwareSerial *alarmPort = &Serial;
HardwareSerial *speedPort = nullptr;
bool alarmHit = false;
AutoPhase autoPhase = AUTO_OFF;
unsigned long autoPhaseStartedMs = 0;
unsigned long autoStartedMs = 0;
uint8_t autoAttempts = 0;
bool turnLeftNext = true;
bool stopLatched = false;
bool stopUnlockEligible = false;
ButtonState buttons[4] = {};
ImuState imuState = IMU_MISSING;
uint8_t imuAddress = 0;
uint8_t imuIdentity = 0;
unsigned long imuLastSampleUs = 0;
unsigned long imuCalStartedMs = 0;
uint16_t imuCalCount = 0;
int32_t imuCalSumZ = 0;
int16_t imuCalMin[3] = {};
int16_t imuCalMax[3] = {};
float gyroBiasZ = 0;
float yawDegrees = 0;
float yawRateDps = 0;
float headingTarget = 0;
Motion headingMotion = STOP;
bool headingLocked = false;
bool turnActive = false;
bool turnRequiresHeartbeat = false;
Motion turnDirection = STOP;
float turnStartYaw = 0;
float turnTargetYaw = 0;
unsigned long turnStartedMs = 0;
unsigned long lastTurnHeartbeatMs = 0;
uint8_t turnPwmValue = TURN_MAX_PWM;
unsigned long lastDriveControlUs = 0;
unsigned long lastMotorStepMs = 0;

HardwareSerial *const ports[] = {&Serial, &Serial1, &Serial2, &Serial3};
HardwareSerial *lastMotionPort = &Serial;
HardwareSerial *photoSender = nullptr;
tuning::Storage tuningStorage;
tuning::Settings driveTuning = tuning::DEFAULT_SETTINGS;

struct TuningInput {
  bool active;
  bool discard;
  bool telemetryPending;
  uint8_t length;
  char data[4 + OLED_CHUNK * 2];
};
TuningInput tuningInputs[sizeof(ports) / sizeof(ports[0])]{};

uint8_t driveSpeed() { return autoMode ? AUTO_PWM : speedValue; }

bool frontProtectionBlocks() { return avoidanceEnabled && frontBlocked; }

bool movingForward() {
  return motion == FORWARD || (motion == JOYSTICK && joystickThrottle > 0);
}

void playBeep(uint16_t frequencyHz, uint16_t durationMs) {
  // Timer2 is needed for motor PWM on D10. Use Timer5 compare B for the buzzer.
  const uint16_t halfPeriodTicks = (F_CPU / 8UL) / (2UL * frequencyHz);
  const uint16_t halfCycles = (2UL * frequencyHz * durationMs) / 1000UL;

  noInterrupts();
  buzzerHalfPeriodTicks = halfPeriodTicks;
  buzzerHalfCycles = halfCycles;
  buzzerHigh = true;
  digitalWrite(BUZZER_PIN, HIGH);
  OCR5B = static_cast<uint16_t>(TCNT5 + halfPeriodTicks);
  TIFR5 = _BV(OCF5B);
  TIMSK5 |= _BV(OCIE5B);
  interrupts();
}

void stopTone() {
  noInterrupts();
  TIMSK5 &= static_cast<uint8_t>(~_BV(OCIE5B));
  buzzerHalfCycles = 0;
  buzzerHigh = false;
  digitalWrite(BUZZER_PIN, LOW);
  interrupts();
}

uint16_t musicNoteFrequency(uint8_t note) {
  if (note == 0) return 0;
  if (note < MUSIC_MIN_NOTE) note = MUSIC_MIN_NOTE;
  if (note > MUSIC_MAX_NOTE) note = MUSIC_MAX_NOTE;
  return pgm_read_word(&MUSIC_NOTE_FREQS[note - MUSIC_MIN_NOTE]);
}

void musicBeginNote(uint16_t index, unsigned long now) {
  musicNoteStartedMs = now;
  const uint8_t note = musicNotes[index * 2];
  const uint8_t ticks = musicNotes[index * 2 + 1] ? musicNotes[index * 2 + 1] : 1;
  const unsigned long total = static_cast<unsigned long>(ticks) * MUSIC_TICK_MS;
  musicNoteDurationMs = total;
  const uint16_t frequency = musicNoteFrequency(note);
  if (frequency == 0) return;
  const uint16_t soundMs = static_cast<uint16_t>(
      total > MUSIC_ARTICULATION_MS ? total - MUSIC_ARTICULATION_MS : total);
  playBeep(frequency, soundMs ? soundMs : 1);
}

void stopMusic() {
  if (!musicPlaying) return;
  musicPlaying = false;
  stopTone();
}

void updateMusic() {
  if (!musicPlaying) return;
  const unsigned long now = millis();
  if (now - musicNoteStartedMs < musicNoteDurationMs) return;
  if (musicCursor >= musicNoteCount) {
    musicPlaying = false;
    if (musicPort) musicPort->println(F("MUSIC=DONE"));
    return;
  }
  musicBeginNote(musicCursor++, now);
}

void applyMotion();
int hexDigit(char value);

const char *imuStatusName() {
  switch (imuState) {
    case IMU_CALIBRATING: return "CAL";
    case IMU_READY: return "READY";
    case IMU_FAULT: return "FAULT";
    case IMU_CAL_FAILED: return "KEEP STILL";
    default: return "MISSING";
  }
}

bool imuRead(uint8_t reg, uint8_t *data, uint8_t count) {
  Wire.beginTransmission(imuAddress);
  Wire.write(reg);
  if (Wire.endTransmission(false) != 0) return false;
  if (Wire.requestFrom(imuAddress, count) != count) return false;
  for (uint8_t i = 0; i < count; ++i) data[i] = static_cast<uint8_t>(Wire.read());
  return true;
}

bool imuWrite(uint8_t reg, uint8_t value) {
  Wire.beginTransmission(imuAddress);
  Wire.write(reg);
  Wire.write(value);
  return Wire.endTransmission() == 0;
}

uint8_t probeImu(HardwareSerial &source, uint8_t address) {
  // Keep probe errors separate so a responding device with a different ID is visible.
  Wire.clearWireTimeoutFlag();
  Wire.beginTransmission(address);
  Wire.write(0x75);  // WHO_AM_I.
  const uint8_t status = Wire.endTransmission(false);
  const uint8_t count = status == 0 ? Wire.requestFrom(address, static_cast<uint8_t>(1)) : 0;
  const bool timedOut = Wire.getWireTimeoutFlag();
  const int identity = count == 1 ? Wire.read() : -1;

  source.print(F("IMU 0x"));
  source.print(address, HEX);
  if (timedOut || status == 5) {
    source.println(F(" I2C_TIMEOUT"));
  } else if (status == 2) {
    source.println(F(" NO_ACK"));
  } else if (status != 0 || identity < 0) {
    source.println(F(" ID_READ_FAILED"));
  } else {
    source.print(F(" ID=0x"));
    source.println(identity, HEX);
    if (identity == MPU6050_ID || identity == MPU6500_ID) {
      return static_cast<uint8_t>(identity);
    }
  }
  return 0;
}

void imuTrip(ImuState state) {
  imuState = state;
  autoMode = false;
  autoPhase = AUTO_OFF;
  turnActive = false;
  headingLocked = false;
  motion = STOP;
  applyMotion();
  lastMotionPort->println(F("IMU STOP: use G status, C recalibrate"));
}

void resetCalibrationWindow() {
  imuCalCount = 0;
  imuCalSumZ = 0;
}

void beginImuCalibration(HardwareSerial &source) {
  autoMode = false;
  autoPhase = AUTO_OFF;
  turnActive = false;
  headingLocked = false;
  motion = STOP;
  applyMotion();
  lastMotionPort = &source;
  Wire.begin();  // Mega hardware I2C: SDA D20, SCL D21.
  Wire.setClock(IMU_I2C_CLOCK_HZ);
  Wire.setWireTimeout(3000, true);
  imuAddress = 0;
  imuIdentity = 0;
  for (uint8_t address = 0x68; address <= 0x69; ++address) {
    imuIdentity = probeImu(source, address);
    if (imuIdentity != 0) {
      imuAddress = address;
      break;
    }
  }
  if (imuAddress == 0) {
    imuState = IMU_MISSING;
    source.println(F("IMU MISSING: see probe results above"));
    return;
  }
  if (!imuWrite(0x6B, 0x01) || !imuWrite(0x1A, 0x03) ||
      !imuWrite(0x19, 0x09) || !imuWrite(0x1B, 0x00) || !imuWrite(0x1C, 0x00) ||
      // The MPU6500 has a separate accelerometer low-pass filter register.
      (imuIdentity == MPU6500_ID && !imuWrite(0x1D, 0x03))) {
    imuTrip(IMU_FAULT);
    return;
  }
  imuState = IMU_CALIBRATING;
  imuCalStartedMs = millis();
  imuLastSampleUs = micros();
  resetCalibrationWindow();
  yawDegrees = 0;
  yawRateDps = 0;
  source.println(F("IMU CAL: keep car still for 2 seconds"));
}

void processImuSample(const int16_t accel[3], const int16_t gyro[3], unsigned long dtUs) {
  if (imuState == IMU_CALIBRATING) {
    if (millis() - imuCalStartedMs >= IMU_CAL_TIMEOUT_MS) {
      imuTrip(IMU_CAL_FAILED);
      return;
    }
    float gravitySquared = 0;
    for (uint8_t i = 0; i < 3; ++i) {
      const float g = accel[i] / 16384.0f;
      gravitySquared += g * g;
      if (imuCalCount == 0) imuCalMin[i] = imuCalMax[i] = gyro[i];
      if (gyro[i] < imuCalMin[i]) imuCalMin[i] = gyro[i];
      if (gyro[i] > imuCalMax[i]) imuCalMax[i] = gyro[i];
      if (gyro[i] < -655 || gyro[i] > 655 ||
          static_cast<int32_t>(imuCalMax[i]) - imuCalMin[i] > 393) {
        resetCalibrationWindow();
        return;
      }
    }
    if (gravitySquared < 0.64f || gravitySquared > 1.44f) {
      resetCalibrationWindow();
      return;
    }
    imuCalSumZ += gyro[2];
    if (++imuCalCount >= IMU_CAL_SAMPLES) {
      gyroBiasZ = imuCalSumZ / static_cast<float>(imuCalCount);
      yawDegrees = 0;
      yawRateDps = 0;
      imuState = IMU_READY;
      lastMotionPort->println(F("IMU READY"));
    }
    return;
  }
  if (imuState != IMU_READY) return;
  if (dtUs > IMU_MAX_GAP_US || gyro[2] <= -32600 || gyro[2] >= 32600) {
    if (motion != STOP) imuTrip(IMU_FAULT);
    return;
  }
  const float rate = (gyro[2] - gyroBiasZ) / 131.0f * GYRO_Z_SIGN;
  yawRateDps = 0.65f * yawRateDps + 0.35f * rate;
  yawDegrees += rate * (dtUs / 1000000.0f);
}

void updateImu() {
  if (imuState != IMU_READY && imuState != IMU_CALIBRATING) return;
  if (imuState == IMU_CALIBRATING && millis() - imuCalStartedMs < 150) return;
  const unsigned long nowUs = micros();
  const unsigned long dtUs = nowUs - imuLastSampleUs;
  if (dtUs < IMU_SAMPLE_US) return;
  imuLastSampleUs = nowUs;
  uint8_t frame[14];
  if (!imuRead(0x3B, frame, sizeof(frame))) { imuTrip(IMU_FAULT); return; }
  int16_t accel[3], gyro[3];
  for (uint8_t i = 0; i < 3; ++i) {
    accel[i] = static_cast<int16_t>((static_cast<uint16_t>(frame[i * 2]) << 8) | frame[i * 2 + 1]);
    gyro[i] = static_cast<int16_t>((static_cast<uint16_t>(frame[8 + i * 2]) << 8) | frame[9 + i * 2]);
  }
  processImuSample(accel, gyro, dtUs);
}

void reportImu(HardwareSerial &source) {
  source.print(F("imu=")); source.println(imuStatusName());
  if (imuIdentity != 0) {
    source.print(F("imu_model="));
    source.println(imuIdentity == MPU6500_ID ? F("MPU6500") : F("MPU6050"));
  }
  source.print(F("yaw_deg10=")); source.println(static_cast<int>(yawDegrees * 10));
  source.print(F("rate_dps10=")); source.println(static_cast<int>(yawRateDps * 10));
  source.print(F("cal_samples=")); source.println(imuCalCount);
}

void updateLights() {
  uint8_t red = 0, green = 0, blue = 0;
  if (stopLatched) {
    red = (millis() / 250UL) % 2 == 0 ? 120 : 0;
  } else if (lightsEnabled) {
    if (frontProtectionBlocks()) {
      red = 80;
    } else if (movingForward()) {
      green = 80;
    } else if (motion == BACKWARD || (motion == JOYSTICK && joystickThrottle < 0)) {
      blue = 80;
    } else if (motion == LEFT || motion == RIGHT || motion == JOYSTICK) {
      red = 60;
      green = 40;
    }
  }
  if (lightsInitialized && red == shownRed && green == shownGreen && blue == shownBlue) return;
  analogWrite(RGB_RED_PIN, RGB_ACTIVE_LOW ? 255 - red : red);
  analogWrite(RGB_GREEN_PIN, RGB_ACTIVE_LOW ? 255 - green : green);
  analogWrite(RGB_BLUE_PIN, RGB_ACTIVE_LOW ? 255 - blue : blue);
  shownRed = red;
  shownGreen = green;
  shownBlue = blue;
  lightsInitialized = true;
}

// The board routes OLED SDA/SCL to D25/D26, not the Mega's hardware I2C pins.
// Use open-drain software I2C so the display module's pull-ups set the bus voltage.
void oledSdaLow() { digitalWrite(OLED_SDA_PIN, LOW); pinMode(OLED_SDA_PIN, OUTPUT); }
void oledSdaRelease() { pinMode(OLED_SDA_PIN, INPUT); }
void oledSclLow() { digitalWrite(OLED_SCL_PIN, LOW); pinMode(OLED_SCL_PIN, OUTPUT); }
void oledSclRelease() { pinMode(OLED_SCL_PIN, INPUT); }
void oledPause() { delayMicroseconds(3); }

void oledStart() {
  oledSdaRelease();
  oledSclRelease();
  oledPause();
  oledSdaLow();
  oledPause();
  oledSclLow();
}

void oledStop() {
  oledSdaLow();
  oledPause();
  oledSclRelease();
  oledPause();
  oledSdaRelease();
  oledPause();
}

bool oledWriteByte(uint8_t value) {
  for (uint8_t bit = 0; bit < 8; ++bit) {
    if (value & 0x80) oledSdaRelease(); else oledSdaLow();
    oledPause();
    oledSclRelease();
    oledPause();
    oledSclLow();
    value <<= 1;
  }
  oledSdaRelease();
  oledPause();
  oledSclRelease();
  oledPause();
  const bool acknowledged = digitalRead(OLED_SDA_PIN) == LOW;
  oledSclLow();
  return acknowledged;
}

bool oledBeginTransmission(uint8_t control) {
  oledStart();
  if (!oledWriteByte(static_cast<uint8_t>(oledAddress << 1)) || !oledWriteByte(control)) {
    oledStop();
    oledReady = false;
    return false;
  }
  return true;
}

bool oledCommands(const uint8_t *commands, uint8_t count) {
  if (!oledBeginTransmission(0x00)) return false;
  bool acknowledged = true;
  for (uint8_t i = 0; i < count; ++i) acknowledged &= oledWriteByte(commands[i]);
  oledStop();
  if (!acknowledged) oledReady = false;
  return acknowledged;
}

uint8_t glyphColumn(char ch, uint8_t column) {
  static const uint8_t digits[10][5] = {
    {0x3E,0x51,0x49,0x45,0x3E}, {0x00,0x42,0x7F,0x40,0x00},
    {0x42,0x61,0x51,0x49,0x46}, {0x21,0x41,0x45,0x4B,0x31},
    {0x18,0x14,0x12,0x7F,0x10}, {0x27,0x45,0x45,0x45,0x39},
    {0x3C,0x4A,0x49,0x49,0x30}, {0x01,0x71,0x09,0x05,0x03},
    {0x36,0x49,0x49,0x49,0x36}, {0x06,0x49,0x49,0x29,0x1E}
  };
  static const uint8_t letters[26][5] = {
    {0x7E,0x11,0x11,0x11,0x7E}, {0x7F,0x49,0x49,0x49,0x36},
    {0x3E,0x41,0x41,0x41,0x22}, {0x7F,0x41,0x41,0x22,0x1C},
    {0x7F,0x49,0x49,0x49,0x41}, {0x7F,0x09,0x09,0x09,0x01},
    {0x3E,0x41,0x49,0x49,0x7A}, {0x7F,0x08,0x08,0x08,0x7F},
    {0x00,0x41,0x7F,0x41,0x00}, {0x20,0x40,0x41,0x3F,0x01},
    {0x7F,0x08,0x14,0x22,0x41}, {0x7F,0x40,0x40,0x40,0x40},
    {0x7F,0x02,0x0C,0x02,0x7F}, {0x7F,0x04,0x08,0x10,0x7F},
    {0x3E,0x41,0x41,0x41,0x3E}, {0x7F,0x09,0x09,0x09,0x06},
    {0x3E,0x41,0x51,0x21,0x5E}, {0x7F,0x09,0x19,0x29,0x46},
    {0x46,0x49,0x49,0x49,0x31}, {0x01,0x01,0x7F,0x01,0x01},
    {0x3F,0x40,0x40,0x40,0x3F}, {0x1F,0x20,0x40,0x20,0x1F},
    {0x3F,0x40,0x38,0x40,0x3F}, {0x63,0x14,0x08,0x14,0x63},
    {0x07,0x08,0x70,0x08,0x07}, {0x61,0x51,0x49,0x45,0x43}
  };
  if (ch >= '0' && ch <= '9') return digits[ch - '0'][column];
  if (ch >= 'A' && ch <= 'Z') return letters[ch - 'A'][column];
  if (ch == ':') return column == 1 || column == 2 ? 0x36 : 0;
  if (ch == '-') return 0x08;
  return 0;
}

bool oledWriteChunk(uint8_t page, uint8_t x, const uint8_t *data) {
  const uint8_t column = x + OLED_COLUMN_OFFSET;
  const uint8_t commands[] = {static_cast<uint8_t>(0xB0 | page),
                              static_cast<uint8_t>(column & 0x0F),
                              static_cast<uint8_t>(0x10 | (column >> 4))};
  if (!oledCommands(commands, sizeof(commands))) return false;
  if (!oledBeginTransmission(0x40)) return false;
  bool acknowledged = true;
  for (uint8_t i = 0; i < OLED_CHUNK && acknowledged; ++i) acknowledged = oledWriteByte(data[i]);
  oledStop();
  if (!acknowledged) oledReady = false;
  return acknowledged;
}

bool oledInitialize() {
  oledPhotoVisible = false;
  photoSender = nullptr;
  oledSdaRelease();
  oledSclRelease();
  oledPause();
  if (digitalRead(OLED_SDA_PIN) != HIGH || digitalRead(OLED_SCL_PIN) != HIGH) return false;
  oledAddress = 0;
  const uint8_t addresses[] = {0x3C, 0x3D};
  for (uint8_t address : addresses) {
    oledStart();
    const bool found = oledWriteByte(static_cast<uint8_t>(address << 1));
    oledStop();
    if (found) { oledAddress = address; break; }
  }
  if (oledAddress == 0) return false;
  oledReady = true;
  const uint8_t commands[] = {
    0xAE, 0xD5, 0x80, 0xA8, 0x3F, 0xD3, 0x00, 0x40,
    0x8D, 0x14, 0x20, 0x02, 0xA1, 0xC8, 0xDA, 0x12,
    0x81, 0x8F, 0xD9, 0xF1, 0xDB, 0x40, 0xA4, 0xA6, 0xAF
  };
  if (!oledCommands(commands, sizeof(commands))) return false;
  // Mark all screen RAM unknown so initialization can finish without a full bus transfer.
  for (uint8_t page = 0; page < OLED_PAGES; ++page) oledDirty[page] = 0xFF;
  lastOledFrameMs = millis() - OLED_FRAME_INTERVAL_MS;
  lastOledChunkMs = millis() - OLED_CHUNK_INTERVAL_MS;
  return true;
}

const char *motionName() {
  switch (motion) {
    case FORWARD: return "FWD";
    case BACKWARD: return "BACK";
    case LEFT: return "LEFT";
    case RIGHT: return "RIGHT";
    case JOYSTICK: return "JOY";
    default: return "STOP";
  }
}

struct OledPage {
  uint8_t number;
  uint8_t *pixels;

  void rect(uint8_t x, uint8_t y, uint8_t width, uint8_t height) {
    const int first = max(static_cast<int>(y), number * 8);
    const int last = min(static_cast<int>(y) + height, number * 8 + 8);
    if (first >= last) return;
    const uint8_t mask = ((1U << (last - first)) - 1) << (first - number * 8);
    const int end = min(static_cast<int>(x) + width, static_cast<int>(OLED_WIDTH));
    for (int col = x; col < end; ++col) pixels[col] |= mask;
  }

  void text(uint8_t x, uint8_t y, const char *value, uint8_t scale) {
    if (y >= number * 8 + 8 || y + 7 * scale <= number * 8) return;
    for (; *value && x < OLED_WIDTH; ++value, x += 6 * scale) {
      for (uint8_t col = 0; col < 5; ++col) {
        const uint8_t bits = glyphColumn(*value, col);
        for (uint8_t bit = 0; bit < 7; ++bit) {
          if (bits & (1U << bit)) rect(x + col * scale, y + bit * scale, scale, scale);
        }
      }
    }
  }

  void center(uint8_t y, const char *value, uint8_t scale) {
    const int width = static_cast<int>(strlen(value)) * 6 * scale - scale;
    text(max(0, (OLED_WIDTH - width) / 2), y, value, scale);
  }
};

const char *oledAction() {
  if (motion == JOYSTICK) {
    if (joystickThrottle == 0) return joystickSteering > 0 ? "RIGHT" : "LEFT";
    if (joystickSteering != 0) return joystickThrottle > 0 ? "ARC FWD" : "ARC BACK";
    return joystickThrottle > 0 ? "FWD" : "BACK";
  }
  return motion == STOP ? "READY" : motionName();
}

void renderOledFrame() {
  const char *mode = musicPlaying ? "MUSIC" : alarmEnabled ? "ALARM" : autoMode ? "AUTO" : "MANUAL";
  const char *title = nullptr;
  const char *detail = oledAction();
  if (stopLatched) {
    title = "STOP";
    detail = "K1 LOCK";
  } else if (imuState != IMU_READY) {
    title = "IMU";
    detail = imuState == IMU_CALIBRATING ? "KEEP STILL" : imuStatusName();
  } else if (avoidanceEnabled && rangeHasResult && frontBlocked) {
    title = "STOP";
    detail = rangeFault ? "RANGE ERR" : "FRONT NEAR";
  }

  char distance[6];
  if (distanceValid) snprintf(distance, sizeof(distance), "%u", static_cast<unsigned>(lastDistanceCm));
  else strcpy(distance, "--");
  const uint8_t distanceX = (OLED_WIDTH - strlen(distance) * 18 - 12) / 2;
  char speedLabel[4];
  const unsigned nearestGear = (static_cast<unsigned>(speedValue) * 9 + 127) / 255;
  const unsigned speedLevel = speedValue ? max(1U, nearestGear) : 0;
  snprintf(speedLabel, sizeof(speedLabel), "S%u", speedLevel);
  const uint8_t power = max(abs(leftMotor.appliedPwm), abs(rightMotor.appliedPwm));
  const uint8_t barFill = (static_cast<uint16_t>(power) * 49 + 127) / 255;
  for (uint8_t p = 0; p < OLED_PAGES; ++p) {
    uint8_t pixels[OLED_WIDTH] = {};
    OledPage page{p, pixels};
    page.text(4, 0, mode, 2);
    page.text(93, 3, avoidanceEnabled ? "AV ON" : "AV OFF", 1);
    page.rect(4, 16, 120, 1);
    if (title) page.center(19, title, 3);
    else {
      page.text(distanceX, 19, distance, 3);
      page.text(distanceX + strlen(distance) * 18 + 1, 32, "CM", 1);
    }
    page.center(41, detail, 2);
    page.text(4, 57, speedLabel, 1);
    page.rect(24, 57, 51, 1);
    page.rect(24, 63, 51, 1);
    page.rect(24, 58, 1, 5);
    page.rect(74, 58, 1, 5);
    page.rect(25, 59, barFill, 3);
    page.text(79, 57, imuState == IMU_READY ? "IMU OK" : "IMU WAIT", 1);
    for (uint8_t chunk = 0; chunk < OLED_WIDTH / OLED_CHUNK; ++chunk) {
      const uint8_t x = chunk * OLED_CHUNK;
      if (memcmp(oledFrame[p] + x, pixels + x, OLED_CHUNK) != 0) {
        memcpy(oledFrame[p] + x, pixels + x, OLED_CHUNK);
        oledDirty[p] |= 1U << chunk;
      }
    }
  }
}

void updateOled() {
  if (!oledReady) return;
  const unsigned long now = millis();
  if (!oledPhotoVisible && now - lastOledFrameMs >= OLED_FRAME_INTERVAL_MS) {
    renderOledFrame();
    lastOledFrameMs = now;
    return;
  }
  if (now - lastOledChunkMs < OLED_CHUNK_INTERVAL_MS) return;
  for (uint8_t page = 0; page < OLED_PAGES; ++page) {
    if (!oledDirty[page]) continue;
    for (uint8_t chunk = 0; chunk < OLED_WIDTH / OLED_CHUNK; ++chunk) {
      const uint8_t bit = 1U << chunk;
      if (!(oledDirty[page] & bit)) continue;
      const uint8_t x = chunk * OLED_CHUNK;
      lastOledChunkMs = now;
      if (oledWriteChunk(page, x, oledFrame[page] + x)) oledDirty[page] &= ~bit;
      return;
    }
  }
}

void showOledDashboard() {
  if (!oledPhotoVisible) return;
  oledPhotoVisible = false;
  lastOledFrameMs = millis() - OLED_FRAME_INTERVAL_MS;
}

void writeMotor(Motor &motor, int16_t logicalPwm, unsigned long now) {
  const int16_t physicalPwm = motor.inverted ? -logicalPwm : logicalPwm;
  if (physicalPwm > 0) {
    analogWrite(motor.reversePin, 0);
    analogWrite(motor.forwardPin, physicalPwm);
  } else if (physicalPwm < 0) {
    analogWrite(motor.forwardPin, 0);
    analogWrite(motor.reversePin, -physicalPwm);
  } else {
    analogWrite(motor.forwardPin, 0);
    analogWrite(motor.reversePin, 0);
  }

  if (logicalPwm != 0) motor.lastDirection = logicalPwm > 0 ? 1 : -1;
  else if (motor.appliedPwm != 0) motor.stoppedAt = now;
  motor.appliedPwm = logicalPwm;
}

void setMotorTarget(Motor &motor, int8_t direction, uint8_t pwm) {
  motor.targetPwm = direction * static_cast<int16_t>(pwm);
}

void stopMotors() {
  const unsigned long now = millis();
  leftMotor.targetPwm = rightMotor.targetPwm = 0;
  if (leftMotor.appliedPwm != 0) writeMotor(leftMotor, 0, now);
  if (rightMotor.appliedPwm != 0) writeMotor(rightMotor, 0, now);
}

void stepMotor(Motor &motor, unsigned long now, int16_t riseStep) {
  const int16_t current = motor.appliedPwm;
  int16_t target = motor.targetPwm;
  if (current == target) return;
  const int8_t nextDirection = (target > 0) - (target < 0);
  if (current != 0 && nextDirection != 0 && nextDirection != motor.lastDirection) {
    target = 0;  // Ramp down before energizing the other bridge input.
  } else if (current == 0 && motor.lastDirection != 0 && nextDirection != motor.lastDirection &&
             now - motor.stoppedAt < MOTOR_REVERSE_PAUSE_MS) {
    return;
  }
  const int16_t step = abs(target) > abs(current) ? riseStep : MOTOR_FALL_STEP;
  const int16_t difference = target - current;
  writeMotor(motor, current + constrain(difference, -step, step), now);
}

void updateMotorOutputs() {
  const unsigned long now = millis();
  if (now - lastMotorStepMs < MOTOR_STEP_MS) return;
  lastMotorStepMs = now;
  // Transfer PWM from the slowing track to the accelerating one on a steering
  // change. Never accelerate a start, pivot or reversal with this allowance.
  int16_t leftRise = MOTOR_RISE_STEP, rightRise = MOTOR_RISE_STEP;
  if (motion == JOYSTICK && joystickThrottle != 0 && joystickSteering != 0) {
    const int direction = joystickThrottle > 0 ? 1 : -1;
    if (leftMotor.appliedPwm * direction > 0 && rightMotor.appliedPwm * direction > 0 &&
        leftMotor.targetPwm * direction >= 0 && rightMotor.targetPwm * direction >= 0) {
      const int leftDrop = (leftMotor.appliedPwm - leftMotor.targetPwm) * direction;
      const int rightDrop = (rightMotor.appliedPwm - rightMotor.targetPwm) * direction;
      leftRise = constrain(rightDrop, MOTOR_RISE_STEP, MOTOR_FALL_STEP);
      rightRise = constrain(leftDrop, MOTOR_RISE_STEP, MOTOR_FALL_STEP);
    }
  }
  stepMotor(leftMotor, now, leftRise);
  stepMotor(rightMotor, now, rightRise);
}

int joystickPower(int peak) {
  const int floor = min(static_cast<int>(driveTuning.minPwm), static_cast<int>(speedValue) * 3 / 4);
  return floor + (static_cast<long>(speedValue - floor) * peak) / 100;
}

int blendTrackPwm(int arcPwm, int pivotPwm, int arcWeight, int totalWeight) {
  const int mixed = (arcPwm * arcWeight + pivotPwm * (totalWeight - arcWeight)) / totalWeight;
  // Keep a small neutral band around zero so jitter at the crossover does not
  // repeatedly request opposite directions from the motor driver.
  return abs(mixed) <= 3 ? 0 : mixed;
}

void applyArc() {
  const float magnitude = sqrtf(joystickThrottle * joystickThrottle + joystickSteering * joystickSteering);
  const int power = joystickPower(min(static_cast<int>(magnitude + 0.5f), 100));
  if (joystickThrottle == 0) {
    const int8_t turn = joystickSteering > 0 ? 1 : -1;
    setMotorTarget(leftMotor, turn, constrain(power + driveTuning.leftTrim, 1, speedValue));
    setMotorTarget(rightMotor, -turn, constrain(power + driveTuning.rightTrim, 1, speedValue));
    return;
  }

  // On a normal diagonal, slow the inside track while both tracks travel
  // in the commanded direction.
  const int8_t travel = joystickThrottle > 0 ? 1 : -1;
  const bool leftOutside = (joystickSteering > 0) == (travel > 0);
  const int outsideTrim = leftOutside ? driveTuning.leftTrim : driveTuning.rightTrim;
  const int insideTrim = leftOutside ? driveTuning.rightTrim : driveTuning.leftTrim;
  const int steer = abs(joystickSteering);
  // Use some remaining headroom on the outside, without raising the speed cap.
  // At 45 degrees use 80% of the available differential instead of 50%.
  const int outsidePwm = constrain(power + steer / 2 + outsideTrim,
                                   min(static_cast<int>(speedValue), max(2, power * 3 / 4)), speedValue);
  const int insideFloor = max(1, min(static_cast<int>(driveTuning.minPwm), outsidePwm * 72 / 100));
  const int weightedSteer = 4 * steer;
  const int span = abs(joystickThrottle) + weightedSteer;
  const int reduction = (static_cast<long>(outsidePwm - insideFloor) * weightedSteer + span / 2) / span;
  const int insidePwm = constrain(outsidePwm - reduction + insideTrim - outsideTrim,
                                  insideFloor, max(insideFloor, outsidePwm - 1));
  int leftPwm = travel * (leftOutside ? outsidePwm : insidePwm);
  int rightPwm = travel * (leftOutside ? insidePwm : outsidePwm);
  const int arcWeight = abs(joystickThrottle) * PIVOT_STEERING_RATIO;
  if (arcWeight < steer) {
    // The app flips steering during reverse travel to follow the tail.
    // Use the stick's lateral side as the pivot direction during the blend.
    const int pivotDirection = leftOutside ? 1 : -1;
    const int leftPivot = pivotDirection * constrain(power + driveTuning.leftTrim, 1, speedValue);
    const int rightPivot = -pivotDirection * constrain(power + driveTuning.rightTrim, 1, speedValue);
    leftPwm = blendTrackPwm(leftPwm, leftPivot, arcWeight, steer);
    rightPwm = blendTrackPwm(rightPwm, rightPivot, arcWeight, steer);
  }
  leftMotor.targetPwm = leftPwm;
  rightMotor.targetPwm = rightPwm;
}

void applyMotion() {
  if (motion != STOP || stopLatched) {
    photoSender = nullptr;
  }
  if (stopLatched || imuState != IMU_READY || motion == STOP ||
      (motion == JOYSTICK && speedValue == 0) ||
      (movingForward() && frontProtectionBlocks())) {
    stopMotors();
    headingLocked = false;
    headingMotion = STOP;
    if (motion == STOP || stopLatched || imuState != IMU_READY) turnActive = false;
    return;
  }

  if (motion == JOYSTICK && joystickSteering != 0) {
    headingLocked = false;
    applyArc();
    return;
  }

  if (motion == FORWARD || motion == BACKWARD || motion == JOYSTICK) {
    const bool joystick = motion == JOYSTICK;
    int base = joystick ? joystickPower(abs(joystickThrottle)) : driveSpeed();
    if (base == 0) {
      stopMotors();
      headingLocked = false;
      return;
    }
    if (!joystick && base < driveTuning.minPwm) base = driveTuning.minPwm;
    const Motion directionMotion = movingForward() ? FORWARD : BACKWARD;
    if (!headingLocked || headingMotion != directionMotion) {
      headingTarget = yawDegrees;
      headingMotion = directionMotion;
      headingLocked = true;
    }
    const float headingError = headingTarget - yawDegrees;
    if (fabsf(headingError) > MAX_STRAIGHT_ERROR_DEG) {
      autoMode = false;
      autoPhase = AUTO_OFF;
      motion = STOP;
      headingLocked = false;
      stopMotors();
      lastMotionPort->println(F("HEADING STOP: check gyro sign / motor sides"));
      return;
    }
    float correction = HEADING_KP * headingError - HEADING_KD * yawRateDps;
    if (correction > MAX_HEADING_CORRECTION) correction = MAX_HEADING_CORRECTION;
    if (correction < -MAX_HEADING_CORRECTION) correction = -MAX_HEADING_CORRECTION;
    const int8_t direction = directionMotion == FORWARD ? 1 : -1;
    int left = base - static_cast<int>(correction * direction) + driveTuning.leftTrim;
    int right = base + static_cast<int>(correction * direction) + driveTuning.rightTrim;
    const int minimum = joystick ? 0 : driveTuning.minPwm;
    const int maximum = joystick ? speedValue : 255;
    left = constrain(left, minimum, maximum);
    right = constrain(right, minimum, maximum);
    setMotorTarget(leftMotor, direction, static_cast<uint8_t>(left));
    setMotorTarget(rightMotor, direction, static_cast<uint8_t>(right));
    return;
  }

  headingLocked = false;
  headingMotion = STOP;
  if (!turnActive) { stopMotors(); return; }
  setMotorTarget(leftMotor, motion == LEFT ? -1 : 1, turnPwmValue);
  setMotorTarget(rightMotor, motion == LEFT ? 1 : -1, turnPwmValue);
}

// A zero argument identifies a legacy turn. Explicit angles, even 90, bypass
// the EEPROM correction calibrated for the original quarter-turn buttons.
bool beginTurn(Motion direction, HardwareSerial &source, bool requiresHeartbeat, uint8_t degrees) {
  if (imuState != IMU_READY || stopLatched) {
    source.println(F("TURN REJECTED: check G / stop lock"));
    return false;
  }
  if (turnActive) {
    source.println(F("TURN BUSY"));
    return false;
  }
  lastMotionPort = &source;
  turnDirection = direction;
  turnStartYaw = yawDegrees;
  const int offset = direction == LEFT ? driveTuning.leftTurnOffset : driveTuning.rightTurnOffset;
  const float angle = degrees ? degrees : TURN_ANGLE_DEG + offset;
  turnTargetYaw = yawDegrees + (direction == LEFT ? angle : -angle);
  turnStartedMs = millis();
  turnRequiresHeartbeat = requiresHeartbeat;
  lastTurnHeartbeatMs = turnStartedMs;
  turnPwmValue = TURN_MAX_PWM;
  turnActive = true;
  motion = direction;
  applyMotion();
  source.print(direction == LEFT ? F("TURN LEFT ") : F("TURN RIGHT "));
  source.println(degrees ? degrees : TURN_ANGLE_DEG);
  return true;
}

void updateTurn() {
  if (!turnActive) return;
  const unsigned long now = millis();
  if (turnRequiresHeartbeat && now - lastTurnHeartbeatMs >= TURN_HEARTBEAT_TIMEOUT_MS) {
    motion = STOP;
    applyMotion();
    lastMotionPort->println(F("TURN LINK LOST"));
    return;
  }
  const unsigned long elapsed = now - turnStartedMs;
  const float sign = turnDirection == LEFT ? 1.0f : -1.0f;
  const float progress = (yawDegrees - turnStartYaw) * sign;
  if (imuState != IMU_READY || stopLatched || elapsed >= TURN_TIMEOUT_MS ||
      progress < -8.0f || (elapsed >= 1200 && progress < 2.0f)) {
    autoMode = false;
    autoPhase = AUTO_OFF;
    turnActive = false;
    motion = STOP;
    applyMotion();
    lastMotionPort->println(F("TURN STOP: GYRO SIGN / STALL / TIMEOUT"));
    return;
  }
  const float remaining = (turnTargetYaw - yawDegrees) * sign;
  float stopLead = fabsf(yawRateDps) * 0.04f;
  stopLead = constrain(stopLead, 1.5f, 6.0f);
  if (remaining <= stopLead) {
    turnActive = false;
    motion = STOP;
    applyMotion();
    // Only a completed, heartbeat-protected turn advances an app program.
    if (turnRequiresHeartbeat) lastMotionPort->println(F("TURN DONE"));
    return;
  }
  const int pwm = TURN_MIN_PWM + static_cast<int>(remaining * 1.5f);
  turnPwmValue = static_cast<uint8_t>(constrain(pwm, TURN_MIN_PWM, TURN_MAX_PWM));
  applyMotion();
}

void updateObstacleFromReading(unsigned long echoDurationUs, bool fault) {
  lastEchoDurationUs = echoDurationUs;
  lastRangeResultMs = millis();
  rangeHasResult = true;
  rangeFault = fault;
  distanceValid = !fault && echoDurationUs != 0;
  if (distanceValid) lastDistanceCm = static_cast<uint16_t>((echoDurationUs + 29UL) / 58UL);

  if (rangeFault || (distanceValid && lastDistanceCm <= STOP_DISTANCE_CM)) {
    frontBlocked = true;
    clearReadings = 0;
  } else if (!distanceValid || lastDistanceCm >= CLEAR_DISTANCE_CM) {
    if (clearReadings < 2) ++clearReadings;
    if (clearReadings >= 2) frontBlocked = false;
  } else {
    clearReadings = 0;
  }

  // The previous command can still be driving forward while a reversal ramps down.
  if (frontProtectionBlocks() &&
      (movingForward() || leftMotor.appliedPwm + rightMotor.appliedPwm > 0)) {
    motion = STOP;
    applyMotion();
    playBeep(1400, 180);
    lastMotionPort->println(rangeFault ? F("RANGE FAULT: stopped") : F("OBSTACLE: stopped"));
  }
}

void initializeRangeTimer() {
  noInterrupts();
  TCCR5A = 0;
  TCCR5B = 0;
  TCNT5 = 0;
  TIFR5 = _BV(OCF5A) | _BV(OCF5B);
  TIMSK5 &= static_cast<uint8_t>(~(_BV(OCIE5A) | _BV(OCIE5B)));
  TCCR5B = _BV(CS51);  // Timer5 free-running, prescaler 8; 0.5 us/count at 16 MHz.
  interrupts();
}

void updateUltrasonic() {
  if (rangePhase == RANGE_READY) {
    noInterrupts();
    const uint16_t ticks = rangePulseTicks;
    rangePhase = RANGE_IDLE;
    interrupts();
    const bool stale = millis() - lastRangeMs > RANGE_RESULT_DEADLINE_MS;
    updateObstacleFromReading(stale ? 0 : ticks / RANGE_COUNTS_PER_US, stale);
  }

  const unsigned long now = millis();
  if (rangePhase != RANGE_IDLE && now - lastRangeMs > RANGE_RESULT_DEADLINE_MS) {
    noInterrupts();
    TIMSK5 &= static_cast<uint8_t>(~_BV(OCIE5A));
    rangePhase = RANGE_IDLE;
    interrupts();
    updateObstacleFromReading(0, true);
  }
  if (rangePhase != RANGE_IDLE || now - lastRangeMs < RANGE_INTERVAL_MS) return;
  lastRangeMs = now;
  if (digitalRead(ULTRASONIC_ECHO_PIN) == HIGH) {
    updateObstacleFromReading(0, true);  // Echo stuck high before a new trigger.
    return;
  }

  digitalWrite(ULTRASONIC_TRIG_PIN, LOW);
  delayMicroseconds(2);
  digitalWrite(ULTRASONIC_TRIG_PIN, HIGH);
  delayMicroseconds(10);
  digitalWrite(ULTRASONIC_TRIG_PIN, LOW);

  noInterrupts();
  rangeRiseTicks = 0;
  rangePulseTicks = 0;
  rangeStartTicks = TCNT5;
  rangePhase = RANGE_WAIT_RISE;
  OCR5A = static_cast<uint16_t>(rangeStartTicks + RANGE_SAMPLE_COUNTS);
  TIFR5 = _BV(OCF5A);
  TIMSK5 |= _BV(OCIE5A);
  interrupts();
}

void reportDistance(HardwareSerial &source) {
  if (distanceValid) {
    source.print(F("distance_cm="));
    source.println(lastDistanceCm);
  } else if (rangeFault) {
    source.println(F("distance=FAULT"));
  } else if (!rangeHasResult) {
    source.println(F("distance=NO_SAMPLE"));
  } else {
    source.println(F("distance=NO_ECHO"));
  }
  source.println(frontBlocked ? F("front=BLOCKED") : F("front=CLEAR"));
  source.println(avoidanceEnabled ? F("avoidance=ON") : F("avoidance=OFF"));
  source.print(F("echo_us=")); source.println(lastEchoDurationUs);
  source.print(F("sample_age_ms="));
  if (rangeHasResult) source.println(millis() - lastRangeResultMs);
  else source.println(F("NO_SAMPLE"));
}

uint8_t alarmChecksum(uint8_t distance) {
  return static_cast<uint8_t>(ALARM_EEPROM_MAGIC ^ distance ^ 0x5A);
}

void loadAlarmDistance() {
  if (EEPROM.read(ALARM_EEPROM_ADDR) != ALARM_EEPROM_MAGIC) return;
  const uint8_t distance = EEPROM.read(ALARM_EEPROM_ADDR + 1);
  const uint8_t checksum = EEPROM.read(ALARM_EEPROM_ADDR + 2);
  if (distance < ALARM_MIN_DISTANCE_CM || distance > ALARM_MAX_DISTANCE_CM ||
      checksum != alarmChecksum(distance)) return;
  alarmDistanceCm = distance;
}

void saveAlarmDistance() {
  const uint8_t distance = static_cast<uint8_t>(alarmDistanceCm);
  // Invalidate the magic first so an interrupted write falls back to 10 cm.
  EEPROM.update(ALARM_EEPROM_ADDR, 0);
  EEPROM.update(ALARM_EEPROM_ADDR + 1, distance);
  EEPROM.update(ALARM_EEPROM_ADDR + 2, alarmChecksum(distance));
  EEPROM.update(ALARM_EEPROM_ADDR, ALARM_EEPROM_MAGIC);
}

void handleAlarmLine(const TuningInput &input, HardwareSerial &source) {
  if (input.length >= 2) alarmPort = &source;
  if (input.length == 2) {
    switch (input.data[1]) {
      case '?':
        source.println(F("ALARM=1"));
        source.println(alarmEnabled ? F("ALARM=ON") : F("ALARM=OFF"));
        source.print(F("ALARM_CM=")); source.println(alarmDistanceCm);
        source.println(alarmHit ? F("ALARM_HIT=1") : F("ALARM_HIT=0"));
        if (alarmHit) {
          source.print(F("ALARM_DIST=")); source.println(lastDistanceCm);
        }
        return;
      case '1':
        alarmEnabled = true;
        alarmBeeped = false;
        source.println(F("ALARM=ON"));
        return;
      case '0':
        alarmEnabled = false;
        alarmBeeped = false;
        source.println(F("ALARM=OFF"));
        return;
      default: return;
    }
  }
  if (input.length >= 3 && input.length <= 5 && input.data[1] == '=') {
    int value = 0;
    bool valid = true;
    for (uint8_t i = 2; i < input.length; ++i) {
      const char digit = input.data[i];
      if (digit < '0' || digit > '9') { valid = false; break; }
      value = value * 10 + digit - '0';
    }
    if (valid && value >= static_cast<int>(ALARM_MIN_DISTANCE_CM) &&
        value <= static_cast<int>(ALARM_MAX_DISTANCE_CM)) {
      if (alarmDistanceCm != static_cast<uint16_t>(value)) {
        alarmDistanceCm = static_cast<uint16_t>(value);
        saveAlarmDistance();
      }
      source.print(F("ALARM_CM=")); source.println(alarmDistanceCm);
      return;
    }
  }
  if (input.length > 2) source.println(F("ALARM_CM=INVALID: 5..100"));
}

void updateAlarm() {
  const bool hit = alarmEnabled && distanceValid && lastDistanceCm <= alarmDistanceCm;
  if (hit != alarmHit) {
    alarmHit = hit;
    if (alarmPort) {
      if (hit) {
        alarmPort->println(F("ALARM_HIT=1"));
        alarmPort->print(F("ALARM_DIST=")); alarmPort->println(lastDistanceCm);
      } else {
        alarmPort->println(F("ALARM_HIT=0"));
      }
    }
  }
  if (!hit) {
    alarmBeeped = false;
    return;
  }
  const unsigned long now = millis();
  if (alarmBeeped && now - lastAlarmBeepMs < ALARM_BEEP_INTERVAL_MS) return;
  const bool repeated = alarmBeeped;
  lastAlarmBeepMs = now;
  alarmBeeped = true;
  if (repeated && alarmPort) {
    alarmPort->print(F("ALARM_DIST=")); alarmPort->println(lastDistanceCm);
  }
  playBeep(ALARM_BEEP_HZ, ALARM_BEEP_MS);
}

void handleMusicLine(const TuningInput &input, HardwareSerial &source) {
  if (input.length == 2) {
    switch (input.data[1]) {
      case '?':
        source.println(F("MUSIC=1"));
        source.print(F("MUSIC_STATE="));
        source.println(musicPlaying ? F("PLAYING") : F("IDLE"));
        source.print(F("MUSIC_NOTES=")); source.println(musicNoteCount);
        source.print(F("MUSIC_MAX=")); source.println(MUSIC_MAX_NOTES);
        return;
      case 'C':
        stopMusic();
        musicNoteCount = 0;
        musicCursor = 0;
        source.println(F("MUSIC=CLEARED"));
        return;
      case '1':
        if (musicNoteCount == 0) {
          source.println(F("MUSIC=EMPTY"));
          return;
        }
        stopMusic();
        musicPlaying = true;
        musicCursor = 0;
        musicPort = &source;
        musicBeginNote(musicCursor++, millis());
        source.print(F("MUSIC=PLAY ")); source.println(musicNoteCount);
        return;
      case '0':
        // Not 'S': a lone S inside an @ line is swallowed as an emergency stop.
        stopMusic();
        musicCursor = musicNoteCount;
        source.println(F("MUSIC=STOPPED"));
        return;
      default: return;
    }
  }
  if (input.length < 6 || input.data[1] != 'A') return;
  const uint8_t payload = input.length - 2;
  if ((payload % 4) != 0) {
    source.println(F("MUSIC=INVALID"));
    return;
  }
  const uint16_t addCount = payload / 4;
  if (musicPlaying) {
    source.println(F("MUSIC=BUSY"));
    return;
  }
  // Validate the whole line before appending so a bad packet never leaves half a phrase.
  for (uint8_t i = 2; i < input.length; i += 4) {
    const int high = hexDigit(input.data[i]);
    const int low = hexDigit(input.data[i + 1]);
    const int ticksHigh = hexDigit(input.data[i + 2]);
    const int ticksLow = hexDigit(input.data[i + 3]);
    if (high < 0 || low < 0 || ticksHigh < 0 || ticksLow < 0) {
      source.println(F("MUSIC=INVALID"));
      return;
    }
    const int note = high * 16 + low;
    const int ticks = ticksHigh * 16 + ticksLow;
    if (!(note == 0 || (note >= MUSIC_MIN_NOTE && note <= MUSIC_MAX_NOTE)) || ticks == 0) {
      source.println(F("MUSIC=INVALID"));
      return;
    }
  }
  if (static_cast<uint16_t>(musicNoteCount + addCount) > MUSIC_MAX_NOTES) {
    source.print(F("MUSIC=FULL ")); source.println(musicNoteCount);
    return;
  }
  for (uint8_t i = 2; i < input.length; i += 4) {
    musicNotes[musicNoteCount * 2] = static_cast<uint8_t>(hexDigit(input.data[i]) * 16 + hexDigit(input.data[i + 1]));
    musicNotes[musicNoteCount * 2 + 1] = static_cast<uint8_t>(hexDigit(input.data[i + 2]) * 16 + hexDigit(input.data[i + 3]));
    ++musicNoteCount;
  }
  source.print(F("MUSIC=ACK ")); source.println(musicNoteCount);
}

void stopAuto(const char *reason) {
  autoMode = false;
  autoPhase = AUTO_OFF;
  motion = STOP;
  applyMotion();
  if (reason) lastMotionPort->println(reason);
}

void startAuto(HardwareSerial &source) {
  if (speedValue == 0) {
    source.println(F("AUTO REJECTED: speed zero"));
    return;
  }
  if (!avoidanceEnabled) {
    source.println(F("AUTO REJECTED: use V to enable avoidance"));
    return;
  }
  if (stopLatched || imuState != IMU_READY) {
    source.println(F("AUTO REJECTED: check G / stop lock"));
    return;
  }
  autoMode = true;
  autoPhase = AUTO_WAIT_CLEAR;
  autoPhaseStartedMs = millis();
  autoStartedMs = autoPhaseStartedMs;
  autoAttempts = 0;
  turnLeftNext = true;
  lastMotionPort = &source;
  motion = STOP;
  applyMotion();
  source.println(F("AUTO=ON"));
}

void updateAuto() {
  if (!autoMode) return;
  if (stopLatched) {
    stopAuto(nullptr);
    return;
  }
  const unsigned long now = millis();
  if (now - autoStartedMs >= AUTO_MAX_RUN_MS) {
    stopAuto("AUTO=OFF TIME_LIMIT");
    return;
  }
  const unsigned long elapsed = now - autoPhaseStartedMs;

  switch (autoPhase) {
    case AUTO_WAIT_CLEAR:
      if (elapsed < AUTO_SETTLE_MS) return;
      if (!rangeHasResult || rangeFault || (!distanceValid && frontBlocked)) {
        if (elapsed >= AUTO_SENSOR_GRACE_MS) stopAuto("AUTO=OFF RANGE NOT READY");
        return;
      }
      if (frontBlocked) {
        if (autoAttempts >= AUTO_MAX_ATTEMPTS) {
          stopAuto("AUTO=OFF BLOCKED");
          return;
        }
        ++autoAttempts;
        autoPhase = AUTO_REVERSE;
        autoPhaseStartedMs = now;
        motion = BACKWARD;
        applyMotion();
        lastMotionPort->println(F("AUTO: reversing"));
      } else {
        autoPhase = AUTO_FORWARD;
        autoPhaseStartedMs = now;
        motion = FORWARD;
        applyMotion();
      }
      break;

    case AUTO_FORWARD:
      if (elapsed >= AUTO_CLEAR_RUN_MS) autoAttempts = 0;
      if (frontBlocked) {
        autoPhase = AUTO_WAIT_CLEAR;
        autoPhaseStartedMs = now;
        motion = STOP;
        applyMotion();
      }
      break;

    case AUTO_REVERSE:
      if (elapsed >= AUTO_REVERSE_MS) {
        autoPhase = AUTO_TURN;
        autoPhaseStartedMs = now;
        const Motion direction = turnLeftNext ? LEFT : RIGHT;
        turnLeftNext = !turnLeftNext;
        if (!beginTurn(direction, *lastMotionPort, false, 0)) stopAuto("AUTO=OFF IMU");
      }
      break;

    case AUTO_TURN:
      if (!turnActive) {
        autoPhase = AUTO_WAIT_CLEAR;
        autoPhaseStartedMs = now;
        motion = STOP;
        applyMotion();
      }
      break;

    case AUTO_OFF:
      stopAuto("AUTO=OFF");
      break;
  }
}

void initializeButtons() {
  const unsigned long now = millis();
  for (uint8_t i = 0; i < 4; ++i) {
    ButtonState &button = buttons[i];
    button.pin = BUTTON_PINS[i];
    pinMode(button.pin, INPUT_PULLUP);
    delayMicroseconds(20);
    button.idleLevel = static_cast<uint8_t>(digitalRead(button.pin));
    button.lastSample = button.idleLevel;
    button.stableLevel = button.idleLevel;
    button.changedMs = now;
    button.pressedMs = now;
  }
}

void reportManualSpeed(HardwareSerial &source) {
  source.print(F("manual_speed="));
  source.println(speedValue);
}

void setManualSpeed(uint8_t value, HardwareSerial *source) {
  speedValue = value;
  // Clear the motion itself, not just the PWM, so a later speed increase
  // cannot restart the old gesture, turn, or autonomous sequence.
  if (value == 0) stopAuto(nullptr);
  else if (!autoMode) applyMotion();
  if (!source) reportManualSpeed(*lastMotionPort);
  if (speedPort && speedPort != (source ? source : lastMotionPort)) reportManualSpeed(*speedPort);
}

void setManualSpeedFromButton(int change) {
  const int next = static_cast<int>(speedValue) + change;
  setManualSpeed(static_cast<uint8_t>(constrain(next, 0, 255)), nullptr);
}

void handleSpeedLine(const TuningInput &input, HardwareSerial &source) {
  if (input.length == 2 && input.data[1] == '?') {
    // The speed subscriber is independent of motion and turn heartbeat ownership.
    speedPort = &source;
  } else {
    bool valid = input.length >= 3 && input.length <= 5 && input.data[1] == '=';
    unsigned value = 0;
    for (uint8_t i = 2; valid && i < input.length; ++i) {
      const char digit = input.data[i];
      valid = digit >= '0' && digit <= '9';
      if (valid) value = value * 10 + digit - '0';
    }
    if (!valid || value > 255) {
      source.println(F("SPEED INVALID"));
      return;
    }
    setManualSpeed(static_cast<uint8_t>(value), &source);
  }
  source.print(F("SPEED_PWM="));
  source.println(speedValue);
}

void handleButtonPress(uint8_t index, unsigned long now) {
  buttons[index].pressedMs = now;
  if (index == 0) {
    if (!stopLatched) {
      stopLatched = true;
      stopUnlockEligible = false;  // A second, deliberate hold unlocks it.
      autoMode = false;
      autoPhase = AUTO_OFF;
      motion = STOP;
      applyMotion();
      playBeep(800, 180);
      lastMotionPort->println(F("STOP LATCHED"));
    }
  } else if (index == 1) {
    if (stopLatched) return;
    if (autoMode) {
      stopAuto(nullptr);
      lastMotionPort->println(F("AUTO=OFF BUTTON"));
    } else {
      startAuto(*lastMotionPort);
    }
  } else if (index == 2) {
    setManualSpeedFromButton(-BUTTON_SPEED_STEP);
  } else {
    setManualSpeedFromButton(BUTTON_SPEED_STEP);
  }
}

void pollButtons() {
  const unsigned long now = millis();
  for (uint8_t i = 0; i < 4; ++i) {
    ButtonState &button = buttons[i];
    const uint8_t sample = static_cast<uint8_t>(digitalRead(button.pin));
    if (sample != button.lastSample) {
      button.lastSample = sample;
      button.changedMs = now;
    }
    if (sample != button.stableLevel && now - button.changedMs >= BUTTON_DEBOUNCE_MS) {
      button.stableLevel = sample;
      if (sample != button.idleLevel) handleButtonPress(i, now);
      else if (i == 0 && stopLatched) stopUnlockEligible = true;
    }
  }

  const ButtonState &stopButton = buttons[0];
  if (stopLatched && stopUnlockEligible &&
      stopButton.stableLevel != stopButton.idleLevel &&
      now - stopButton.pressedMs >= BUTTON_UNLOCK_HOLD_MS) {
    stopLatched = false;
    stopUnlockEligible = false;
    motion = STOP;
    applyMotion();
    playBeep(1800, 120);
    lastMotionPort->println(F("STOP UNLOCKED"));
  }
}

void reportButtons(HardwareSerial &source) {
  source.print(F("keys="));
  for (const ButtonState &button : buttons) {
    source.write(digitalRead(button.pin) == HIGH ? '1' : '0');
  }
  source.print(F(" idle="));
  for (const ButtonState &button : buttons) source.write(button.idleLevel == HIGH ? '1' : '0');
  source.print(F(" locked="));
  source.println(stopLatched ? 1 : 0);
}

void handleCommand(char command, HardwareSerial &source) {
  if (command >= 'a' && command <= 'z') command -= 'a' - 'A';
  if (command == 'S') photoSender = nullptr;

  Motion nextMotion = motion;
  bool isMotionCommand = true;
  switch (command) {
    case 'F': nextMotion = FORWARD; break;
    case 'B': nextMotion = BACKWARD; break;
    case 'L': nextMotion = LEFT; break;
    case 'R': nextMotion = RIGHT; break;
    case 'S': nextMotion = STOP; break;
    default: isMotionCommand = false; break;
  }

  if (isMotionCommand) {
    if (stopLatched && nextMotion != STOP) {
      source.println(F("STOP LATCHED"));
      return;
    }
    if (nextMotion != STOP && imuState != IMU_READY) {
      source.println(F("IMU NOT READY: G status, C recalibrate"));
      return;
    }
    if (nextMotion != STOP && speedValue == 0) {
      source.println(F("SPEED ZERO"));
      return;
    }
    if (nextMotion == LEFT || nextMotion == RIGHT) {
      if (beginTurn(nextMotion, source, false, 0)) {
        autoMode = false;
        autoPhase = AUTO_OFF;
      }
      return;
    }
    autoMode = false;
    autoPhase = AUTO_OFF;
    turnActive = false;
    if (nextMotion == FORWARD && frontProtectionBlocks()) {
      motion = STOP;
      applyMotion();
      source.println(F("BLOCKED: check distance with D"));
      return;
    }
    motion = nextMotion;
    lastMotionPort = &source;
    lastMotionCommandMs = millis();
    applyMotion();
    source.write(command);
    source.write('\n');
    return;
  }

  if (command >= '0' && command <= '9') {
    setManualSpeed(static_cast<uint8_t>((static_cast<uint16_t>(command - '0') * 255U) / 9U), &source);
    source.print(autoMode ? F("manual_speed=") : F("speed="));
    source.println(speedValue);
  } else if (command == 'A') {
    if (stopLatched) {
      source.println(F("STOP LATCHED"));
      return;
    }
    if (autoMode) {
      stopAuto(nullptr);
      source.println(F("AUTO=OFF"));
    } else {
      startAuto(source);
    }
  } else if (command == 'D') {
    reportDistance(source);
  } else if (command == 'V') {
    stopAuto(nullptr);
    avoidanceEnabled = !avoidanceEnabled;
    source.println(avoidanceEnabled ? F("avoidance=ON") : F("avoidance=OFF"));
  } else if (command == 'G') {
    reportImu(source);
  } else if (command == 'C') {
    beginImuCalibration(source);
  } else if (command == 'K') {
    reportButtons(source);
  } else if (command == 'H') {
    playBeep(2200, 200);
    source.println(F("HORN"));
  } else if (command == 'X') {
    lightsEnabled = !lightsEnabled;
    updateLights();
    source.println(lightsEnabled ? F("lights=ON") : F("lights=OFF"));
  } else if (command == 'O') {
    stopAuto(nullptr);
    oledReady = oledInitialize();
    source.println(oledReady ? F("OLED=OK") : F("OLED=NOT_FOUND"));
  } else if (command == '?') {
    source.println(F("F/B drive; L/R turn; S stop; A auto; V avoidance; @B? alarm @B=<cm>; @M? music; 0-9 speed; D range; G IMU; C calibrate; K keys; H horn; X lights; O OLED; @? tuning"));
  }
}

void reportTuning(HardwareSerial &source) {
  source.print(F("MIN_PWM=")); source.println(driveTuning.minPwm);
  source.print(F("LEFT_TRIM=")); source.println(static_cast<int>(driveTuning.leftTrim));
  source.print(F("RIGHT_TRIM=")); source.println(static_cast<int>(driveTuning.rightTrim));
  source.print(F("TURN_OFFSET_DEG=")); source.println(static_cast<int>(driveTuning.leftTurnOffset));
  source.print(F("TURN_LEFT_DEG=")); source.println(static_cast<int>(driveTuning.leftTurnOffset));
  source.print(F("TURN_RIGHT_DEG=")); source.println(static_cast<int>(driveTuning.rightTurnOffset));
  source.println(tuningStorage.hasSaved(driveTuning) ? F("TUNE SAVED") : F("TUNE NOT SAVED"));
}

bool setTuningValue(const TuningInput &input) {
  if (input.length < 3 || input.length > 5 || input.data[1] != '=') return false;
  uint8_t index = 2;
  const bool negative = input.data[index] == '-';
  if (negative) ++index;
  if (index == input.length) return false;
  int value = 0;
  for (; index < input.length; ++index) {
    const char digit = input.data[index];
    if (digit < '0' || digit > '9') return false;
    value = value * 10 + digit - '0';
  }
  if (negative) value = -value;

  switch (input.data[0]) {
    case 'P':
      if (value < tuning::MIN_PWM || value > tuning::MAX_PWM) return false;
      driveTuning.minPwm = static_cast<uint8_t>(value);
      return true;
    case 'L':
    case 'R':
      if (value < -tuning::MAX_TRIM || value > tuning::MAX_TRIM) return false;
      (input.data[0] == 'L' ? driveTuning.leftTrim : driveTuning.rightTrim) = static_cast<int8_t>(value);
      return true;
    case 'T':
    case 'I':
    case 'N':
      if (value < -tuning::MAX_TURN_OFFSET || value > tuning::MAX_TURN_OFFSET) return false;
      if (input.data[0] != 'N') driveTuning.leftTurnOffset = static_cast<int8_t>(value);
      if (input.data[0] != 'I') driveTuning.rightTurnOffset = static_cast<int8_t>(value);
      return true;
    default:
      return false;
  }
}

void handleTuningLine(const TuningInput &input, HardwareSerial &source) {
  if (motion != STOP || autoMode || turnActive) {
    source.println(F("TUNE: STOP FIRST"));
    return;
  }
  if (input.length == 1) {
    switch (input.data[0]) {
      case '?':
        reportTuning(source);
        source.println(F("@P=80..150 @L/R=-40..40 @T/I/N=-15..15; @W save @U reload @D defaults"));
        return;
      case 'W':
        source.println(tuningStorage.save(driveTuning) ? F("TUNE SAVED") : F("TUNE SAVE ERROR"));
        return;
      case 'U':
        driveTuning = tuningStorage.saved();
        source.println(F("TUNE RELOADED"));
        return;
      case 'D':
        driveTuning = tuning::DEFAULT_SETTINGS;
        source.println(F("TUNE DEFAULTS (RAM)"));
        return;
    }
  }
  if (setTuningValue(input)) source.println(F("TUNE APPLIED (RAM)"));
  else source.println(F("TUNE INVALID: @? for ranges"));
}

int hexDigit(char value) {
  if (value >= '0' && value <= '9') return value - '0';
  if (value >= 'A' && value <= 'F') return value - 'A' + 10;
  return -1;
}

int decodeAxis(char high, char low) {
  const int upper = hexDigit(high);
  const int lower = hexDigit(low);
  return upper < 0 || lower < 0 ? 101 : upper * 16 + lower - 100;
}

void handleJoystickLine(const TuningInput &input, HardwareSerial &source) {
  if (input.length == 2 && input.data[1] == '?') {
    source.println(F("JOY=1"));
    return;
  }
  if (input.length != 5) return;
  const int throttle = decodeAxis(input.data[1], input.data[2]);
  const int steering = decodeAxis(input.data[3], input.data[4]);
  if (throttle < -100 || throttle > 100 || steering < -100 || steering > 100) return;
  if (throttle == 0 && steering == 0) {
    stopAuto(nullptr);
    return;
  }
  if (stopLatched || imuState != IMU_READY || turnActive || speedValue == 0) return;
  if (throttle > 0 && frontProtectionBlocks()) {
    // Keep a held forward gesture stopped without stopping unrelated manual modes.
    if (motion == JOYSTICK) stopAuto(nullptr);
    return;
  }
  autoMode = false;
  autoPhase = AUTO_OFF;
  joystickThrottle = static_cast<int8_t>(throttle);
  joystickSteering = static_cast<int8_t>(steering);
  motion = JOYSTICK;
  lastMotionPort = &source;
  lastMotionCommandMs = millis();
  applyMotion();
}

int photoHexByte(const char *value) {
  const int high = hexDigit(value[0]);
  const int low = hexDigit(value[1]);
  return high < 0 || low < 0 ? -1 : high * 16 + low;
}

uint16_t photoCrcByte(uint16_t crc, uint8_t value) {
  crc ^= static_cast<uint16_t>(value) << 8;
  for (uint8_t bit = 0; bit < 8; ++bit) {
    crc = (crc & 0x8000) ? (crc << 1) ^ 0x1021 : crc << 1;
  }
  return crc;
}

bool canShowPhoto() {
  return oledReady && motion == STOP && !autoMode && !turnActive && !stopLatched;
}

void handlePhotoLine(const TuningInput &input, HardwareSerial &source) {
  if (input.length < 2) return;
  const char operation = input.data[1];
  if (input.length == 2 && operation == '?') {
    source.println(oledReady ? F("PIC=1") : F("PIC=NO OLED"));
    return;
  }
  if (input.length == 2 && operation == 'D') {
    photoSender = nullptr;
    showOledDashboard();
    source.println(F("PIC=DASH"));
    return;
  }
  if (input.length == 2 && operation == 'B') {
    if (!canShowPhoto() || (photoSender && photoSender != &source)) {
      source.println(F("PIC=BUSY"));
      return;
    }
    photoSender = &source;
    photoNextBlock = 0;
    photoCrc = 0xFFFF;
    photoLastPacketMs = millis();
    source.println(F("PIC=BEGIN"));
    return;
  }
  if (photoSender != &source) {
    source.println(F("PIC=ABORT"));
    return;
  }
  if (millis() - photoLastPacketMs < PHOTO_TIMEOUT_MS && canShowPhoto()) {
    if (operation == 'X' && input.length == sizeof(input.data)) {
      const int block = photoHexByte(input.data + 2);
      if (block == photoNextBlock && block < PHOTO_BLOCKS) {
        bool valid = true;
        for (uint8_t i = 0; i < OLED_CHUNK; ++i) {
          const int value = photoHexByte(input.data + 4 + i * 2);
          if (value < 0) { valid = false; break; }
          photoPixels[block * OLED_CHUNK + i] = value;
          photoCrc = photoCrcByte(photoCrc, value);
        }
        if (valid) {
          ++photoNextBlock;
          photoLastPacketMs = millis();
          source.print(F("PIC=ACK "));
          source.println(photoNextBlock);
          return;
        }
      }
    } else if (operation == 'E' && input.length == 6 && photoNextBlock == PHOTO_BLOCKS) {
      const int high = photoHexByte(input.data + 2);
      const int low = photoHexByte(input.data + 4);
      if (high >= 0 && low >= 0 && (static_cast<uint16_t>(high) << 8 | low) == photoCrc) {
        memcpy(oledFrame, photoPixels, sizeof(oledFrame));
        memset(oledDirty, 0xFF, sizeof(oledDirty));
        oledPhotoVisible = true;
        photoSender = nullptr;
        source.println(F("PIC=SHOWN"));
        return;
      }
    }
  }
  photoSender = nullptr;
  source.println(F("PIC=ABORT"));
}

// Parse the entire suffix before narrowing. Never interpret an invalid angle
// as a legacy turn or wrap a value such as 301 into a valid 45-degree turn.
uint8_t parseTurnAngle(const TuningInput &input) {
  if (input.length < 4 || input.length > 5 || input.data[2] == '0') return 0;
  unsigned angle = 0;
  for (uint8_t i = 2; i < input.length; ++i) {
    const char digit = input.data[i];
    if (digit < '0' || digit > '9') return 0;
    angle = angle * 10 + digit - '0';
  }
  return angle >= 15 && angle <= 180 ? static_cast<uint8_t>(angle) : 0;
}

void handleProtectedTurnLine(const TuningInput &input, HardwareSerial &source) {
  if (input.length < 2) return;
  switch (input.data[1]) {
    case '?':
      if (input.length != 2) return;
      source.println(F("TURN_HEARTBEAT=1"));
      source.println(F("TURN_ANGLE=1"));
      return;
    case 'L':
    case 'R': {
      const uint8_t degrees = parseTurnAngle(input);
      if (input.length != 2 && degrees == 0) {
        source.println(F("TURN REJECTED: angle 15..180"));
        return;
      }
      if (speedValue == 0) {
        source.println(F("TURN SPEED ZERO"));
      } else if (beginTurn(input.data[1] == 'L' ? LEFT : RIGHT, source, true, degrees)) {
        autoMode = false;
        autoPhase = AUTO_OFF;
      }
      return;
    }
    case 'K': {
      if (input.length != 2) return;
      const unsigned long now = millis();
      if (turnActive && turnRequiresHeartbeat && lastMotionPort == &source &&
          now - lastTurnHeartbeatMs < TURN_HEARTBEAT_TIMEOUT_MS) {
        lastTurnHeartbeatMs = now;
      }
      return;
    }
    default:
      return;
  }
}

// One pending sample per port: under load skip duplicate polls, never stall
// the control loop waiting for the 9600-baud UART to drain a telemetry line.
void sendTelemetry(HardwareSerial &source, TuningInput &input) {
  if (!input.telemetryPending || source.availableForWrite() < 60) return;
  input.telemetryPending = false;
  const int cm = rangeFault ? -2 : !rangeHasResult ? -3 :
                 distanceValid ? static_cast<int>(lastDistanceCm) : -1;
  const int error = headingLocked ? static_cast<int>((headingTarget - yawDegrees) * 10) : 0;
  const unsigned flags = (frontBlocked ? 1 : 0) | (avoidanceEnabled ? 2 : 0) |
                         (stopLatched ? 4 : 0) | (imuState == IMU_READY ? 8 : 0) |
                         (headingLocked ? 16 : 0) | (turnActive ? 32 : 0) | (autoMode ? 64 : 0);
  char line[60];
  const int size = snprintf(line, sizeof(line), "TEL=%lu,%ld,%d,%d,%d,%d,%d,%u",
                            millis(), static_cast<long>(yawDegrees * 10),
                            static_cast<int>(yawRateDps * 10), error, cm,
                            leftMotor.appliedPwm, rightMotor.appliedPwm, flags);
  if (size > 0 && size <= 58) source.println(line);  // Reserve CR + LF.
}

void handleSerialByte(char command, HardwareSerial &source, TuningInput &input) {
  if (command >= 'a' && command <= 'z') command -= 'a' - 'A';
  if (command == '@') {
    input.active = true;
    input.discard = false;
    input.length = 0;
  } else if (!input.active) {
    handleCommand(command, source);
  } else if (command == '\r' || command == '\n') {
    if (!input.discard) {
      if (input.length > 0 && input.data[0] == 'J') handleJoystickLine(input, source);
      else if (input.length > 0 && input.data[0] == 'B') handleAlarmLine(input, source);
      else if (input.length > 0 && input.data[0] == 'M') handleMusicLine(input, source);
      else if (input.length > 0 && input.data[0] == 'Q') handleProtectedTurnLine(input, source);
      else if (input.length > 0 && input.data[0] == 'V') handleSpeedLine(input, source);
      else if (input.length > 0 && input.data[0] == 'E') {
        if (input.length == 2 && input.data[1] == '?') source.println(F("LAB=1"));
        else if (input.length == 1) input.telemetryPending = true;
      }
      else if (input.length > 1 && input.data[0] == 'P' && input.data[1] != '=') handlePhotoLine(input, source);
      else handleTuningLine(input, source);
    }
    input.active = false;
  } else if (command == 'S') {
    // Stop remains available even if a tuning line is incomplete.
    handleCommand(command, source);
    input.discard = true;
  } else if (!input.discard) {
    if (input.length < sizeof(input.data)) input.data[input.length++] = command;
    else {
      input.discard = true;
      source.println(F("COMMAND LINE TOO LONG"));
    }
  }
}

}  // namespace

ISR(TIMER5_COMPA_vect) {
  if (rangePhase != RANGE_WAIT_RISE && rangePhase != RANGE_WAIT_FALL) return;

  const uint16_t counter = TCNT5;
  OCR5A = static_cast<uint16_t>(counter + RANGE_SAMPLE_COUNTS);
  const bool echoHigh = (PINC & _BV(PC6)) != 0;  // Arduino Mega D31.
  if (rangePhase == RANGE_WAIT_RISE && echoHigh) {
    rangeRiseTicks = counter;
    rangePhase = RANGE_WAIT_FALL;
  } else if (rangePhase == RANGE_WAIT_FALL && !echoHigh) {
    rangePulseTicks = static_cast<uint16_t>(counter - rangeRiseTicks);
    rangePhase = RANGE_READY;
  }

  if (static_cast<uint16_t>(counter - rangeStartTicks) >= RANGE_TIMEOUT_COUNTS && rangePhase != RANGE_READY) {
    rangePulseTicks = 0;
    rangePhase = RANGE_READY;
  }
  if (rangePhase == RANGE_READY) TIMSK5 &= static_cast<uint8_t>(~_BV(OCIE5A));
}

ISR(TIMER5_COMPB_vect) {
  if (buzzerHalfCycles <= 1) {
    TIMSK5 &= static_cast<uint8_t>(~_BV(OCIE5B));
    buzzerHalfCycles = 0;
    buzzerHigh = false;
  } else {
    --buzzerHalfCycles;
    buzzerHigh = !buzzerHigh;
    OCR5B = static_cast<uint16_t>(TCNT5 + buzzerHalfPeriodTicks);
  }
  digitalWrite(BUZZER_PIN, buzzerHigh ? HIGH : LOW);
}

void setup() {
  // Initialize outputs LOW before opening the serial ports.
  digitalWrite(LEFT_FORWARD_PIN, LOW);
  digitalWrite(LEFT_REVERSE_PIN, LOW);
  digitalWrite(RIGHT_FORWARD_PIN, LOW);
  digitalWrite(RIGHT_REVERSE_PIN, LOW);
  pinMode(LEFT_FORWARD_PIN, OUTPUT);
  pinMode(LEFT_REVERSE_PIN, OUTPUT);
  pinMode(RIGHT_FORWARD_PIN, OUTPUT);
  pinMode(RIGHT_REVERSE_PIN, OUTPUT);
  pinMode(ULTRASONIC_TRIG_PIN, OUTPUT);
  pinMode(ULTRASONIC_ECHO_PIN, INPUT);
  digitalWrite(ULTRASONIC_TRIG_PIN, LOW);
  initializeRangeTimer();
  pinMode(BUZZER_PIN, OUTPUT);
  digitalWrite(BUZZER_PIN, LOW);
  pinMode(RGB_RED_PIN, OUTPUT);
  pinMode(RGB_GREEN_PIN, OUTPUT);
  pinMode(RGB_BLUE_PIN, OUTPUT);
  applyMotion();
  tuningStorage.load();
  driveTuning = tuningStorage.saved();
  loadAlarmDistance();
  updateLights();

  for (HardwareSerial *port : ports) port->begin(BAUD_RATE);
  oledReady = oledInitialize();
  initializeButtons();
  Serial.println(oledReady ? F("Bluetooth car ready; OLED found")
                           : F("Bluetooth car ready; OLED not found"));
  lastRangeMs = millis() - RANGE_INTERVAL_MS;
  beginImuCalibration(Serial);
}

void loop() {
  pollButtons();
  updateUltrasonic();
  updateImu();
  if (photoSender && millis() - photoLastPacketMs >= PHOTO_TIMEOUT_MS) photoSender = nullptr;

  for (uint8_t i = 0; i < sizeof(ports) / sizeof(ports[0]); ++i) {
    HardwareSerial &port = *ports[i];
    uint8_t remaining = 32;
    while (remaining-- > 0 && port.available() > 0) {
      handleSerialByte(static_cast<char>(port.read()), port, tuningInputs[i]);
    }
  }

  updateTurn();
  updateAuto();
  updateAlarm();
  updateMusic();
  if ((motion == FORWARD || motion == BACKWARD || (motion == JOYSTICK && joystickSteering == 0)) &&
      micros() - lastDriveControlUs >= IMU_SAMPLE_US) {
    lastDriveControlUs = micros();
    applyMotion();
  }

  const unsigned long timeoutMs = motion == JOYSTICK ? JOYSTICK_TIMEOUT_MS : COMMAND_TIMEOUT_MS;
  if (!autoMode && !turnActive && motion != STOP && millis() - lastMotionCommandMs >= timeoutMs) {
    motion = STOP;
    applyMotion();
    Serial.println(F("timeout: stopped"));
  }
  updateMotorOutputs();
  for (uint8_t i = 0; i < sizeof(ports) / sizeof(ports[0]); ++i) {
    sendTelemetry(*ports[i], tuningInputs[i]);
  }
  updateLights();
  if (rangePhase == RANGE_IDLE && !turnActive) updateOled();
}
