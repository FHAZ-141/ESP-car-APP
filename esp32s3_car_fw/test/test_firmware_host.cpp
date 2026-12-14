// ============================================================================
//  Host-side unit tests for the v2.4 motion & safety firmware.
//
//  Build (no Arduino / ESP-IDF needed):
//    g++ -std=c++17 -O2 -Wall -Wextra -Iinclude \
//        test/test_firmware_host.cpp src/motion_control.cpp -o test_firmware_host
//    ./test_firmware_host
//
//  Optional cross-core smoke test (needs a thread-capable runtime):
//    g++ -std=c++17 -O2 -DCAR_TEST_THREADS -pthread ...
// ============================================================================
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <cmath>
#include <iostream>

#include "car_protocol.h"
#include "car_state.h"
#include "car_config.h"
#include "lighting_engine.h"
#include "street_tuning.h"
#include "lighting_matrix.h"
#include "light_pal_persist.h"
#include "light_persist.h"
#include "imu_zupt.h"

#if defined(CAR_TEST_THREADS)
#include <thread>
#include <atomic>
#endif

// ---------------------------------------------------------------------------
//  Tiny check framework (no assert(): we want every check to run and report)
// ---------------------------------------------------------------------------
static int g_checks = 0;
static int g_failures = 0;
static int g_sectionStartFailures = 0;
static int g_sectionIndex = 0;

static void checkImpl(bool ok, const char* expr, int line) {
  ++g_checks;
  if (!ok) {
    ++g_failures;
    std::cout << "    [FAIL] " << expr << "   (test_firmware_host.cpp:" << line << ")\n";
  }
}

#define CHECK(cond) checkImpl(static_cast<bool>(cond), #cond, __LINE__)
#define CHECK_NEAR(a, b, eps) \
  checkImpl(std::fabs(static_cast<double>(a) - static_cast<double>(b)) <= (eps), \
            #a " ~= " #b, __LINE__)

static void section(const char* title) {
  g_sectionStartFailures = g_failures;
  ++g_sectionIndex;
  std::cout << "\n[" << g_sectionIndex << "] " << title << "\n";
}

static void endSection() {
  if (g_failures == g_sectionStartFailures) {
    std::cout << "    -> PASS (" << g_sectionIndex << ")\n";
  } else {
    std::cout << "    -> FAIL (" << (g_failures - g_sectionStartFailures) << " check(s))\n";
  }
}

// ---------------------------------------------------------------------------
//  Packet / engine helpers
// ---------------------------------------------------------------------------
static const uint8_t KEY[16] = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15};

static UdpDrivePacket makePkt(uint16_t seq, uint8_t flags, uint8_t prof, uint8_t mode,
                              int16_t thr, uint16_t brk, int16_t str, int16_t stf,
                              uint8_t gear = 2, uint8_t pivot = PIVOT_CENTER,
                              uint8_t tsm = 50, uint8_t macroCtrl = 0,
                              uint32_t sid = 0xCAFEBABEu,
                              const uint8_t* key = KEY) {
  UdpDrivePacket p{};
  p.magic = UDP_MAGIC_HEADER;
  p.seq = seq;
  p.sessionId = sid;
  p.flags = flags;
  p.profile = prof;
  p.mode = mode;
  p.gear = gear;
  p.pivotCenter = pivot;
  p.throttle = thr;
  p.brake = brk;
  p.steer = str;
  p.strafe = stf;
  p.tsmGain = tsm;
  p.macroCtrl = macroCtrl;
  p.rsv = 0;
  computeUdpMacTag(key, reinterpret_cast<const uint8_t*>(&p), UDP_HEADER_BYTES, p.macTag);
  return p;
}

static void arm(MotionSafetyEngine& e, uint32_t t0, uint8_t prof = PROFILE_MECANUM,
                uint8_t mode = MODE_MECANUM_STD, uint16_t seq = 1) {
  if (prof != PROFILE_MECANUM) e.setProfile(static_cast<TireProfile>(prof));
  e.onValidUdpPacket(makePkt(seq, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, prof, mode, 0, 0, 0, 0), t0);
  CHECK(e.getSafetyState() == STATE_ARMED);
  CHECK(e.getQ1Cmd());
}

static bool isCoast(const MotorCommand& c) {
  for (int i = 0; i < 4; i++) {
    if (c.pwmOut[i] != 0 || c.bridgeMode[i] != BRIDGE_COAST || c.targetRpm[i] != 0.0f) return false;
  }
  return true;
}


// ---------- v2.3.2-rc43: 街道标定参数（T-016 运行时化） ----------
static void testStreetTuning() {
  section("Street tuning: 默认值=常量、clamp、数组往返、复位");
  const StreetTuning d = streetTuningDefaults();
  CHECK_NEAR(d.wheelbaseM, STREET_WHEELBASE_M, 1e-6f);
  CHECK_NEAR(d.trackWidthM, STREET_TRACK_WIDTH_M, 1e-6f);
  CHECK_NEAR(d.maxSteerDeg, STREET_MAX_STEER_DEG, 1e-6f);
  CHECK_NEAR(d.steerDeadband, STREET_STEER_DEADBAND, 1e-6f);
  CHECK_NEAR(d.steerExpo, STREET_STEER_EXPO, 1e-6f);
  CHECK_NEAR(d.servoRate, STREET_SERVO_RATE, 1e-6f);
  CHECK_NEAR(d.coastRetain, STREET_COAST_RETAIN, 1e-6f);
  CHECK_NEAR(d.yawGain, STREET_YAW_GAIN, 1e-6f);
  CHECK_NEAR(d.maxYawDps, STREET_MAX_YAW_DPS, 1e-6f);
  CHECK_NEAR(d.yawKp, STREET_YAW_KP, 1e-6f);
  CHECK_NEAR(d.yawKi, STREET_YAW_KI, 1e-6f);
  CHECK_NEAR(d.yawKd, STREET_YAW_KD, 1e-6f);
  CHECK_NEAR(d.yawIntegMax, STREET_YAW_INTEG_MAX, 1e-6f);
  CHECK_NEAR(d.maxDiffFrac, STREET_MAX_DIFF_FRAC, 1e-6f);
  CHECK_NEAR(d.rearDiffRatio, STREET_REAR_DIFF_RATIO, 1e-6f);
  CHECK_NEAR(d.hsFadeStart, STREET_HIGH_SPEED_FADE_START, 1e-6f);
  CHECK_NEAR(d.hsFadeAmt, STREET_HIGH_SPEED_FADE_AMT, 1e-6f);
  CHECK_NEAR(d.tsmGainScale, STREET_TSM_GAIN_SCALE, 1e-6f);

  streetTuningReset();
  CHECK(streetTuningIndexOf("yaw_kp") == ST_TUNE_YAW_KP);
  CHECK(streetTuningIndexOf("nope") < 0);

  const StreetTuneMeta& m = streetTuningMeta(ST_TUNE_YAW_KP);
  CHECK(streetTuningSetKey("yaw_kp", 99.0f));
  CHECK_NEAR(streetTuning().yawKp, m.maxV, 1e-6f);
  CHECK(streetTuningSetKey("yaw_kp", -5.0f));
  CHECK_NEAR(streetTuning().yawKp, m.minV, 1e-6f);

  const float before = streetTuning().yawKi;
  CHECK(!streetTuningSetKey("does_not_exist", 1.0f));
  CHECK_NEAR(streetTuning().yawKi, before, 1e-6f);

  float buf[ST_TUNE_COUNT];
  streetTuningReset();
  streetTuningToArray(buf);
  buf[ST_TUNE_YAW_KI] = 3.5f;
  streetTuningFromArray(buf);
  CHECK_NEAR(streetTuning().yawKi, 3.5f, 1e-6f);

  streetTuningReset();
  CHECK_NEAR(streetTuning().yawKi, STREET_YAW_KI, 1e-6f);
  CHECK_NEAR(streetTuning().yawKp, STREET_YAW_KP, 1e-6f);
  endSection();
}

