#pragma once
#include <stdint.h>
#include "car_config.h"
#include "car_state.h"

struct LightRgb {
  uint8_t r;
  uint8_t g;
  uint8_t b;
};

struct LightMatrixOverlay {
  bool     enabled = false;
  uint32_t color   = 0xFFD600u;
  const char* rows[MATRIX_ROWS] = {nullptr, nullptr, nullptr, nullptr};
};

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
