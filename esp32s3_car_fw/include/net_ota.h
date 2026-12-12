#pragma once
#include <stdint.h>
#include "car_config.h"
#include "car_state.h"

struct TailMatrixConfig {
  bool     enabled = false;
  uint32_t color   = 0xFFD600u;
  char     rows[MATRIX_ROWS][MATRIX_COLS + 1] = {
      "000000000000000000",
      "000000000000000000",
      "000000000000000000",
      "000000000000000000"
  };
};

struct NetRuntimeConfig {
  uint8_t          lightMode;       // 0..11
  uint8_t          lightBrightness; // 0..255
  uint8_t          turnSignal;      // 0=off, 1=left, 2=right, 3=hazard
  uint8_t          fanDutyPct;      // 0..100 manual fan PWM
  uint32_t         lightColor;      // 0xRRGGBB custom color (mode=4)
  uint8_t          lightPattern;    // 0=solid, 1=breath, 2=chase, 3=rainbow
  uint8_t          lightSpeed;      // 1..10 animation speed
  TailMatrixConfig matrix;          // v2.2 4x18 tail pixel sign
};

void netOtaInit(MotionSafetyEngine* engine, CarTelemetry* sharedTel, portMUX_TYPE* telMux);
void netOtaLoop();
NetRuntimeConfig netGetUiConfig();
bool netIsApStarted();
// v2.3.2-rc5：是否还有 App 的 WS 连接（锁车呼吸换色用；不区分认证/租约）
bool netHasWsClient();
// v2.3.1：驾驶模式 → 灯效绑定（游标 / 自动套用 / 只读查询）
void netOtaNoteActiveMode(uint8_t driveMode);
void netOtaApplyModeLight(uint8_t driveMode);
void netOtaGetModeLightBindings(int8_t out[8]);
