#include "car_state.h"
#include "car_config.h"
#include <math.h>
#include <stdlib.h>
#include <string.h>

#ifdef ARDUINO
#include "mbedtls/md.h"
void computeUdpMacTag(const uint8_t key[SESSION_KEY_LEN], const uint8_t* data, size_t len, uint8_t outTag[UDP_MAC_BYTES]) {
  uint8_t fullMac[32];
  const mbedtls_md_info_t* info = mbedtls_md_info_from_type(MBEDTLS_MD_SHA256);
  mbedtls_md_hmac(info, key, SESSION_KEY_LEN, data, len, fullMac);
  memcpy(outTag, fullMac, UDP_MAC_BYTES);
}
#else
// Self-contained RFC 2104 HMAC-SHA256 for host unit tests (matches mbedTLS & Java HmacSHA256 bit-for-bit)
namespace {
static inline uint32_t rotr32(uint32_t x, uint32_t n) { return (x >> n) | (x << (32 - n)); }
static void sha256_raw(const uint8_t* msg, size_t len, uint8_t out[32]) {
  static const uint32_t K[64] = {
    0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
    0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
    0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
    0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
    0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
    0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
    0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
    0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2
  };
  uint32_t H[8] = {
    0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,
    0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19
  };
  size_t bitLen = len * 8;
  size_t total = ((len + 9 + 63) / 64) * 64;
  uint8_t buf[256] = {0};
  memcpy(buf, msg, len);
  buf[len] = 0x80;
  for (int i = 0; i < 8; i++) buf[total - 1 - i] = static_cast<uint8_t>((bitLen >> (i * 8)) & 0xFF);
  for (size_t off = 0; off < total; off += 64) {
    uint32_t w[64];
    for (int i = 0; i < 16; i++) {
      w[i] = (uint32_t(buf[off+i*4])<<24)|(uint32_t(buf[off+i*4+1])<<16)|(uint32_t(buf[off+i*4+2])<<8)|buf[off+i*4+3];
    }
    for (int i = 16; i < 64; i++) {
      uint32_t s0 = rotr32(w[i-15],7) ^ rotr32(w[i-15],18) ^ (w[i-15]>>3);
      uint32_t s1 = rotr32(w[i-2],17) ^ rotr32(w[i-2],19) ^ (w[i-2]>>10);
      w[i] = w[i-16] + s0 + w[i-7] + s1;
    }
    uint32_t a=H[0],b=H[1],c=H[2],d=H[3],e=H[4],f=H[5],g=H[6],h=H[7];
    for (int i = 0; i < 64; i++) {
      uint32_t S1 = rotr32(e,6)^rotr32(e,11)^rotr32(e,25);
      uint32_t ch = (e&f)^((~e)&g);
      uint32_t t1 = h + S1 + ch + K[i] + w[i];
      uint32_t S0 = rotr32(a,2)^rotr32(a,13)^rotr32(a,22);
      uint32_t maj = (a&b)^(a&c)^(b&c);
      uint32_t t2 = S0 + maj;
      h=g; g=f; f=e; e=d+t1; d=c; c=b; b=a; a=t1+t2;
    }
    H[0]+=a; H[1]+=b; H[2]+=c; H[3]+=d; H[4]+=e; H[5]+=f; H[6]+=g; H[7]+=h;
  }
  for (int i = 0; i < 8; i++) {
    out[i*4]=(H[i]>>24)&0xFF; out[i*4+1]=(H[i]>>16)&0xFF; out[i*4+2]=(H[i]>>8)&0xFF; out[i*4+3]=H[i]&0xFF;
  }
}
} // namespace

