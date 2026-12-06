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
