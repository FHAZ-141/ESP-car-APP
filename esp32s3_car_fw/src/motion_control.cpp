#include "car_state.h"
#include "car_config.h"
#include "udp_crypto.h"
#include "macro_controller.h"
#include <math.h>
#include <stdlib.h>
#include <string.h>

static inline float clampf(float v, float lo, float hi) {
  return (v < lo) ? lo : (v > hi ? hi : v);
}

// Wrap angle difference cleanly to [-180, +180) without loops (safe for huge or NaN inputs).
static inline float wrapAngleDeg(float deg) {
  if (!isfinite(deg)) return 0.0f;
  float a = fmodf(deg + 180.0f, 360.0f);
  if (a < 0.0f) a += 360.0f;
  return a - 180.0f;
}

// v2.3.1 摇杆油门整形（真机反馈「推少了不动、用力一点就窜」）：
//   1) 3% 死区，避免摇杆机械漂移造成蠕行；
//   2) |x| 取 x^0.75（<1 的指数把低行程抬高），满行程仍为 1.0，极速不受影响。
// 只作用于运动映射，不影响 areInputsZero()/解锁门控使用的原始油门。
static inline float shapeStick(float x) {
  const float a = fabsf(x);
  if (a <= STICK_DEADBAND) return 0.0f;
  const float n = clampf((a - STICK_DEADBAND) / (1.0f - STICK_DEADBAND), 0.0f, 1.0f);
  const float shaped = powf(n, STICK_SHAPING_EXP);
  return (x < 0.0f) ? -shaped : shaped;
}

// ============================================================================
//  Internal state lock
// ----------------------------------------------------------------------------
//  Target: FreeRTOS critical section (spinlock + local IRQ mask).  Holding it
//  across stepControl() is bounded to the control math (a few microseconds per
//  10 ms tick) and guarantees that onValidUdpPacket() can never interleave with
//  a state transition inside stepControl().
//  Host: std::atomic_flag spinlock so the unit tests need no pthread runtime.
// ============================================================================
void MotionSafetyEngine::lockState() const {
#if CAR_STATE_USE_FREERTOS_LOCK
  portENTER_CRITICAL(&mux_);
#else
  while (mux_.test_and_set(std::memory_order_acquire)) {
    // spin
  }
#endif
}

void MotionSafetyEngine::unlockState() const {
#if CAR_STATE_USE_FREERTOS_LOCK
  portEXIT_CRITICAL(&mux_);
#else
  mux_.clear(std::memory_order_release);
#endif
}

MotionSafetyEngine::MotionSafetyEngine() {
  // [T-013] 参数只从 ControlParams 默认值来，避免构造函数与结构体两套数字分叉；
  // 同时让 setParams() 真正被执行（此前它从未被调用，等于死接口）。
  setParams(ControlParams{});
  profile_ = PROFILE_MECANUM;
  tempSensorPresent_ = false;
  reset();
}

void MotionSafetyEngine::reset() {
  StateLock guard(*this);
  resetLocked();
}

void MotionSafetyEngine::resetLocked() {
  state_ = STATE_LOCKED;
  faultMask_ = FAULT_NONE;
  mode_ = (profile_ == PROFILE_MECANUM) ? MODE_MECANUM_STD : MODE_DRIFT_STREET;
  gear_ = 2;
  pivot_ = PIVOT_CENTER;
  memset(&lastPkt_, 0, sizeof(lastPkt_));
  hasPkt_ = false;
  lastPktMs_ = 0;
  prevUnlockBit_ = false;
  lastMacroSeq_ = 0;
  activeMacroId_ = 0;
  macroStartMs_ = 0;
  handbrakeStartMs_ = 0;
  handbrakeActive_ = false;
  rolloverTiming_ = false;
  rolloverExceedStartMs_ = 0;
  for (int i = 0; i < 4; i++) {
    pidInteg_[i] = 0.0f;
    pidPrevErr_[i] = 0.0f;
    stictionRampMs_[i] = 0;
    encZeroMs_[i] = 0;
    encFaultLatched_[i] = false;
    encHardLatch_[i] = false;
    encRetryCount_[i] = 0;
    encRetryCooldownMs_[i] = 0;
  }
  resetDriftControllersLocked();
  slipEstDeg_ = 0.0f;
  // tempSensorPresent_ intentionally survives reset(): it models fitted
  // hardware, not a latched fault.
}

void MotionSafetyEngine::resetDriftControllersLocked() {
  prevYawErr_ = 0.0f;
  streetSteerFilt_ = 0.0f;
  streetYawInteg_ = 0.0f;
  avcsTargetInit_ = false;
  avcsWasSteering_ = false;
  avcsTargetYawDeg_ = 0.0f;
}

void MotionSafetyEngine::setProfile(TireProfile prof) {
  if (prof > PROFILE_DRIFT) return;
  StateLock guard(*this);
  if (state_ == STATE_LOCKED || state_ == STATE_FAULT_LATCHED) {
    profile_ = prof;
    mode_ = (prof == PROFILE_MECANUM) ? MODE_MECANUM_STD : MODE_DRIFT_STREET;
    resetDriftControllersLocked();
    slipEstDeg_ = 0.0f;
  }
}

void MotionSafetyEngine::setParams(const ControlParams& p) {
  StateLock guard(*this);
  params_ = p;
}

ControlParams MotionSafetyEngine::getParams() const {
  StateLock guard(*this);
  return params_;
}

void MotionSafetyEngine::setTempSensorPresent(bool present) {
  StateLock guard(*this);
  tempSensorPresent_ = present;
  if (!present) faultMask_ &= ~FAULT_TEMP_OFFLINE;
}

bool MotionSafetyEngine::isTempSensorPresent() const {
  StateLock guard(*this);
  return tempSensorPresent_;
}

bool MotionSafetyEngine::areInputsZero(const UdpDrivePacket& p) const {
  return (abs(static_cast<int>(p.throttle)) <= 40) &&
         (p.brake <= 50) &&
         (abs(static_cast<int>(p.steer)) <= 40) &&
         (abs(static_cast<int>(p.strafe)) <= 40);
}

void MotionSafetyEngine::triggerFault(uint16_t bit) {
  StateLock guard(*this);
  triggerFaultLocked(bit);
}

void MotionSafetyEngine::triggerFaultLocked(uint16_t bit) {
  faultMask_ |= bit;
  state_ = STATE_FAULT_LATCHED;
  activeMacroId_ = 0;
  handbrakeActive_ = false;
  for (int i = 0; i < 4; i++) {
    pidInteg_[i] = 0.0f;
    pidPrevErr_[i] = 0.0f;
    stictionRampMs_[i] = 0;
    encZeroMs_[i] = 0;
    encFaultLatched_[i] = false;
    encHardLatch_[i] = false;
    encRetryCount_[i] = 0;
    encRetryCooldownMs_[i] = 0;
  }
  resetDriftControllersLocked();
}

