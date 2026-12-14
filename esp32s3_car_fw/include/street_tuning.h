#pragma once
// 街道（Street）模式运行时可调参数 + 标定元数据。
//
// 背景：18 个 STREET_* 常量原本是编译期固定值，实车标定必须能在线改、能存 NVS、
// 能一键恢复出厂。默认值仍取自 car_config.h，未标定时行为与编译期常量完全一致。
//
// 线程模型：参数由 WS 任务写、由控制环 100 Hz 读。字段是 float，单写者在写时用
// 临界区保护（见 net_ota.cpp），读者取引用直接读——与既有的 gTel 快照同级别风险，
// 但单个 float 在 32 位 Xtensa 上不会撕裂，且最坏后果是一帧用了新旧混合值。
#include <cstddef>

// 下标用于协议与 NVS，顺序一旦发布不可变（App/网页按名字而不是下标访问，
// NVS blob 里存的就是这 18 个 float 的有序数组）。
enum StreetTuneIndex : int {
  ST_TUNE_WHEELBASE = 0,
  ST_TUNE_TRACK_WIDTH,
  ST_TUNE_MAX_STEER_DEG,
  ST_TUNE_STEER_DEADBAND,
  ST_TUNE_STEER_EXPO,
  ST_TUNE_SERVO_RATE,
  ST_TUNE_COAST_RETAIN,
  ST_TUNE_YAW_GAIN,
  ST_TUNE_MAX_YAW_DPS,
  ST_TUNE_YAW_KP,
  ST_TUNE_YAW_KI,
  ST_TUNE_YAW_KD,
  ST_TUNE_YAW_INTEG_MAX,
  ST_TUNE_MAX_DIFF_FRAC,
  ST_TUNE_REAR_DIFF_RATIO,
  ST_TUNE_HS_FADE_START,
  ST_TUNE_HS_FADE_AMT,
  ST_TUNE_TSM_GAIN_SCALE,
  ST_TUNE_COUNT
};

struct StreetTuning {
  float wheelbaseM;      // 前后轴距 (m)
  float trackWidthM;     // 左右轮中心距 (m)
  float maxSteerDeg;     // 虚拟前轮最大转角 (deg)
  float steerDeadband;   // 摇杆中位死区 (0..1)
  float steerExpo;       // 转向柔和指数混合系数 (0..1)
  float servoRate;       // 虚拟舵机满行程爬坡速率 (1/s)
  float coastRetain;     // 带速滑行时纵向转速保留系数
  float yawGain;         // 阿克曼差速前馈增益
  float maxYawDps;       // 期望横摆角速度硬限 (deg/s)
  float yawKp;           // 偏航角速度闭环 Kp (RPM per deg/s)
  float yawKi;           // 偏航积分增益
  float yawKd;           // 偏航微分阻尼
  float yawIntegMax;     // 偏航积分限幅 (deg)
  float maxDiffFrac;     // 差速上限占纵向基准比例
  float rearDiffRatio;   // 前后轴差速比例
  float hsFadeStart;     // 高速转角衰减起点 (speedFrac)
  float hsFadeAmt;       // 极速段转角最大衰减比例
  float tsmGainScale;    // 街道模式下 TSM 增益缩放（0 = 关）
};

struct StreetTuneMeta {
  const char* key;    // 协议/NVS 用的稳定键名
  const char* label;  // 网页显示名
  const char* group;  // 网页分组
  float minV;
  float maxV;
  float step;
  const char* unit;
  bool primary;       // 首选旋钮（网页高亮）
};

// 出厂默认（= car_config.h 当前常量）
StreetTuning streetTuningDefaults();
// 当前生效值（只读引用，控制环每帧读）
const StreetTuning& streetTuning();
// 按下标写入并 clamp 到元数据范围；返回实际落盘的值
float streetTuningSetIndex(int idx, float value);
// 按键名写入（找不到返回 false）
bool streetTuningSetKey(const char* key, float value);
// 按名字查下标（找不到返回 -1）
int streetTuningIndexOf(const char* key);
// 恢复出厂（只改 RAM，不动 NVS）
void streetTuningReset();
float streetTuningByIndex(int idx);
void streetTuningToArray(float out[ST_TUNE_COUNT]);
// 用数组覆盖（逐项 clamp）；用于 NVS 载入
void streetTuningFromArray(const float in[ST_TUNE_COUNT]);
const StreetTuneMeta& streetTuningMeta(int idx);