int main() {
  const float zeroRpm[4] = {0, 0, 0, 0};
  const float fastRpm[4] = {240, 240, 240, 240};

  std::cout << "ESP32-S3 car firmware v2.4 - host unit tests\n";
  std::cout << "sizeof(UdpDrivePacket) = " << sizeof(UdpDrivePacket) << " B\n";

  // =========================================================================
  // 1. 36-byte frame layout, HMAC-SHA256 known-answer, tamper & anti-replay
  // =========================================================================
  section("36B UDP frame: layout, HMAC-SHA256 KAT, tamper, seq anti-replay");
  {
    static_assert(sizeof(UdpDrivePacket) == 36, "UdpDrivePacket must be 36B");
    CHECK(UDP_HEADER_BYTES == 24);
    CHECK(UDP_MAC_BYTES == 12);
    CHECK(UDP_PACKET_BYTES == 36);

    CHECK(offsetof(UdpDrivePacket, magic) == 0);
    CHECK(offsetof(UdpDrivePacket, seq) == 2);
    CHECK(offsetof(UdpDrivePacket, sessionId) == 4);
    CHECK(offsetof(UdpDrivePacket, flags) == 8);
    CHECK(offsetof(UdpDrivePacket, profile) == 9);
    CHECK(offsetof(UdpDrivePacket, mode) == 10);
    CHECK(offsetof(UdpDrivePacket, gear) == 11);
    CHECK(offsetof(UdpDrivePacket, pivotCenter) == 12);
    CHECK(offsetof(UdpDrivePacket, throttle) == 13);
    CHECK(offsetof(UdpDrivePacket, brake) == 15);
    CHECK(offsetof(UdpDrivePacket, steer) == 17);
    CHECK(offsetof(UdpDrivePacket, strafe) == 19);
    CHECK(offsetof(UdpDrivePacket, tsmGain) == 21);
    CHECK(offsetof(UdpDrivePacket, macroCtrl) == 22);
    CHECK(offsetof(UdpDrivePacket, rsv) == 23);
    CHECK(offsetof(UdpDrivePacket, macTag) == 24);

    // RFC 4231 Test Case 2: key="Jefe" (zero-padded to 16 B), data below,
    // HMAC-SHA256 = 5bdcc146bf60754e6a042426089575c7...  (first 12 bytes).
    uint8_t jefe[16] = {'J', 'e', 'f', 'e', 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    const char msg[] = "what do ya want for nothing?";
    uint8_t kat[UDP_MAC_BYTES];
    computeUdpMacTag(jefe, reinterpret_cast<const uint8_t*>(msg),
                     sizeof(msg) - 1, kat);
    static const uint8_t KAT[UDP_MAC_BYTES] = {0x5b, 0xdc, 0xc1, 0x46, 0xbf, 0x60,
                                               0x75, 0x4e, 0x6a, 0x04, 0x24, 0x26};
    CHECK(memcmp(kat, KAT, UDP_MAC_BYTES) == 0);

    // A real 36-byte frame signs & verifies; the tag is not all-zero.
    auto p1 = makePkt(65535, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                      500, 0, 0, 0);
    CHECK(p1.magic == UDP_MAGIC_HEADER);
    CHECK(verifyUdpMacTag(KEY, p1));
    uint8_t tagOr = 0;
    for (size_t i = 0; i < UDP_MAC_BYTES; i++) tagOr |= p1.macTag[i];
    CHECK(tagOr != 0);

    // Every protected header byte is covered by the MAC.
    for (int i = 0; i < static_cast<int>(UDP_HEADER_BYTES); i++) {
      auto bad = p1;
      reinterpret_cast<uint8_t*>(&bad)[i] ^= 0x01;
      CHECK(!verifyUdpMacTag(KEY, bad));
    }
    // Every tag bit matters (96-bit truncation still rejects single-bit flips).
    for (int i = 0; i < static_cast<int>(UDP_MAC_BYTES); i++) {
      auto bad = p1;
      bad.macTag[i] ^= 0x80;
      CHECK(!verifyUdpMacTag(KEY, bad));
    }
    // Wrong session key must never verify.
    uint8_t otherKey[16];
    memcpy(otherKey, KEY, sizeof(otherKey));
    otherKey[0] ^= 0xFF;
    CHECK(!verifyUdpMacTag(otherKey, p1));

    // Anti-replay window: strictly newer within +32767, wrap-aware.
    CHECK(isSeqNewer(1, 0, true));
    CHECK(!isSeqNewer(0, 0, true));
    CHECK(!isSeqNewer(0, 1, true));
    CHECK(isSeqNewer(0, 65535, true));       // 16-bit wrap
    CHECK(!isSeqNewer(65535, 0, true));      // replay across wrap
    CHECK(isSeqNewer(0, 0, false));          // first packet after auth
    CHECK(isSeqNewer(32767, 0, true));       // +32767 accepted
    CHECK(!isSeqNewer(32768, 0, true));      // -32768 = replay
    CHECK(isSeqNewer(100, 50, true));
    CHECK(!isSeqNewer(50, 100, true));
    CHECK(!isSeqNewer(65535, 32767, true));  // window edge: diff == -32768
  }
  endSection();

  // =========================================================================
  // 2. Rising-edge unlock: needs zero input + FLAG_CTRL_LEASE
  // =========================================================================
  section("Unlock edge: zero input + lease, throttle/steer/no-lease rejected");
  {
    MotionSafetyEngine e;
    CHECK(e.getSafetyState() == STATE_LOCKED);
    CHECK(!e.getQ1Cmd());
    auto c0 = e.stepControl(10, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
    CHECK(isCoast(c0));

    // (a) unlock with throttle = 500 -> rejected (not zero input)
    e.onValidUdpPacket(makePkt(1, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 500, 0, 0, 0), 100);
    CHECK(e.getSafetyState() == STATE_LOCKED);

    // release the button so the next attempt is a real rising edge
    e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 110);
    CHECK(e.getSafetyState() == STATE_LOCKED);

    // (b) unlock without a control lease -> rejected
    e.onValidUdpPacket(makePkt(3, FLAG_UNLOCK_REQ, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 120);
    CHECK(e.getSafetyState() == STATE_LOCKED);

    e.onValidUdpPacket(makePkt(4, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 130);

    // (c) unlock with steer = 200 -> rejected
    e.onValidUdpPacket(makePkt(5, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 0, 0, 200, 0), 140);
    CHECK(e.getSafetyState() == STATE_LOCKED);

    e.onValidUdpPacket(makePkt(6, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 150);

    // (d) proper rising edge: zero input + lease -> ARMED
    e.onValidUdpPacket(makePkt(7, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 0, 0, 0, 0), 160);
    CHECK(e.getSafetyState() == STATE_ARMED);
    CHECK(e.getQ1Cmd());

    // (e) holding the button (no new edge) must not toggle/latch anything
    e.onValidUdpPacket(makePkt(8, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 0, 0, 0, 0), 170);
    CHECK(e.getSafetyState() == STATE_ARMED);
    e.onValidUdpPacket(makePkt(9, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 180);
    CHECK(e.getSafetyState() == STATE_ARMED);
  }
  endSection();

  // =========================================================================
  // 3. E-STOP latch + explicit re-unlock
  // =========================================================================
  section("E-STOP latches Q1 OFF and never auto-recovers");
  {
    MotionSafetyEngine e;
    arm(e, 100);

    e.onValidUdpPacket(makePkt(2, FLAG_ESTOP, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 110);
    CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
    CHECK(!e.getQ1Cmd());
    CHECK((e.getFaultMask() & FAULT_ESTOP) != 0);
    CHECK(isCoast(e.stepControl(120, 0.01f, fastRpm, 0, 0, 0, 11.8f, false)));

    // A later valid packet with a lease (but no unlock edge) must NOT resume.
    e.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               600, 0, 0, 0), 130);
    CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
    CHECK(!e.getQ1Cmd());
    CHECK(isCoast(e.stepControl(140, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false)));

    // Explicit zero-input rising-edge unlock clears the ESTOP bit.
    e.onValidUdpPacket(makePkt(4, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 0, 0, 0, 0), 150);
    CHECK(e.getSafetyState() == STATE_ARMED);
    CHECK((e.getFaultMask() & FAULT_ESTOP) == 0);
    CHECK(e.getQ1Cmd());
  }
  endSection();

  // =========================================================================
  // 4. FLAG_LEASE_LOST latch + no auto-resume
  // =========================================================================
  section("Lease loss latches immediately and requires explicit unlock");
  {
    MotionSafetyEngine e;
    arm(e, 100);

    e.onValidUdpPacket(makePkt(2, 0, PROFILE_MECANUM, MODE_MECANUM_STD,
                               600, 0, 0, 0), 110); // lease bit dropped
    CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
    CHECK(!e.getQ1Cmd());
    CHECK((e.getFaultMask() & FAULT_LEASE_LOST) != 0);
    CHECK(isCoast(e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false)));

    // Re-acquiring the lease alone must not auto-resume.
    e.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 130);
    CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
    CHECK(!e.getQ1Cmd());

    // Explicit zero-input rising edge does.
    e.onValidUdpPacket(makePkt(4, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 0, 0, 0, 0), 140);
    CHECK(e.getSafetyState() == STATE_ARMED);
    CHECK((e.getFaultMask() & FAULT_LEASE_LOST) == 0);
  }
  endSection();

  // =========================================================================
  // 5. 200 ms soft brake -> 1500 ms hard latch -> Q1 cut, reconnect refused
  // =========================================================================
  section("200ms soft brake, 1500ms hard latch, reconnection does not resume");
  {
    MotionSafetyEngine e;
    arm(e, 1000);
    // Last good packet at t=1010 with real throttle, so the armed command is DRIVE.
    e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               500, 0, 0, 0), 1010);

    auto cmdArmed = e.stepControl(1209, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
    CHECK(e.getSafetyState() == STATE_ARMED);
    CHECK(cmdArmed.bridgeMode[0] == BRIDGE_DRIVE);

    // 200 ms exactly -> SOFT_BRAKE (controlled ramp, Q1 still ON, no hard brake)
    auto cmdSoft = e.stepControl(1210, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
    CHECK(e.getSafetyState() == STATE_SOFT_BRAKE);
    CHECK(e.getQ1Cmd());
    for (int i = 0; i < 4; i++) {
      CHECK(cmdSoft.bridgeMode[i] != BRIDGE_BRAKE);
      CHECK(cmdSoft.targetRpm[i] < fastRpm[i]);
    }

    // 1499 ms -> still soft-braking (not yet latched)
    e.stepControl(2509, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
    CHECK(e.getSafetyState() == STATE_SOFT_BRAKE);
    CHECK(e.getQ1Cmd());

    // [D-005(B)] 1500 ms 只是第一个窗口用尽：继续软刹，不锁存
    e.stepControl(2510, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
    CHECK(e.getSafetyState() == STATE_SOFT_BRAKE);
    CHECK(e.getQ1Cmd());
    CHECK((e.getFaultMask() & FAULT_UDP_TIMEOUT) == 0);

    // 2999 ms 仍在第二个窗口内，不锁存
    e.stepControl(4009, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
    CHECK(e.getSafetyState() == STATE_SOFT_BRAKE);
    CHECK(e.getQ1Cmd());

    // 3000 ms = 连续两个 1.5s 窗口无包 -> 锁存, Q1 OFF, motors coast
    auto cmdCut = e.stepControl(4010, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
    CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
    CHECK(!e.getQ1Cmd());
    CHECK((e.getFaultMask() & FAULT_UDP_TIMEOUT) != 0);
    CHECK(isCoast(cmdCut));

    // Reconnect after the cut must NOT auto-resume, even with a lease + throttle.
    e.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               600, 0, 0, 0), 4020);
    CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
    CHECK(!e.getQ1Cmd());
    CHECK((e.getFaultMask() & FAULT_UDP_TIMEOUT) != 0);

    // Explicit unlock recovers.
    e.onValidUdpPacket(makePkt(4, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 0, 0, 0, 0), 4040);
    CHECK(e.getSafetyState() == STATE_ARMED);
    CHECK((e.getFaultMask() & FAULT_UDP_TIMEOUT) == 0);
  }
  endSection();

  // =========================================================================
  // 5b. Encoder stall guard: the old 6..25 RPM blind band must be closed, and
  //     drive targets below the engage floor must never raise a stall fault.
  // =========================================================================
  section("Encoder stall guard: mid-band target trips, below-engage target never trips");
  {
    const float zeroRpm4[4] = {0, 0, 0, 0};
    // Mecanum straight drive: tgt[i] = shapeStick(throttle/1000) * MOTOR_MAX_RPM_NOM (407 RPM).
    // v2.3.1 起 shapeStick() 会先扣 STICK_DEADBAND(1.2%) 再取 |x|^STICK_SHAPING_EXP(0.75)，
    // 油门到转速不再是线性的，所以这三个油门值按"落在哪个区间"选取，
    // 断言也改判区间而不是钉死具体数值（钉死的数字每次改整形参数都会过期）。
    //   thr = 24 -> 14.89 RPM（旧的 6..25 RPM 盲区，必须武装失步检测）
    //   thr = 14 ->  3.88 RPM（低于 MOTOR_COAST_RPM_THRESH 5 RPM）
    //   thr = 15 ->  5.26 RPM（高于 coast、低于 ENCODER_FAULT_TGT_RPM 6 RPM）
    constexpr int16_t THR_15RPM = 24;
    constexpr int16_t THR_4RPM = 14;
    constexpr int16_t THR_57RPM = 15;

    // ---- (a) |tgt| ~= 15 RPM with zero feedback must latch the stall guard ----
    {
      MotionSafetyEngine e;
      arm(e, 1000, PROFILE_MECANUM, MODE_MECANUM_STD, 1);
      uint16_t seq = 2;
      uint32_t t = 1010;
      e.onValidUdpPacket(makePkt(seq++, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 THR_15RPM, 0, 0, 0), t);
      auto c0 = e.stepControl(t, 0.01f, zeroRpm4, 0, 0, 0, 11.8f, false);
      // 真的落在旧的 6..25 RPM 盲区里（下界是武装门限，上界是旧 ENCODER_FAULT_TGT_RPM=25）
      CHECK(c0.targetRpm[0] >= ENCODER_FAULT_TGT_RPM);
      CHECK(c0.targetRpm[0] < 25.0f);
      CHECK((e.getFaultMask() & FAULT_ENCODER_STALL) == 0);

      bool stalled = false;
      MotorCommand last{};
      for (t = 1020; t <= 1900 && !stalled; t += 10) {
        // Keep the control lease alive (UDP timeout is 200 ms) without resetting the
        // stall accumulator: only |tgt| < engage clears it.
        if (((t - 1010) % 100) == 0) {
          e.onValidUdpPacket(makePkt(seq++, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                     THR_15RPM, 0, 0, 0), t);
        }
        last = e.stepControl(t, 0.01f, zeroRpm4, 0, 0, 0, 11.8f, false);
        if ((e.getFaultMask() & FAULT_ENCODER_STALL) != 0) stalled = true;
      }
      CHECK(stalled);
      // The affected wheels are cut to COAST with the integrator cleared.
      for (int i = 0; i < 4; i++) {
        CHECK(last.pwmOut[i] == 0);
        CHECK(last.bridgeMode[i] == BRIDGE_COAST);
      }
      // Non-latching by design: Q1 stays on, state stays ARMED, no auto-unlock involved.
      CHECK(e.getQ1Cmd());
      CHECK(e.getSafetyState() == STATE_ARMED);
      CHECK((FAULT_LATCH_MASK & FAULT_ENCODER_STALL) == 0);
    }

    // ---- (b) |tgt| ~= 4 RPM (below coast floor): never report a stall ----
    {
      MotionSafetyEngine e;
      arm(e, 1000, PROFILE_MECANUM, MODE_MECANUM_STD, 1);
      uint16_t seq = 2;
      uint32_t t = 1010;
      bool first = true;
      for (t = 1010; t <= 3000; t += 10) {
        if (((t - 1010) % 100) == 0) {
          e.onValidUdpPacket(makePkt(seq++, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                     THR_4RPM, 0, 0, 0), t);
        }
        auto c = e.stepControl(t, 0.01f, zeroRpm4, 0, 0, 0, 11.8f, false);
        if (first) {
          // 严格低于 COAST 门限：该轮直接进 COAST，不参与闭环也不该计时
          CHECK(c.targetRpm[0] > 0.0f);
          CHECK(c.targetRpm[0] < MOTOR_COAST_RPM_THRESH);
          first = false;
        }
      }
      CHECK((e.getFaultMask() & FAULT_ENCODER_STALL) == 0);
      CHECK(e.getQ1Cmd());
    }

    // ---- (c) |tgt| ~= 5.7 RPM (below engage floor): timer must be cleared, no fault ----
    {
      MotionSafetyEngine e;
      arm(e, 1000, PROFILE_MECANUM, MODE_MECANUM_STD, 1);
      uint16_t seq = 2;
      uint32_t t = 1010;
      bool first = true;
      for (t = 1010; t <= 3000; t += 10) {
        if (((t - 1010) % 100) == 0) {
          e.onValidUdpPacket(makePkt(seq++, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                     THR_57RPM, 0, 0, 0), t);
        }
        auto c = e.stepControl(t, 0.01f, zeroRpm4, 0, 0, 0, 11.8f, false);
        if (first) {
          // 高于 COAST（不直接切断）但低于武装门限：计时必须被清零，不得报失步
          CHECK(c.targetRpm[0] >= MOTOR_COAST_RPM_THRESH);
          CHECK(c.targetRpm[0] < ENCODER_FAULT_TGT_RPM);
          first = false;
        }
      }
      CHECK((e.getFaultMask() & FAULT_ENCODER_STALL) == 0);
      CHECK(e.getQ1Cmd());
    }

    // ---- (d) Conditional integration: a long saturated (out = +pwmCap) run must not
    //      wind the integrator up, so reversing the command reacts immediately instead
    //      of staying saturated positive for many cycles. ----
    {
      MotionSafetyEngine e;
      arm(e, 1000, PROFILE_MECANUM, MODE_MECANUM_STD, 1);
      const float measFwd[4] = {200, 200, 200, 200};
      uint16_t seq = 2;
      uint32_t t = 1010;
      MotorCommand c{};
      for (t = 1010; t <= 2500; t += 10) { // 1.5 s of |tgt| = 407 vs meas = 200 RPM
        if (((t - 1010) % 100) == 0) {
          e.onValidUdpPacket(makePkt(seq++, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                     1000, 0, 0, 0), t);
        }
        c = e.stepControl(t, 0.01f, measFwd, 0, 0, 0, 11.8f, false);
      }
      CHECK(c.pwmOut[0] == 255); // saturated high for the whole window
      CHECK((e.getFaultMask() & FAULT_ENCODER_STALL) == 0); // wheel is turning, not stalled

      // Reverse command (tgt ~= -20 RPM) while the car is still rolling forward at 200 RPM.
      e.onValidUdpPacket(makePkt(seq++, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 -49, 0, 0, 0), t + 10);
      auto cRev = e.stepControl(t + 10, 0.01f, measFwd, 0, 0, 0, 11.8f, false);
      CHECK(cRev.targetRpm[0] < 0.0f);
      CHECK(cRev.pwmOut[0] < 0); // no residual wind-up holding the drive positive
    }

    // ---- (e) v2.3.2 回归：重试预算耗尽后必须真的停下，且摇杆回中能解除硬锁存 ----
    // 对应真机反馈的「轻推卡死、加大油门也不动」：
    //   · 旧代码在预算耗尽时先置 encHardLatch_=true，随后**无条件**清掉锁存标志并继续往下
    //     驱动，等于「首次 + N 次短重试 + 1 次额外满程脉冲」，之后每 ~600ms 再猛推一次：
    //     轮子不转，驱动级持续发热；
    //   · 唯一能清 encHardLatch_ 的代码被放在永远走不到的 else-if 分支里，
    //     硬锁存一旦置位就只能靠锁车/复位解除。
    {
      MotionSafetyEngine e;
      arm(e, 1000, PROFILE_MECANUM, MODE_MECANUM_STD, 1);
      uint16_t seq = 2;
      uint32_t t = 1010;
      uint32_t lastDriveMs = 0; // 最后一次真正出力的时刻
      bool sawDemand = false;    // 是否真的出现过闭合环驱动需求
      MotorCommand last{};

      // 阶段 1：|tgt| ~= 15 RPM、反馈恒为 0，一直推到预算耗尽 + 长退避结束。
      // 预算时间线（ENCODER_RETRY_MAX=2）：550ms 首次锁存 → 600ms 重试 → 550ms 再锁存
      // → 600ms 重试 → 550ms 再锁存 → 2000ms 长退避 → 约 5.8s 进入硬锁存并永久静默。
      for (; t <= 9000; t += 10) {
        if (((t - 1010) % 100) == 0) {
          e.onValidUdpPacket(makePkt(seq++, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                     THR_15RPM, 0, 0, 0), t);
        }
        auto c = e.stepControl(t, 0.01f, zeroRpm4, 0, 0, 0, 11.8f, false);
        last = c;
        if (c.targetRpm[0] >= ENCODER_FAULT_TGT_RPM) sawDemand = true;
        if (c.pwmOut[0] != 0) lastDriveMs = t;
      }
      CHECK(sawDemand);
      // 至少真的驱动过一次，但 5s 之后不许再有任何驱动脉冲。
      // 旧代码 lastDriveMs 会一路跟到循环末尾（永远每 ~600ms 再推一次），这里必红。
      CHECK(lastDriveMs > 0);
      CHECK(lastDriveMs < 5000);
      // 循环末尾必须停在「有需求、但输出为 0、桥臂 COAST」的硬锁存态。
      CHECK(last.targetRpm[0] >= ENCODER_FAULT_TGT_RPM);
      CHECK(last.pwmOut[0] == 0);
      CHECK(last.bridgeMode[0] == BRIDGE_COAST);
      // 故障位一直置位（App 能持续看到异常），但车没掉出 ARMED / Q1。
      CHECK((e.getFaultMask() & FAULT_ENCODER_STALL) != 0);
      CHECK(e.getQ1Cmd());
      CHECK(e.getSafetyState() == STATE_ARMED);

      // 阶段 2：摇杆回中（|tgt| < COAST 门限）——唯一的人工恢复入口。
      // 旧代码在这条路径上不碰 encHardLatch_，于是后面再推也不动。
      for (int k = 0; k < 5; k++, t += 10) {
        if (((t - 1010) % 100) == 0) {
          e.onValidUdpPacket(makePkt(seq++, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                     0, 0, 0, 0), t);
        }
        auto c = e.stepControl(t, 0.01f, zeroRpm4, 0, 0, 0, 11.8f, false);
        CHECK(c.targetRpm[0] < MOTOR_COAST_RPM_THRESH);
        CHECK(c.pwmOut[0] == 0);
        CHECK(c.bridgeMode[0] == BRIDGE_COAST);
      }

      // 阶段 3：再次推住 2.5s。
      // 注意：回中那一拍已经把 encFaultLatched_ 清掉，所以「再推一拍」走的是正常 PID
      // 路径，看不出 ①。必须推够 ENCODER_FAULT_TIMEOUT_MS(550ms) 让它**重新锁存**，
      // 再看锁存之后还有没有预算再试一次：
      //   · ① 修好  → 回中已清硬锁存、计数归零 → 550ms 锁存 → 600ms 冷却 → 约 1.15s 再次出力；
      //   · ① 未修  → 硬锁存仍在 → retryAllowed=false → 那 550ms 之后就永远不出力。
      const uint32_t pushStart = t;
      uint32_t lastDriveAfterCoast = 0;
      bool firstPulse = false;
      int demandSteps = 0;
      for (; t <= pushStart + 2500; t += 10) {
        if (((t - 1010) % 100) == 0) {
          e.onValidUdpPacket(makePkt(seq++, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                     THR_15RPM, 0, 0, 0), t);
        }
        auto c = e.stepControl(t, 0.01f, zeroRpm4, 0, 0, 0, 11.8f, false);
        if (c.targetRpm[0] >= ENCODER_FAULT_TGT_RPM) demandSteps++;
        if (c.pwmOut[0] != 0) {
          firstPulse = true;
          lastDriveAfterCoast = t;
        }
      }
      // 绝大多数拍都应处于闭合环驱动需求（末尾几拍可能刚好跨过租约边界）。
      CHECK(demandSteps > 200);
      // 第一段 550ms 内必须先出力一次（说明摇杆回中确实恢复了驱动）。
      CHECK(firstPulse);
      // 而且 800ms 之后还得再出一次力——这才证明「预算已随回中清零」。
      CHECK(lastDriveAfterCoast >= pushStart + 800u);
    }
  }
  endSection();

  // =========================================================================
  // 6. Rollover protection (armed + soft-brake), IMU-offline immunity
  // =========================================================================
  section("Rollover latch (incl. during soft-brake) and IMU-offline immunity");
  {
    {
      // 翻车保护带 300ms 持续消抖（ROLLOVER_DEBOUNCE_MS）：单帧超限不得立刻锁存，
      // 持续超过 55° 满 300ms 才置 FAULT_ROLLOVER 并拉低 Q1。
      MotionSafetyEngine e;
      arm(e, 100);
      e.stepControl(130, 0.01f, zeroRpm, 0, 0, 60.0f, 11.8f, false, true);
      CHECK(e.getSafetyState() != STATE_FAULT_LATCHED);          // 130ms：刚开始计时
      CHECK((e.getFaultMask() & FAULT_ROLLOVER) == 0);
      e.stepControl(380, 0.01f, zeroRpm, 0, 0, 60.0f, 11.8f, false, true);
      CHECK(e.getSafetyState() != STATE_FAULT_LATCHED);          // 250ms：未满 300ms
      e.stepControl(430, 0.01f, zeroRpm, 0, 0, 60.0f, 11.8f, false, true);
      CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);          // 300ms：锁存
      CHECK((e.getFaultMask() & FAULT_ROLLOVER) != 0);
      CHECK(!e.getQ1Cmd());
    }
    {
      // 软刹窗口内（UDP 抖动 200..1500ms）持续超限同样必须锁存。
      MotionSafetyEngine e;
      arm(e, 100);
      e.stepControl(300, 0.01f, zeroRpm, 0, 0, 0.0f, 11.8f, false, true);
      CHECK(e.getSafetyState() == STATE_SOFT_BRAKE);
      e.stepControl(320, 0.01f, zeroRpm, 0, 0, 60.0f, 11.8f, false, true);
      e.stepControl(570, 0.01f, zeroRpm, 0, 0, 60.0f, 11.8f, false, true);
      CHECK(e.getSafetyState() == STATE_SOFT_BRAKE);             // 250ms 仍未满 300ms
      e.stepControl(620, 0.01f, zeroRpm, 0, 0, 60.0f, 11.8f, false, true);
      CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
      CHECK((e.getFaultMask() & FAULT_ROLLOVER) != 0);
    }
    {
      // IMU offline: tilt is meaningless, no rollover latch, 60% speed cap.
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 1000, 0, 0, 0), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 60.0f, 11.8f, false, false);
      CHECK(e.getSafetyState() == STATE_ARMED);
      CHECK((e.getFaultMask() & FAULT_ROLLOVER) == 0);
      CHECK((e.getFaultMask() & FAULT_IMU_OFFLINE) != 0);
      CHECK_NEAR(c.targetRpm[0], MOTOR_MAX_RPM_NOM * 0.60f, 0.6f);
    }
  }
  endSection();

  // =========================================================================
  // 7. Mecanum inverse kinematics: 3 rotation centres + headless
  // =========================================================================
  section("Mecanum kinematics: pivot CENTER/FRONT/REAR and headless rotation");
  {
    {
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 1000, 0, 0, 0), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      for (int i = 0; i < 4; i++) CHECK_NEAR(c.targetRpm[i], MOTOR_MAX_RPM_NOM, 0.6f);
    }
    {
      // Pure strafe-left: FL/RR forward, FR/RL backward, equal magnitudes.
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 0, 0, 0, 1000), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      CHECK_NEAR(c.targetRpm[0], MOTOR_MAX_RPM_NOM, 0.6f);
      CHECK_NEAR(c.targetRpm[1], -MOTOR_MAX_RPM_NOM, 0.6f);
      CHECK_NEAR(c.targetRpm[2], -MOTOR_MAX_RPM_NOM, 0.6f);
      CHECK_NEAR(c.targetRpm[3], MOTOR_MAX_RPM_NOM, 0.6f);
    }
    {
      // Pivot CENTER: symmetric CCW spin (left wheels back, right wheels fwd).
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 0, 0, 1000, 0, 2, PIVOT_CENTER), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      CHECK(c.targetRpm[0] < 0 && c.targetRpm[1] > 0);
      CHECK_NEAR(c.targetRpm[0], -MOTOR_MAX_RPM_NOM, 0.6f);
      CHECK_NEAR(c.targetRpm[2], -MOTOR_MAX_RPM_NOM, 0.6f);
      CHECK_NEAR(c.targetRpm[1], MOTOR_MAX_RPM_NOM, 0.6f);
      CHECK_NEAR(c.targetRpm[3], MOTOR_MAX_RPM_NOM, 0.6f);
    }
    {
      // Pivot FRONT: rear sweeps (|rear| >> |front|).
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 0, 0, 1000, 0, 2, PIVOT_FRONT), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      CHECK(std::fabs(c.targetRpm[2]) > std::fabs(c.targetRpm[0]) * 5.0f);
      CHECK(std::fabs(c.targetRpm[3]) > std::fabs(c.targetRpm[1]) * 5.0f);
      CHECK_NEAR(c.targetRpm[3], MOTOR_MAX_RPM_NOM, 0.6f);
      CHECK(e.getPivot() == PIVOT_FRONT);
    }
    {
      // Pivot REAR: front sweeps.
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 0, 0, 1000, 0, 2, PIVOT_REAR), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      CHECK(std::fabs(c.targetRpm[0]) > std::fabs(c.targetRpm[2]) * 5.0f);
      CHECK(std::fabs(c.targetRpm[1]) > std::fabs(c.targetRpm[3]) * 5.0f);
      CHECK_NEAR(c.targetRpm[1], MOTOR_MAX_RPM_NOM, 0.6f);
      CHECK(e.getPivot() == PIVOT_REAR);
    }
    {
      // Headless at yaw = +90 deg turns "push forward" into a strafe-left.
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_HEADLESS | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                                 MODE_MECANUM_STD, 1000, 0, 0, 0), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 90.0f, 0, 11.8f, false);
      CHECK_NEAR(c.targetRpm[0], -MOTOR_MAX_RPM_NOM, 1.0f);
      CHECK_NEAR(c.targetRpm[1], MOTOR_MAX_RPM_NOM, 1.0f);
      CHECK_NEAR(c.targetRpm[2], MOTOR_MAX_RPM_NOM, 1.0f);
      CHECK_NEAR(c.targetRpm[3], -MOTOR_MAX_RPM_NOM, 1.0f);
    }
    {
      // Headless is disabled when the IMU is offline -> plain forward.
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_HEADLESS | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                                 MODE_MECANUM_STD, 1000, 0, 0, 0), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 90.0f, 0, 11.8f, false, false);
      for (int i = 0; i < 4; i++) {
        CHECK(c.targetRpm[i] > 0.0f);
        CHECK_NEAR(c.targetRpm[i], MOTOR_MAX_RPM_NOM * 0.60f, 0.6f);
      }
    }
  }
  endSection();

  // =========================================================================
  // 8. Drift profile: strafe disabled, G1..G4, Forza, anti-slam, TSM, handbrake
  // =========================================================================
  section("Drift: strafe off, G1..G4 limits, Normal/Street/AVCS, anti-reverse, TSM, 5s HB");
  {
    // (a) strafe is ignored in the drift profile
    {
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                 500, 0, 300, 1000, 4, PIVOT_CENTER, 0), 110);
      auto withStrafe = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      e.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                 500, 0, 300, 0, 4, PIVOT_CENTER, 0), 130);
      auto withoutStrafe = e.stepControl(140, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      for (int i = 0; i < 4; i++) {
        CHECK_NEAR(withStrafe.targetRpm[i], withoutStrafe.targetRpm[i], 0.001f);
      }
    }
    // (b) G1..G4 absolute speed limits (throttle 1000, no steer, no TSM)
    {
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
      const float expectScale[4] = {0.45f, 0.65f, 0.85f, 1.00f};
      float prev = -1.0f;
      uint32_t t = 120;
      for (int g = 1; g <= 4; g++) {
        e.onValidUdpPacket(makePkt(static_cast<uint16_t>(g + 1), FLAG_CTRL_LEASE,
                                   PROFILE_DRIFT, MODE_DRIFT_NORMAL, 1000, 0, 0, 0,
                                   static_cast<uint8_t>(g), PIVOT_CENTER, 0), t);
        auto c = e.stepControl(t + 10, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
        const float cap = MOTOR_MAX_RPM_NOM * expectScale[g - 1];
        for (int i = 0; i < 4; i++) {
          CHECK(std::fabs(c.targetRpm[i]) <= cap + 0.6f);
          CHECK_NEAR(c.targetRpm[i], cap, 0.6f);
        }
        CHECK(cap > prev);
        prev = cap;
        CHECK(e.getGear() == g);
        t += 40;
      }
    }
    // (c) Normal Drift: dynamic front unload + rear high diff across G1..G4 (incl. full G4 cap)
    {
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
      uint16_t nsq = 2;
      uint32_t nt = 110;
      for (uint8_t g = 1; g <= 4; g++) {
        e.onValidUdpPacket(makePkt(nsq++, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                   1000, 0, 1000, 0, g, PIVOT_CENTER, 0), nt);
        auto c = e.stepControl(nt + 10, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
        const float frontAvg = 0.5f * (c.targetRpm[0] + c.targetRpm[1]);
        const float rearAvg  = 0.5f * (c.targetRpm[2] + c.targetRpm[3]);
        CHECK(rearAvg > frontAvg + 20.0f);
        CHECK((c.targetRpm[3] - c.targetRpm[2]) > (c.targetRpm[1] - c.targetRpm[0]));
        nt += 30;
      }
      CHECK(e.getMode() == MODE_DRIFT_NORMAL);
    }
    // (c2) Street (4): virtual servo + Ackerman feedforward + IMU yaw closed-loop
    {
      // Zero-speed steering must NOT tank-spin
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_STREET);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_STREET,
                                 0, 0, 1000, 0, 4, PIVOT_CENTER, 50), 110);
      auto cZero = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      CHECK(isCoast(cZero));

      // Forward + left steer: virtual servo ramps smoothly, left < right, inner wheel never reverses
      const float rollRpm[4] = {180, 180, 180, 180};
      e.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_STREET,
                                 600, 0, 1000, 0, 4, PIVOT_CENTER, 0), 130);
      auto cStep1 = e.stepControl(140, 0.01f, rollRpm, 0.0f, 0, 0, 11.8f, false);
      MotorCommand cRamped = cStep1;
      for (uint32_t t = 150; t <= 300; t += 10) {
        if ((t % 100) == 0) {
          e.onValidUdpPacket(makePkt(static_cast<uint16_t>(t), FLAG_CTRL_LEASE, PROFILE_DRIFT,
                                     MODE_DRIFT_STREET, 600, 0, 1000, 0, 4, PIVOT_CENTER, 0), t);
        }
        cRamped = e.stepControl(t, 0.01f, rollRpm, 0.0f, 0, 0, 11.8f, false);
      }
      // Virtual servo slew-rate means full turn diff grows over ticks rather than instant jump
      const float diff1 = cStep1.targetRpm[1] - cStep1.targetRpm[0];
      const float diffN = cRamped.targetRpm[1] - cRamped.targetRpm[0];
      CHECK(diff1 > 0.0f);
      CHECK(diffN > diff1 + 30.0f);
      // Inner wheel stays forward (no tank reversal) and front/rear diffs match (ratio 1.0)
      CHECK(cRamped.targetRpm[0] >= 0.0f);
      CHECK_NEAR(cRamped.targetRpm[1] - cRamped.targetRpm[0],
                 cRamped.targetRpm[3] - cRamped.targetRpm[2], 1.0f);

      // IMU closed loop boosts differential when car understeers (yawRate=0) vs matching target
      MotionSafetyEngine eImuOn;
      arm(eImuOn, 100, PROFILE_DRIFT, MODE_DRIFT_STREET);
      MotionSafetyEngine eImuOff;
      arm(eImuOff, 100, PROFILE_DRIFT, MODE_DRIFT_STREET);
      uint16_t sq = 2;
      MotorCommand cOn{}, cOff{};
      for (uint32_t t = 110; t <= 260; t += 10) {
        eImuOn.onValidUdpPacket(makePkt(sq, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_STREET,
                                        600, 0, 1000, 0, 4, PIVOT_CENTER, 0), t);
        eImuOff.onValidUdpPacket(makePkt(sq, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_STREET,
                                         600, 0, 1000, 0, 4, PIVOT_CENTER, 0), t);
        ++sq;
        cOn  = eImuOn.stepControl(t, 0.01f, rollRpm, 0.0f, 0, 0, 11.8f, false, true);
        cOff = eImuOff.stepControl(t, 0.01f, rollRpm, 0.0f, 0, 0, 11.8f, false, false);
      }
      CHECK((cOn.targetRpm[1] - cOn.targetRpm[0]) > (cOff.targetRpm[1] - cOff.targetRpm[0]) + 40.0f);

      // Straight throttle + unwanted CCW yaw disturbance (+60 dps) -> IMU counter-steers CW (left > right)
      MotionSafetyEngine eHold;
      arm(eHold, 100, PROFILE_DRIFT, MODE_DRIFT_STREET);
      eHold.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_STREET,
                                     600, 0, 0, 0, 4, PIVOT_CENTER, 0), 110);
      auto cDamp = eHold.stepControl(120, 0.01f, rollRpm, 60.0f, 0, 0, 11.8f, false, true);
      CHECK(cDamp.targetRpm[0] > cDamp.targetRpm[1] + 20.0f);

      // Reverse + left steer -> CW yaw (right reverses faster than left, matching real car)
      MotionSafetyEngine eRev;
      arm(eRev, 100, PROFILE_DRIFT, MODE_DRIFT_STREET);
      const float revRpm[4] = {-120, -120, -120, -120};
      uint16_t rsq = 2;
      MotorCommand cRev{};
      for (uint32_t t = 110; t <= 260; t += 10) {
        eRev.onValidUdpPacket(makePkt(rsq++, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_STREET,
                                      -500, 0, 1000, 0, 4, PIVOT_CENTER, 0), t);
        cRev = eRev.stepControl(t, 0.01f, revRpm, 0.0f, 0, 0, 11.8f, false, true);
      }
      CHECK(cRev.targetRpm[1] < cRev.targetRpm[0] - 20.0f); // right more negative -> CW

      // Coasting turn (thr=0, full steer ramped 150ms while rolling forward) -> inner wheel NEVER reverses
      MotionSafetyEngine eCoast;
      arm(eCoast, 100, PROFILE_DRIFT, MODE_DRIFT_STREET);
      uint16_t csq = 2;
      MotorCommand cCoastTurn{};
      for (uint32_t t = 110; t <= 260; t += 10) {
        eCoast.onValidUdpPacket(makePkt(csq++, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_STREET,
                                        0, 0, 1000, 0, 4, PIVOT_CENTER, 0), t);
        cCoastTurn = eCoast.stepControl(t, 0.01f, rollRpm, 0.0f, 0, 0, 11.8f, false, true);
      }
      CHECK(cCoastTurn.targetRpm[0] >= 0.0f);
      CHECK(cCoastTurn.targetRpm[2] >= 0.0f);
      CHECK(cCoastTurn.targetRpm[1] > cCoastTurn.targetRpm[0] + 50.0f);
    }
    // (c3) AVCS Heading-Hold Drift (reusing MODE_DRIFT_FORZA=3 slot)
    {
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_FORZA);
      CHECK(e.getMode() == MODE_DRIFT_FORZA);

      // Parked zero-input must COAST even if car is rotated by hand (safety anti-spin)
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                 0, 0, 0, 0, 4, PIVOT_CENTER, 50), 110);
      (void)e.stepControl(120, 0.01f, zeroRpm, 0.0f, 0.0f, 0, 11.8f, false, true);
      auto cPickedUp = e.stepControl(130, 0.01f, zeroRpm, 0.0f, 90.0f, 0, 11.8f, false, true);
      CHECK(isCoast(cPickedUp));

      // Steer to 45 deg then release -> locks 45 deg; disturb nose to 30 deg -> CCW correction (right > left)
      const float driftRpm[4] = {200, 200, 200, 200};
      e.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                 600, 0, 800, 0, 4, PIVOT_CENTER, 50), 140);
      (void)e.stepControl(140, 0.01f, driftRpm, 40.0f, 45.0f, 0, 11.8f, false, true);
      // Release steering -> locks exactly 45 deg
      e.onValidUdpPacket(makePkt(4, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                 600, 0, 0, 0, 4, PIVOT_CENTER, 50), 150);
      (void)e.stepControl(160, 0.01f, driftRpm, 0.0f, 45.0f, 0, 11.8f, false, true);
      // Disturb yaw to 30 deg (error = +15 deg CCW) -> right wheels must pull ahead of left
      auto cHold = e.stepControl(170, 0.01f, driftRpm, 0.0f, 30.0f, 0, 11.8f, false, true);
      CHECK(cHold.targetRpm[3] > cHold.targetRpm[2] + 30.0f);
      CHECK(cHold.targetRpm[1] > cHold.targetRpm[0] + 15.0f);

      // Wrap-around +/-180 deg boundary: lock at +178 deg, disturb to -178 deg (+4 deg CCW past target -> err = -4 deg CW)
      MotionSafetyEngine eWrap;
      arm(eWrap, 100, PROFILE_DRIFT, MODE_DRIFT_FORZA);
      eWrap.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                     600, 0, 0, 0, 4, PIVOT_CENTER, 50), 110);
      (void)eWrap.stepControl(110, 0.01f, driftRpm, 0.0f, 178.0f, 0, 11.8f, false, true);
      auto cWrap = eWrap.stepControl(120, 0.01f, driftRpm, 0.0f, -178.0f, 0, 11.8f, false, true);
      // err = wrap(178 - (-178)) = -4 deg -> gentle CW correction (left > right), NOT a 356 deg spike!
      CHECK(cWrap.targetRpm[2] > cWrap.targetRpm[3]);
      CHECK((cWrap.targetRpm[2] - cWrap.targetRpm[3]) < 50.0f);

      // Anti-windup wall-stuck check: hold full steer for 2s with yaw stuck at 0, then release -> locks 0, no runaway
      MotionSafetyEngine eWall;
      arm(eWall, 100, PROFILE_DRIFT, MODE_DRIFT_FORZA);
      uint16_t wsq = 2;
      for (uint32_t t = 110; t <= 2110; t += 10) {
        if ((t % 100) == 0) {
          eWall.onValidUdpPacket(makePkt(wsq++, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                         500, 0, 1000, 0, 4, PIVOT_CENTER, 50), t);
        }
        (void)eWall.stepControl(t, 0.01f, driftRpm, 0.0f, 0.0f, 0, 11.8f, false, true);
      }
      // Release steering at yaw=0 -> immediately locks 0 deg -> symmetric straight drive!
      eWall.onValidUdpPacket(makePkt(wsq++, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                     500, 0, 0, 0, 4, PIVOT_CENTER, 50), 2120);
      auto cRel = eWall.stepControl(2120, 0.01f, driftRpm, 0.0f, 0.0f, 0, 11.8f, false, true);
      CHECK_NEAR(cRel.targetRpm[0], cRel.targetRpm[1], 0.5f);
      CHECK_NEAR(cRel.targetRpm[2], cRel.targetRpm[3], 0.5f);

      // Handbrake release re-latches new drift angle (0 deg -> handbrake swing to 50 deg -> release holds 50 deg)
      MotionSafetyEngine eHb;
      arm(eHb, 100, PROFILE_DRIFT, MODE_DRIFT_FORZA);
      eHb.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                   600, 0, 0, 0, 4, PIVOT_CENTER, 50), 110);
      (void)eHb.stepControl(110, 0.01f, driftRpm, 0.0f, 0.0f, 0, 11.8f, false, true);
      eHb.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE | FLAG_HANDBRAKE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                   600, 0, 500, 0, 4, PIVOT_CENTER, 50), 120);
      (void)eHb.stepControl(120, 0.01f, driftRpm, 80.0f, 50.0f, 0, 11.8f, false, true);
      eHb.onValidUdpPacket(makePkt(4, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                   600, 0, 0, 0, 4, PIVOT_CENTER, 50), 130);
      auto cAfterHb = eHb.stepControl(130, 0.01f, driftRpm, 0.0f, 50.0f, 0, 11.8f, false, true);
      // Newly latched at 50 deg -> zero error at 50 deg -> does NOT fight back to 0 deg
      CHECK_NEAR(cAfterHb.targetRpm[2], cAfterHb.targetRpm[3], 0.5f);

      // tsmGain=0 disables AVCS gyro cleanly (pure open-loop straight bench mode)
      MotionSafetyEngine eZeroGain;
      arm(eZeroGain, 100, PROFILE_DRIFT, MODE_DRIFT_FORZA);
      eZeroGain.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                         600, 0, 0, 0, 4, PIVOT_CENTER, 0), 110);
      auto cZeroGain = eZeroGain.stepControl(120, 0.01f, driftRpm, 50.0f, 35.0f, 0, 11.8f, false, true);
      CHECK_NEAR(cZeroGain.targetRpm[0], cZeroGain.targetRpm[1], 0.5f);
      CHECK_NEAR(cZeroGain.targetRpm[2], cZeroGain.targetRpm[3], 0.5f);

      // IMU offline degradation: 60% speed cap and zero AVCS heading panic
      MotionSafetyEngine eOff;
      arm(eOff, 100, PROFILE_DRIFT, MODE_DRIFT_FORZA);
      eOff.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                    1000, 0, 0, 0, 4, PIVOT_CENTER, 100), 110);
      auto cOff = eOff.stepControl(120, 0.01f, zeroRpm, 100.0f, 45.0f, 0, 11.8f, false, false);
      CHECK((eOff.getFaultMask() & FAULT_IMU_OFFLINE) != 0);
      CHECK_NEAR(cOff.targetRpm[2], MOTOR_MAX_RPM_NOM * 0.60f, 0.6f);
      CHECK_NEAR(cOff.targetRpm[2], cOff.targetRpm[3], 0.5f);

      // Mode switch Street -> AVCS clears stale heading & never produces NaN even on bad IMU yaw
      MotionSafetyEngine eSw;
      arm(eSw, 100, PROFILE_DRIFT, MODE_DRIFT_STREET);
      eSw.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_STREET,
                                   600, 0, 1000, 0, 4, PIVOT_CENTER, 50), 110);
      (void)eSw.stepControl(110, 0.01f, driftRpm, 0.0f, 20.0f, 0, 11.8f, false, true);
      eSw.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                   600, 0, 0, 0, 4, PIVOT_CENTER, 50), 120);
      auto cSw = eSw.stepControl(120, 0.01f, driftRpm, 0.0f, 120.0f, 0, 11.8f, false, true);
      CHECK_NEAR(cSw.targetRpm[2], cSw.targetRpm[3], 0.5f); // fresh latch at 120 deg, no jump
      auto cNan = eSw.stepControl(130, 0.01f, driftRpm, 0.0f, NAN, 0, 11.8f, false, true);
      for (int i = 0; i < 4; i++) CHECK(std::isfinite(cNan.targetRpm[i]));
    }
    // (d) no instant reverse slam above 0.1 m/s, reverse allowed at standstill
    {
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                 -1000, 0, 0, 0, 4, PIVOT_CENTER, 0), 110);
      auto moving = e.stepControl(120, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      for (int i = 0; i < 4; i++) CHECK(moving.targetRpm[i] >= 0.0f);

      e.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                 -1000, 0, 0, 0, 4, PIVOT_CENTER, 0), 130);
      auto stopped = e.stepControl(140, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      CHECK(stopped.targetRpm[0] < -100.0f);
    }
    // (e) TSM yaw-rate loop, disabled with IMU offline
    {
      MotionSafetyEngine noTsm;
      arm(noTsm, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
      noTsm.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                     500, 0, 1000, 0, 4, PIVOT_CENTER, 0), 110);
      auto cNoTsm = noTsm.stepControl(120, 0.01f, zeroRpm, 0.0f, 0, 0, 11.8f, false);

      MotionSafetyEngine tsm;
      arm(tsm, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
      tsm.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                   500, 0, 1000, 0, 4, PIVOT_CENTER, 100), 110);
      auto cTsm = tsm.stepControl(120, 0.01f, zeroRpm, 0.0f, 0, 0, 11.8f, false);
      CHECK(cTsm.targetRpm[0] < cNoTsm.targetRpm[0] - 50.0f);
      CHECK(tsm.getSlipEstDeg() > 1.0f);

      MotionSafetyEngine imuOffA;
      arm(imuOffA, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
      imuOffA.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                       500, 0, 1000, 0, 4, PIVOT_CENTER, 100), 110);
      auto cImuOff = imuOffA.stepControl(120, 0.01f, zeroRpm, 0.0f, 0, 0, 11.8f, false, false);

      MotionSafetyEngine imuOffB;
      arm(imuOffB, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
      imuOffB.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                       500, 0, 1000, 0, 4, PIVOT_CENTER, 0), 110);
      auto cImuOffNoTsm = imuOffB.stepControl(120, 0.01f, zeroRpm, 0.0f, 0, 0, 11.8f, false, false);
      for (int i = 0; i < 4; i++) {
        CHECK_NEAR(cImuOff.targetRpm[i], cImuOffNoTsm.targetRpm[i], 0.001f);
      }
      CHECK_NEAR(imuOffA.getSlipEstDeg(), 0.0f, 0.0001f);
    }
    // (f) 连续手刹：按住期间后轮 BRIDGE_BRAKE + 前轮切断；超过
    //     HANDBRAKE_MAX_HOLD_MS(5000ms) 热保护后四轮全切断且不得悄悄恢复动力，
    //     必须松开手刹才允许重新驱动。旧版断言的 160ms 自动释放已随现行固件废弃。
    {
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
      e.onValidUdpPacket(makePkt(2, FLAG_HANDBRAKE | FLAG_CTRL_LEASE, PROFILE_DRIFT,
                                 MODE_DRIFT_NORMAL, 500, 0, 0, 0, 4), 120);
      auto c0 = e.stepControl(120, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      CHECK(c0.bridgeMode[2] == BRIDGE_BRAKE);
      CHECK(c0.bridgeMode[3] == BRIDGE_BRAKE);
      CHECK(c0.bridgeMode[0] != BRIDGE_BRAKE);
      CHECK(c0.bridgeMode[1] != BRIDGE_BRAKE);

      // 持续按住到 3.6s（每 100ms 补包，避开 UDP 两级看门狗）
      uint16_t hbSeq = 2;
      MotorCommand cHold{};
      for (uint32_t t = 220; t <= 3600; t += 100) {
        e.onValidUdpPacket(makePkt(++hbSeq, FLAG_HANDBRAKE | FLAG_CTRL_LEASE, PROFILE_DRIFT,
                                   MODE_DRIFT_NORMAL, 500, 0, 0, 0, 4), t);
        cHold = e.stepControl(t, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      }
      CHECK(cHold.bridgeMode[2] == BRIDGE_BRAKE); // 3.6s 仍在热保护窗口内
      CHECK(cHold.bridgeMode[3] == BRIDGE_BRAKE);

      // 超过 5000ms：热保护，后轮退 COAST，四轮目标转速全部为 0
      e.onValidUdpPacket(makePkt(++hbSeq, FLAG_HANDBRAKE | FLAG_CTRL_LEASE, PROFILE_DRIFT,
                                 MODE_DRIFT_NORMAL, 500, 0, 0, 0, 4), 5200);
      auto cGuard = e.stepControl(5200, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      CHECK(cGuard.bridgeMode[2] != BRIDGE_BRAKE); // 热保护后不再动态制动
      for (int i = 0; i < 4; i++) {
        CHECK(cGuard.targetRpm[i] == 0.0f); // 四轮全切断，不悄悄恢复动力
      }

      // 仍按着手刹：不得自动恢复
      e.onValidUdpPacket(makePkt(++hbSeq, FLAG_HANDBRAKE | FLAG_CTRL_LEASE, PROFILE_DRIFT,
                                 MODE_DRIFT_NORMAL, 500, 0, 0, 0, 4), 5300);
      auto cStill = e.stepControl(5300, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      for (int i = 0; i < 4; i++) {
        CHECK(cStill.targetRpm[i] == 0.0f);
      }

      // 松开手刹后才恢复驱动
      e.onValidUdpPacket(makePkt(++hbSeq, FLAG_CTRL_LEASE, PROFILE_DRIFT,
                                 MODE_DRIFT_NORMAL, 500, 0, 0, 0, 4), 5400);
      auto cReleased = e.stepControl(5400, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      CHECK(cReleased.targetRpm[0] > 0.0f);

      // 重新按下：重新进入后轮动态制动
      e.onValidUdpPacket(makePkt(++hbSeq, FLAG_HANDBRAKE | FLAG_CTRL_LEASE, PROFILE_DRIFT,
                                 MODE_DRIFT_NORMAL, 500, 0, 0, 0, 4), 5500);
      auto cPulse2 = e.stepControl(5500, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      CHECK(cPulse2.bridgeMode[2] == BRIDGE_BRAKE);
    }
  }
  endSection();

  // =========================================================================
  // 9. Temperature supervision: no false FAULT_TEMP_OFFLINE without a DS18B20
  // =========================================================================
  section("Temperature: absent sensor never raises FAULT_TEMP_OFFLINE");
  {
    MotionSafetyEngine e;
    arm(e, 100);
    e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               1000, 0, 0, 0), 110);

    CHECK(!e.isTempSensorPresent()); // v2.4 default: no DS18B20 fitted

    // tempOk == true -> never sets the bit
    auto cOk = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false, true, true, true);
    CHECK((e.getFaultMask() & FAULT_TEMP_OFFLINE) == 0);
    CHECK(cOk.targetRpm[0] > 100.0f);

    // tempOk == false while no sensor is fitted -> still must not set the bit
    auto cNoSensor = e.stepControl(130, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false, true, false, true);
    CHECK((e.getFaultMask() & FAULT_TEMP_OFFLINE) == 0);
    CHECK(e.getSafetyState() == STATE_ARMED);
    CHECK(e.getQ1Cmd());
    CHECK(cNoSensor.targetRpm[0] > 100.0f);

    // A build that really fits a DS18B20 opts in: bit appears, but never latches.
    e.setTempSensorPresent(true);
    CHECK(e.isTempSensorPresent());
    e.stepControl(140, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false, true, false, true);
    CHECK((e.getFaultMask() & FAULT_TEMP_OFFLINE) != 0);
    CHECK(e.getSafetyState() == STATE_ARMED);
    CHECK(e.getQ1Cmd());

    // Sensor healthy again -> bit clears.
    e.stepControl(150, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false, true, true, true);
    CHECK((e.getFaultMask() & FAULT_TEMP_OFFLINE) == 0);

    // Declaring the sensor absent clears the bit immediately.
    e.stepControl(160, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false, true, false, true);
    CHECK((e.getFaultMask() & FAULT_TEMP_OFFLINE) != 0);
    e.setTempSensorPresent(false);
    CHECK((e.getFaultMask() & FAULT_TEMP_OFFLINE) == 0);

    // reset() keeps the fitted-hardware flag.
    e.setTempSensorPresent(true);
    e.reset();
    CHECK(e.isTempSensorPresent());
    CHECK(e.getSafetyState() == STATE_LOCKED);
    CHECK((e.getFaultMask() & FAULT_TEMP_OFFLINE) == 0);
  }
  endSection();

  // =========================================================================
  // 10. IMU / INA226 offline degradation & low-battery flag
  // =========================================================================
  section("IMU / INA226 offline caps, low battery flag");
  {
    MotionSafetyEngine e;
    arm(e, 100);
    e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               1000, 0, 0, 0), 110);

    auto cInaOff = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false, true, true, false);
    CHECK((e.getFaultMask() & FAULT_INA_OFFLINE) != 0);
    CHECK_NEAR(cInaOff.targetRpm[0], MOTOR_MAX_RPM_NOM * 0.50f, 0.6f);

    auto cImuOff = e.stepControl(130, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false, false, true, true);
    CHECK((e.getFaultMask() & FAULT_IMU_OFFLINE) != 0);
    CHECK_NEAR(cImuOff.targetRpm[0], MOTOR_MAX_RPM_NOM * 0.60f, 0.6f);

    auto cBoth = e.stepControl(140, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false, false, true, false);
    CHECK_NEAR(cBoth.targetRpm[0], MOTOR_MAX_RPM_NOM * 0.60f * 0.50f, 0.6f);

    auto cLowBat = e.stepControl(150, 0.01f, zeroRpm, 0, 0, 0, 9.0f, false, true, true, true);
    CHECK((e.getFaultMask() & FAULT_LOW_VBAT) != 0);
    CHECK_NEAR(cLowBat.targetRpm[0], MOTOR_MAX_RPM_NOM * 0.55f, 0.6f);

    auto cNoBat = e.stepControl(160, 0.01f, zeroRpm, 0, 0, 0, 0.0f, false, true, true, true);
    CHECK((e.getFaultMask() & FAULT_LOW_VBAT) == 0); // INA offline -> 0 V is not "low"
    CHECK_NEAR(cNoBat.targetRpm[0], MOTOR_MAX_RPM_NOM, 0.6f);
  }
  endSection();

  // =========================================================================
  // 11. Coherent snapshot API
  // =========================================================================
  section("Coherent snapshot (single lock acquisition)");
  {
    MotionSafetyEngine e;
    arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_FORZA);
    e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                               500, 0, 0, 0, 3), 250);
    auto s = e.snapshot(300);
    CHECK(s.state == STATE_ARMED);
    CHECK(s.q1On);
    CHECK(s.profile == PROFILE_DRIFT);
    CHECK(s.mode == MODE_DRIFT_FORZA);
    CHECK(s.gear == 3);
    CHECK(s.hasPkt);
    CHECK(s.lastPktAgeMs == 50);
    CHECK(s.lastPktSeq == 2);

    MotionSafetyEngine fresh;
    auto s0 = fresh.snapshot(1000);
    CHECK(!s0.hasPkt);
    CHECK(s0.lastPktAgeMs == 0xFFFFFFFFu);
    CHECK(s0.state == STATE_LOCKED);
    CHECK(!s0.q1On);
  }
  endSection();

  // =========================================================================
  // 12. Optional cross-core concurrency smoke test
  // =========================================================================