void computeUdpMacTag(const uint8_t key[SESSION_KEY_LEN], const uint8_t* data, size_t len, uint8_t outTag[UDP_MAC_BYTES]) {
  uint8_t kPad[64] = {0};
  memcpy(kPad, key, SESSION_KEY_LEN);
  uint8_t inner[128] = {0};
  uint8_t outer[96] = {0};
  for (int i = 0; i < 64; i++) { inner[i] = kPad[i] ^ 0x36; outer[i] = kPad[i] ^ 0x5c; }
  memcpy(inner + 64, data, len);
  sha256_raw(inner, 64 + len, outer + 64);
  uint8_t fullMac[32];
  sha256_raw(outer, 96, fullMac);
  memcpy(outTag, fullMac, UDP_MAC_BYTES);
}
#endif

static inline float clampf(float v, float lo, float hi) {
  return (v < lo) ? lo : (v > hi ? hi : v);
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
  params_.pidKp = 0.45f;
  params_.pidKi = 1.20f;
  params_.pidKd = 0.01f;
  params_.tsmKp = 0.90f;
  params_.tsmKd = 0.05f;
  params_.tsmMaxDiffRpm = 140.0f;
  params_.gearScale[0] = 0.45f;
  params_.gearScale[1] = 0.65f;
  params_.gearScale[2] = 0.85f;
  params_.gearScale[3] = 1.00f;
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
  mode_ = (profile_ == PROFILE_MECANUM) ? MODE_MECANUM_STD : MODE_DRIFT_NORMAL;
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
  for (int i = 0; i < 4; i++) { pidInteg_[i] = 0.0f; pidPrevErr_[i] = 0.0f; }
  prevYawErr_ = 0.0f;
  slipEstDeg_ = 0.0f;
  // tempSensorPresent_ intentionally survives reset(): it models fitted
  // hardware, not a latched fault.
}