// ============================================================================
//  Core 0: packet ingest
// ----------------------------------------------------------------------------
//  Ordering is the safety contract:
//    1. ESTOP                  -> immediate hard latch, highest priority
//    2. Lease loss while armed -> immediate hard latch (never auto-resumes)
//    3. Profile change         -> only while Q1 is OFF
//    4. Unlock                 -> rising edge + zero inputs + live lease
//    5. Soft-brake recovery    -> lease regained before the 1.5 s hard lock
//    6. Mode / gear / pivot / macro bookkeeping
// ============================================================================
void MotionSafetyEngine::onValidUdpPacket(const UdpDrivePacket& pkt, uint32_t nowMs) {
  StateLock guard(*this);
  onValidUdpPacketLocked(pkt, nowMs);
}

void MotionSafetyEngine::onValidUdpPacketLocked(const UdpDrivePacket& pkt, uint32_t nowMs) {
  lastPkt_ = pkt;
  hasPkt_ = true;
  lastPktMs_ = nowMs;
  udpHardWindows_ = 0;
  udpHardWindowIdx_ = 0;

  // 1. Highest priority: software E-STOP latches immediately and cancels any macro.
  if (pkt.flags & FLAG_ESTOP) {
    triggerFaultLocked(FAULT_ESTOP);
    prevUnlockBit_ = (pkt.flags & FLAG_UNLOCK_REQ) != 0;
    return;
  }

  // 2. Explicit loss of control authority (app background, gamepad disconnect,
  //    or frozen HID deadman) latches immediately.  NEVER auto-resumes without
  //    an explicit zero-input rising-edge unlock.
  const bool hasLease = (pkt.flags & FLAG_CTRL_LEASE) != 0;
  if (!hasLease && (state_ == STATE_ARMED || state_ == STATE_SOFT_BRAKE)) {
    triggerFaultLocked(FAULT_LEASE_LOST);
    prevUnlockBit_ = (pkt.flags & FLAG_UNLOCK_REQ) != 0;
    return;
  }

  // 2.5 User-initiated quiet lock (e.g. gamepad B button): transitions cleanly
  //     to STATE_LOCKED (Q1 OFF, calm locked LED, NO FAULT_LATCHED / L7 strobe).
  if ((pkt.flags & FLAG_USER_LOCK) != 0 &&
      (state_ == STATE_ARMED || state_ == STATE_SOFT_BRAKE)) {
    state_ = STATE_LOCKED;
    activeMacroId_ = 0;
    handbrakeActive_ = false;
    rolloverTiming_ = false;
    rolloverExceedStartMs_ = 0;
    for (int i = 0; i < 4; i++) {
    pidInteg_[i] = 0.0f;
    pidPrevErr_[i] = 0.0f;
    stictionRampMs_[i] = 0;
    encZeroMs_[i] = 0;
    encFaultLatched_[i] = false;
    encHardLatch_[i] = false;
    encRetryCount_[i] = 0;
    encRetryCooldownMs_[i] = 0;
  }
    resetDriftControllersLocked();
    prevUnlockBit_ = (pkt.flags & FLAG_UNLOCK_REQ) != 0;
    return;
  }

  // 3. Profile switch allowed ONLY when Q1 is OFF (LOCKED or FAULT_LATCHED).
  if (state_ == STATE_LOCKED || state_ == STATE_FAULT_LATCHED) {
    if (pkt.profile <= PROFILE_DRIFT) {
      const TireProfile newProfile = static_cast<TireProfile>(pkt.profile);
      if (newProfile != profile_) {
        profile_ = newProfile;
        resetDriftControllersLocked();
      }
    }
  }

  // 4. Explicit edge-triggered unlock: zero inputs + active control lease.
  //    The edge detector is updated in EVERY path so a held button can never
  //    unlock twice, and a rejected attempt must be released before retrying.
  const bool unlockBit = (pkt.flags & FLAG_UNLOCK_REQ) != 0;
  if (unlockBit && !prevUnlockBit_) {
    if ((state_ == STATE_LOCKED || state_ == STATE_FAULT_LATCHED) &&
        areInputsZero(pkt) && hasLease) {
      faultMask_ &= ~FAULT_LATCH_MASK;
      state_ = STATE_ARMED;
      for (int i = 0; i < 4; i++) {
    pidInteg_[i] = 0.0f;
    pidPrevErr_[i] = 0.0f;
    stictionRampMs_[i] = 0;
    encZeroMs_[i] = 0;
    encFaultLatched_[i] = false;
    encHardLatch_[i] = false;
    encRetryCount_[i] = 0;
    encRetryCooldownMs_[i] = 0;
  }
      resetDriftControllersLocked();
      handbrakeActive_ = false;
    }
  }
  prevUnlockBit_ = unlockBit;

  // 5. Recover from soft-brake back to ARMED only if the lease is live before
  //    the 1.5 s hard lock (checked in stepControl).
  if (state_ == STATE_SOFT_BRAKE && hasLease) {
    state_ = STATE_ARMED;
  }

  // 6. Mode / gear / pivot updates.
  if (profile_ == PROFILE_MECANUM) {
    mode_ = MODE_MECANUM_STD;
    pivot_ = (pkt.pivotCenter <= PIVOT_REAR) ? pkt.pivotCenter
                                             : static_cast<uint8_t>(PIVOT_CENTER);
  } else {
    // Explicitly recognize STREET / NORMAL / FORZA; invalid drift submode falls back to MODE_DRIFT_STREET.
    DriveSubMode newMode = MODE_DRIFT_STREET;
    if (pkt.mode == MODE_DRIFT_FORZA) {
      newMode = MODE_DRIFT_FORZA;
    } else if (pkt.mode == MODE_DRIFT_NORMAL) {
      newMode = MODE_DRIFT_NORMAL;
    } else if (pkt.mode == MODE_DRIFT_STREET) {
      newMode = MODE_DRIFT_STREET;
    }
    const uint8_t newGear = (pkt.gear >= 1 && pkt.gear <= 4) ? pkt.gear : 2;
    if (newMode != mode_) {
      // 切模式时清零虚拟舵机/偏航积分/AVCS 锁角基准，防止切入新模式瞬跳
      resetDriftControllersLocked();
    } else if (newGear != gear_) {
      prevYawErr_ = 0.0f; // no D-kick
    }
    mode_ = newMode;
    gear_ = newGear;
  }

  // 7. Edge-triggered macro control (v2.2: macroId 1..8; aborted immediately on any stick, handbrake, or macroId=0).
  const uint8_t mId  = pkt.macroCtrl & 0x0F;
  const uint8_t mSeq = (pkt.macroCtrl >> 4) & 0x0F;
  const bool manualAbort = !areInputsZero(pkt) || ((pkt.flags & FLAG_HANDBRAKE) != 0);
  if (manualAbort) {
    activeMacroId_ = 0;
  } else if (mSeq != lastMacroSeq_) {
    lastMacroSeq_ = mSeq;
    if (state_ == STATE_ARMED && hasLease && mId >= 1 && mId <= 8) {
      activeMacroId_ = mId;
      macroStartMs_ = nowMs;
      macroStartYawDeg_ = 1e9f; // sentinel: latched on first stepControl tick
    } else {
      activeMacroId_ = 0;
    }
  }
}

// ============================================================================
//  Core 1: 100 Hz control step
// ============================================================================
MotorCommand MotionSafetyEngine::stepControl(uint32_t nowMs, float dtSec,
                                             const float measRpm[4],
                                             float yawRateDps, float yawEstDeg,
                                             float tiltDeg, float vbatV, bool currSat,
                                             bool imuOk, bool tempOk, bool inaOk) {
  StateLock guard(*this);
  return stepControlLocked(nowMs, dtSec, measRpm, yawRateDps, yawEstDeg, tiltDeg,
                           vbatV, currSat, imuOk, tempOk, inaOk);
}

