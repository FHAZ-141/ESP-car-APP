#pragma once
#include <stdint.h>
#include "car_state.h"

struct NetRuntimeConfig {
  uint8_t  lightMode;       // 0..3 presets, 4=custom
  uint8_t  lightBrightness;
  uint8_t  turnSignal;      // 0=off, 1=left, 2=right, 3=hazard
  uint8_t  fanDutyPct;      // 0..100 App manual fan PWM
  uint32_t lightColor;      // 0xRRGGBB custom color (mode=4)
  uint8_t  lightPattern;    // 0=solid, 1=breath, 2=chase, 3=rainbow
  uint8_t  lightSpeed;      // 1..10 animation speed
};

void netOtaInit(MotionSafetyEngine* engine, CarTelemetry* sharedTel, portMUX_TYPE* telMux);
void netOtaLoop();
NetRuntimeConfig netGetUiConfig();
bool netIsApStarted();