void MotionSafetyEngine::setProfile(TireProfile prof) {
  if (prof > PROFILE_DRIFT) return;
  StateLock guard(*this);
  if (state_ == STATE_LOCKED || state_ == STATE_FAULT_LATCHED) {
    profile_ = prof;
    mode_ = (prof == PROFILE_MECANUM) ? MODE_MECANUM_STD : MODE_DRIFT_NORMAL;
    prevYawErr_ = 0.0f;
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
  for (int i = 0; i < 4; i++) { pidInteg_[i] = 0.0f; pidPrevErr_[i] = 0.0f; }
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

  // 3. Profile switch allowed ONLY when Q1 is OFF (LOCKED or FAULT_LATCHED).
  if (state_ == STATE_LOCKED || state_ == STATE_FAULT_LATCHED) {
    if (pkt.profile <= PROFILE_DRIFT) {
      const TireProfile newProfile = static_cast<TireProfile>(pkt.profile);
      if (newProfile != profile_) {
        profile_ = newProfile;
        prevYawErr_ = 0.0f;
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
      for (int i = 0; i < 4; i++) { pidInteg_[i] = 0.0f; pidPrevErr_[i] = 0.0f; }
      prevYawErr_ = 0.0f;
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
    const DriveSubMode newMode = (pkt.mode == MODE_DRIFT_FORZA) ? MODE_DRIFT_FORZA
                                                                : MODE_DRIFT_NORMAL;
    const uint8_t newGear = (pkt.gear >= 1 && pkt.gear <= 4) ? pkt.gear : 2;
    if (newMode != mode_ || newGear != gear_) prevYawErr_ = 0.0f; // no D-kick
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

  // ---- Rollover hard protection (valid only while the IMU is online) ----
  // Includes SOFT_BRAKE: a car that keeps tilting during the jitter window must
  // still cut Q1 instead of waiting for the lease to come back.
  if (imuOk && fabsf(tiltDeg) > ROLLOVER_DEG &&
      (state_ == STATE_ARMED || state_ == STATE_SOFT_BRAKE)) {
    triggerFaultLocked(FAULT_ROLLOVER);
  }

  // ---- Two-stage UDP network-jitter watchdog ----
  if (state_ == STATE_ARMED || state_ == STATE_SOFT_BRAKE) {
    const uint32_t pktElapsed = !hasPkt_ ? UDP_HARD_LOCK_MS
                                         : ((nowMs >= lastPktMs_) ? (nowMs - lastPktMs_) : 0u);
    if (pktElapsed >= UDP_HARD_LOCK_MS) {
      triggerFaultLocked(FAULT_UDP_TIMEOUT);
    } else if (pktElapsed >= UDP_SOFT_BRAKE_MS) {
      state_ = STATE_SOFT_BRAKE;
      activeMacroId_ = 0;
      handbrakeActive_ = false;
    }
  }

  if (state_ == STATE_LOCKED || state_ == STATE_FAULT_LATCHED) {
    for (int i = 0; i < 4; i++) {
      cmd.targetRpm[i] = 0.0f;
      cmd.pwmOut[i] = 0;
      cmd.bridgeMode[i] = BRIDGE_COAST;
    }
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
    for (int i = 0; i < 4; i++) {
      tgt[i] = (fabsf(measRpm[i]) > 30.0f) ? (measRpm[i] * 0.45f) : 0.0f;
    }
  } else {
    float maxRpm = MOTOR_MAX_RPM_NOM;
    if (faultMask_ & FAULT_LOW_VBAT) maxRpm *= 0.55f;
    if (!imuOk) maxRpm *= 0.60f; // Degraded speed cap when IMU is offline
    if (!inaOk) maxRpm *= 0.50f; // Current-blind protection when INA226 is offline

    if (activeMacroId_ != 0) {
      if (macroStartYawDeg_ > 1e8f) macroStartYawDeg_ = yawEstDeg;
      const uint32_t mElapsed = (nowMs >= macroStartMs_) ? (nowMs - macroStartMs_) : 0u;
      const float yawDelta = fabsf(yawEstDeg - macroStartYawDeg_);

      // v2.2 Closed-loop Macro Engine (macroId 1..8)
      if (profile_ == PROFILE_MECANUM) {
        switch (activeMacroId_) {
          case 1: { // 360-deg CCW spin
            if ((imuOk && yawDelta >= 358.0f) || mElapsed >= 2400u) {
              activeMacroId_ = 0;
            } else {
              const float spin = maxRpm * 0.55f;
              tgt[0] = -spin; tgt[1] = +spin; tgt[2] = -spin; tgt[3] = +spin;
            }
            break;
          }
          case 2: { // 90-deg left turn
            if ((imuOk && yawDelta >= 88.0f) || mElapsed >= 1200u) {
              activeMacroId_ = 0;
            } else {
              const float spin = maxRpm * 0.45f;
              tgt[0] = -spin; tgt[1] = +spin; tgt[2] = -spin; tgt[3] = +spin;
            }
            break;
          }
          case 3: { // 180-deg U-turn
            if ((imuOk && yawDelta >= 178.0f) || mElapsed >= 1600u) {
              activeMacroId_ = 0;
            } else {
              const float spin = maxRpm * 0.50f;
              tgt[0] = -spin; tgt[1] = +spin; tgt[2] = -spin; tgt[3] = +spin;
            }
            break;
          }
          case 4: { // Figure-8 demo (3.2s alternating arcs)
            if (mElapsed >= 3200u) {
              activeMacroId_ = 0;
            } else {
              const float dir = (mElapsed < 1600u) ? 1.0f : -1.0f;
              const float fwd = maxRpm * 0.48f;
              const float yaw = maxRpm * 0.28f * dir;
              tgt[0] = fwd - yaw; tgt[1] = fwd + yaw;
              tgt[2] = fwd - yaw; tgt[3] = fwd + yaw;
            }
            break;
          }
          default:
            activeMacroId_ = 0;
            break;
        }
      } else {
        switch (activeMacroId_) {
          case 5: { // Drift Donut (2.5s)
            if (mElapsed >= 2500u) {
              activeMacroId_ = 0;
            } else {
              tgt[0] = maxRpm * 0.30f; tgt[1] = maxRpm * 0.58f;
              tgt[2] = maxRpm * 0.22f; tgt[3] = maxRpm * 0.85f;
            }
            break;
          }
          case 6: { // 180-deg J-Turn (1.5s)
            if (mElapsed >= 1500u) {
              activeMacroId_ = 0;
            } else if (mElapsed < HANDBRAKE_LOCK_MS) {
              useRearBrake = true;
              tgt[0] = maxRpm * 0.30f; tgt[1] = maxRpm * 0.55f;
            } else {
              tgt[0] = -maxRpm * 0.30f; tgt[1] = +maxRpm * 0.60f;
              tgt[2] = -maxRpm * 0.55f; tgt[3] = +maxRpm * 0.78f;
            }
            break;
          }
          case 7: { // Launch Control (0.8s preheat hold + 1.2s full throttle)
            if (mElapsed >= 2000u) {
              activeMacroId_ = 0;
            } else if (mElapsed < 800u) {
              useAllBrake = true;
            } else {
              tgt[0] = maxRpm; tgt[1] = maxRpm; tgt[2] = maxRpm; tgt[3] = maxRpm;
            }
            break;
          }
          case 8: { // Continuous Slalom Drift (3.0s)
            if (mElapsed >= 3000u) {
              activeMacroId_ = 0;
            } else {
              const float dir = (((mElapsed / 750u) & 1u) == 0u) ? 1.0f : -1.0f;
              const float fwd = maxRpm * 0.72f;
              const float diff = maxRpm * 0.32f * dir;
              tgt[0] = clampf(fwd - diff * 0.6f, -maxRpm, maxRpm);
              tgt[1] = clampf(fwd + diff * 0.6f, -maxRpm, maxRpm);
              tgt[2] = clampf(fwd - diff * 1.1f, -maxRpm, maxRpm);
              tgt[3] = clampf(fwd + diff * 1.1f, -maxRpm, maxRpm);
            }
            break;
          }
          default:
            activeMacroId_ = 0;
            break;
        }
      }
    } else {
      float thr = clampf(lastPkt_.throttle / 1000.0f, -1.0f, 1.0f);
      const float brk = clampf(lastPkt_.brake / 1000.0f, 0.0f, 1.0f);
      const float str = clampf(lastPkt_.steer / 1000.0f, -1.0f, 1.0f); // + = left (CCW)
      // Strafe is hard-disabled outside the mecanum profile.
      const float stf = (profile_ == PROFILE_MECANUM)
                            ? clampf(lastPkt_.strafe / 1000.0f, -1.0f, 1.0f)
                            : 0.0f;

      // Priority rule: brake > 50 overrides BOTH forward throttle AND reverse.
      if (lastPkt_.brake > 50) {
        thr = 0.0f;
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
            for (int i = 0; i < 4; i++) tgt[i] = measRpm[i] * 0.35f;
          } else {
            const float gScale = params_.gearScale[(gear_ >= 1 && gear_ <= 4) ? (gear_ - 1) : 1];
            const float baseRpm = thr * maxRpm * gScale;
            // Gear speed limit also bounds the Forza "front follows" term so
            // G1..G4 stays an absolute longitudinal cap.
            const float gearCap = maxRpm * gScale;

            const float speedFrac = clampf(fabsf(vEstMs) / 1.38f, 0.0f, 1.0f);
            const float wMaxDps = 220.0f - 90.0f * speedFrac;
            const float omegaTarget = wMaxDps * str;

            // TSM yaw-rate closed loop (automatically disabled if IMU offline).
            const float tsmScale = imuOk ? clampf(lastPkt_.tsmGain / 100.0f, 0.0f, 1.0f) : 0.0f;
            const float errYaw = omegaTarget - yawRateDps;
            const float dErrYaw = (dtSec > 0.001f) ? (errYaw - prevYawErr_) / dtSec : 0.0f;
            prevYawErr_ = errYaw;
            const float tsmDiff =
                clampf(tsmScale * (params_.tsmKp * errYaw + params_.tsmKd * dErrYaw),
                       -params_.tsmMaxDiffRpm, params_.tsmMaxDiffRpm);

            slipEstDeg_ = imuOk ? clampf((omegaTarget - yawRateDps) * 0.18f, -60.0f, 60.0f)
                                : 0.0f;

            if (mode_ == MODE_DRIFT_FORZA) {
              const float frontBase = clampf(avgFwdRpm + thr * 60.0f, -gearCap, gearCap);
              const float rearBase  = clampf(baseRpm * 1.18f, -gearCap, gearCap);
              const float steerDiff = str * maxRpm * 0.35f + tsmDiff;
              tgt[0] = clampf(frontBase - steerDiff * 0.55f, -maxRpm, maxRpm);
              tgt[1] = clampf(frontBase + steerDiff * 0.55f, -maxRpm, maxRpm);
              tgt[2] = clampf(rearBase  - steerDiff * 1.10f, -maxRpm, maxRpm);
              tgt[3] = clampf(rearBase  + steerDiff * 1.10f, -maxRpm, maxRpm);
            } else {
              const float steerDiff = str * maxRpm * 0.40f + tsmDiff;
              tgt[0] = clampf(baseRpm - steerDiff, -maxRpm, maxRpm);
              tgt[1] = clampf(baseRpm + steerDiff, -maxRpm, maxRpm);
              tgt[2] = clampf(baseRpm - steerDiff * 0.85f, -maxRpm, maxRpm);
              tgt[3] = clampf(baseRpm + steerDiff * 0.85f, -maxRpm, maxRpm);
            }

            // Handbrake rear AT8236 dynamic-brake short lock (160 ms capped) in
            // BOTH Normal & Forza drift.  A held flag yields exactly one pulse;
            // the flag must be released before a second pulse can start.
            const bool hb = (lastPkt_.flags & FLAG_HANDBRAKE) != 0;
            if (hb && !handbrakeActive_) {
              handbrakeActive_ = true;
              handbrakeStartMs_ = nowMs;
            } else if (!hb) {
              handbrakeActive_ = false;
            }
            if (handbrakeActive_ && (nowMs - handbrakeStartMs_ <= HANDBRAKE_LOCK_MS)) {
              useRearBrake = true;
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
  for (int i = 0; i < 4; i++) {
    cmd.targetRpm[i] = tgt[i];
    if ((useAllBrake && fabsf(measRpm[i]) > 25.0f) || (useRearBrake && i >= 2)) {
      cmd.pwmOut[i] = 0;
      cmd.bridgeMode[i] = BRIDGE_BRAKE; // IN1=HIGH, IN2=HIGH (AT8236 dynamic brake)
      pidInteg_[i] = 0.0f;
      continue;
    }
    if (fabsf(tgt[i]) < 5.0f && (!softDecelActive || fabsf(measRpm[i]) <= 25.0f)) {
      cmd.pwmOut[i] = 0;
      cmd.bridgeMode[i] = BRIDGE_COAST; // IN1=LOW, IN2=LOW (smooth coast)
      pidInteg_[i] *= 0.8f;
      continue;
    }
    const float err = tgt[i] - measRpm[i];
    pidInteg_[i] = clampf(pidInteg_[i] + err * dtSec, -180.0f, 180.0f);
    const float dErr = (dtSec > 0.001f) ? (err - pidPrevErr_[i]) / dtSec : 0.0f;
    pidPrevErr_[i] = err;
    const float ff = (tgt[i] / MOTOR_MAX_RPM_NOM) * 235.0f;
    const float out = ff + params_.pidKp * err + params_.pidKi * pidInteg_[i] + params_.pidKd * dErr;
    const float pwmCap = softDecelActive ? 140.0f : 255.0f; // Bound decel current
    cmd.pwmOut[i] = static_cast<int16_t>(clampf(out, -pwmCap, pwmCap));
    cmd.bridgeMode[i] = BRIDGE_DRIVE;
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