MotorCommand MotionSafetyEngine::stepControlLocked(uint32_t nowMs, float dtSec,
                                                   const float measRpm[4],
                                                   float yawRateDps, float yawEstDeg,
                                                   float tiltDeg, float vbatV, bool currSat,
                                                   bool imuOk, bool tempOk, bool inaOk) {
  MotorCommand cmd;
  memset(&cmd, 0, sizeof(cmd));

  // ---- Battery, saturation & sensor-health flags (never latch Q1 by themselves) ----
  if (vbatV > 4.0f && vbatV < VBAT_LOW_WARN_V) faultMask_ |= FAULT_LOW_VBAT;
  else faultMask_ &= ~FAULT_LOW_VBAT;
  if (currSat) faultMask_ |= FAULT_INA_SAT;
  else faultMask_ &= ~FAULT_INA_SAT;
  if (!imuOk) faultMask_ |= FAULT_IMU_OFFLINE;
  else faultMask_ &= ~FAULT_IMU_OFFLINE;
  if (!inaOk) faultMask_ |= FAULT_INA_OFFLINE;
  else faultMask_ &= ~FAULT_INA_OFFLINE;

  // Temperature supervision is opt-in: with no DS18B20 fitted (v2.4 default),
  // a caller reporting tempOk == false must NOT raise FAULT_TEMP_OFFLINE.
  // Even when a sensor IS fitted the bit stays informational: it never latches
  // STATE_FAULT_LATCHED and never cuts Q1.
  if (tempSensorPresent_ && !tempOk) faultMask_ |= FAULT_TEMP_OFFLINE;
  else faultMask_ &= ~FAULT_TEMP_OFFLINE;

  // ---- Rollover hard protection with sustained-duration debounce ----
  // Valid only while IMU is online in ARMED/SOFT_BRAKE; requires tilt > 55 deg
  // sustained for ROLLOVER_DEBOUNCE_MS (default 300ms) so transient acceleration
  // spikes do not false-trip, while a real rollover still cuts Q1 safely.
  if (imuOk && fabsf(tiltDeg) > ROLLOVER_DEG &&
      (state_ == STATE_ARMED || state_ == STATE_SOFT_BRAKE)) {
    if (!rolloverTiming_) {
      rolloverTiming_ = true;
      rolloverExceedStartMs_ = nowMs;
    } else if ((nowMs >= rolloverExceedStartMs_) &&
               ((nowMs - rolloverExceedStartMs_) >= ROLLOVER_DEBOUNCE_MS)) {
      rolloverTiming_ = false;
      triggerFaultLocked(FAULT_ROLLOVER);
    }
  } else {
    rolloverTiming_ = false;
    rolloverExceedStartMs_ = 0;
  }

  // ---- Two-stage UDP network-jitter watchdog ----
  if (state_ == STATE_ARMED || state_ == STATE_SOFT_BRAKE) {
    const uint32_t pktElapsed = !hasPkt_ ? (UDP_HARD_LOCK_MS * 2u)
                                         : ((nowMs >= lastPktMs_) ? (nowMs - lastPktMs_) : 0u);
    if (pktElapsed >= UDP_HARD_LOCK_MS) {
      // [D-005(B)] 以 1.5s 为一个窗口计数：连续两个窗口收不到新包才锁存故障。
      const uint32_t windowIdx = pktElapsed / UDP_HARD_LOCK_MS;
      if (windowIdx != udpHardWindowIdx_) {
        udpHardWindowIdx_ = windowIdx;
        if (udpHardWindows_ < 0xFFu) ++udpHardWindows_;
      }
      if (udpHardWindows_ >= 2u) triggerFaultLocked(FAULT_UDP_TIMEOUT);
    } else {
      udpHardWindows_ = 0;
      udpHardWindowIdx_ = 0;
      if (pktElapsed >= UDP_SOFT_BRAKE_MS) {
        state_ = STATE_SOFT_BRAKE;
        activeMacroId_ = 0;
        handbrakeActive_ = false;
      }
    }
  }

  if (state_ == STATE_LOCKED || state_ == STATE_FAULT_LATCHED) {
    for (int i = 0; i < 4; i++) {
      cmd.targetRpm[i] = 0.0f;
      cmd.pwmOut[i] = 0;
      cmd.bridgeMode[i] = BRIDGE_COAST;
      pidInteg_[i] = 0.0f;
      pidPrevErr_[i] = 0.0f;
      stictionRampMs_[i] = 0;
      encZeroMs_[i] = 0;
      encFaultLatched_[i] = false;
      encHardLatch_[i] = false;
      encRetryCount_[i] = 0;
      encRetryCooldownMs_[i] = 0;
    }
    resetDriftControllersLocked();
    faultMask_ &= ~FAULT_ENCODER_STALL;
    return cmd;
  }

  // ---- Wheel target RPMs ----
  float tgt[4] = {0, 0, 0, 0};
  bool useRearBrake  = false;
  bool useAllBrake   = false;
  bool softDecelActive = false;

  if (state_ == STATE_SOFT_BRAKE) {
    // Controlled smooth deceleration ramp (NO immediate AT8236 hard short brake).
    softDecelActive = true;
    resetDriftControllersLocked();
    for (int i = 0; i < 4; i++) {
      tgt[i] = (fabsf(measRpm[i]) > 30.0f) ? (measRpm[i] * 0.45f) : 0.0f;
    }
  } else {
    float maxRpm = MOTOR_MAX_RPM_NOM;
    if (faultMask_ & FAULT_LOW_VBAT) maxRpm *= 0.55f;
    if (!imuOk) maxRpm *= 0.60f; // Degraded speed cap when IMU is offline
    if (!inaOk) maxRpm *= 0.50f; // Current-blind protection when INA226 is offline

    if (activeMacroId_ != 0) {
      resetDriftControllersLocked();
      if (macroStartYawDeg_ > 1e8f) macroStartYawDeg_ = yawEstDeg;
      const uint32_t mElapsed = (nowMs >= macroStartMs_) ? (nowMs - macroStartMs_) : 0u;
      const float yawDelta = fabsf(yawEstDeg - macroStartYawDeg_);
      if (!evaluateMacroStep(profile_, activeMacroId_, mElapsed, yawDelta, imuOk, maxRpm,
                             tgt, useRearBrake, useAllBrake)) {
        activeMacroId_ = 0;
      }
    } else {
      float thr = shapeStick(clampf(lastPkt_.throttle / 1000.0f, -1.0f, 1.0f));
      const float brk = clampf(lastPkt_.brake / 1000.0f, 0.0f, 1.0f);
      // v2.3.2 评审修正：转向**不做**整形，只有油门做。
      // shapeStick(0.05) ≈ 0.087，5% 打舵会被抬到 8.7%、8% 抬到 9.9%，等于悄悄改掉了
      // 普通模式的自行车差速（v*tan(delta)/L）和 STREET_YAW_GAIN 的既有手感；
      // 而"推少了不动"是纵向驱动的问题，跟横向无关。（+ = left, CCW）
      const float str = clampf(lastPkt_.steer / 1000.0f, -1.0f, 1.0f);
      // Strafe is hard-disabled outside the mecanum profile.
      const float stf = (profile_ == PROFILE_MECANUM)
                            ? clampf(lastPkt_.strafe / 1000.0f, -1.0f, 1.0f)
                            : 0.0f;

      // Priority rule: brake > 50 overrides BOTH forward throttle AND reverse.
      if (lastPkt_.brake > 50) {
        thr = 0.0f;
        streetYawInteg_ = 0.0f;
        avcsTargetInit_ = false;
        avcsWasSteering_ = false;
        if (brk > 0.85f) {
          useAllBrake = true; // Full panic brake -> AT8236 dynamic brake
        } else {
          softDecelActive = true;
          const float retain = clampf(1.0f - brk, 0.0f, 0.95f);
          for (int i = 0; i < 4; i++) {
            tgt[i] = (fabsf(measRpm[i]) > 25.0f) ? (measRpm[i] * retain) : 0.0f;
          }
        }
      }

      if (!useAllBrake && !softDecelActive) {
        if (profile_ == PROFILE_MECANUM) {
          // Clear drift yaw-tracking error when leaving drift profile so no stale value lingers.
          slipEstDeg_ = 0.0f;
          resetDriftControllersLocked();
          // ---- Mecanum inverse kinematics (v2.4) -------------------------
          //  fl = vx + vy - w*wF     fr = vx - vy + w*wF
          //  rl = vx - vy - w*wR     rr = vx + vy + w*wR
          //  +vx forward, +vy strafe-left, +w CCW (steer > 0 = left).
          //  wF/wR move the instantaneous centre: 0.15/1.40 puts it on the
          //  front axle (front wheels nearly still, rear sweeps), and the
          //  mirror values put it on the rear axle.
          float vx = thr;
          float vy = stf;
          if ((lastPkt_.flags & FLAG_HEADLESS) && imuOk) {
            // Body = R(-(yaw - offset)) * field: operator-relative "push forward".
            const float rad = (yawEstDeg - headlessYawOffsetDeg_) * 0.01745329f;
            const float c = cosf(rad), s = sinf(rad);
            const float rx = vx * c + vy * s;
            const float ry = -vx * s + vy * c;
            vx = rx; vy = ry;
          }
          float wF = 1.0f, wR = 1.0f;
          if (pivot_ == PIVOT_FRONT) { wF = 0.15f; wR = 1.40f; }
          else if (pivot_ == PIVOT_REAR) { wF = 1.40f; wR = 0.15f; }

          const float fl = vx + vy - str * wF;
          const float fr = vx - vy + str * wF;
          const float rl = vx - vy - str * wR;
          const float rr = vx + vy + str * wR;
          const float m = fmaxf(1.0f, fmaxf(fmaxf(fabsf(fl), fabsf(fr)),
                                           fmaxf(fabsf(rl), fabsf(rr))));
          tgt[0] = (fl / m) * maxRpm;
          tgt[1] = (fr / m) * maxRpm;
          tgt[2] = (rl / m) * maxRpm;
          tgt[3] = (rr / m) * maxRpm;
        } else {
          // ---- Drift profile (65mm PVC tires, strafe strictly disabled) ----
          const float avgFwdRpm = 0.25f * (measRpm[0] + measRpm[1] + measRpm[2] + measRpm[3]);
          const float vEstMs = avgFwdRpm * (3.1415926f * WHEEL_DRIFT_DIAM_M / 60.0f);

          // Prevent an instant reverse slam while rolling forward (> 0.1 m/s):
          // ramp down smoothly instead of reversing the bridge.
          if (thr < -0.05f && vEstMs > 0.10f) {
            thr = 0.0f;
            softDecelActive = true;
            streetYawInteg_ = 0.0f;
            avcsTargetInit_ = false;
            avcsWasSteering_ = false;
            for (int i = 0; i < 4; i++) tgt[i] = measRpm[i] * 0.35f;
          } else {
            const float gScale = params_.gearScale[(gear_ >= 1 && gear_ <= 4) ? (gear_ - 1) : 1];
            // Gear speed limit keeps G1..G4 as an absolute longitudinal cap.
            const float gearCap = maxRpm * gScale;
#if GEAR_SCALE_AS_CAP
            // gearScale 作为 |tgt| 上限帽：低档低行程也能获得足够目标转速，同时保持 G1..G4 极速上限；设 GEAR_SCALE_AS_CAP=0 可切回线性乘算
            const float baseRpm = clampf(thr * maxRpm, -gearCap, gearCap);
#else
            const float baseRpm = thr * maxRpm * gScale;
#endif

            const float speedFrac = clampf(fabsf(vEstMs) / 1.38f, 0.0f, 1.0f);
            float omegaTargetForSlip = 0.0f;
            float slipExtraDeg = 0.0f;

            if (mode_ == MODE_DRIFT_STREET) {
              // ---- Street (4): 仿舵机公路循迹（虚拟阿克曼前馈 + 专属 IMU 偏航闭环）----
              // 1) 虚拟舵机动态：中位柔和 expo + 爬坡速率限幅，消除摇杆拨动发贼
              float strTarget = 0.0f;
              if (fabsf(str) > STREET_STEER_DEADBAND) {
                const float sn = clampf((fabsf(str) - STREET_STEER_DEADBAND) /
                                        (1.0f - STREET_STEER_DEADBAND), 0.0f, 1.0f);
                const float shaped = (1.0f - STREET_STEER_EXPO) * sn +
                                     STREET_STEER_EXPO * (sn * sn * sn);
                strTarget = (str < 0.0f) ? -shaped : shaped;
              }
              if (dtSec > 0.0f) {
                const float maxStep = STREET_SERVO_RATE * dtSec;
                streetSteerFilt_ += clampf(strTarget - streetSteerFilt_, -maxStep, maxStep);
              } else {
                streetSteerFilt_ = strTarget;
              }

              // 2) 有符号车速基准：停车不自旋，倒车自动反转目标角速度，滑行打舵保持纵向衰减基准
              const float rpmPerMs = 60.0f / (3.1415926f * WHEEL_DRIFT_DIAM_M);
              const float vCmdMs = baseRpm / rpmPerMs;
              const bool thrIdle = (fabsf(thr) < 0.03f);
              const bool steerIdle = (fabsf(streetSteerFilt_) <= 0.02f);
              const bool nearlyStopped = thrIdle && (fabsf(vEstMs) < 0.05f);
              const bool cleanCoast = nearlyStopped || (thrIdle && steerIdle);

              if (cleanCoast) {
                // 静止或双杆回中滑行：干净进 COAST，清零偏航积分防残留偏拉
                streetYawInteg_ = 0.0f;
                prevYawErr_ = 0.0f;
                for (int i = 0; i < 4; i++) tgt[i] = 0.0f;
              } else {
                const float vEffMs = (fabsf(vCmdMs) >= fabsf(vEstMs)) ? vCmdMs : vEstMs;
                const float longBaseRpm = thrIdle ? (avgFwdRpm * STREET_COAST_RETAIN) : baseRpm;

                // 3) 随速衰减作用于虚拟前轮转角 -> 前馈与闭环目标保持同一条转弯半径曲线
                const float hsExcess = (speedFrac > STREET_HIGH_SPEED_FADE_START)
                    ? ((speedFrac - STREET_HIGH_SPEED_FADE_START) / (1.0f - STREET_HIGH_SPEED_FADE_START))
                    : 0.0f;
                const float highSpeedFade = 1.0f - STREET_HIGH_SPEED_FADE_AMT * clampf(hsExcess, 0.0f, 1.0f);
                const float deltaRad = streetSteerFilt_ * (STREET_MAX_STEER_DEG * 0.01745329f) * highSpeedFade;
                const float omegaDesRadRaw = (STREET_WHEELBASE_M > 0.02f)
                    ? (vEffMs * tanf(deltaRad) / STREET_WHEELBASE_M)
                    : 0.0f;
                const float omegaDesDps = clampf(omegaDesRadRaw * 57.2957795f,
                                                 -STREET_MAX_YAW_DPS, STREET_MAX_YAW_DPS);
                const float omegaDesRad = omegaDesDps * 0.01745329f;
                omegaTargetForSlip = omegaDesDps;

                // 4) 阿克曼差速前馈 + 专属 IMU PI+D 闭环（IMU 离线自动降级为纯前馈）
                const float dvMs = 0.5f * omegaDesRad * STREET_TRACK_WIDTH_M;
                const float ffDiffRpm = dvMs * rpmPerMs * STREET_YAW_GAIN;

                // 以实际纵向输出基准 longBaseRpm 约束差速上限，数学上保证无论加速、巡航、
                // 倒车还是收油带速滑行过弯，内侧轮始终与纵向同号（绝不反转为坦克自旋）。
                const float maxDiffRpm = fminf(fabsf(longBaseRpm) * STREET_MAX_DIFF_FRAC, maxRpm);

                float rawDiffRpm = ffDiffRpm;
                if (imuOk) {
                  const float errYaw = omegaDesDps - yawRateDps;
                  const float dErrYaw = (dtSec > 0.001f) ? (errYaw - prevYawErr_) / dtSec : 0.0f;
                  prevYawErr_ = errYaw;
                  const float dTerm = clampf(STREET_YAW_KD * dErrYaw, -35.0f, 35.0f);

                  // 反号快速泄放：出弯回正或反打时立刻消掉旧弯道积分，防甩头过冲
                  if (errYaw * streetYawInteg_ < 0.0f) {
                    streetYawInteg_ *= 0.85f;
                  }
                  const float candInteg = clampf(streetYawInteg_ + errYaw * dtSec,
                                                 -STREET_YAW_INTEG_MAX, STREET_YAW_INTEG_MAX);
                  const float rawCand = ffDiffRpm + STREET_YAW_KP * errYaw +
                                        STREET_YAW_KI * candInteg + dTerm;
                  const bool yawWindUp = (rawCand > maxDiffRpm && errYaw > 0.0f) ||
                                         (rawCand < -maxDiffRpm && errYaw < 0.0f);
                  if (!yawWindUp) streetYawInteg_ = candInteg;

                  rawDiffRpm = ffDiffRpm + STREET_YAW_KP * errYaw +
                               STREET_YAW_KI * streetYawInteg_ + dTerm;
                } else {
                  streetYawInteg_ = 0.0f;
                  prevYawErr_ = 0.0f;
                }

                const float steerDiff = clampf(rawDiffRpm, -maxDiffRpm, maxDiffRpm);
                tgt[0] = clampf(longBaseRpm - steerDiff, -maxRpm, maxRpm);
                tgt[1] = clampf(longBaseRpm + steerDiff, -maxRpm, maxRpm);
                tgt[2] = clampf(longBaseRpm - steerDiff * STREET_REAR_DIFF_RATIO, -maxRpm, maxRpm);
                tgt[3] = clampf(longBaseRpm + steerDiff * STREET_REAR_DIFF_RATIO, -maxRpm, maxRpm);
              }
            } else if (mode_ == MODE_DRIFT_FORZA) {
              // ---- AVCS 航向锁角漂移（复用 MODE_DRIFT_FORZA=3 槽位）----
              // 打舵时按目标角速度推进目标航向（超前角限幅 ±AVCS_MAX_HEADING_ERR_DEG 防顶墙暴走）；
              // 松舵瞬间锁死当前车头朝向，靠角度比例 + 陀螺速度阻尼稳住侧滑夹角或直线弹射。
              const bool thrIdle = (fabsf(thr) < 0.03f);
              const bool steeringNow = (fabsf(str) > AVCS_STEER_DEADBAND);
              const float wMaxDps = AVCS_MAX_YAW_RATE_DPS - AVCS_SPEED_YAW_REDUCE_DPS * speedFrac;
              const float omegaCmdDps = steeringNow ? (wMaxDps * str) : 0.0f;
              omegaTargetForSlip = omegaCmdDps;

              // 复用 App 的 tsmGain(0..100%) 作为 AVCS 锁角刚度旋钮：
              //   0% -> 0.0（纯开环，方便抬轮/调参基准）；50% -> 1.0（标准刚度）；100% -> 1.5（硬锁）。
              const float tsmNorm = clampf(lastPkt_.tsmGain / 100.0f, 0.0f, 1.0f);
              const float avcsGainScale = (tsmNorm <= 0.5f)
                  ? (tsmNorm * 2.0f)
                  : (1.0f + (tsmNorm - 0.5f));

              if (thrIdle && !steeringNow) {
                // 停稳或松油松舵：同步目标航向到当前机身朝向并干净进 COAST，
                // 避免「武装状态下用手拿起转车身导致四轮突然狂转」的经典 AVCS 隐患。
                avcsTargetYawDeg_ = wrapAngleDeg(yawEstDeg);
                avcsTargetInit_ = imuOk;
                avcsWasSteering_ = false;
                prevYawErr_ = 0.0f;
                for (int i = 0; i < 4; i++) tgt[i] = 0.0f;
              } else {
                float avcsDiff = 0.0f;
                float avcsErrDeg = 0.0f;
                if (imuOk && avcsGainScale > 0.001f) {
                  if (!avcsTargetInit_) {
                    avcsTargetYawDeg_ = wrapAngleDeg(yawEstDeg);
                    avcsTargetInit_ = true;
                    avcsWasSteering_ = false;
                  }
                  if (steeringNow) {
                    avcsTargetYawDeg_ = wrapAngleDeg(avcsTargetYawDeg_ + omegaCmdDps * dtSec);
                    avcsErrDeg = clampf(wrapAngleDeg(avcsTargetYawDeg_ - yawEstDeg),
                                        -AVCS_MAX_HEADING_ERR_DEG, AVCS_MAX_HEADING_ERR_DEG);
                    // 反写限幅后的目标航向，防止顶墙/悬空时目标角无限超前
                    avcsTargetYawDeg_ = wrapAngleDeg(yawEstDeg + avcsErrDeg);
                    avcsWasSteering_ = true;
                    const float rawHold = avcsGainScale *
                        (AVCS_HEADING_KP * avcsErrDeg + AVCS_RATE_KD * (omegaCmdDps - yawRateDps));
                    avcsDiff = clampf(rawHold, -AVCS_MAX_DIFF_RPM, AVCS_MAX_DIFF_RPM);
                  } else {
                    // 松舵沿：立刻把当前车头朝向锁为目标角（甩尾后松手稳住当前夹角）
                    if (avcsWasSteering_) {
                      avcsTargetYawDeg_ = wrapAngleDeg(yawEstDeg);
                      avcsWasSteering_ = false;
                    }
                    avcsErrDeg = clampf(wrapAngleDeg(avcsTargetYawDeg_ - yawEstDeg),
                                        -AVCS_MAX_HEADING_ERR_DEG, AVCS_MAX_HEADING_ERR_DEG);
                    float effErrDeg = 0.0f;
                    if (avcsErrDeg > AVCS_HOLD_DEADBAND_DEG) {
                      effErrDeg = avcsErrDeg - AVCS_HOLD_DEADBAND_DEG;
                    } else if (avcsErrDeg < -AVCS_HOLD_DEADBAND_DEG) {
                      effErrDeg = avcsErrDeg + AVCS_HOLD_DEADBAND_DEG;
                    }
                    // 无微分噪声：直接用陀螺仪实测 yawRateDps 提供阻尼抑制摆尾
                    const float rawHold = avcsGainScale *
                        (AVCS_HEADING_KP * effErrDeg - AVCS_RATE_KD * yawRateDps);
                    avcsDiff = clampf(rawHold, -AVCS_MAX_DIFF_RPM, AVCS_MAX_DIFF_RPM);
                  }
                  slipExtraDeg = avcsErrDeg * 0.45f;
                } else {
                  avcsTargetInit_ = false;
                  avcsWasSteering_ = false;
                }

                const float unloadFrac = fmaxf(fabsf(str), clampf(fabsf(avcsErrDeg) / 30.0f, 0.0f, 1.0f));
                const float steerDiff = str * maxRpm * AVCS_STEER_DIFF_SCALE + avcsDiff;
                // 饱和一致性分配：先算后轴可达转速，再按实际后轴均速与差速比例分配前轴，
                // 避免满油门(G4)外侧后轮顶到 ±maxRpm 时前轴反向追平后轴。
                const float rearDiff = steerDiff * AVCS_REAR_STEER_RATIO;
                const float rl = clampf(baseRpm - rearDiff, -maxRpm, maxRpm);
                const float rr = clampf(baseRpm + rearDiff, -maxRpm, maxRpm);
                const float effRearAvg = 0.5f * (rl + rr);
                const float actualRearHalfDiff = 0.5f * (rr - rl);
                const float frontBase = effRearAvg * (1.0f - AVCS_FRONT_UNLOAD_MAX * unloadFrac);
                const float frontDiff = actualRearHalfDiff * (AVCS_FRONT_STEER_RATIO / AVCS_REAR_STEER_RATIO);
                tgt[0] = clampf(frontBase - frontDiff, -maxRpm, maxRpm);
                tgt[1] = clampf(frontBase + frontDiff, -maxRpm, maxRpm);
                tgt[2] = rl;
                tgt[3] = rr;
              }
            } else {
              // ---- Normal Drift (2): 主力自动漂移（前轴动态卸载 + 后轴高差速 + TSM）----
              const float wMaxDps = 220.0f - 90.0f * speedFrac;
              const float omegaTarget = wMaxDps * str;
              omegaTargetForSlip = omegaTarget;

              const float tsmScale = imuOk ? clampf(lastPkt_.tsmGain / 100.0f, 0.0f, 1.0f) : 0.0f;
              const float errYaw = omegaTarget - yawRateDps;
              const float dErrYaw = (dtSec > 0.001f) ? (errYaw - prevYawErr_) / dtSec : 0.0f;
              prevYawErr_ = errYaw;
              const float tsmDiff = (tsmScale > 0.001f)
                  ? clampf(tsmScale * (params_.tsmKp * errYaw + params_.tsmKd * dErrYaw),
                           -params_.tsmMaxDiffRpm, params_.tsmMaxDiffRpm)
                  : 0.0f;

              // 直行时前轴 100% 出力不降速；打舵时采用饱和一致性分配：
              // 先算后轴可达转速，再基于实际后轴均速动态卸载前轴并按同比例缩窄前轴差速，
              // 确保 1..4 挡哪怕满油门撞到 ±maxRpm 顶棚，仍能稳定维持后驱超速与后轴主导甩尾。
              const float steerDiff = str * maxRpm * DRIFT_STEER_DIFF_SCALE + tsmDiff;
              const float rearDiff = steerDiff * DRIFT_REAR_STEER_RATIO;
              const float rl = clampf(baseRpm - rearDiff, -maxRpm, maxRpm);
              const float rr = clampf(baseRpm + rearDiff, -maxRpm, maxRpm);
              const float effRearAvg = 0.5f * (rl + rr);
              const float actualRearHalfDiff = 0.5f * (rr - rl);
              const float frontBase = effRearAvg * (1.0f - DRIFT_FRONT_UNLOAD_MAX * fabsf(str));
              const float frontDiff = actualRearHalfDiff * (DRIFT_FRONT_STEER_RATIO / DRIFT_REAR_STEER_RATIO);
              tgt[0] = clampf(frontBase - frontDiff, -maxRpm, maxRpm);
              tgt[1] = clampf(frontBase + frontDiff, -maxRpm, maxRpm);
              tgt[2] = rl;
              tgt[3] = rr;
            }

            // Yaw tracking error (NOT true tire slip angle; never triggers faults):
            // Suppress false spikes when driving straight (|str| < 0.08 & |yawRate| < 12 dps) + light LPF.
            float rawSlip = 0.0f;
            if (imuOk) {
              const bool straightDriving = (fabsf(str) < 0.08f) && (fabsf(yawRateDps) < 12.0f) &&
                                           (fabsf(slipExtraDeg) < 1.5f);
              if (!straightDriving) {
                rawSlip = clampf((omegaTargetForSlip - yawRateDps) * 0.18f + slipExtraDeg, -60.0f, 60.0f);
              }
            }
            slipEstDeg_ += (rawSlip - slipEstDeg_) * 0.25f;

            // Continuous handbrake hold (Street / Normal / AVCS):
            // - While FLAG_HANDBRAKE is held within HANDBRAKE_MAX_HOLD_MS: rear wheels
            //   hold BRIDGE_BRAKE and front wheels cut drive (tgt=0 -> BRIDGE_COAST).
            // - After HANDBRAKE_MAX_HOLD_MS thermal guard: release rear dynamic brake
            //   to BRIDGE_COAST AND cut all 4 wheels to 0 (no silent torque recovery!).
            //   Motor drive stays inhibited until the user releases A (!hb).
            const bool hb = (lastPkt_.flags & FLAG_HANDBRAKE) != 0;
            if (hb && !handbrakeActive_) {
              handbrakeActive_ = true;
              handbrakeStartMs_ = nowMs;
            } else if (!hb) {
              handbrakeActive_ = false;
            }
            if (handbrakeActive_) {
              // 手刹甩尾期间清空 Street 偏航积分与 AVCS 旧锁角；松开手刹后 AVCS 自动锁住新的漂移角
              streetYawInteg_ = 0.0f;
              avcsTargetInit_ = false;
              avcsWasSteering_ = false;
              if ((nowMs - handbrakeStartMs_) <= HANDBRAKE_MAX_HOLD_MS) {
                useRearBrake = true;
                tgt[0] = 0.0f;
                tgt[1] = 0.0f;
                pidInteg_[0] = 0.0f;
                pidInteg_[1] = 0.0f;
              } else {
                // Thermal guard reached: drop rear BRIDGE_BRAKE to COAST, keep all drive cut until A is released.
                useRearBrake = false;
                for (int i = 0; i < 4; i++) {
                  tgt[i] = 0.0f;
                  pidInteg_[i] = 0.0f;
                }
              }
            }
          }
        }
      }
    }
  }

  // ---- v2.2 Front/Rear Torque Bias (frontPct 0..100, default 50 = 1.0/1.0) ----
  if (!useAllBrake && !softDecelActive) {
    const float frontScale = clampf(static_cast<float>(torqueBiasFrontPct_) / 50.0f, 0.0f, 1.0f);
    const float rearScale  = clampf(static_cast<float>(100u - torqueBiasFrontPct_) / 50.0f, 0.0f, 1.0f);
    tgt[0] *= frontScale;
    tgt[1] *= frontScale;
    tgt[2] *= rearScale;
    tgt[3] *= rearScale;
  }

  // ---- 4-wheel closed-loop velocity PID -> AT8236 PWM & bridge mode ----
  const uint32_t dtMs = (dtSec > 0.0f) ? static_cast<uint32_t>(dtSec * 1000.0f + 0.5f) : 0u;
  bool anyEncFault = false;
  for (int i = 0; i < 4; i++) {
    cmd.targetRpm[i] = tgt[i];
    if ((useAllBrake && fabsf(measRpm[i]) > 25.0f) || (useRearBrake && i >= 2)) {
      cmd.pwmOut[i] = 0;
      cmd.bridgeMode[i] = BRIDGE_BRAKE; // IN1=HIGH, IN2=HIGH (AT8236 dynamic brake)
      pidInteg_[i] = 0.0f;
      stictionRampMs_[i] = 0;
      encZeroMs_[i] = 0;
      continue;
    }
    if (fabsf(tgt[i]) < MOTOR_COAST_RPM_THRESH && (!softDecelActive || fabsf(measRpm[i]) <= 25.0f)) {
      cmd.pwmOut[i] = 0;
      cmd.bridgeMode[i] = BRIDGE_COAST; // IN1=LOW, IN2=LOW (smooth coast)
      pidInteg_[i] *= 0.8f;
      stictionRampMs_[i] = 0;
      encZeroMs_[i] = 0;
      encFaultLatched_[i] = false;
      encRetryCount_[i] = 0;
      encRetryCooldownMs_[i] = 0;
      // v2.3.2 评审修正：硬锁存的唯一人工恢复入口就在这条 COAST 分支里。
      // 旧代码把清 encHardLatch_ 的代码放进了下面的 else-if 链（|tgt| < ENCODER_FAULT_TGT_RPM），
      // 但 |tgt| < COAST_THRESH(5) 必然先命中这里并 continue，那段代码永远执行不到，
      // 于是硬锁存一旦置位只能靠锁车/复位解除——真机"s 加大油门也不动"就是这么回来的。
      encHardLatch_[i] = false;
      continue;
    }

    // Per-wheel encoder stall / missing-feedback protection:
    // Armed as soon as the wheel is *commanded* at or above the closed-loop engage floor
    // (ENCODER_FAULT_TGT_RPM == MOTOR_STICTION_RPM_ENGAGE = 6 RPM) while feedback is ~0.
    // Only |tgt| < engage cancels the timer, which closes the old 6..25 RPM blind band;
    // recovering feedback (> ENCODER_FAULT_MEAS_RPM) also clears it.
    const bool encArm = !softDecelActive && fabsf(tgt[i]) >= ENCODER_FAULT_TGT_RPM &&
                        fabsf(measRpm[i]) <= ENCODER_FAULT_MEAS_RPM;
    if (encArm) {
      encZeroMs_[i] += dtMs;
      if (encZeroMs_[i] >= ENCODER_FAULT_TIMEOUT_MS) {
        encFaultLatched_[i] = true;
      }
    } else if (fabsf(measRpm[i]) > ENCODER_FAULT_MEAS_RPM) {
      encZeroMs_[i] = 0; // feedback reappeared: wheel is turning, not stalled
      encFaultLatched_[i] = false;
      encRetryCount_[i] = 0;
      encRetryCooldownMs_[i] = 0;
    } else if (fabsf(tgt[i]) < ENCODER_FAULT_TGT_RPM) {
      encZeroMs_[i] = 0; // below engage floor: no drive demand, reset only here
      if (fabsf(tgt[i]) < MOTOR_COAST_RPM_THRESH) {
        // 摇杆真正回中：解除硬锁存，下次推动从零预算开始（唯一的人工恢复入口）
        encHardLatch_[i] = false;
        encRetryCount_[i] = 0;
        encRetryCooldownMs_[i] = 0;
      }
    }
    if (encFaultLatched_[i]) {
      // v2.3.1：锁存后 PWM=0，measRpm 不可能自己恢复；旧逻辑只等摇杆回中才清 latched，
      // 于是「轻推卡死 → 加大油门也不动」。这里改成**有预算**的自动重试：
      //   冷却 ENCODER_RETRY_COOLDOWN_MS → 清锁存并重新驱动（带 kick + 破静摩擦斜坡）；
      //   多次仍无反馈 → 长退避；再不行 → 硬锁存，等摇杆回中才解除（避免永久满压脉冲）。
      // 冷却/重试期间 FAULT_ENCODER_STALL 一直保持置位：不是「时有时无」的抖动。
      anyEncFault = true;
      encRetryCooldownMs_[i] += dtMs;
      const uint32_t cooldownNeed = (encRetryCount_[i] < ENCODER_RETRY_MAX)
                                        ? ENCODER_RETRY_COOLDOWN_MS
                                        : ENCODER_RETRY_RESTART_MS;
      // 全油门时不自动重试：轮子顶在墙/石头上时反复满压脉冲只会发热、拉垮电池
      const bool retryAllowed = !encHardLatch_[i] &&
                                fabsf(tgt[i]) <= MOTOR_MAX_RPM_NOM * 0.25f;
      if (retryAllowed && encRetryCooldownMs_[i] >= cooldownNeed) {
        if (encRetryCount_[i] >= ENCODER_RETRY_MAX) {
          // v2.3.2 评审修正：预算耗尽后这里必须**停下**。
          // 旧代码先置 encHardLatch_=true，随后无条件清掉锁存标志并继续往下驱动，
          // 实际是"首次 + N 次短重试 + 1 次额外满程驱动"，最后那一下是最长 550ms 的
          // 满占空脉冲：打不出转动，只让驱动级发热。
          encHardLatch_[i] = true;
          anyEncFault = true;
          cmd.pwmOut[i] = 0;
          cmd.bridgeMode[i] = BRIDGE_COAST;
          pidInteg_[i] = 0.0f;
          pidPrevErr_[i] = 0.0f;
          stictionRampMs_[i] = 0;
          // 保持 encFaultLatched_=true：否则下一周期会跳过本块、落回正常 PID 驱动，
          // 相当于在「预算耗尽」之后又补打一次 550ms 满程脉冲（旧 bug 的残留形态）。
          encFaultLatched_[i] = true;
          continue;
        }
        encRetryCount_[i]++;
        encRetryCooldownMs_[i] = 0;
        encFaultLatched_[i] = false;
        encZeroMs_[i] = 0;
        stictionRampMs_[i] = 0;
        pidInteg_[i] = 0.0f;
        pidPrevErr_[i] = 0.0f;
        // 本周期继续往下走，重新给一次驱动；失败会在 ENCODER_FAULT_TIMEOUT_MS 后再次锁存。
      } else {
        anyEncFault = true;
        cmd.pwmOut[i] = 0;
        cmd.bridgeMode[i] = BRIDGE_COAST;
        pidInteg_[i] = 0.0f;
        pidPrevErr_[i] = 0.0f;
        stictionRampMs_[i] = 0;
        continue;
      }
    }

    const float err = tgt[i] - measRpm[i];
    const float dErr = (dtSec > 0.001f) ? (err - pidPrevErr_[i]) / dtSec : 0.0f;
    pidPrevErr_[i] = err;
    const float ff = (tgt[i] / MOTOR_MAX_RPM_NOM) * 235.0f;
    const float effKi = (fabsf(tgt[i]) < 60.0f) ? (params_.pidKi * MOTOR_LOW_SPEED_KI_SCALE) : params_.pidKi;
    const float pwmCap = softDecelActive ? 140.0f : 255.0f; // Bound decel current

    // Conditional integration (anti-windup): accumulate only while doing so does not push
    // the output further into saturation in the direction of the current error. The ±180
    // hard clamp on the integrator is preserved. Gains are untouched.
    const float integCandidate = clampf(pidInteg_[i] + err * dtSec, -180.0f, 180.0f);
    const float outCandidate =
        ff + params_.pidKp * err + effKi * integCandidate + params_.pidKd * dErr;
    const bool windUp = (outCandidate >= pwmCap && err > 0.0f) ||
                        (outCandidate <= -pwmCap && err < 0.0f);
    if (!windUp) pidInteg_[i] = integCandidate;
    float out = ff + params_.pidKp * err + effKi * pidInteg_[i] + params_.pidKd * dErr;

    // Low-speed stiction breakaway ramp: when |tgt| >= MOTOR_STICTION_RPM_ENGAGE and wheel hasn't
    // started turning yet (|meas| < MOTOR_STICTION_MEAS_THRESH), gently ramp minimum drive over
    // MOTOR_STICTION_RAMP_MS; immediately hand back to PID once |meas| rises above threshold.
    if (!softDecelActive && fabsf(tgt[i]) >= MOTOR_STICTION_RPM_ENGAGE && fabsf(measRpm[i]) < MOTOR_STICTION_MEAS_THRESH) {
      stictionRampMs_[i] = (stictionRampMs_[i] + dtMs <= MOTOR_STICTION_RAMP_MS)
                               ? (stictionRampMs_[i] + dtMs)
                               : MOTOR_STICTION_RAMP_MS;
      // 两段式：先 kick 顶过静摩擦，再回落到 PWM_MIN 平滑续推（线性从 0 爬升会白等一个斜坡）
      const float minDrive = (stictionRampMs_[i] <= MOTOR_KICK_MS)
                                 ? MOTOR_KICK_PWM
                                 : MOTOR_STICTION_PWM_MIN;
      if (tgt[i] > 0.0f && out < minDrive) out = minDrive;
      else if (tgt[i] < 0.0f && out > -minDrive) out = -minDrive;
    } else {
      stictionRampMs_[i] = 0;
    }

    cmd.pwmOut[i] = static_cast<int16_t>(clampf(out, -pwmCap, pwmCap));
    cmd.bridgeMode[i] = BRIDGE_DRIVE;
  }
  if (anyEncFault) {
    faultMask_ |= FAULT_ENCODER_STALL;
  } else {
    faultMask_ &= ~FAULT_ENCODER_STALL;
  }
  return cmd;
}