#if defined(CAR_TEST_THREADS)
  section("Cross-core concurrency smoke (packet ingest vs control step)");
  {
    MotionSafetyEngine e;
    arm(e, 100);
    std::atomic<bool> stop{false};
    std::atomic<int> rangeViolations{0};

    std::thread udpThread([&]() {
      uint16_t seq = 2;
      uint32_t t = 120;
      while (!stop.load(std::memory_order_relaxed)) {
        const uint16_t flags = ((seq & 1u) ? FLAG_CTRL_LEASE
                                           : (FLAG_CTRL_LEASE | FLAG_HANDBRAKE));
        e.onValidUdpPacket(makePkt(seq++, static_cast<uint8_t>(flags), PROFILE_MECANUM,
                                   MODE_MECANUM_STD, 300, 0, 100, 0), t);
        t += 5;
      }
    });

    std::thread ctlThread([&]() {
      float rpm[4] = {0, 0, 0, 0};
      for (int i = 0; i < 20000; i++) {
        const uint32_t t = 120 + static_cast<uint32_t>(i / 10);
        auto c = e.stepControl(t, 0.001f, rpm, 0, 0, 0, 11.8f, false);
        for (int w = 0; w < 4; w++) {
          if (c.pwmOut[w] < -255 || c.pwmOut[w] > 255) rangeViolations.fetch_add(1);
          if (c.targetRpm[w] < -MOTOR_MAX_RPM_NOM * 1.01f ||
              c.targetRpm[w] > MOTOR_MAX_RPM_NOM * 1.01f) {
            rangeViolations.fetch_add(1);
          }
        }
        auto s = e.snapshot(t);
        if (s.state > STATE_FAULT_LATCHED) rangeViolations.fetch_add(1);
      }
    });

    ctlThread.join();
    stop.store(true);
    udpThread.join();
    CHECK(rangeViolations.load() == 0);
  }
  endSection();
