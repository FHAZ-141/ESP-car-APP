#include "street_tuning.h"

#include <cmath>
#include <cstring>

#include "car_config.h"

namespace {

// 下标 -> 成员指针。motion_control 用命名成员，协议/网页/NVS 用下标。
float StreetTuning::*const kField[ST_TUNE_COUNT] = {
    &StreetTuning::wheelbaseM,
    &StreetTuning::trackWidthM,
    &StreetTuning::maxSteerDeg,
    &StreetTuning::steerDeadband,
    &StreetTuning::steerExpo,
    &StreetTuning::servoRate,
    &StreetTuning::coastRetain,
    &StreetTuning::yawGain,
    &StreetTuning::maxYawDps,
    &StreetTuning::yawKp,
    &StreetTuning::yawKi,
    &StreetTuning::yawKd,
    &StreetTuning::yawIntegMax,
    &StreetTuning::maxDiffFrac,
    &StreetTuning::rearDiffRatio,
    &StreetTuning::hsFadeStart,
    &StreetTuning::hsFadeAmt,
    &StreetTuning::tsmGainScale,
};

// 顺序必须与 StreetTuneIndex 一致。
const StreetTuneMeta kMeta[ST_TUNE_COUNT] = {
    {"wheelbase_m", "轴距 L", "几何", 0.060f, 0.300f, 0.005f, "m", false},
    {"track_width_m", "轮距 W", "几何", 0.080f, 0.300f, 0.005f, "m", false},
    {"max_steer_deg", "最大虚拟转角", "几何", 10.0f, 45.0f, 1.0f, "°", false},
    {"steer_deadband", "转向死区", "手感", 0.005f, 0.100f, 0.005f, "", false},
    {"steer_expo", "转向柔和度", "手感", 0.0f, 0.80f, 0.05f, "", false},
    {"servo_rate", "舵机爬坡速率", "手感", 2.0f, 20.0f, 0.5f, "1/s", true},
    {"coast_retain", "滑行转速保留", "手感", 0.30f, 1.00f, 0.05f, "", false},
    {"yaw_gain", "前馈增益", "差速", 0.50f, 3.00f, 0.05f, "", false},
    {"max_yaw_dps", "期望横摆限", "差速", 60.0f, 400.0f, 10.0f, "°/s", false},
    {"yaw_kp", "偏航 Kp", "闭环", 0.0f, 4.00f, 0.05f, "", true},
    {"yaw_ki", "偏航 Ki", "闭环", 0.0f, 6.00f, 0.05f, "", true},
    {"yaw_kd", "偏航 Kd", "闭环", 0.0f, 0.200f, 0.005f, "", false},
    {"yaw_integ_max", "积分限幅", "闭环", 0.0f, 60.0f, 1.0f, "°", false},
    {"max_diff_frac", "差速上限比例", "限幅", 0.30f, 1.00f, 0.05f, "", false},
    {"rear_diff_ratio", "后轴差速比例", "限幅", 0.50f, 1.50f, 0.05f, "", false},
    {"hs_fade_start", "高速衰减起点", "限幅", 0.20f, 0.90f, 0.05f, "", false},
    {"hs_fade_amt", "高速衰减量", "限幅", 0.0f, 0.80f, 0.05f, "", false},
    {"tsm_gain_scale", "TSM 增益缩放", "限幅", 0.0f, 1.00f, 0.05f, "", false},
};

StreetTuning gTuning;

float clampi(float lo, float hi, float v) {
  if (v < lo) return lo;
  if (v > hi) return hi;
  return v;
}

}  // namespace

StreetTuning streetTuningDefaults() {
  StreetTuning t{};
  t.wheelbaseM = STREET_WHEELBASE_M;
  t.trackWidthM = STREET_TRACK_WIDTH_M;
  t.maxSteerDeg = STREET_MAX_STEER_DEG;
  t.steerDeadband = STREET_STEER_DEADBAND;
  t.steerExpo = STREET_STEER_EXPO;
  t.servoRate = STREET_SERVO_RATE;
  t.coastRetain = STREET_COAST_RETAIN;
  t.yawGain = STREET_YAW_GAIN;
  t.maxYawDps = STREET_MAX_YAW_DPS;
  t.yawKp = STREET_YAW_KP;
  t.yawKi = STREET_YAW_KI;
  t.yawKd = STREET_YAW_KD;
  t.yawIntegMax = STREET_YAW_INTEG_MAX;
  t.maxDiffFrac = STREET_MAX_DIFF_FRAC;
  t.rearDiffRatio = STREET_REAR_DIFF_RATIO;
  t.hsFadeStart = STREET_HIGH_SPEED_FADE_START;
  t.hsFadeAmt = STREET_HIGH_SPEED_FADE_AMT;
  t.tsmGainScale = STREET_TSM_GAIN_SCALE;
  return t;
}

const StreetTuning& streetTuning() { return gTuning; }

const StreetTuneMeta& streetTuningMeta(int idx) {
  if (idx < 0 || idx >= ST_TUNE_COUNT) idx = 0;
  return kMeta[idx];
}

float streetTuningByIndex(int idx) {
  if (idx < 0 || idx >= ST_TUNE_COUNT) return 0.0f;
  return gTuning.*kField[idx];
}

float streetTuningSetIndex(int idx, float value) {
  if (idx < 0 || idx >= ST_TUNE_COUNT) return 0.0f;
  const StreetTuneMeta& m = kMeta[idx];
  const float v = clampi(m.minV, m.maxV, value);
  gTuning.*kField[idx] = v;
  return v;
}

int streetTuningIndexOf(const char* key) {
  if (!key) return -1;
  for (int i = 0; i < ST_TUNE_COUNT; ++i) {
    if (strcmp(kMeta[i].key, key) == 0) return i;
  }
  return -1;
}

bool streetTuningSetKey(const char* key, float value) {
  const int idx = streetTuningIndexOf(key);
  if (idx < 0) return false;
  streetTuningSetIndex(idx, value);
  return true;
}

void streetTuningToArray(float out[ST_TUNE_COUNT]) {
  for (int i = 0; i < ST_TUNE_COUNT; ++i) out[i] = gTuning.*kField[i];
}

void streetTuningFromArray(const float in[ST_TUNE_COUNT]) {
  for (int i = 0; i < ST_TUNE_COUNT; ++i) streetTuningSetIndex(i, in[i]);
}

void streetTuningReset() { gTuning = streetTuningDefaults(); }

// 模块加载时先填默认值，netOtaInit() 再用 NVS 覆盖。
namespace {
struct StreetTuningBootstrap {
  StreetTuningBootstrap() { gTuning = streetTuningDefaults(); }
} gStreetTuningBootstrap;
}  // namespace