// ============================================================================
//  Coherent snapshot & getters
// ============================================================================
MotionSafetyEngine::Snapshot MotionSafetyEngine::snapshot(uint32_t nowMs) const {
  StateLock guard(*this);
  Snapshot s;
  s.state = state_;
  s.profile = profile_;
  s.mode = mode_;
  s.gear = gear_;
  s.pivot = pivot_;
  s.faultMask = faultMask_;
  s.q1On = (state_ == STATE_ARMED || state_ == STATE_SOFT_BRAKE);
  s.hasPkt = hasPkt_;
  s.lastPktAgeMs = hasPkt_ ? ((nowMs >= lastPktMs_) ? (nowMs - lastPktMs_) : 0u) : 0xFFFFFFFFu;
  s.lastPktSeq = lastPkt_.seq;
  s.activeMacroId = activeMacroId_;
  s.torqueBiasFrontPct = torqueBiasFrontPct_;
  s.slipEstDeg = slipEstDeg_;
  s.tempSensorPresent = tempSensorPresent_;
  // v2.3.0 (批次 7): 把已解析的踏板/手刹字段镜像给灯效；链路失联时归零，
  // 免得旧包的 brake 值在灯上一直"踩着刹车"。
  s.brakeRaw = hasPkt_ ? lastPkt_.brake : 0u;
  s.handbrakeOn = hasPkt_ && ((lastPkt_.flags & FLAG_HANDBRAKE) != 0);
  return s;
}