#endif

  // =========================================================================
  // 11. Lighting engine: safety overlays are mode-independent and never
  //     write user settings (批次 5/9 的灯效断言)
  // =========================================================================
  section("Lighting: FAULT red 2Hz, LOCKED cap 45, L4b brake/handbrake");
  {
    LightRgb leds[LED_TOTAL_COUNT];

    // (a) FAULT_LATCHED：无论用户选哪个 mode，首帧都是全红（L7 亮相位）
    for (uint8_t mode = 0; mode < 8; mode++) {
      lightingResetClock();
      CarTelemetry tel{};
      tel.safetyState = STATE_FAULT_LATCHED;
      lightingComputeFrame(leds, tel, 0.02f, mode, 200, 0);
      bool allRed = true;
      for (int i = 0; i < LED_TOTAL_COUNT; i++) {
        if (leds[i].r < 200 || leds[i].g != 0 || leds[i].b != 0) allRed = false;
      }
      CHECK(allRed);
    }

    // (b) 2 Hz 红闪：半个周期后进入暗红相位 (18,0,0)
    lightingResetClock();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_FAULT_LATCHED;
      for (int i = 0; i < 13; i++) lightingComputeFrame(leds, tel, 0.02f, 0, 200, 0);
      CHECK(leds[0].r == 18 && leds[0].g == 0 && leds[0].b == 0);
    }

    // (c) LOCKED：有效亮度硬顶 <= 45，且是冷蓝呼吸而不是红色警灯
    lightingResetClock();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_LOCKED;
      const uint8_t eff = lightingComputeFrame(leds, tel, 0.02f, 0, 255, 0);
      CHECK(eff <= 45);
      CHECK(leds[0].b >= leds[0].r); // 冷色：蓝分量不低于红分量
    }

    // (c2) v2.3.2-rc5 LOCKED 在线/离线换色：App 断开后转暖橙，亮度上限仍是 45
    lightingResetClock();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_LOCKED;
      lightingSetAppLinked(false);
      // dt=2s 把呼吸推进到半周期附近，避免在谷底（各通道都舍入成 0）比较颜色
      const uint8_t eff = lightingComputeFrame(leds, tel, 2.0f, 0, 255, 0);
      CHECK(eff <= 45);            // 亮度不因换色抬升
      long sumR = 0, sumB = 0;
      for (int i = 0; i < LED_TOTAL_COUNT; i++) { sumR += leds[i].r; sumB += leds[i].b; }
      CHECK(sumR > sumB);          // 暖色：整盘红分量高于蓝分量
      CHECK(!lightingGetAppLinked());
      lightingSetAppLinked(true);   // 复位，避免污染后续用例
    }

    // (d) L4b 真踏板刹车：ARMED + brakeRaw>50 -> 后排整片大红
    lightingResetClock();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      tel.brakeRaw = 500;
      lightingComputeFrame(leds, tel, 0.02f, 0, 180, 0);
      bool rearRed = true;
      for (int i = 48; i < LED_TOTAL_COUNT; i++) {
        if (leds[i].r < 210 || leds[i].g != 0 || leds[i].b != 0) rearRed = false;
      }
      CHECK(rearRed);
    }

    // (e) L4b 手刹：ARMED + handbrakeOn -> 后排出现琥珀（绿分量>0）且不是整片红
    lightingResetClock();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      tel.handbrakeOn = true;
      lightingComputeFrame(leds, tel, 0.02f, 0, 180, 0);
      int amber = 0;
      for (int i = 48; i < LED_TOTAL_COUNT; i++) {
        if (leds[i].r > 60 && leds[i].g >= 30 && leds[i].b == 0) amber++;
      }
      CHECK(amber > 0);
    }

    // (f) 覆盖层只在 ARMED 生效：锁车时旧包里的 brakeRaw/handbrakeOn 不得点亮刹车灯
    lightingResetClock();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_LOCKED;
      tel.brakeRaw = 900;
      tel.handbrakeOn = true;
      lightingComputeFrame(leds, tel, 0.02f, 0, 180, 0);
      bool anyBrightRed = false;
      for (int i = 48; i < LED_TOTAL_COUNT; i++) {
        if (leds[i].r > 120 && leds[i].g == 0 && leds[i].b == 0) anyBrightRed = true;
      }
      CHECK(!anyBrightRed);
    }
  }
  endSection();

  // ---------------------------------------------------------------------------
  section("set_light persist: session theme never reaches NVS, explicit persist does");
  {
    using namespace light_persist;

    // 1) persist 缺省（老 App）仍然持久化；显式 false 才是会话主题
    CHECK(lightPersistRequested(false, false));
    CHECK(lightPersistRequested(false, true));
    CHECK(!lightPersistRequested(true, false));
    CHECK(lightPersistRequested(true, true));

    // 2) 基线 = 用户保存的设定
    SavedLight st;
    st.saved = LightCfg{0, 180, 0x00D4FFu, 1, 5};
    st.sessionActive = false;
    const LightCfg baseline = st.saved;

    // 3) 会话主题：live 变了，但落盘内容仍是基线
    const LightCfg streetTheme{1, 255, 0x00C8FFu, 1, 5};
    lightOnSession(st);
    CHECK(st.sessionActive);
    LightCfg toSave = lightCfgToSave(streetTheme, st);
    CHECK(toSave.mode == baseline.mode);
    CHECK(toSave.brightness == baseline.brightness);
    CHECK(toSave.color == baseline.color);

    // 4) 连续换两次会话主题（普通 -> Forza 推荐 2），保存内容依然是基线
    const LightCfg forzaTheme{2, 200, 0xAA1200u, 2, 7};
    lightOnSession(st);
    toSave = lightCfgToSave(forzaTheme, st);
    CHECK(toSave.mode == baseline.mode);
    CHECK(toSave.pattern == baseline.pattern);
    CHECK(toSave.speed == baseline.speed);

    // 5) 用户显式「保存为默认」后才真正改变基线
    lightOnPersist(st, forzaTheme);
    CHECK(!st.sessionActive);
    CHECK(st.saved.mode == forzaTheme.mode);
    CHECK(st.saved.color == forzaTheme.color);
    toSave = lightCfgToSave(forzaTheme, st);
    CHECK(toSave.mode == forzaTheme.mode);

    // 6) 重新 load 后回到"全部已持久化"，会话标志必须为 false
    SavedLight reloaded;
    reloaded.saved = forzaTheme;
    reloaded.sessionActive = false;
    CHECK(lightCfgToSave(forzaTheme, reloaded).brightness == forzaTheme.brightness);

    // 7) 安全覆盖层与持久化完全解耦：LightCfg 里没有 fault/estop/turn 字段
    const LightCfg* probe = &st.saved;
    CHECK(probe->mode <= 7);
    CHECK(probe->speed >= 1 && probe->speed <= 10);
  }
  endSection();

  // =========================================================================
  // 12. v2.3.2-rc4: 解锁进度层「全车联动」（前 DRL + 地灯 + 尾灯底行）
  // =========================================================================
  section("Unlock progress: all-channel sweep, rear bar row, 96 cap, auto-drop");
  {
    LightRgb leds[LED_TOTAL_COUNT];

    // (a) LOCKED + 50%：三段都有进度，尾灯只有底行亮、其余三行压暗
    lightingResetClock();
    lightingSetUnlockProgress(50);
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_LOCKED;
      (void)lightingComputeFrame(leds, tel, 0.02f, 0, 255, 0);
      // 前 DRL：idxFront(x)=15-x，x<seg 已点亮 -> 物理 15 亮、物理 0 是轨迹
      CHECK(leds[15].b > leds[0].b);
      // 地灯：y=15（车尾）先亮，左右都要动
      CHECK(leds[16 + 15].b > leds[16 + 0].b);
      CHECK(leds[32 + 15].b > leds[32 + 0].b);
      // 尾灯底行（row 3）有进度；其余行被压到不足底行一半
      CHECK(leds[rearMatrixIndex(0, 3)].b > leds[rearMatrixIndex(17, 3)].b);
      CHECK(leds[rearMatrixIndex(0, 0)].b * 2 < leds[rearMatrixIndex(0, 3)].b);
    }

    // (b) 亮度上限从锁车态的 45 抬到 96（真机反馈 45 在日光下看不见）
    lightingSetUnlockProgress(50);
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_LOCKED;
      const uint8_t eff = lightingComputeFrame(leds, tel, 0.02f, 0, 255, 0);
      CHECK(eff == 96);
    }

    // (c) 100%：整圈冷白 150，提示「可以松手」
    lightingSetUnlockProgress(100);
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_LOCKED;
      (void)lightingComputeFrame(leds, tel, 0.02f, 0, 255, 0);
      bool allWhite = true;
      for (int i = 0; i < LED_TOTAL_COUNT; i++) {
        if (leds[i].r != 150 || leds[i].g != 150 || leds[i].b != 150) allWhite = false;
      }
      CHECK(allWhite);
    }

    // (d) FAULT_LATCHED 下清故障：前灯环红闪保留，地灯/尾灯底行走琥珀
    // 先 -1 把 startState 清成 0xFF，否则上一段从 LOCKED 起步的进度会被当成
    // 「长按途中新进 FAULT」直接收层（这是有意行为，见 lighting_engine.cpp 注释）。
    lightingResetClock();
    lightingSetUnlockProgress(-1);
    lightingSetUnlockProgress(50);
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_FAULT_LATCHED;
      (void)lightingComputeFrame(leds, tel, 0.02f, 0, 255, 0);
      CHECK(leds[0].r >= 200 && leds[0].g == 0 && leds[0].b == 0);
      const LightRgb under = leds[16 + 15];
      CHECK(under.r > under.g && under.g > under.b);
    }

    // (e) 2s 无新值 -> 自动收层，回到锁车暗呼吸（亮度回落 <= 45）
    lightingResetClock();
    lightingSetUnlockProgress(40);
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_LOCKED;
      uint8_t eff = 255;
      for (int i = 0; i < 120; i++) eff = lightingComputeFrame(leds, tel, 0.02f, 0, 255, 0);
      CHECK(lightingGetUnlockProgress() == -1);
      CHECK(eff <= 45);
    }
  }
  endSection();

  // -------------------------------------------------------------------------
  section("Per-mode palette: custom colors apply, reset restores factory");
  {
    CarTelemetry tel{};
    tel.safetyState = STATE_ARMED;  // 锁车态会走 L5b 暗呼吸，基灯不渲染
    LightRgb factory[LED_TOTAL_COUNT];
    lightingResetClock();
    (void)lightingComputeFrame(factory, tel, 0.02f, 0, 200, 0);
    CHECK(!lightingModePaletteCustomized(0));

    lightingSetModePalette(0, 0x000000u, 0xFF0000u, 0x330000u);
    CHECK(lightingModePaletteCustomized(0));
    CHECK(lightingGetModePalette(0).primary == 0xFF0000u);

    LightRgb custom[LED_TOTAL_COUNT];
    lightingResetClock();
    (void)lightingComputeFrame(custom, tel, 0.02f, 0, 200, 0);
    int litRed = 0;
    for (uint16_t i = 0; i < LED_TOTAL_COUNT; i++) if (custom[i].r > 0) litRed++;
    CHECK(litRed > 0);

    lightingResetModePalette(0);
    CHECK(!lightingModePaletteCustomized(0));
    LightRgb again[LED_TOTAL_COUNT];
    lightingResetClock();
    (void)lightingComputeFrame(again, tel, 0.02f, 0, 200, 0);
    bool identical = true;
    for (uint16_t i = 0; i < LED_TOTAL_COUNT; i++) {
      if (factory[i].r != again[i].r || factory[i].g != again[i].g || factory[i].b != again[i].b) {
        identical = false;
        break;
      }
    }
    CHECK(identical);

    // 极光用 primary/secondary 当色带两端：都设红 → 至少半个环偏红
    lightingSetModePalette(6, 0x000000u, 0xFF0000u, 0xFF0000u);
    lightingResetClock();
    (void)lightingComputeFrame(again, tel, 0.02f, 6, 200, 0);
    int reddish = 0;
    for (uint16_t i = 0; i < LED_TOTAL_COUNT; i++) if (again[i].r > again[i].b) reddish++;
    CHECK(reddish > LED_TOTAL_COUNT / 2);
    // B-006 回归：mode 1 星轨流光曾经「算出了 palette 却从不使用」（全用 PAL_DRIFT 常量），
    // 于是调色面板对 1 号灯效完全无效。改成 pal.* 后，改纯红应让追逐亮点大面积转红。
    lightingSetModePalette(1, 0x000000u, 0xFF0000u, 0xFF0000u);
    for (int i = 0; i < 4; i++) tel.wheelRpm[i] = 300.0f;
    lightingResetClock();
    (void)lightingComputeFrame(again, tel, 0.02f, 1, 200, 0);
    int starRed = 0;
    for (uint16_t i = 0; i < LED_TOTAL_COUNT; i++) if (again[i].r > again[i].b) starRed++;
    CHECK(starRed > LED_TOTAL_COUNT / 2);
    for (int i = 0; i < 4; i++) tel.wheelRpm[i] = 0.0f;

    lightingResetModePalettes();
    CHECK(!lightingModePaletteCustomized(6));
  }
  endSection();

  // -------------------------------------------------------------------------
  section("Light modes 0..11: coverage, dtSec parity, palette reactivity, motion & safety");
  {
    CarTelemetry tel{};
    tel.safetyState   = STATE_ARMED; // 避开 L5b/L7 抢占，才能看到 L0
    tel.activeProfile = PROFILE_MECANUM;
    tel.activeMode    = MODE_MECANUM_STD;
    tel.vbatV         = 11.8f;

    LightRgb leds[LED_TOTAL_COUNT];
    lightingResetModePalettes();

    // 1) 全覆盖与亮度返回语义：mode 0..11 均必须点亮前脸、左底、右底、尾矩阵
    for (uint8_t mode = 0; mode < LIGHT_MODE_COUNT; mode++) {
      lightingResetClock();
      const uint8_t eff = lightingComputeFrame(leds, tel, 0.02f, mode, 255, 0);
      CHECK(eff <= 255);
      bool front = false, underLeft = false, underRight = false, rear = false;
      for (uint16_t i = 0; i < 16; i++)   if (leds[i].r || leds[i].g || leds[i].b) front = true;
      for (uint16_t i = 16; i < 32; i++)  if (leds[i].r || leds[i].g || leds[i].b) underLeft = true;
      for (uint16_t i = 32; i < 48; i++)  if (leds[i].r || leds[i].g || leds[i].b) underRight = true;
      for (uint16_t i = 48; i < LED_TOTAL_COUNT; i++) if (leds[i].r || leds[i].g || leds[i].b) rear = true;
      CHECK(front && underLeft && underRight && rear);
    }

    // 2) dtSec 相位推进一致性：全部模式 10 帧×0.02s 与 2 帧×0.10s 逐像素一致
    for (uint8_t mode = 0; mode < LIGHT_MODE_COUNT; mode++) {
      LightRgb a[LED_TOTAL_COUNT], b[LED_TOTAL_COUNT];
      lightingResetClock();
      for (int i = 0; i < 10; i++) lightingComputeFrame(a, tel, 0.02f, mode, 200, 0);
      lightingResetClock();
      for (int i = 0; i < 2; i++)  lightingComputeFrame(b, tel, 0.10f, mode, 200, 0);
      bool same = true;
      for (uint16_t i = 0; i < LED_TOTAL_COUNT; i++) {
        if (a[i].r != b[i].r || a[i].g != b[i].g || a[i].b != b[i].b) {
          same = false;
          break;
        }
      }
      CHECK(same);
    }

    // 3) 安全层不被新灯效破坏（L7 故障抢占）
    for (uint8_t mode = 8; mode < LIGHT_MODE_COUNT; mode++) {
      lightingResetClock();
      CarTelemetry fault{};
      fault.safetyState = STATE_FAULT_LATCHED;
      lightingComputeFrame(leds, fault, 0.02f, mode, 200, 0);
      CHECK((leds[0].r == 255 || leds[0].r == 18) && leds[0].g == 0 && leds[0].b == 0);
    }

    // 4) 不越界：末尾哨兵灯珠必须保持原值
    for (uint8_t mode = 8; mode < LIGHT_MODE_COUNT; mode++) {
      LightRgb guard[LED_TOTAL_COUNT + 1];
      for (uint16_t i = 0; i <= LED_TOTAL_COUNT; i++) guard[i] = LightRgb{7, 7, 7};
      lightingResetClock();
      lightingComputeFrame(guard, tel, 0.02f, mode, 200, 0);
      CHECK(guard[LED_TOTAL_COUNT].r == 7 &&
            guard[LED_TOTAL_COUNT].g == 7 &&
            guard[LED_TOTAL_COUNT].b == 7);
    }

    // 5) 出厂色回归与全员三色改色实效性检查（mode 0..11 的 bg / primary / secondary 均生效）
    for (uint8_t mode = 0; mode < LIGHT_MODE_COUNT; mode++) {
      CHECK(!lightingModePaletteCustomized(mode));
      const uint8_t pat = (mode == 4) ? 2u : 1u; // Mode 4 用跑马验证三色槽
      LightRgb baseFrame[LED_TOTAL_COUNT], bgFrame[LED_TOTAL_COUNT];
      LightRgb priFrame[LED_TOTAL_COUNT], secFrame[LED_TOTAL_COUNT];

      lightingResetClock();
      lightingComputeFrame(baseFrame, tel, 0.05f, mode, 220, 0, 0x00D4FFu, pat, 5);

      lightingSetModePalette(mode, 0x401060u, 0xE6A83Au, 0xFFF2CCu);
      CHECK(lightingModePaletteCustomized(mode));
      lightingResetClock();
      lightingComputeFrame(bgFrame, tel, 0.05f, mode, 220, 0, 0x00D4FFu, pat, 5);

      lightingSetModePalette(mode, 0x401060u, 0x10B0FFu, 0xFFF2CCu);
      lightingResetClock();
      lightingComputeFrame(priFrame, tel, 0.05f, mode, 220, 0, 0x00D4FFu, pat, 5);

      lightingSetModePalette(mode, 0x401060u, 0x10B0FFu, 0xFF2080u);
      lightingResetClock();
      lightingComputeFrame(secFrame, tel, 0.05f, mode, 220, 0, 0x00D4FFu, pat, 5);

      bool diffBg = false, diffPri = false, diffSec = false;
      for (uint16_t i = 0; i < LED_TOTAL_COUNT; i++) {
        if (baseFrame[i].r != bgFrame[i].r || baseFrame[i].g != bgFrame[i].g || baseFrame[i].b != bgFrame[i].b) diffBg = true;
        if (bgFrame[i].r != priFrame[i].r || bgFrame[i].g != priFrame[i].g || bgFrame[i].b != priFrame[i].b) diffPri = true;
        if (priFrame[i].r != secFrame[i].r || priFrame[i].g != secFrame[i].g || priFrame[i].b != secFrame[i].b) diffSec = true;
      }
      CHECK(diffBg && diffPri && diffSec);
      lightingResetModePalette(mode);
      CHECK(!lightingModePaletteCustomized(mode));
    }

    // 6) 运动状态联动检查：车速/偏航/侧滑变化必须反映到帧输出（mode 0..11 全覆盖）
    CarTelemetry moving = tel;
    moving.activeProfile = PROFILE_DRIFT;
    moving.activeMode    = MODE_DRIFT_NORMAL;
    moving.wheelRpm[0]   = 320.0f;
    moving.wheelRpm[1]   = 260.0f;
    moving.wheelRpm[2]   = 310.0f;
    moving.wheelRpm[3]   = 250.0f;
    moving.yawRateDps    = 110.0f;
    moving.slipEstDeg    = 24.0f;

    for (uint8_t mode = 0; mode < LIGHT_MODE_COUNT; mode++) {
      LightRgb idleF[LED_TOTAL_COUNT], moveF[LED_TOTAL_COUNT];
      lightingResetClock();
      for (int i = 0; i < 5; i++) lightingComputeFrame(idleF, tel, 0.02f, mode, 220, 0);
      lightingResetClock();
      for (int i = 0; i < 5; i++) lightingComputeFrame(moveF, moving, 0.02f, mode, 220, 0);
      bool changed = false;
      for (uint16_t i = 0; i < LED_TOTAL_COUNT; i++) {
        if (idleF[i].r != moveF[i].r || idleF[i].g != moveF[i].g || idleF[i].b != moveF[i].b) {
          changed = true;
          break;
        }
      }
      CHECK(changed);
    }
  }
  endSection();

  // -------------------------------------------------------------------------
  //  [18] ZUPT 零偏自适应与抗饱和（include/imu_zupt.h）
  // -------------------------------------------------------------------------
  section("[18] ZUPT bias adaptation");
  {
    const float dt = 0.01f;

    // 18a 静止收敛：零偏 0.35 deg/s，30 s 内收敛，且静止不产生积分航向
    {
      car::ImuZuptState st;
      float yaw = 0.0f;
      for (int i = 0; i < 3000; i++) yaw += car::imuZuptApply(st, 0.35f) * dt;
      CHECK(fabsf(st.biasDps - 0.35f) < 0.02f);
      CHECK(fabsf(yaw) < 0.01f);
    }

    // 18b 慢起转不得把偏置推饱和（评审 P0 场景）：0.16 Hz、峰值 20 deg/s、20 s
    {
      car::ImuZuptState st;
      float peak = 0.0f;
      for (int i = 0; i < 2000; i++) {
        const float t = i * dt;
        const float w = 20.0f * sinf(2.0f * 3.14159265f * 0.16f * t);
        car::imuZuptApply(st, 0.35f + w);
        if (fabsf(st.biasDps) > peak) peak = fabsf(st.biasDps);
      }
      CHECK(peak < 1.2f);
      for (int i = 0; i < 2000; i++) car::imuZuptApply(st, 0.35f);
      CHECK(fabsf(st.biasDps - 0.35f) < 0.05f);
    }

    // 18c 死区边界抖动不得 bang-bang（原 |yawRateFilt|<1.0 写法每帧翻转）
    {
      car::ImuZuptState st;
      st.biasDps = 0.35f;
      int flips = 0;
      float last = 0.0f;
      for (int i = 0; i < 2000; i++) {
        const float g = 0.35f + ((i & 1) ? 1.02f : 0.98f);
        const float r = car::imuZuptApply(st, g);
        if (last != 0.0f && r != 0.0f && ((r > 0.0f) != (last > 0.0f))) ++flips;
        last = r;
      }
      CHECK(flips < 50);
    }

    // 18d 抗饱和回漏：偏置贴上限且残差反向时必须往回漏
    {
      car::ImuZuptState st;
      st.biasDps = 4.98f;
      for (int i = 0; i < 100; i++) car::imuZuptApply(st, -0.5f);
      CHECK(st.biasDps < 4.0f);
    }
  }
  endSection();

  // -------------------------------------------------------------------------
  //  [19] ControlParams 单一真源（构造函数不得与结构默认值分叉）
  // -------------------------------------------------------------------------
  section("[19] ControlParams single source of truth");
  {
    MotionSafetyEngine e;
    const ControlParams p = e.getParams();
    CHECK(fabsf(p.pidKp - 0.45f) < 1e-4f);
    CHECK(fabsf(p.pidKi - 1.20f) < 1e-4f);
    CHECK(fabsf(p.pidKd - 0.01f) < 1e-4f);
    CHECK(fabsf(p.tsmKp - 0.90f) < 1e-4f);
    CHECK(fabsf(p.tsmKd - 0.05f) < 1e-4f);
    CHECK(fabsf(p.tsmMaxDiffRpm - 140.0f) < 1e-4f);
    const float wantGear[4] = {0.45f, 0.65f, 0.85f, 1.00f};
    for (int i = 0; i < 4; i++) CHECK(fabsf(p.gearScale[i] - wantGear[i]) < 1e-4f);

    // 构造函数必须等价于 setParams(ControlParams{})
    ControlParams dflt;
    CHECK(fabsf(dflt.pidKp - p.pidKp) < 1e-4f);
    CHECK(fabsf(dflt.pidKi - p.pidKi) < 1e-4f);
    CHECK(fabsf(dflt.pidKd - p.pidKd) < 1e-4f);
    CHECK(fabsf(dflt.tsmKp - p.tsmKp) < 1e-4f);
    CHECK(fabsf(dflt.tsmKd - p.tsmKd) < 1e-4f);
    for (int i = 0; i < 4; i++) CHECK(fabsf(dflt.gearScale[i] - p.gearScale[i]) < 1e-4f);

    // setParams 必须真的生效（此前是死接口）
    ControlParams custom;
    custom.gearScale[3] = 0.90f;
    e.setParams(custom);
    CHECK(fabsf(e.getParams().gearScale[3] - 0.90f) < 1e-4f);
  }
  endSection();

  // =========================================================================
  // T-002: 全灯光随车辆状态统一映射（单一状态字 + 单一优先级分派）
  // =========================================================================
  auto resetLighting = []() {
    lightingResetClock();
    lightingSetUnlockProgress(-1);
    lightingSetAppLinked(true);
    lightingSetStateOverlay(LightStateOverlay{});
  };
  auto framesEqual = [](const LightRgb a[LED_TOTAL_COUNT], const LightRgb b[LED_TOTAL_COUNT]) {
    for (int i = 0; i < LED_TOTAL_COUNT; i++) {
      if (a[i].r != b[i].r || a[i].g != b[i].g || a[i].b != b[i].b) return false;
    }
    return true;
  };
  // 琥珀（L3）与刹车红（L4）必须可区分：刹车红 g==0，琥珀 g>=12。
  auto isAmber    = [](const LightRgb& c) { return c.r >= 40 && c.g >= 12 && c.b <= 30; };
  auto isBrakeRed = [](const LightRgb& c) { return c.r >= 200 && c.g == 0 && c.b == 0; };

  // ---------------------------------------------------------------------------
  section("T-002: default overlay is bit-identical to tel-derived state");
  {
    const SafetyState states[4] = {STATE_ARMED, STATE_SOFT_BRAKE, STATE_LOCKED, STATE_FAULT_LATCHED};
    const uint8_t modes[3]  = {0, 7, 11};
    for (SafetyState st : states) {
      for (uint8_t mode : modes) {
        LightRgb a[LED_TOTAL_COUNT], b[LED_TOTAL_COUNT];
        CarTelemetry tel{};
        tel.safetyState = st;
        tel.vbatV = 12.0f;
        resetLighting();
        const uint8_t ea = lightingComputeFrame(a, tel, 0.02f, mode, 200, 0);
        resetLighting();
        LightStateOverlay mirror;
        mirror.fault     = (st == STATE_FAULT_LATCHED);
        mirror.locked    = (st == STATE_LOCKED);
        mirror.softBrake = (st == STATE_SOFT_BRAKE);
        lightingSetStateOverlay(mirror);
        const uint8_t eb = lightingComputeFrame(b, tel, 0.02f, mode, 200, 0);
        CHECK(ea == eb);
        CHECK(framesEqual(a, b));
        if (st == STATE_FAULT_LATCHED) {
          bool allRed = true;
          for (int i = 0; i < LED_TOTAL_COUNT; i++) {
            if (a[i].r < 200 || a[i].g != 0 || a[i].b != 0) allRed = false;
          }
          CHECK(allRed);
        }
        if (st == STATE_LOCKED) CHECK(ea <= 45);
      }
    }
  }
  endSection();

  // ---------------------------------------------------------------------------
  section("T-002: overlay drives L7/L5b/L6 with ARMED telemetry");
  {
    LightRgb leds[LED_TOTAL_COUNT];

    // (a) ARMED + overlay.fault：整盘红闪、亮度不套 LOCKED 硬顶
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      LightStateOverlay st; st.fault = true;
      lightingSetStateOverlay(st);
      const uint8_t eff = lightingComputeFrame(leds, tel, 0.02f, 0, 200, 0);
      bool allRed = true;
      for (int i = 0; i < LED_TOTAL_COUNT; i++) {
        if (leds[i].r < 200 || leds[i].g != 0 || leds[i].b != 0) allRed = false;
      }
      CHECK(allRed);
      // FAULT 不套 LOCKED 硬顶：返回值与 tel 真故障完全一致（>45）
      resetLighting();
      CarTelemetry realFault{}; realFault.safetyState = STATE_FAULT_LATCHED;
      const uint8_t effReal = lightingComputeFrame(leds, realFault, 0.02f, 0, 200, 0);
      CHECK(eff == effReal);
      CHECK(eff > 45);
    }

    // (b) ARMED + overlay.locked：冷蓝暗呼吸、硬顶 45
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      LightStateOverlay st; st.locked = true;
      lightingSetStateOverlay(st);
      const uint8_t eff = lightingComputeFrame(leds, tel, 0.02f, 0, 255, 0);
      CHECK(eff <= 45);
      CHECK(leds[0].b >= leds[0].r);
    }

    // (c) overlay.lowBattery：四角红色警告（与不置位时逐像素不同）
    LightRgb plain[LED_TOTAL_COUNT];
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      (void)lightingComputeFrame(plain, tel, 0.02f, 6, 200, 0);
    }
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      LightStateOverlay st; st.lowBattery = true;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(leds, tel, 0.02f, 6, 200, 0);
      CHECK(!framesEqual(plain, leds));
      CHECK(leds[0].r >= 200 && leds[0].g < 40 && leds[0].b == 0);
    }

    // (d) overlay.appLinked 只改这一帧的锁车配色，不碰全局 gAppLinked
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_LOCKED;
      LightStateOverlay st; st.appLinked = false;
      lightingSetStateOverlay(st);
      const uint8_t eff = lightingComputeFrame(leds, tel, 2.0f, 0, 255, 0);
      long sumR = 0, sumB = 0;
      for (int i = 0; i < LED_TOTAL_COUNT; i++) { sumR += leds[i].r; sumB += leds[i].b; }
      CHECK(eff <= 45);
      CHECK(sumR > sumB);
      CHECK(lightingGetAppLinked());  // 全局 setter 未被覆盖层改动
    }
  }
  endSection();

  // ---------------------------------------------------------------------------
  section("T-002: overlay brake/reverse/drift keep ARMED safety gates");
  {
    LightRgb leds[LED_TOTAL_COUNT];

    // (a) overlay.realBrake 在 ARMED 下驱动整片大红
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      LightStateOverlay st; st.realBrake = true;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(leds, tel, 0.02f, 0, 180, 0);
      int red = 0;
      for (uint8_t r = 0; r < 4; r++)
        for (uint8_t c = 4; c <= 13; c++) if (isBrakeRed(leds[rearMatrixIndex(c, r)])) red++;
      CHECK(red == 40);  // 4 行 × 10 个中间列，全部为刹车红
    }

    // (b) LOCKED 下同样的覆盖层不得点亮刹车灯（旧包攻击面）
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_LOCKED;
      LightStateOverlay st; st.realBrake = true; st.handbrake = true; st.reverse = true;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(leds, tel, 0.02f, 0, 255, 0);
      bool anyRed = false;
      for (int i = 48; i < LED_TOTAL_COUNT; i++) {
        if (leds[i].r > 120 && leds[i].g == 0 && leds[i].b == 0) anyRed = true;
      }
      CHECK(!anyRed);
    }

    // (c) overlay.handbrake 在 ARMED 下画中下琥珀脉动
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      LightStateOverlay st; st.handbrake = true;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(leds, tel, 0.02f, 0, 180, 0);
      int amber = 0;
      for (uint8_t r = 2; r < 4; r++)
        for (uint8_t c = 6; c <= 11; c++) if (isAmber(leds[rearMatrixIndex(c, r)])) amber++;
      CHECK(amber > 0);
    }

    // (d) overlay.reverse 必须走原 100ms 去抖；两帧后倒车灯出现
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      LightStateOverlay st; st.reverse = true;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(leds, tel, 0.05f, 0, 180, 0);
      const LightRgb mid = leds[rearMatrixIndex(5, 1)];
      CHECK(!(mid.r == 210 && mid.g == 240 && mid.b == 255));
      (void)lightingComputeFrame(leds, tel, 0.05f, 0, 180, 0);
      const LightRgb lit = leds[rearMatrixIndex(5, 1)];
      CHECK(lit.r == 210 && lit.g == 240 && lit.b == 255);
    }

    // (e) overlay.driftSlip 在 ARMED 下画箭阵；FAULT 下仍是红闪独占
    LightRgb plain[LED_TOTAL_COUNT];
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      (void)lightingComputeFrame(plain, tel, 0.02f, 6, 180, 0);
    }
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      LightStateOverlay st; st.driftSlip = true;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(leds, tel, 0.02f, 6, 180, 0);
      CHECK(!framesEqual(plain, leds));
      int chevrons = 0;
      for (uint8_t r = 0; r < 4; r++)
        for (uint8_t c = 3; c <= 8; c++) if (leds[rearMatrixIndex(c, r)].g > 0) chevrons++;
      CHECK(chevrons > 0);
    }
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_FAULT_LATCHED;
      LightStateOverlay st; st.driftSlip = true; st.reverse = true; st.realBrake = true;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(leds, tel, 0.02f, 6, 180, 0);
      bool allRed = true;
      for (int i = 0; i < LED_TOTAL_COUNT; i++) {
        if (leds[i].g != 0 || leds[i].b != 0) allRed = false;
      }
      CHECK(allRed);  // L7 独占，任何覆盖层的运动位都不得漏出
    }
  }
  endSection();

  // ---------------------------------------------------------------------------
  section("T-002: L3 outer-4 survival under brake + hazard");
  {
    LightRgb leds[LED_TOTAL_COUNT];
    auto checkOuterHazard = [&](const char* tag) {
      (void)tag;
      for (uint8_t r = 0; r < 4; r++) {
        for (uint8_t c = 0; c < 4; c++) CHECK(isAmber(leds[rearMatrixIndex(c, r)]));
        for (uint8_t c = 14; c < 18; c++) CHECK(isAmber(leds[rearMatrixIndex(c, r)]));
      }
      for (uint8_t c = 0; c < 4; c++) CHECK(isAmber(leds[c]));
      for (uint8_t c = 12; c < 16; c++) CHECK(isAmber(leds[c]));
      // 中间区域仍是刹车红：证明 L4 真的画过，而 L3 只让开外侧 4 列。
      int midRed = 0;
      for (uint8_t r = 0; r < 4; r++)
        for (uint8_t c = 4; c <= 13; c++) if (isBrakeRed(leds[rearMatrixIndex(c, r)])) midRed++;
      CHECK(midRed == 40);
    };

    // (a) 真刹车 + 双闪：两侧 outer-4 必须仍是琥珀，中间是刹车红
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      tel.brakeRaw = 500;
      LightStateOverlay st; st.hazard = true;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(leds, tel, 0.02f, 0, 180, 3);
      checkOuterHazard("realBrake+hazard");
    }

    // (a2) B-003 真回归点：跨过闪烁暗半周，外侧 4 列不得被刹车红侵占。
    //      (a) 只取 1 帧（dt=0.02，turnBlink≈0.031 < 0.5）永远落在亮半周，
    //      删掉 lighting_engine.cpp 的 outer-4 让位时它照样全过；这里跑 40 帧
    //      跨半个周期，暗半周一旦回落到 L4 刹车红就会抓住。
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      tel.brakeRaw = 500;
      LightStateOverlay st; st.hazard = true;
      lightingSetStateOverlay(st);
      int outerRedFrames = 0;
      int amberFrames = 0;
      for (int f = 0; f < 40; f++) {
        (void)lightingComputeFrame(leds, tel, 0.02f, 0, 180, 3);
        bool anyRed = false;
        int amber = 0;
        for (uint8_t r = 0; r < 4; r++) {
          for (uint8_t c = 0; c < 4; c++) {
            if (isBrakeRed(leds[rearMatrixIndex(c, r)])) anyRed = true;
            if (isAmber(leds[rearMatrixIndex(c, r)])) amber++;
          }
          for (uint8_t c = 14; c < 18; c++) {
            if (isBrakeRed(leds[rearMatrixIndex(c, r)])) anyRed = true;
            if (isAmber(leds[rearMatrixIndex(c, r)])) amber++;
          }
        }
        if (anyRed) outerRedFrames++;
        if (amber > 0) amberFrames++;
      }
      CHECK(outerRedFrames == 0);   // 任何相位外侧都不是刹车红
      CHECK(amberFrames >= 10);     // 但确实在闪（亮半周有琥珀）
    }

    // (b) 网络软刹 + 双闪：同一条 L3/L4 防线
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_SOFT_BRAKE;
      LightStateOverlay st; st.hazard = true;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(leds, tel, 0.02f, 0, 180, 3);
      checkOuterHazard("softBrake+hazard");
    }

    // (c) 手刹 + 左转：左侧让位必须存在，右侧不亮琥珀
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      LightStateOverlay st; st.handbrake = true; st.turnSignal = 1;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(leds, tel, 0.02f, 0, 180, 0);
      int left = 0, right = 0;
      for (uint8_t r = 0; r < 4; r++) {
        for (uint8_t c = 0; c < 4; c++) if (isAmber(leds[rearMatrixIndex(c, r)])) left++;
        for (uint8_t c = 14; c < 18; c++) if (isAmber(leds[rearMatrixIndex(c, r)])) right++;
      }
      CHECK(left == 16);
      CHECK(right == 0);
    }

    // (d) 基灯（警灯模式 3）+ 双闪：L3 在 L0 之后，不能被基灯盖掉
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_ARMED;
      LightStateOverlay st; st.hazard = true;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(leds, tel, 0.02f, 3, 200, 3);
      int outer = 0;
      for (uint8_t r = 0; r < 4; r++) {
        for (uint8_t c = 0; c < 4; c++) if (isAmber(leds[rearMatrixIndex(c, r)])) outer++;
        for (uint8_t c = 14; c < 18; c++) if (isAmber(leds[rearMatrixIndex(c, r)])) outer++;
      }
      CHECK(outer == 32);
    }
  }
  endSection();

  // ---------------------------------------------------------------------------
  section("T-002: overlay unlock progress keeps 96 cap and FAULT red");
  {
    LightRgb legacy[LED_TOTAL_COUNT], viaOverlay[LED_TOTAL_COUNT];

    // (a) 50%：覆盖层与旧 setter 逐像素一致，仍是 96 硬顶
    resetLighting();
    lightingSetUnlockProgress(50);
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_LOCKED;
      const uint8_t eff = lightingComputeFrame(legacy, tel, 0.02f, 0, 255, 0);
      CHECK(eff == 96);
    }
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_LOCKED;
      LightStateOverlay st; st.unlockProgress = 50;
      lightingSetStateOverlay(st);
      const uint8_t eff = lightingComputeFrame(viaOverlay, tel, 0.02f, 0, 255, 0);
      CHECK(eff == 96);
      CHECK(framesEqual(legacy, viaOverlay));
    }

    // (b) 100%：整圈冷白，但亮度仍被 96 钳住（不能回落到 LOCKED 的 45）
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_LOCKED;
      LightStateOverlay st; st.unlockProgress = 100;
      lightingSetStateOverlay(st);
      const uint8_t eff = lightingComputeFrame(viaOverlay, tel, 0.02f, 0, 255, 0);
      bool allWhite = true;
      for (int i = 0; i < LED_TOTAL_COUNT; i++) {
        if (viaOverlay[i].r != 150 || viaOverlay[i].g != 150 || viaOverlay[i].b != 150) allWhite = false;
      }
      CHECK(allWhite);
      CHECK(eff == 96);
    }

    // (c) FAULT 下只画地灯 + 尾底行，前灯红闪必须保留
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_FAULT_LATCHED;
      LightStateOverlay st; st.unlockProgress = 50;
      lightingSetStateOverlay(st);
      const uint8_t eff = lightingComputeFrame(viaOverlay, tel, 0.02f, 0, 255, 0);
      CHECK(eff == 96);
      CHECK(viaOverlay[0].r >= 200 && viaOverlay[0].g == 0 && viaOverlay[0].b == 0);
      const LightRgb under = viaOverlay[16 + 15];
      CHECK(under.r > under.g && under.g > under.b);
    }

    // (d) 超时后必须收层且不因旧值重入闪一帧；新值到达才重新武装
    resetLighting();
    {
      CarTelemetry tel{};
      tel.safetyState = STATE_LOCKED;
      LightStateOverlay st; st.unlockProgress = 50;
      lightingSetStateOverlay(st);
      uint8_t eff = 255;
      for (int i = 0; i < 120; i++) eff = lightingComputeFrame(viaOverlay, tel, 0.02f, 0, 255, 0);
      CHECK(eff <= 45);
      const LightRgb under = viaOverlay[16 + 15];
      CHECK(!(under.r > under.g && under.g > under.b));
      eff = lightingComputeFrame(viaOverlay, tel, 0.02f, 0, 255, 0);
      CHECK(eff <= 45);  // 同值重发不得闪回 96
      // 主循环下一帧从 lightingGetUnlockProgress() 回填 -1，清掉闩锁
      st.unlockProgress = -1;
      lightingSetStateOverlay(st);
      st.unlockProgress = 50;
      lightingSetStateOverlay(st);
      eff = lightingComputeFrame(viaOverlay, tel, 0.02f, 0, 255, 0);
      CHECK(eff == 96);
    }
  }
  endSection();

  // ---------------------------------------------------------------------------
  section("T-002: overlay never touches global setter state / palette");
  {
    CarTelemetry tel{};
    tel.safetyState = STATE_ARMED;
    LightRgb before[LED_TOTAL_COUNT], after[LED_TOTAL_COUNT];

    // 基灯模式帧不受「先置覆盖层再清空」影响（模式没有被动过）
    resetLighting();
    const uint8_t e0 = lightingComputeFrame(before, tel, 0.02f, 3, 200, 0);
    {
      LightStateOverlay st; st.fault = true; st.locked = true; st.realBrake = true;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(after, tel, 0.02f, 0, 100, 2);
    }
    resetLighting();
    const uint8_t e1 = lightingComputeFrame(after, tel, 0.02f, 3, 200, 0);
    CHECK(e0 == e1);
    CHECK(framesEqual(before, after));

    // 覆盖层不调用全局 setter：进度/在线态仍保持原值
    resetLighting();
    {
      LightStateOverlay st; st.unlockProgress = 60; st.appLinked = false;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(after, tel, 0.02f, 0, 200, 0);
      CHECK(lightingGetUnlockProgress() == -1);
      CHECK(lightingGetAppLinked());
    }

    // forward 是 App 独有态，固件无对应灯层：置位不得凭空改灯
    resetLighting();
    (void)lightingComputeFrame(before, tel, 0.02f, 6, 200, 0);
    resetLighting();
    {
      LightStateOverlay st; st.forward = true;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(after, tel, 0.02f, 6, 200, 0);
    }
    CHECK(framesEqual(before, after));

    // 自定义配色表不受覆盖层影响
    lightingSetModePalette(4, 0x112233u, 0x445566u, 0x778899u);
    const LightModePalette pal = lightingGetModePalette(4);
    resetLighting();
    {
      LightStateOverlay st; st.fault = true;
      lightingSetStateOverlay(st);
      (void)lightingComputeFrame(after, tel, 0.02f, 0, 200, 0);
    }
    CHECK(lightingModePaletteCustomized(4));
    CHECK(lightingGetModePalette(4).bg == pal.bg);
    CHECK(lightingGetModePalette(4).primary == pal.primary);
    lightingResetModePalette(4);
    resetLighting();
  }
  endSection();

  // -------------------------------------------------------------------------
  //  section 27: 灯效三色落盘闸门（rev-merge-app P1-1）
  //
  //  回归场景：rc7~rc41 里 lm_col 与其它 uiCfg 共用一个 dirty 标志，
  //  「预览」（persist=false）只改 RAM 的草稿，会被之后任意一次
  //  set_light / set_mode_light / set_matrix 触发的落盘顺带写进 NVS，
  //  用户没点保存，重启后却是预览色。
  //  修复后三色落盘权收到 light_pal_persist::Gate：只有「保存 / 恢复默认」
  //  （persist=true）置位，其余落盘时机 takeDirty 返回 false。
  // -------------------------------------------------------------------------
  section("palette NVS gate (P1-1: preview must not reach lm_col)");
  {
    light_pal_persist::Gate g;

    // 冷启动：从未保存过三色 -> 任何落盘都不写 lm_col
    CHECK(!light_pal_persist::takeDirty(g));
    CHECK(!light_pal_persist::takeDirty(g));

    // 预览（persist=false 等价于：不调用 markDirty）-> 其它命令触发的落盘不写
    for (int i = 0; i < 3; ++i) {
      CHECK(!light_pal_persist::takeDirty(g));
    }

    // 点「保存」-> 置位，下一次落盘写一次
    light_pal_persist::markDirty(g);
    CHECK(light_pal_persist::takeDirty(g));
    // 消费后不再重复写（避免反复重试把 NVS 写坏）
    CHECK(!light_pal_persist::takeDirty(g));
    CHECK(!light_pal_persist::takeDirty(g));

    // 保存后又做了若干次预览 -> 不会把预览色带进下一次落盘
    light_pal_persist::markDirty(g);
    CHECK(light_pal_persist::takeDirty(g));
    for (int i = 0; i < 5; ++i) {
      CHECK(!light_pal_persist::takeDirty(g));
    }

    // 「恢复默认」走同一条 persist=true 路径 -> 也要能写
    light_pal_persist::markDirty(g);
    CHECK(light_pal_persist::takeDirty(g));
    CHECK(!light_pal_persist::takeDirty(g));
  }
  endSection();

  // v2.3.2-rc43: 街道标定参数（T-016）
  testStreetTuning();

  // -------------------------------------------------------------------------
  std::cout << "\n============================================================\n";
  std::cout << "checks executed : " << g_checks << "\n";
  std::cout << "checks failed   : " << g_failures << "\n";
  if (g_failures == 0) {
    std::cout << "ALL HOST UNIT TESTS PASSED\n";
  } else {
    std::cout << "HOST UNIT TESTS FAILED\n";
  }
  // -------------------------------------------------------------------------
  return (g_failures == 0) ? 0 : 1;
}
