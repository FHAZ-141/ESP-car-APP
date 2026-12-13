#pragma once
#include <stdint.h>
#include "car_protocol.h"

// ============================================================================
//  MotionSafetyEngine - cross-core concurrency contract (v2.4)
// ----------------------------------------------------------------------------
//  Core 0 (net/WS task)   : onValidUdpPacket(), triggerFault(), setProfile()
//  Core 1 (100 Hz task)   : stepControl()
//  Core 0 (telemetry/LED) : all const getters + snapshot()
//
//  Every public method takes an internal lock (FreeRTOS critical section on the
//  target, a std::atomic_flag spinlock on the host unit-test build).  Callers
//  therefore do NOT need to wrap engine calls in their own
//  portENTER_CRITICAL(&gTelMux) section.  The engine lock is a leaf lock: it
//  never calls back into caller-owned locks, so nesting it inside the global
//  gTelMux section (as net_ota.cpp already does around onValidUdpPacket) is
//  safe and cannot deadlock (lock order is always gTelMux -> engine lock).
//
//  Rules:
//    - stepControl() must be called from exactly ONE task (Core 1).
//    - No public method may be called from an ISR.
//    - When several fields must agree with each other (state + profile + mode +
//      gear + faultMask ...), use snapshot() instead of N separate getters.
// ============================================================================

// The lock selection MUST be identical in every translation unit, otherwise the
// class layout (and therefore sizeof/offsets) would differ between net_ota.cpp
// (which includes this header before Arduino.h) and main.cpp.  Use compiler /
// SDK globals only - never a macro that depends on include order.
#if defined(__xtensa__) || defined(ESP_PLATFORM) || defined(ARDUINO) || defined(ESP32)
  #include <freertos/FreeRTOS.h>
  #include <freertos/portmacro.h>
  #define CAR_STATE_USE_FREERTOS_LOCK 1
#else
  #include <atomic>
  #define CAR_STATE_USE_FREERTOS_LOCK 0
#endif

enum SafetyState : uint8_t {
  STATE_LOCKED        = 0, // Boot default: Q1 OFF, driver inputs Hi-Z
  STATE_ARMED         = 1, // Q1 ON, active closed-loop driving
  STATE_SOFT_BRAKE    = 2, // Brief UDP network jitter (200ms..1500ms): controlled ramp-down
  STATE_FAULT_LATCHED = 3  // E-STOP / Lease Lost / 1.5s timeout / Rollover: Q1 OFF, requires explicit unlock
};

enum FaultBits : uint16_t {
  FAULT_NONE         = 0,
  FAULT_ESTOP        = (1u << 0),
  FAULT_UDP_TIMEOUT  = (1u << 1),
  FAULT_ROLLOVER     = (1u << 2),
  FAULT_LOW_VBAT     = (1u << 3),
  FAULT_INA_SAT      = (1u << 4),
  FAULT_IMU_OFFLINE  = (1u << 5), // Degrades TSM=0, Headless=OFF, 60% speed cap
  FAULT_TEMP_OFFLINE = (1u << 6), // Optional DS18B20: informational only, never latches Q1
  FAULT_INA_OFFLINE  = (1u << 7), // Current-blind protection: 50% speed cap
  FAULT_LEASE_LOST   = (1u << 8), // Explicit control authority loss (bg/gamepad disconnect/freeze) -> hard latch
  FAULT_ENCODER_STALL = (1u << 9) // Per-wheel encoder missing/stall guard (non-latching, cuts affected wheel)
};

// Faults that force STATE_FAULT_LATCHED and therefore need an explicit
// zero-input rising-edge FLAG_UNLOCK_REQ before Q1 may be re-energised.
constexpr uint16_t FAULT_LATCH_MASK =
    FAULT_ESTOP | FAULT_UDP_TIMEOUT | FAULT_ROLLOVER | FAULT_LEASE_LOST;

enum MotorBridgeMode : uint8_t {
  BRIDGE_COAST = 0, // IN1=LOW,  IN2=LOW  (freewheel)
  BRIDGE_DRIVE = 1, // 20kHz PWM drive
  BRIDGE_BRAKE = 2  // IN1=HIGH, IN2=HIGH (AT8236 dynamic brake)
};

struct MotorCommand {
  float           targetRpm[4];
  int16_t         pwmOut[4];
  MotorBridgeMode bridgeMode[4];
};

