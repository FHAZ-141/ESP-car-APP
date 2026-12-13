#pragma once
#include <stdint.h>
#include "car_config.h"
#include "car_state.h"

struct LightRgb {
  uint8_t r;
  uint8_t g;
  uint8_t b;
};

// ---- v2.3.2-rc7: 每灯效可调三色（App「灯光」页按灯效配色） ----
// 语义：bg = 底色/暗场，primary = 主色，secondary = 辅色/高光。
// 未自定义的灯效仍走各渲染函数里的出厂常量，默认观感与 rc6 逐像素一致。
struct LightModePalette {
  uint32_t bg        = 0x000000u;
  uint32_t primary   = 0x00D4FFu;
  uint32_t secondary = 0x000000u;
};

LightModePalette lightingGetModePalette(uint8_t mode);
void lightingSetModePalette(uint8_t mode, uint32_t bg, uint32_t primary, uint32_t secondary);
bool lightingModePaletteCustomized(uint8_t mode);
void lightingResetModePalette(uint8_t mode);
void lightingResetModePalettes();

struct LightMatrixOverlay {
  bool     enabled = false;
  uint32_t color   = 0xFFD600u;
  const char* rows[MATRIX_ROWS] = {nullptr, nullptr, nullptr, nullptr};
};

// ---- T-002: 全灯光随车辆状态统一映射（单一状态字）----
// 语义：这是「额外输入」，不是对 CarTelemetry 的替换。缺省构造（从未调用 setter）
// 等于全 false / unlockProgress=-1 / turnSignal=0 / appLinked=true，渲染完全回落旧行为：
// 各层仍从 tel / vbat / lightingComputeFrame 入参自行推导。显式置位只在对应层上追加
// 触发；安全门（LOCKED/FAULT 抑制、三类亮度硬顶）永不因覆盖层而放宽。
// 覆盖层不写 NVS、不改 uiCfg.lightMode、不改 36B 协议或 tel JSON。
struct LightStateOverlay {
  bool     fault       = false;  // STATE_FAULT_LATCHED（L7 提前返回）
  bool     locked      = false;  // STATE_LOCKED（L5b 提前返回）
  bool     lowBattery  = false;  // 低电滞回（L6）
  bool     hazard      = false;  // 双闪（turnSignal==3）
  uint8_t  turnSignal  = 0;      // 0..3；0 = 沿用 lightingComputeFrame 的 turnSignal 入参
  bool     softBrake   = false;  // STATE_SOFT_BRAKE（L4）
  bool     realBrake   = false;  // UDP brakeRaw>50（L4b）
  bool     handbrake   = false;  // FLAG_HANDBRAKE（L4b）
  bool     reverse     = false;  // 倒车 RPM 条件（L2，去抖仍在引擎内）
  bool     driftSlip   = false;  // 漂移箭阵（L1，仍受 PROFILE_DRIFT/MODE_DRIFT_FORZA 门控）
  bool     forward     = false;  // App 独有 FORWARD 态：固件无对应灯层，保留字段但不渲染
  int      unlockProgress = -1;  // -1 = 未显式提供，沿用 lightingSetUnlockProgress 的值
  bool     appLinked   = true;   // true = 未显式离线，沿用 lightingSetAppLinked 的值
};

// 每帧或状态变化时写入（主循环在调用 lightingRenderFrame 的同一任务里填）。
void lightingSetStateOverlay(const LightStateOverlay& s);

// Pure host-testable 120-LED compositor (usable both on ESP32-S3 and Linux g++ dual-env tests).
// Returns the effective mapped brightness byte (0..255) applied to FastLED.
uint8_t lightingComputeFrame(LightRgb outLeds[LED_TOTAL_COUNT],
                             const CarTelemetry& tel,
                             float dtSec,
                             uint8_t lightMode,
                             uint8_t brightness,
                             uint8_t turnSignal,
                             uint32_t customRgb = 0x00D4FFu,
                             uint8_t customPattern = 1,
                             uint8_t customSpeed = 5,
                             const LightMatrixOverlay* matrix = nullptr);

void lightingResetClock();

// v2.3.1 解锁进度层：App 在长按解锁期间以 0..100 持续下发，固件用两条底灯从后向前
// 填充显示进度；-1 = 关闭。2s 没有新值自动关闭（满格 100 时为 800ms），
// 所以 App 崩溃/断连时不会把进度条留在车上。
void lightingSetUnlockProgress(int pct);
int  lightingGetUnlockProgress();

// v2.3.2-rc5 锁车在线态：LOCKED 呼吸要能区分「App 还连着」与「App 已断开」。
// linked=true 保持原来的冷蓝睡眠呼吸；false 换成极暗暖橙并放慢一倍，亮度上限不变。
// 主循环每帧写入，默认 true（保持既有观感与既有主机测试断言）。
void lightingSetAppLinked(bool linked);
bool lightingGetAppLinked();

#if defined(ARDUINO) || defined(ESP_PLATFORM)
void lightingInit();
void lightingRenderFrame(const CarTelemetry& tel,
                         uint8_t lightMode,
                         uint8_t brightness,
                         uint8_t turnSignal,
                         uint32_t customRgb = 0x00D4FFu,
                         uint8_t customPattern = 1,
                         uint8_t customSpeed = 5,
                         const LightMatrixOverlay* matrix = nullptr);
#endif
