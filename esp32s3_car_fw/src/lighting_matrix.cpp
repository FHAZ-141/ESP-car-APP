#include "lighting_matrix.h"

void applyTailMatrixOverlay(LightRgb leds[LED_TOTAL_COUNT], const LightMatrixOverlay& m) {
  if (!m.enabled) return;
  const LightRgb onCol{
      static_cast<uint8_t>((m.color >> 16) & 0xFFu),
      static_cast<uint8_t>((m.color >> 8) & 0xFFu),
      static_cast<uint8_t>(m.color & 0xFFu)
  };
  const LightRgb offCol{0, 0, 0};
  for (uint8_t r = 0; r < MATRIX_ROWS; r++) {
    const char* rowStr = m.rows[r];
    for (uint8_t c = 0; c < MATRIX_COLS; c++) {
      bool lit = (rowStr != nullptr && rowStr[c] == '1');
      leds[rearMatrixIndex(c, r)] = lit ? onCol : offCol;
    }
  }
}