// [T-013] 参数唯一真源：这里的默认值就是上车生效值。
// 历史问题：构造函数曾另外写死一套（0.45/1.20/0.01、gearScale 0.45..1.00），
// 而 setParams() 全仓没有任何调用点，导致本结构里的 0.52/0.18/0.015、
// gearScale 0.35..1.00 以及 App 的 GEAR_SPEED_RATIOS 全部是「看着有、实际不生效」。
// 现在构造函数改为 setParams(ControlParams{})，调参只改这里；
// 主机单测 [19] 会锁住这组数值，分叉即失败。
struct ControlParams {
  float pidKp = 0.45f;
  float pidKi = 1.20f;
  float pidKd = 0.01f;
  float tsmKp = 0.90f;
  float tsmKd = 0.05f;
  float tsmMaxDiffRpm = 140.0f;
  float gearScale[4] = {0.45f, 0.65f, 0.85f, 1.00f};
};

struct CarTelemetry {
  SafetyState safetyState = STATE_LOCKED;
  TireProfile activeProfile = PROFILE_MECANUM;
  DriveSubMode activeMode = MODE_MECANUM_STD;
  uint8_t  activeGear = 2;
  uint8_t  activePivot = PIVOT_CENTER;
  uint8_t  torqueBiasFrontPct = 50; // v2.2: 0..100 (default 50 = 50:50)
  uint8_t  activeMacroId = 0;       // v2.2: 0=none, 1..8=active macro
  bool     matrixEnabled = false;   // v2.2: 4x18 tail pixel sign active
  // v2.3.0 (批次 7): 真实踏板 / 手刹的只读镜像，供灯效 L4b 使用。
  // 只是把已经解析进 lastPkt_ 的字段搬出来，不新增/不修改 36 字节 UDP 布局，
  // 控制与故障判断仍走 lastPkt_ 自身（灯效不得反写任何控制量）。
  uint16_t brakeRaw = 0;            // UDP brake 原始值 0..1000（>50 视为真刹车踩下）
  bool     handbrakeOn = false;     // UDP FLAG_HANDBRAKE
  bool     q1CmdOn = false;
  float    vbatV = 0.0f;
  float    currA = 0.0f;
  bool     currSat = false;
  float    pwrW = 0.0f;
  float    tempC = 25.0f;
  uint8_t  fanDutyPct = 0;
  uint8_t  fanLevel = 0;
  float    yawRateDps = 0.0f;
  float    yawEstDeg = 0.0f;
  float    slipEstDeg = 0.0f;
  float    tiltDeg = 0.0f;
  float    wheelRpm[4] = {0, 0, 0, 0};
  int32_t  encCounts[4] = {0, 0, 0, 0};
  uint32_t localLatencyUs = 0;
  uint16_t faultMask = FAULT_NONE;
  bool     imuOk = false;
  bool     inaOk = false;
  bool     tempOk = false;
};

class MotionSafetyEngine {
public:
  MotionSafetyEngine();

  // ---- lifecycle / configuration (safe from any task) ----
  void reset();
  void setProfile(TireProfile prof);
  void setParams(const ControlParams& p);
  ControlParams getParams() const;

  // Temperature supervision is OPT-IN.  v2.4 hardware drops the DS18B20, so the
  // default (absent) guarantees FAULT_TEMP_OFFLINE is never raised, no matter
  // what tempOk the caller reports.  A build that really fits a DS18B20 must
  // call setTempSensorPresent(true) once after probing the 1-Wire bus.
  void setTempSensorPresent(bool present);
  bool isTempSensorPresent() const;

  // v2.2 extensions (thread-safe, callable from Core 0 WS handler)
  void setTorqueBias(uint8_t frontPct);
  uint8_t getTorqueBias() const;
  void zeroHeadlessHeading(float currentYawDeg);
  float getHeadlessYawOffset() const;

  // ---- Core 0: packet ingest (locks internally) ----
  void onValidUdpPacket(const UdpDrivePacket& pkt, uint32_t nowMs);
  void triggerFault(uint16_t faultBit);

  // ---- Core 1: 100 Hz control step (single owner task) ----
  MotorCommand stepControl(uint32_t nowMs, float dtSec,
                           const float measRpm[4],
                           float yawRateDps, float yawEstDeg,
                           float tiltDeg, float vbatV, bool currSat,
                           bool imuOk = true, bool tempOk = true, bool inaOk = true);

  // ---- coherent multi-field snapshot (one lock acquisition) ----
  struct Snapshot {
    SafetyState state;
    TireProfile profile;
    DriveSubMode mode;
    uint8_t  gear;
    uint8_t  pivot;
    uint16_t faultMask;
    bool     q1On;
    bool     hasPkt;
    uint32_t lastPktAgeMs;   // 0xFFFFFFFF when no packet has ever arrived
    uint16_t lastPktSeq;
    uint8_t  activeMacroId;
    uint8_t  torqueBiasFrontPct;
    float    slipEstDeg;
    bool     tempSensorPresent;
    // v2.3.0 (批次 7): 灯效 L4b 只读输入（见 CarTelemetry 同名注释）
    uint16_t brakeRaw;
    bool     handbrakeOn;
  };
  Snapshot snapshot(uint32_t nowMs) const;

