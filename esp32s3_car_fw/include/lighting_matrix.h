#pragma once
#include <stdint.h>
#include "car_config.h"
#include "lighting_engine.h"

#ifndef REAR_SERPENTINE
#define REAR_SERPENTINE 1
#endif

// Physical serpentine mapping for the 4x18 rear LED matrix (indices 48..119).
inline uint16_t rearMatrixIndex(uint8_t col, uint8_t row) {
  if (row >= MATRIX_ROWS || col >= MATRIX_COLS) return 48;
  uint8_t invRow = static_cast<uint8_t>((MATRIX_ROWS - 1) - row);
  uint16_t offset = (REAR_SERPENTINE && (invRow % 2 == 1))
      ? static_cast<uint16_t>(invRow * MATRIX_COLS + col)
      : static_cast<uint16_t>(invRow * MATRIX_COLS + (MATRIX_COLS - 1 - col));
  return static_cast<uint16_t>(48 + offset);
}

// L0.5: Render 4x18 tail pixel sign (`set_matrix`) above L0 and below L3/L4/L6/L7.
void applyTailMatrixOverlay(LightRgb leds[LED_TOTAL_COUNT], const LightMatrixOverlay& m);
