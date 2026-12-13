#pragma once
// 静止零速修正（ZUPT）：用「静止时读数≈纯零偏」这一前提，慢速估计陀螺零偏，
// 并把静止区间的角速度强制归零，避免温漂残差被持续积分成航向漂移。
//
// 2026-12-13 评审（rev-imu-zupt）指出的两个坑，本实现都规避了：
//  1) 判据必须用「未滤波」的 gzDps：原写法 |yawRateFilt| < 1.0 在静止时等价于
//     |gzDps| < 2.857，死区被放大 2.86 倍，边界 0 <-> 1.0 deg/s 抖动。
//  2) 偏置自适应必须有抗饱和回漏：偏置顶到限幅且残差反向时往回漏，否则慢起转
//     把偏置推到 5 deg/s 后会永久锁死，变成 ~5 deg/s 的航向漂移，只能人工 gyro_cal。
//
// 纯计算、无硬件依赖，供 hw_drivers.cpp 与主机单测共用。
#include <cmath>

namespace car {

struct ImuZuptState {
  float biasDps     = 0.0f;  // 当前估计的陀螺零偏（deg/s）
  float rateFiltDps = 0.0f;  // 一阶低通后的角速度（deg/s）
};

constexpr float kZuptDeadbandDps = 1.0f;    // 判定静止的死区（基于未滤波 gzDps）
constexpr float kZuptBiasGain    = 0.002f;  // 100 Hz 下 tau 约 5 s（原 0.01 -> tau 约 1 s）
constexpr float kZuptBiasLimit   = 5.0f;    // 零偏幅度上限（deg/s）
constexpr float kZuptBiasRecover = 2.0f;    // 超过此值视为「估计已经跑飞」，进入回漏
constexpr float kZuptBiasLeak    = 0.995f;  // 抗饱和回漏系数（100 Hz 下约 2 s 回落到 2 deg/s）
constexpr float kZuptRateAlpha   = 0.35f;   // 角速度低通系数

inline float zuptClampBias(float v) {
  if (v > kZuptBiasLimit) return kZuptBiasLimit;
  if (v < -kZuptBiasLimit) return -kZuptBiasLimit;
  return v;
}

// 输入：未减零偏的原始角速度 gzRawDps。
// 输出：这一帧应当用于积分的角速度（静止时为 0）。
inline float imuZuptApply(ImuZuptState& st, float gzRawDps) {
  const float gz = gzRawDps - st.biasDps;
  st.rateFiltDps += kZuptRateAlpha * (gz - st.rateFiltDps);

  if (std::fabs(gz) < kZuptDeadbandDps) {
    st.biasDps = zuptClampBias(st.biasDps + kZuptBiasGain * gz);
    st.rateFiltDps = 0.0f;
    return 0.0f;
  }

  // 偏置明显超出真实零偏量级（MPU6050 一般 < 1 deg/s），且残差与偏置反号
  // -> 说明偏置估跑了，按固定速率往回漏。若只在「贴限幅」时才漏，会卡在
  // 4.88 这类刚好低于限幅的值上再也不动（单测 [18d] 抓到的就是这个）。
  if (std::fabs(st.biasDps) > kZuptBiasRecover && (gz * st.biasDps) < 0.0f) {
    st.biasDps *= kZuptBiasLeak;
  }
  return st.rateFiltDps;
}

}  // namespace car