void MotionSafetyEngine::setTorqueBias(uint8_t frontPct) {
  StateLock guard(*this);
  torqueBiasFrontPct_ = (frontPct > 100u) ? 100u : frontPct;
}

uint8_t MotionSafetyEngine::getTorqueBias() const {
  StateLock guard(*this);
  return torqueBiasFrontPct_;
}

void MotionSafetyEngine::zeroHeadlessHeading(float currentYawDeg) {
  StateLock guard(*this);
  headlessYawOffsetDeg_ = currentYawDeg;
}

float MotionSafetyEngine::getHeadlessYawOffset() const {
  StateLock guard(*this);
  return headlessYawOffsetDeg_;
}

SafetyState MotionSafetyEngine::getSafetyState() const { StateLock guard(*this); return state_; }
TireProfile MotionSafetyEngine::getProfile() const { StateLock guard(*this); return profile_; }
DriveSubMode MotionSafetyEngine::getMode() const { StateLock guard(*this); return mode_; }
uint8_t MotionSafetyEngine::getGear() const { StateLock guard(*this); return gear_; }
uint8_t MotionSafetyEngine::getPivot() const { StateLock guard(*this); return pivot_; }
uint8_t MotionSafetyEngine::getPivotCenter() const { StateLock guard(*this); return pivot_; }
uint16_t MotionSafetyEngine::getFaultMask() const { StateLock guard(*this); return faultMask_; }
float MotionSafetyEngine::getSlipEstDeg() const { StateLock guard(*this); return slipEstDeg_; }
uint8_t MotionSafetyEngine::getActiveMacroId() const { StateLock guard(*this); return activeMacroId_; }

bool MotionSafetyEngine::getQ1Cmd() const {
  StateLock guard(*this);
  return state_ == STATE_ARMED || state_ == STATE_SOFT_BRAKE;
}

bool MotionSafetyEngine::isQ1CommandedOn() const {
  StateLock guard(*this);
  return state_ == STATE_ARMED || state_ == STATE_SOFT_BRAKE;
}
