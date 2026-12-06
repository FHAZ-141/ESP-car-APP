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

    // 1500 ms -> hard latch, Q1 OFF, motors coast
    auto cmdCut = e.stepControl(2510, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
    CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
    CHECK(!e.getQ1Cmd());
    CHECK((e.getFaultMask() & FAULT_UDP_TIMEOUT) != 0);
    CHECK(isCoast(cmdCut));

    // Reconnect after the cut must NOT auto-resume, even with a lease + throttle.
    e.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               600, 0, 0, 0), 2520);
    CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
    CHECK(!e.getQ1Cmd());
    CHECK((e.getFaultMask() & FAULT_UDP_TIMEOUT) != 0);

    // Explicit unlock recovers.
    e.onValidUdpPacket(makePkt(4, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 0, 0, 0, 0), 2540);
    CHECK(e.getSafetyState() == STATE_ARMED);
    CHECK((e.getFaultMask() & FAULT_UDP_TIMEOUT) == 0);
  }
  endSection();

  // =========================================================================
  // 6. Rollover protection (armed + soft-brake), IMU-offline immunity
  // =========================================================================
  section("Rollover latch (incl. during soft-brake) and IMU-offline immunity");
  {
    {
      MotionSafetyEngine e;
      arm(e, 100);
      e.stepControl(130, 0.01f, zeroRpm, 0, 0, 60.0f, 11.8f, false, true);
      CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
      CHECK((e.getFaultMask() & FAULT_ROLLOVER) != 0);
      CHECK(!e.getQ1Cmd());
    }
    {
      // Tilt while already in the 200..1500 ms jitter window must still latch.
      MotionSafetyEngine e;
      arm(e, 100);
      e.stepControl(300, 0.01f, zeroRpm, 0, 0, 0.0f, 11.8f, false, true);
      CHECK(e.getSafetyState() == STATE_SOFT_BRAKE);
      e.stepControl(320, 0.01f, zeroRpm, 0, 0, 60.0f, 11.8f, false, true);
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
  section("Drift: strafe off, G1..G4 limits, Forza, anti-reverse, TSM, 160ms HB");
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
    // (c) Forza: rear overdrive + front follow
    {
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_FORZA);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                 500, 0, 500, 0, 4, PIVOT_CENTER, 0), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      CHECK(c.targetRpm[2] > c.targetRpm[0] + 100.0f);
      CHECK(c.targetRpm[3] > c.targetRpm[1] + 100.0f);
      CHECK(e.getMode() == MODE_DRIFT_FORZA);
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
    // (f) 160 ms handbrake pulse, auto-release while the flag is still held,
    //     and a fresh pulse only after the flag is released.
    {
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
      e.onValidUdpPacket(makePkt(2, FLAG_HANDBRAKE | FLAG_CTRL_LEASE, PROFILE_DRIFT,
                                 MODE_DRIFT_NORMAL, 500, 0, 0, 0, 4), 120);
      auto c0 = e.stepControl(120, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      CHECK(c0.bridgeMode[2] == BRIDGE_BRAKE);
      CHECK(c0.bridgeMode[3] == BRIDGE_BRAKE);
      CHECK(c0.bridgeMode[0] != BRIDGE_BRAKE);

      auto c160 = e.stepControl(280, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      CHECK(c160.bridgeMode[2] == BRIDGE_BRAKE); // 160 ms inclusive

      auto c161 = e.stepControl(281, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      CHECK(c161.bridgeMode[2] != BRIDGE_BRAKE); // auto-released

      // Flag still held but no re-arm until it is actually released.
      auto cHold = e.stepControl(300, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      CHECK(cHold.bridgeMode[2] != BRIDGE_BRAKE);

      e.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                 500, 0, 0, 0, 4), 310);
      e.stepControl(320, 0.01f, fastRpm, 0, 0, 0, 11.8f, false); // clears handbrakeActive_

      e.onValidUdpPacket(makePkt(4, FLAG_HANDBRAKE | FLAG_CTRL_LEASE, PROFILE_DRIFT,
                                 MODE_DRIFT_NORMAL, 500, 0, 0, 0, 4), 330);
      auto cPulse2 = e.stepControl(340, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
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

  // -------------------------------------------------------------------------
  std::cout << "\n============================================================\n";
  std::cout << "checks executed : " << g_checks << "\n";
  std::cout << "checks failed   : " << g_failures << "\n";
  if (g_failures == 0) {
    std::cout << "ALL HOST UNIT TESTS PASSED\n";
  } else {
    std::cout << "HOST UNIT TESTS FAILED\n";
  }
  return (g_failures == 0) ? 0 : 1;
}
