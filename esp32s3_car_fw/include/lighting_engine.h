#pragma once
#include "car_state.h"

void lightingInit();
void lightingRenderFrame(const CarTelemetry& tel, uint8_t lightMode, uint8_t brightness,
                         uint8_t turnSignal, uint32_t customRgb = 0x00D4FFu,
                         uint8_t customPattern = 1, uint8_t customSpeed = 5);