  // ---- simple getters (each locks internally) ----
  SafetyState getSafetyState() const;
  TireProfile getProfile() const;
  DriveSubMode getMode() const;
  uint8_t getGear() const;
  uint8_t getPivot() const;
  uint8_t getPivotCenter() const;
  uint16_t getFaultMask() const;
  bool getQ1Cmd() const;
  bool isQ1CommandedOn() const;
  float getSlipEstDeg() const;
  uint8_t getActiveMacroId() const;

private:
  // RAII guard for the internal state lock.
  struct StateLock {
    const MotionSafetyEngine& eng;
    explicit StateLock(const MotionSafetyEngine& e) : eng(e) { eng.lockState(); }
    ~StateLock() { eng.unlockState(); }
    StateLock(const StateLock&) = delete;
    StateLock& operator=(const StateLock&) = delete;
  };

  void lockState() const;
  void unlockState() const;

  // Body implementations; caller must already hold the state lock.
  void resetLocked();
  void resetDriftControllersLocked();
  void triggerFaultLocked(uint16_t faultBit);
  void onValidUdpPacketLocked(const UdpDrivePacket& pkt, uint32_t nowMs);
  MotorCommand stepControlLocked(uint32_t nowMs, float dtSec,
                                 const float measRpm[4],
                                 float yawRateDps, float yawEstDeg,
                                 float tiltDeg, float vbatV, bool currSat,
                                 bool imuOk, bool tempOk, bool inaOk);

  bool areInputsZero(const UdpDrivePacket& pkt) const;

  ControlParams params_;
  SafetyState state_ = STATE_LOCKED;
  TireProfile profile_ = PROFILE_DRIFT;
  DriveSubMode mode_ = MODE_DRIFT_STREET;
  uint8_t gear_ = 2;
  uint8_t pivot_ = PIVOT_CENTER;
  uint16_t faultMask_ = FAULT_NONE;

  bool hasPkt_ = false;
  uint32_t lastPktMs_ = 0;
  // [D-005(B)] UDP 连续两个 1.5s 窗口都没有新包才锁存 FAULT_UDP_TIMEOUT；
  // 单次抖动（截图卡顿、息屏）只走 200ms 软刹，不再直接整机故障。
  uint8_t  udpHardWindows_ = 0;
  uint32_t udpHardWindowIdx_ = 0;
  UdpDrivePacket lastPkt_{};
  bool prevUnlockBit_ = false;

  uint8_t lastMacroSeq_ = 0;
  uint8_t activeMacroId_ = 0;
  uint32_t macroStartMs_ = 0;
  float macroStartYawDeg_ = 0.0f;

  uint8_t torqueBiasFrontPct_ = 50; // 0..100 (default 50 = 50:50)
  float headlessYawOffsetDeg_ = 0.0f;

  bool handbrakeActive_ = false;
  uint32_t handbrakeStartMs_ = 0;

  bool rolloverTiming_ = false;
  uint32_t rolloverExceedStartMs_ = 0;

  bool tempSensorPresent_ = false; // v2.4: no DS18B20 fitted by default

  float pidInteg_[4] = {0, 0, 0, 0};
  float pidPrevErr_[4] = {0, 0, 0, 0};
  uint32_t stictionRampMs_[4] = {0, 0, 0, 0};
  uint32_t encZeroMs_[4] = {0, 0, 0, 0};
  bool encFaultLatched_[4] = {false, false, false, false};
  // v2.3.1：失步锁存后的自动重试窗口（PWM 归零时编码器永远不可能恢复，
  // 只靠摇杆回中复位会让轮子一直死着，见 motion_control.cpp 的 latch 分支）。
  bool     encHardLatch_[4] = {false, false, false, false}; // 重试预算耗尽，等摇杆回中才解除
  uint32_t encRetryCooldownMs_[4] = {0, 0, 0, 0};
  uint8_t encRetryCount_[4] = {0, 0, 0, 0};
  float prevYawErr_ = 0.0f;
  float slipEstDeg_ = 0.0f;

  // Street 仿舵机内部状态（虚拟舵机转角 + 偏航闭环积分器）
  float streetSteerFilt_ = 0.0f;
  float streetYawInteg_ = 0.0f;
  // AVCS（复用 MODE_DRIFT_FORZA=3 槽位）航向锁角内部状态
  bool  avcsTargetInit_ = false;
  bool  avcsWasSteering_ = false;
  float avcsTargetYawDeg_ = 0.0f;

#if CAR_STATE_USE_FREERTOS_LOCK
  mutable portMUX_TYPE mux_ = portMUX_INITIALIZER_UNLOCKED;
#else
  mutable std::atomic_flag mux_ = ATOMIC_FLAG_INIT;
#endif
};
