#include "lighting_engine.h"
#include "lighting_matrix.h"
#include "car_config.h"
#include <math.h>
#include <string.h>

#if defined(ARDUINO) || defined(ESP_PLATFORM)
#include <Arduino.h>
#include <FastLED.h>
#endif

// ============================================================================
//  ESP32-S3 4WD RC Lighting Engine v2.2 (Host-Testable + 8-Layer Compositor)
//
//  Base modes (L0) — v2.3.0 三套驾驶推荐主题（批次 7）:
//    0 = 街车穹光 (Street Dome)         - 普通/街车默认：冷白→浅青慢 DRL，约 0.22 Hz 浅呼吸
//    1 = 星轨流光 (Star-Trail Comet)    - 漂移正常默认：青→品红分区彗星，静止时退化成微星点
//    2 = 夜雨烈焰 (Night-Rain Flame)    - Forza 默认：紫→橙热浪，后中心热核 + 外扩
//    3 = 警灯双闪 (Police Strobe)
//    4 = 自定义   (Custom RGB/Pattern/Speed)
//    5 = 赛博脉冲 (Cyber Pulse)         - Mecanum Headless default
//    6 = 极光波浪 (Aurora Wave)         - Dual-wave interference
//    7 = 赛道遥测 (Track Telemetry)     - Live RPM / Yaw / Slip visualizer
//  注意：3..7 仍完整保留在抽屉里，不再当作三套驾驶模式的"推荐"入口。
//
//  v2.2 Extension:
//    Tail 4x18 Pixel Sign (`set_matrix`) renders above L0 and below L3/L4/L6/L7
//
//  Strict State-Condition Priority (L0 -> L7):
//    L0: Base mode (0..7)
//    L0.5: Tail 4x18 pixel sign (`set_matrix`, when enabled)
//    L1: Forza Drift Slip Chevrons (ARMED + DRIFT_FORZA + |yaw|>25 or |slip|>8)
//    L2: Reverse Lamps (ARMED + debounced mean wheelRpm < -20 for >= 100ms)
//    L4b: Real pedal brake (ARMED + UDP brake > 50) / handbrake (ARMED + FLAG_HANDBRAKE)
//         - rear red (pedal) and mid-lower amber pulse (handbrake), both yield L3 outer 4 cols
//    L4: Brake Override (SOFT_BRAKE = network jitter ramp-down; yields outer 4 cols to L3)
//    L3: Turn Signal / Hazard Amber Flow (outer 4 cols rear + outer 4 front)
//    L5: Locked Guard (LOCKED suppresses motion-only L1/L2/L4/L4b)
//    L5b: Locked Ambient (LOCKED renders only the 0.25 Hz dim cool-blue breath below,
//         keeps L3/L6 on top, and clamps the returned brightness to <= 45/255)
//    L6: Low-Battery Corner Warning (1.0V < vbat < 10.2V w/ 10.6V hysteresis)
//    L7: Fault Latched / E-Stop Strobe (STATE_FAULT_LATCHED overrides all 120 LEDs)
//  v2.3.0 (批次 7): L4b 只读 CarTelemetry.brakeRaw / handbrakeOn（由 lastPkt_ 镜像而来，
//  不改 36 字节 UDP 布局）；安全覆盖层（L4b/L3/L6/L7/L5b）一律不写 NVS。
// ============================================================================

namespace {
constexpr float TWO_PI_F = 6.2831853f;

struct LightingClockState {
  uint32_t lastFrameUs = 0;
  float breath         = 0.0f;
  float domeFlow1      = 0.0f;
  float domeFlow2      = 0.5f;
  float starFlow       = 0.0f;
  float starHue        = 0.0f;
  float flameRise      = 0.0f;
  float flameHeat      = 0.0f;
  float strobe         = 0.0f;
  float custom         = 0.0f;
  float cyberScan      = 0.0f;
  float cyberUnder     = 0.0f;
  float aurora1        = 0.0f;
  float aurora2        = 0.0f;
  float telemetryShift = 0.0f;
  float pixelPhase    = 0.0f;  // Mode 8:  参量像素
  float rainPhase     = 0.0f;  // Mode 9:  矩阵微雨
  float scannerPhase  = 0.0f;  // Mode 10: 骑士扫描
  float gforcePhase   = 0.0f;  // Mode 11: 离心光翼
  float chevron        = 0.0f;
  float turnBlink      = 0.0f;
  float turnFlow       = 0.0f;
  float hbPulse        = 0.0f;   // v2.3.0 L4b: handbrake amber pulse phase
  float faultBlink     = 0.0f;
  float lowBatBlink    = 0.0f;
  uint32_t reverseHoldMs = 0;
  bool reverseActive     = false;
  bool lowBatLatched     = false;
};

LightingClockState gClk;

#if defined(ARDUINO) || defined(ESP_PLATFORM)
CRGB gHwLeds[LED_TOTAL_COUNT];
#endif

// Physical 120-LED mapping verified on welded strips (v3.4):
// v2.3.1 修正：两条底面灯条排线方向不一致（真机实测普通漂移前进时「左底灯往后、右底灯
// 往前」，即左右呈镜像）。这里把两侧的 y 方向统一到同一物理方向，并留下两个编译期开关
// 便于实车一键翻转（改 1 即把该侧灯条反向）。
#ifndef UNDERGLOW_FLIP_LEFT
#define UNDERGLOW_FLIP_LEFT 0
#endif
#ifndef UNDERGLOW_FLIP_RIGHT
#define UNDERGLOW_FLIP_RIGHT 0
#endif
inline uint16_t idxFront(uint8_t x)  { return (x < 16) ? (15 - x) : 0; }
inline uint16_t idxUnderL(uint8_t y) { return (y < 16) ? (16 + (UNDERGLOW_FLIP_LEFT ? (15 - y) : y)) : 16; }
inline uint16_t idxUnderR(uint8_t y) { return (y < 16) ? (32 + (UNDERGLOW_FLIP_RIGHT ? (15 - y) : y)) : 32; }

inline uint16_t rearXY(uint8_t col, uint8_t row) {
  return rearMatrixIndex(col, row);
}

inline uint16_t loopLed(uint16_t p) {
  if (p < 16) return idxFront(static_cast<uint8_t>(p));
  if (p < 32) return idxUnderR(static_cast<uint8_t>(p - 16));
  if (p < 104) {
    uint16_t k      = static_cast<uint16_t>(p - 32);
    uint8_t  colIdx = static_cast<uint8_t>(k / 4);
    uint8_t  step   = static_cast<uint8_t>(k % 4);
    uint8_t  col    = static_cast<uint8_t>(17 - colIdx);
    uint8_t  row    = (colIdx & 1u) ? step : static_cast<uint8_t>(3 - step);
    return rearXY(col, row);
  }
  return idxUnderL(static_cast<uint8_t>(15 - (p - 104)));
}

// v2.3.0 (批次 7): 后矩阵的「同高度左右镜像」索引。
// loopLed() 把后 4x18 映射到 120 灯环 seq；彗星要左右对称，就让 18 列里
// col 与 17-col 取同一个强度（列对称，行保持原高度，不会上下翻）。
inline uint16_t loopLedMirror(uint16_t p) {
  if (p < 32 || p >= 104) return p;
  const uint16_t k      = static_cast<uint16_t>(p - 32);
  const uint8_t  colIdx = static_cast<uint8_t>(k / 4);
  const uint8_t  step   = static_cast<uint8_t>(k % 4);
  const uint8_t  row    = (colIdx & 1u) ? step : static_cast<uint8_t>(3 - step);
  const uint8_t  colIdx2 = static_cast<uint8_t>(17 - colIdx);
  const uint8_t  step2   = (colIdx2 & 1u) ? row : static_cast<uint8_t>(3 - row);
  return static_cast<uint16_t>(32 + colIdx2 * 4 + step2);
}

inline float advancePhase(float phase, float dt, float freqHz) {
  phase += dt * freqHz;
  if (phase >= 1.0f || phase < 0.0f) {
    phase = fmodf(phase, 1.0f);
    if (phase < 0.0f) phase += 1.0f;
  }
  return phase;
}

inline float clamp01(float v) { return (v < 0.0f) ? 0.0f : ((v > 1.0f) ? 1.0f : v); }
inline float wrapf(float v, float m) { float r = fmodf(v, m); return (r < 0.0f) ? (r + m) : r; }

inline uint8_t to8(float v) {
  if (v <= 0.0f) return 0;
  if (v >= 255.0f) return 255;
  return static_cast<uint8_t>(v + 0.5f);
}

inline uint8_t qadd8_portable(uint8_t a, uint8_t b) {
  uint16_t s = static_cast<uint16_t>(a) + static_cast<uint16_t>(b);
  return (s > 255u) ? 255u : static_cast<uint8_t>(s);
}

inline LightRgb rgbOf(uint8_t r, uint8_t g, uint8_t b) { return LightRgb{r, g, b}; }

inline LightRgb rgbFromHex(uint32_t hex) {
  return LightRgb{
      static_cast<uint8_t>((hex >> 16) & 0xFFu),
      static_cast<uint8_t>((hex >> 8) & 0xFFu),
      static_cast<uint8_t>(hex & 0xFFu)
  };
}

inline LightRgb mixf(const LightRgb& a, const LightRgb& b, float f) {
  if (f <= 0.0f) return a;
  if (f >= 1.0f) return b;
  return LightRgb{
      static_cast<uint8_t>(a.r + (b.r - a.r) * f + 0.5f),
      static_cast<uint8_t>(a.g + (b.g - a.g) * f + 0.5f),
      static_cast<uint8_t>(a.b + (b.b - a.b) * f + 0.5f)
  };
}

inline LightRgb mul1(const LightRgb& c, float f) {
  if (f <= 0.0f) return LightRgb{0, 0, 0};
  if (f > 1.0f) f = 1.0f;
  return LightRgb{
      static_cast<uint8_t>(c.r * f + 0.5f),
      static_cast<uint8_t>(c.g * f + 0.5f),
      static_cast<uint8_t>(c.b * f + 0.5f)
  };
}

inline LightRgb addSat(const LightRgb& a, const LightRgb& b) {
  return LightRgb{qadd8_portable(a.r, b.r), qadd8_portable(a.g, b.g), qadd8_portable(a.b, b.b)};
}

// Portable HSV(0..255) -> RGB(0..255) for host & target parity
inline LightRgb hsvToRgb(uint8_t h, uint8_t s, uint8_t v) {
  if (s == 0) return LightRgb{v, v, v};
  const uint8_t region = h / 43;
  const uint8_t rem = (h - (region * 43)) * 6;
  const uint8_t p = static_cast<uint8_t>((static_cast<uint16_t>(v) * (255u - s)) >> 8);
  const uint8_t q = static_cast<uint8_t>((static_cast<uint16_t>(v) * (255u - ((static_cast<uint16_t>(s) * rem) >> 8))) >> 8);
  const uint8_t t = static_cast<uint8_t>((static_cast<uint16_t>(v) * (255u - ((static_cast<uint16_t>(s) * (255u - rem)) >> 8))) >> 8);
  switch (region) {
    case 0:  return LightRgb{v, t, p};
    case 1:  return LightRgb{q, v, p};
    case 2:  return LightRgb{p, v, t};
    case 3:  return LightRgb{p, q, v};
    case 4:  return LightRgb{t, p, v};
    default: return LightRgb{v, p, q};
  }
}

inline void fillSolid(LightRgb leds[LED_TOTAL_COUNT], const LightRgb& c) {
  for (uint16_t i = 0; i < LED_TOTAL_COUNT; i++) leds[i] = c;
}

// ---- v2.3.0 (批次 7): 三套驾驶主题调色板 ----
// 三套可见驾驶模式各有一套基灯，不再靠运行时 Hue 旋转凑色：
//   街车（普通 / 麦轮）: 冷白 → 浅青，彩度极低
//   漂移正常            : 青 → 品红（彗星拖尾）
//   Forza               : 紫 → 橙（热浪 + 热核）
struct ThemePalette {
  LightRgb deep; // 最暗的底（暗场/内部填充）
  LightRgb mid;  // 主体色
  LightRgb hot;  // 高光 / 头灯核心
};

constexpr ThemePalette PAL_STREET    = {{0, 14, 38},    {30, 132, 190},  {186, 236, 255}};
constexpr ThemePalette PAL_DOME_WARM = {{110, 0, 26},   {232, 18, 42},   {255, 88, 66}};
constexpr ThemePalette PAL_DRIFT     = {{0, 24, 44},    {0, 208, 226},   {236, 0, 178}};
constexpr ThemePalette PAL_FORZA     = {{56, 0, 74},    {168, 18, 0},    {255, 150, 24}};

// v2.3.2-rc8+: 12 项出厂三色表（gModePal 与 lightingResetModePalette 必须逐值一致）
static constexpr LightModePalette kFactoryModePalettes[LIGHT_MODE_COUNT] = {
  { 0x000E26u, 0x1E84BEu, 0xBAECFFu }, // 0 穹光呼吸
  { 0x00182Cu, 0x00D0E2u, 0xEC00B2u }, // 1 星轨流光
  { 0x38004Au, 0xA81200u, 0xFF9618u }, // 2 夜雨烈焰
  { 0x000000u, 0xFF0008u, 0x001CFFu }, // 3 警灯双闪
  { 0x000000u, 0x00D4FFu, 0x000000u }, // 4 自定义
  { 0x080E22u, 0x00E4FFu, 0xEB00AFu }, // 5 赛博脉冲
  { 0x000000u, 0x22C8FFu, 0x9A5CFFu }, // 6 极光波浪
  { 0x060C12u, 0x00DC78u, 0xFF4600u }, // 7 赛道遥测
  { 0x120C04u, 0xE6A83Au, 0xFFF2CCu }, // 8 参量像素 (暖香槟金 OLED)
  { 0x021008u, 0x00E676u, 0xB8FFE0u }, // 9 矩阵微雨 (矩阵翠绿)
  { 0x140A00u, 0xFF9E00u, 0xFFF0B3u }, // 10 骑士扫描 (熔岩琥珀金)
  { 0x081018u, 0x9EFF00u, 0x00E5FFu }, // 11 离心光翼 (深靛电光青柠)
};

// ---- v2.3.2-rc7: 每灯效可调三色 ----
// 这里只放「出厂色」与「用户是否改过」；改过（gModePalCustom=true）才让渲染函数
// 用下表取色，否则继续走各模式原有的常量，保证默认观感不变。
LightModePalette gModePal[LIGHT_MODE_COUNT] = {
  {0x000E26u, 0x1E84BEu, 0xBAECFFu},  // 0 穹光：冷白 → 浅青
  {0x00182Cu, 0x00D0E2u, 0xEC00B2u},  // 1 彗星：青 → 品红
  {0x38004Au, 0xA81200u, 0xFF9618u},  // 2 热浪：紫 → 琥珀
  {0x000000u, 0xFF0008u, 0x001CFFu},  // 3 警灯：红 / 蓝
  {0x000000u, 0x00D4FFu, 0x000000u},  // 4 自定义：单色
  {0x080E22u, 0x00E4FFu, 0xEB00AFu},  // 5 赛博：青 / 品红
  {0x000000u, 0x22C8FFu, 0x9A5CFFu},  // 6 极光：青 → 紫
  {0x060C12u, 0x00DC78u, 0xFF4600u},  // 7 遥测：绿 / 橙
  {0x120C04u, 0xE6A83Au, 0xFFF2CCu},  // 8 参量像素 (暖香槟金 OLED)
  {0x021008u, 0x00E676u, 0xB8FFE0u},  // 9 矩阵微雨 (薄荷绿 OLED)
  {0x140A00u, 0xFF9E00u, 0xFFF0B3u},  // 10 骑士扫描 (琥珀金 OLED)
  {0x081018u, 0x9EFF00u, 0x00E5FFu},  // 11 离心光翼 (荧光青绿 OLED)
};
bool gModePalCustom[LIGHT_MODE_COUNT] = {false, false, false, false, false, false, false, false, false, false, false, false};
const LightModePalette* gActivePal = nullptr;

// Gamma 2.2 感知亮度（批次 7）：
// 旧实现是 0.04x + 0.96x² 的二次近似，暗部被抬得偏高，低亮度呼吸发灰、
// LOCKED 的 45/255 上限也显得不够"睡着"。改成接近 sRGB 的 2.2 gamma 查表：
// 0→0、255→255、单调不减；表只在首次调用时算一次，不在每帧调 powf。
// 注意：这是"亮度映射"，不参与任何控制/故障判断，也不改 L5b 的 45 上限常量。
inline uint8_t mapPerceptualBrightness(uint8_t b) {
  static uint8_t lut[256];
  static bool    lutReady = false;
  if (!lutReady) {
    for (int i = 0; i < 256; i++) {
      if (i == 0) {
        lut[0] = 0;
        continue;
      }
      const float x = static_cast<float>(i) / 255.0f;
      const float y = powf(x, 2.2f);
      const int   v = static_cast<int>(255.0f * y + 0.5f);
      lut[i] = static_cast<uint8_t>(v > 255 ? 255 : (v < 0 ? 0 : v));
    }
    lutReady = true;
  }
  return lut[b];
}

// ---- Mode 0: Street Dome (v2.3.0 批次 7) ----
// 普通（街车 / 麦轮）走冷白→浅青：0.22 Hz 浅呼吸、底盘同色弱洗、不做彩虹与追逐；
// 漂移正常 / Forza 仍保留暖红穹光，不把漂移的暖色语言换成冷色。
// 关键修复：冷/暖按「可见驾驶模式」判定，而不是 activeProfile == PROFILE_MECANUM
// （默认 profile 就是 PROFILE_DRIFT，所以旧代码在街车模式下一直渲染成绯红穹光）。
void renderDomeBreath(LightRgb leds[LED_TOTAL_COUNT], const CarTelemetry& tel, float dt) {
  const bool driftWarm = (tel.activeMode == MODE_DRIFT_NORMAL) ||
                         (tel.activeMode == MODE_DRIFT_FORZA);
  const ThemePalette pal = gActivePal
      ? ThemePalette{rgbFromHex(gActivePal->bg), rgbFromHex(gActivePal->primary),
                     rgbFromHex(gActivePal->secondary)}
      : (driftWarm ? PAL_DOME_WARM : PAL_STREET);
  const LightRgb deep = pal.deep;
  const LightRgb halo = pal.mid;
  const LightRgb glow = pal.hot;

  // 冷色街车要「慢而浅」：呼吸 0.22 Hz，两条流动几乎停住（明确不做追光）。
  gClk.breath    = advancePhase(gClk.breath, dt, driftWarm ? 0.30f : 0.22f);
  gClk.domeFlow1 = advancePhase(gClk.domeFlow1, dt, driftWarm ? 0.55f : 0.13f);
  gClk.domeFlow2 = advancePhase(gClk.domeFlow2, dt, driftWarm ? 0.38f : 0.08f);

  const float breath = 0.5f - 0.5f * cosf(gClk.breath * TWO_PI_F);
  // 漂移保留深呼吸（0.18..1.00）；街车只做浅呼吸（0.70..1.00），像稳定 DRL 而不是闪。
  const float amp = driftWarm ? (0.18f + 0.82f * breath) : (0.70f + 0.30f * breath);

  // 前 1x16：中间最亮的 DRL，向两端收成浅青
  for (uint8_t x = 0; x < 16; x++) {
    const uint8_t d = (x < 8) ? static_cast<uint8_t>(7 - x) : static_cast<uint8_t>(x - 8);
    const float e = static_cast<float>(d) / 7.0f;
    leds[idxFront(x)] = mul1(mixf(glow, halo, e * 0.85f), amp * (0.98f - 0.30f * e));
  }

  // 底盘 2x16：同色弱洗（冷色分支不做方向性 ripple，只留极浅的纵向渐变）
  for (uint8_t y = 0; y < 16; y++) {
    const float g = static_cast<float>(y) / 15.0f;
    LightRgb c;
    if (driftWarm) {
      const float ripple = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.breath - y * 0.52f);
      c = mixf(mixf(halo, deep, g), glow, 0.28f * ripple);
    } else {
      c = mixf(mixf(halo, deep, g * 0.85f), glow, 0.10f * (1.0f - g));
    }
    const LightRgb out = mul1(c, amp * (1.0f - 0.30f * g));
    leds[idxUnderL(y)] = out;
    leds[idxUnderR(y)] = out;
  }

  // 后 4x18：只让最外一圈「细亮」，内部压暗
  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t c = 0; c < 18; c++) {
      const bool topBottom = (r == 0 || r == 3);
      const bool leftRight = (c == 0 || c == 17);
      if (topBottom || leftRight) {
        if (driftWarm) {
          const float w = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.domeFlow1 - (r * 1.15f + c * 0.34f));
          leds[rearXY(c, r)] = mul1(mixf(halo, glow, w), amp * (0.55f + 0.45f * w));
        } else {
          // 冷色：细亮、不追逐；靠近中轴的上下边框更亮一点
          const float cd = fabsf(static_cast<float>(c) - 8.5f) / 8.5f;
          const float w = 1.0f - 0.55f * cd;
          leds[rearXY(c, r)] = mul1(mixf(glow, halo, cd), amp * (topBottom ? 0.62f : 0.48f) * w);
        }
      } else {
        leds[rearXY(c, r)] = mul1(deep, (driftWarm ? 0.22f : 0.10f) * amp);
      }
    }
  }

  // 后框内侧 2 行：一条很慢的柔和高光，冷色分支幅度更小（不做左右流动）
  const float head1 = gClk.domeFlow1 * 18.0f;
  const float head2 = gClk.domeFlow2 * 18.0f;
  const float flowGain = driftWarm ? 1.15f : 0.55f;
  for (uint8_t r = 1; r <= 2; r++) {
    for (uint8_t c = 1; c <= 16; c++) {
      float d1 = fabsf(static_cast<float>(c) - head1);
      if (d1 > 9.0f) d1 = 18.0f - d1;
      float d2 = fabsf(static_cast<float>(c) - head2);
      if (d2 > 9.0f) d2 = 18.0f - d2;
      float g1 = 1.0f - d1 / 4.2f;
      float g2 = 1.0f - d2 / 6.0f;
      g1 = (g1 > 0.0f) ? (g1 * g1) : 0.0f;
      g2 = (g2 > 0.0f) ? (g2 * g2 * 0.75f) : 0.0f;
      const float g = (g1 > g2) ? g1 : g2;
      if (g <= 0.02f) continue;
      const LightRgb flow = mixf(glow, rgbOf(235, 245, 255), g);
      leds[rearXY(c, r)] = addSat(leds[rearXY(c, r)], mul1(flow, g * amp * flowGain));
    }
  }
}
// ---- Mode 1: Star-Trail Comet (v2.3.0 批次 7) ----
// 旧实现把 120 灯当成一条 Hue 递增的彩虹环（hue = starHue*256 + p*68/120），
// 转起来像色轮而不是彗星。现在按物理分区上色：
//   前 1x16 = 青（冷头）／底盘 2x16 = 青→品红过渡／后 4x18 = 品红，左右镜像对称。
// 速度跟转速走：静止几乎不动并退化成稀薄微星点，满转约 1 Hz。
void renderStarTrail(LightRgb leds[LED_TOTAL_COUNT], const CarTelemetry& tel, float dt) {
  float rpm = 0.25f * (fabsf(tel.wheelRpm[0]) + fabsf(tel.wheelRpm[1]) +
                       fabsf(tel.wheelRpm[2]) + fabsf(tel.wheelRpm[3]));
  if (rpm > 520.0f) rpm = 520.0f;
  const float norm = rpm / 520.0f;
  const float freqHz = 0.06f + norm * 0.94f; // 0.06 Hz 静止 → 约 1.0 Hz 满转
  gClk.starFlow = advancePhase(gClk.starFlow, dt, freqHz);
  const float boost = 0.55f + 0.45f * norm;
  const bool parked = (norm < 0.04f);

  const ThemePalette pal = gActivePal
      ? ThemePalette{rgbFromHex(gActivePal->bg), rgbFromHex(gActivePal->primary),
                     rgbFromHex(gActivePal->secondary)}
      : PAL_DRIFT;

  const float headPos = gClk.starFlow * 120.0f;
  const float TAIL = 13.0f;

  // 单颗彗星在 120 灯环上推进（保留原来 5 个等距头的密度）
  auto cometAt = [&](float pos) -> float {
    float best = 0.0f;
    for (uint8_t k = 0; k < 5; k++) {
      const float d = wrapf(pos - headPos - k * 24.0f, 120.0f);
      if (d < TAIL) {
        float f = 1.0f - d / TAIL;
        f *= f;
        if (f > best) best = f;
      }
    }
    return best;
  };

  for (uint16_t p = 0; p < LED_TOTAL_COUNT; p++) {
    // 分区基色：前青、底盘过渡、后品红（不再按位置旋转 Hue）
    LightRgb base;
    if (p < 16) {
      base = pal.mid;            // B-006：[P] 原来写死 PAL_DRIFT，palette 面板改了也不生效
    } else if (p < 32 || p >= 104) {
      base = mixf(pal.mid, pal.hot, 0.35f);
    } else {
      base = mixf(pal.mid, pal.hot, 0.58f);
    }

    if (parked) {
      // 停车：不追逐，只留极暗的静止微星点 + 深色底
      const float tw = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.starFlow + p * 0.37f);
      const bool star = ((p % 37u) == 5u) || ((p % 53u) == 11u);
      leds[loopLed(p)] = star ? mul1(base, 0.045f + 0.05f * tw) : mul1(pal.deep, 0.60f);
      continue;
    }

    float best = cometAt(static_cast<float>(p));
    if (p >= 32 && p < 104) {
      const float bestMirror = cometAt(static_cast<float>(loopLedMirror(p)));
      if (bestMirror > best) best = bestMirror; // 后部左右对称尾迹
    }

    if (best <= 0.01f) {
      leds[loopLed(p)] = mul1(base, 0.05f); // 拖尾外的暗底，保留分区色相
      continue;
    }
    // 亚像素加权：头部更白，拖尾按 best² 收束；boost 随转速抬起整体亮度
    const LightRgb head = mixf(base, rgbOf(240, 250, 255), best * best * best);
    leds[loopLed(p)] = mul1(head, (0.08f + 0.92f * best) * boost);
  }
}
// ---- Mode 2: Night-Rain Flame (v2.3.0 批次 7 换 Forza 调色板) ----
// 旧配色是「紫 58,0,48 / 砖红 148,12,0 / 琥珀 255,116,0」自成一派，和穹光/彗星
// 两套主题不在一个色族里。现在统一取 PAL_FORZA：紫罗兰底 → 暗橙 ember → 琥珀热浪
// → 亮黄热核，并把中心热核项加强，让后排像"熔炉"而不是一片橙雾。
void renderNightFlame(LightRgb leds[LED_TOTAL_COUNT], float dt) {
  gClk.flameRise = advancePhase(gClk.flameRise, dt, 1.35f);
  gClk.flameHeat = advancePhase(gClk.flameHeat, dt, 0.65f);

  const LightRgb violet = gActivePal ? rgbFromHex(gActivePal->bg)        : PAL_FORZA.deep;   // (56, 0, 74)
  const LightRgb ember  = gActivePal ? rgbFromHex(gActivePal->primary)   : PAL_FORZA.mid;    // (168, 18, 0)
  const LightRgb amber  = gActivePal ? rgbFromHex(gActivePal->secondary) : PAL_FORZA.hot;    // (255, 150, 24)
  const LightRgb hot    = rgbOf(255, 214, 120); // 比调色板高光更亮的黄白热核

  for (uint8_t x = 0; x < 16; x++) {
    const float w = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.flameHeat - x * 0.42f);
    LightRgb c = mixf(mixf(violet, ember, w), amber, 0.32f * w * w);
    leds[idxFront(x)] = mul1(c, 0.62f + 0.38f * w);
  }
  for (uint8_t y = 0; y < 16; y++) {
    const float wL = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.flameHeat + y * 0.34f);
    leds[idxUnderL(y)] = mul1(mixf(mixf(violet, ember, wL), amber, 0.30f * wL), 0.65f + 0.35f * wL);
    const float wR = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.flameHeat + y * 0.34f + 0.9f);
    leds[idxUnderR(y)] = mul1(mixf(mixf(violet, ember, wR), amber, 0.30f * wR), 0.65f + 0.35f * wR);
  }
  const float cx = 8.5f, cy = 1.5f;
  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t c = 0; c < 18; c++) {
      const float dx = static_cast<float>(c) - cx;
      const float dy = (static_cast<float>(r) - cy) * 1.8f;
      const float dist = sqrtf(dx * dx + dy * dy);
      const float heat = (dist < 10.0f) ? (1.0f - dist / 10.0f) : 0.0f;
      LightRgb col = mixf(violet, ember, 0.22f + 0.55f * heat);
      const float ring  = wrapf(dist * 0.27f - gClk.flameRise, 1.0f);
      const float oneMinusRing = 1.0f - ring;
      const float front = oneMinusRing * oneMinusRing * oneMinusRing * heat;
      col = addSat(col, mul1(mixf(ember, amber, 0.80f), front * 0.95f));
      const float core = expf(-dist * dist * 0.32f) * (0.55f + 0.45f * sinf(TWO_PI_F * gClk.flameRise * 2.0f));
      col = addSat(col, mul1(amber, core * 0.72f));
      col = addSat(col, mul1(hot, core * core * 0.22f));
      if (sinf(TWO_PI_F * gClk.flameRise + c * 1.7f + r * 2.3f) > 0.94f) {
        col = addSat(col, rgbOf(32, 68, 110));
      }
      leds[rearXY(c, r)] = col;
    }
  }
}

// ---- Mode 3: Patrol Strobe ----
void renderPoliceStrobe(LightRgb leds[LED_TOTAL_COUNT], float dt) {
  gClk.strobe = advancePhase(gClk.strobe, dt, 0.85f);
  const float ph = gClk.strobe;
  const bool burstL = (ph < 0.35f);
  const bool burstR = (ph >= 0.50f && ph < 0.85f);
  const bool onL = burstL && ((static_cast<int>(ph * 18.0f) & 1) == 0);
  const bool onR = burstR && ((static_cast<int>((ph - 0.50f) * 18.0f) & 1) == 0);

  const LightRgb redC  = gActivePal ? rgbFromHex(gActivePal->primary)   : rgbOf(255, 0, 8);
  const LightRgb blueC = gActivePal ? rgbFromHex(gActivePal->secondary) : rgbOf(0, 28, 255);
  const LightRgb dimRed = mul1(redC, 0.10f), dimBlue = mul1(blueC, 0.10f);

  for (uint8_t x = 0; x < 16; x++) {
    const bool leftZone = (x < 8);
    leds[idxFront(x)] = (onL && leftZone) ? redC : ((onR && !leftZone) ? blueC : (leftZone ? dimRed : dimBlue));
  }
  for (uint8_t y = 0; y < 16; y++) {
    leds[idxUnderL(y)] = onL ? mul1(redC, 0.42f) : dimRed;
    leds[idxUnderR(y)] = onR ? mul1(blueC, 0.42f) : dimBlue;
  }
  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t c = 0; c < 18; c++) {
      const bool leftZone = (c < 9);
      leds[rearXY(c, r)] = (onL && leftZone) ? redC : ((onR && !leftZone) ? blueC : (leftZone ? dimRed : dimBlue));
    }
  }
}

// ---- Mode 4: Custom Effect ----
void renderCustomEffect(LightRgb leds[LED_TOTAL_COUNT], float dt, uint32_t rgb, uint8_t pattern, uint8_t speed) {
  const LightRgb base = rgbFromHex(rgb);
  const float spd = static_cast<float>((speed < 1) ? 1 : (speed > 10 ? 10 : speed));
  gClk.custom = advancePhase(gClk.custom, dt, 0.20f + spd * 0.16f);

  switch (pattern & 0x03u) {
    case 0:
      fillSolid(leds, base);
      break;
    case 1: {
      const float wave = 0.5f - 0.5f * cosf(gClk.custom * TWO_PI_F);
      fillSolid(leds, mul1(base, 0.14f + 0.86f * wave));
      break;
    }
    case 2: {
      const float head = gClk.custom * static_cast<float>(LED_TOTAL_COUNT);
      const LightRgb dimBase = mul1(base, 0.08f);
      for (uint16_t p = 0; p < LED_TOTAL_COUNT; p++) {
        float dist = wrapf(head - static_cast<float>(p), static_cast<float>(LED_TOTAL_COUNT));
        LightRgb c = dimBase;
        if (dist < 18.0f) {
          const float f = 1.0f - (dist / 18.0f);
          c = mixf(dimBase, base, f * f);
        }
        leds[loopLed(p)] = c;
      }
      break;
    }
    default: {
      const uint8_t shift = static_cast<uint8_t>(gClk.custom * 256.0f);
      for (uint16_t p = 0; p < LED_TOTAL_COUNT; p++) {
        const uint8_t hue = static_cast<uint8_t>((p * 256u) / LED_TOTAL_COUNT + shift);
        leds[loopLed(p)] = hsvToRgb(hue, 245, 235);
      }
      break;
    }
  }
}

// ---- v2.3.1 解锁进度层（App 长按解锁期间 0..100 实时下发）----
static int   gUnlockProgress        = -1;    // -1 = 关闭，0..100 = 进度
static float gUnlockProgressHoldSec = 0.0f;  // 距离上次更新的时长，用于断连自动关闭
// 0xFF = 尚未记录。用来区分"解锁中途突然进 FAULT"与"本来就在 FAULT 里长按解锁"。
static uint8_t gUnlockProgressStartState = 0xFF;
// 常规 2s：长按过程中 App 每 50..200ms 续一次，掉线 2s 收层足够宽松、不会误收。
static constexpr float UNLOCK_PROGRESS_HOLD_SEC = 2.0f;

// ---- v2.3.2-rc5 锁车在线态（区分 App 是否还连着）----
// true  = 保持原冷蓝睡眠呼吸（默认，兼容既有观感与既有断言）
// false = 极暗暖橙、呼吸放慢一倍；亮度上限仍是 LOCK_AMBIENT_MAX_BRIGHT，不增功耗
static bool gAppLinked = true;

// T-002 单一状态字：缺省构造 = 全 false / -1 / 0 / true，等价于「从未调用 setter」。
// 只有显式置位的字段才会在对应层追加触发；存储只在本文件内，绝不落 NVS。
static LightStateOverlay gStateOverlay{};
// 覆盖层进度的「已超时」闩锁：主循环每帧把 lightingGetUnlockProgress() 回填进覆盖层，
// 因此超时后必须停住，不能因为上一帧的旧值再画一次（否则会有一帧闪烁）。
static int  gLastOverlayUnlockPct = -1;
static bool gOverlayUnlockExpired = false;

// 满格单独用 800ms（v2.3.2 评审修正）：100 之后 App 会持续心跳续 100，真正的空档只剩
// "发完 100 就崩/被杀"，这时没必要留 2s 白灯照路，800ms 足够确认后收掉。
static constexpr float UNLOCK_PROGRESS_HOLD_DONE_SEC = 0.8f;

// 公共设置入口在匿名命名空间之外定义（见文件末尾），这里只有内部状态与绘制。
//
// v2.3.2-rc4 全车联动：进度不再只画两条底灯，而是「前 DRL 16 颗 + 地灯两条 + 尾灯底行」
// 三段一起走，用户一眼能看到整车在响应长按。
// 视觉节奏：车尾先亮（y=15）→ 向车头推进 → 前脸从左到右收满；100% 时整圈冷白提示松手。
// 只覆盖像素，亮度上限由外层各自 clamp（见 UNLOCK_PROGRESS_BRIGHT_CAP）。
// 尾灯 4×18 里当进度条的那一行：装车后如果看到进度条在上沿，把它改成 0 即可。
static constexpr uint8_t UNLOCK_REAR_BAR_ROW = 3;
// 进度层单独给一个更亮的亮度上限：锁车态常亮用 45 是为了安静省电，
// 但长按解锁是几秒钟的交互反馈，45 在日光下几乎看不见（v2.3.2-rc4 真机反馈）。
static constexpr uint8_t UNLOCK_PROGRESS_BRIGHT_CAP = 96;

static void paintUnlockProgress(LightRgb leds[LED_TOTAL_COUNT], int pct,
                                const LightRgb& tip, const LightRgb& trail,
                                bool includeFront, bool includeRear) {
  int seg = (pct * 16) / 100;             // 0..16 段（前 DRL 与地灯各 16 颗）
  if (pct > 0 && seg == 0) seg = 1;

  if (includeFront) {
    for (uint8_t x = 0; x < 16; x++) {
      leds[idxFront(x)] = (static_cast<int>(x) < seg) ? tip : trail;
    }
  }
  // 地灯：从车尾(y=15)向车头(y=0)填充，保持 v2.3.1 的方向感
  for (uint8_t y = 0; y < 16; y++) {
    const int order = 15 - static_cast<int>(y);
    const LightRgb col = (order < seg) ? tip : trail;
    leds[idxUnderL(y)] = col;
    leds[idxUnderR(y)] = col;
  }
  if (includeRear) {
    const int lit = (pct * 18) / 100;
    for (uint8_t c = 0; c < 18; c++) {
      for (uint8_t r = 0; r < MATRIX_ROWS; r++) {
        leds[rearXY(c, r)] = (r == UNLOCK_REAR_BAR_ROW)
            ? ((static_cast<int>(c) < lit) ? tip : trail)
            : mul1(trail, 0.35f);   // 其余三行压暗，别把后车晃成白墙
      }
    }
  }
}

static void applyUnlockProgress(LightRgb leds[LED_TOTAL_COUNT], int pct) {
  for (int i = 0; i < LED_TOTAL_COUNT; i++) leds[i] = rgbOf(0, 0, 0);

  if (pct >= 100) {
    // 100% = 「可以松手了」：整圈冷白但只给 60% 通道值（外层再压亮度上限），
    // 不做 120 灯满白常亮（1500mA 限流下会明显压降、锁车态也不该这么费电）。
    const LightRgb done = rgbOf(150, 150, 150);
    for (int i = 0; i < LED_TOTAL_COUNT; i++) leds[i] = done;
    return;
  }
  const float u = static_cast<float>(pct) / 100.0f;
  const LightRgb tip   = rgbOf(0, static_cast<int>(120 + 135 * u), static_cast<int>(255 - 60 * u));
  const LightRgb trail = rgbOf(0, 34, 76);
  paintUnlockProgress(leds, pct, tip, trail, true, true);
}

// FAULT_LATCHED 下长按解锁（清故障）：前灯环的 2Hz 红闪是整车唯一故障指示，必须留着，
// 所以进度只画地灯 + 尾灯底行，并用琥珀色跟正常解锁的蓝条区分。
static void applyUnlockProgressOnFault(LightRgb leds[LED_TOTAL_COUNT], int pct) {
  const LightRgb tip   = rgbOf(255, 150, 0);
  const LightRgb trail = rgbOf(26, 15, 0);
  paintUnlockProgress(leds, pct, tip, trail, false, true);
}

// ---- Mode 5: Cyber Pulse ----
void renderCyberPulse(LightRgb leds[LED_TOTAL_COUNT], const CarTelemetry& tel, float dt) {
  float avgRpm = 0.25f * (tel.wheelRpm[0] + tel.wheelRpm[1] + tel.wheelRpm[2] + tel.wheelRpm[3]);
  float normV = avgRpm / 320.0f;
  if (normV > 1.0f) normV = 1.0f;
  if (normV < -1.0f) normV = -1.0f;

  gClk.cyberScan  = advancePhase(gClk.cyberScan, dt, 0.80f);
  gClk.cyberUnder = advancePhase(gClk.cyberUnder, dt, 0.35f + 1.15f * fabsf(normV));

  const LightRgb cyan    = gActivePal ? rgbFromHex(gActivePal->primary)   : rgbOf(0, 228, 255);
  const LightRgb magenta = gActivePal ? rgbFromHex(gActivePal->secondary) : rgbOf(235, 0, 175);
  const LightRgb deepBg  = gActivePal ? rgbFromHex(gActivePal->bg)        : rgbOf(8, 14, 34);
  const float center = 0.5f + 0.5f * sinf(gClk.cyberScan * TWO_PI_F);
  for (uint8_t x = 0; x < 16; x++) {
    const float ux = static_cast<float>(x) / 15.0f;
    const float d = ux - center;
    const float i = expf(-22.0f * d * d);
    leds[idxFront(x)] = mixf(mul1(deepBg, 0.5f), mixf(cyan, magenta, 0.35f * (1.0f - i)), i);
  }
  const float dir = (normV < -0.05f) ? -1.0f : 1.0f;
  for (uint8_t y = 0; y < 16; y++) {
    const float uy = static_cast<float>(y) / 15.0f;
    const float ph = wrapf(gClk.cyberUnder * dir - uy, 1.0f);
    const float c0 = 0.5f + 0.5f * cosf(ph * TWO_PI_F);
    const float w  = c0 * c0 * sqrtf(c0);
    const LightRgb col = mixf(mul1(cyan, 0.16f), mixf(cyan, magenta, w), 0.20f + 0.80f * w);
    leds[idxUnderL(y)] = col;
    leds[idxUnderR(y)] = col;
  }
  for (uint8_t r = 0; r < 4; r++) {
    const bool outer = (r == 0 || r == 3);
    for (uint8_t c = 0; c < 18; c++) {
      const float uc = static_cast<float>(c) / 17.0f;
      const float d = uc - center;
      const float i = expf(-16.0f * d * d);
      leds[rearXY(c, r)] = outer ? mul1(cyan, 0.18f + 0.82f * i)
                                 : mul1(magenta, 0.15f + 0.75f * (1.0f - fabsf(uc - 0.5f) * 1.4f));
    }
  }
}

// ---- Mode 6: Aurora Wave ----
// RGB → 0..255 Hue（极光用 primary/secondary 当色带两端）
inline uint8_t hueOfRgb(const LightRgb& c) {
  const float r = c.r / 255.0f, g = c.g / 255.0f, b = c.b / 255.0f;
  const float mx = fmaxf(r, fmaxf(g, b));
  const float mn = fminf(r, fminf(g, b));
  const float d  = mx - mn;
  float h = 0.0f;
  if (d > 1e-6f) {
    if (mx == r)      h = fmodf((g - b) / d, 6.0f);
    else if (mx == g) h = (b - r) / d + 2.0f;
    else              h = (r - g) / d + 4.0f;
    h /= 6.0f;
    if (h < 0.0f) h += 1.0f;
  }
  return static_cast<uint8_t>(h * 255.0f + 0.5f);
}

void renderAuroraWave(LightRgb leds[LED_TOTAL_COUNT], float dt) {
  gClk.aurora1 = advancePhase(gClk.aurora1, dt, 0.18f);
  gClk.aurora2 = advancePhase(gClk.aurora2, dt, 0.29f);
  for (uint16_t p = 0; p < LED_TOTAL_COUNT; p++) {
    const float q  = static_cast<float>(p) / static_cast<float>(LED_TOTAL_COUNT);
    const float w1 = sinf(TWO_PI_F * (gClk.aurora1 + 2.0f * q));
    const float w2 = sinf(TWO_PI_F * (gClk.aurora2 - 3.0f * q));
    const float a  = clamp01(0.5f + 0.28f * w1 + 0.22f * w2);
    const uint8_t hueBase = gActivePal ? hueOfRgb(rgbFromHex(gActivePal->primary)) : 106u;
    const uint8_t hueSpan = gActivePal
        ? static_cast<uint8_t>((hueOfRgb(rgbFromHex(gActivePal->secondary)) - hueBase) & 0xFFu)
        : 92u;
    const uint8_t hue = static_cast<uint8_t>(hueBase + static_cast<uint8_t>(a * static_cast<float>(hueSpan)));
    const uint8_t val = to8((0.28f + 0.72f * a * a) * 255.0f);
    leds[loopLed(p)] = hsvToRgb(hue, 225, val);
  }
}

// ---- Mode 7: Track Telemetry ----
void renderTrackTelemetry(LightRgb leds[LED_TOTAL_COUNT], const CarTelemetry& tel, float dt) {
  gClk.telemetryShift = advancePhase(gClk.telemetryShift, dt, 5.5f);
  const float avgAbsRpm = 0.25f * (fabsf(tel.wheelRpm[0]) + fabsf(tel.wheelRpm[1]) +
                                   fabsf(tel.wheelRpm[2]) + fabsf(tel.wheelRpm[3]));
  const float speedNorm = clamp01(avgAbsRpm / 450.0f);

  const LightRgb trkA  = gActivePal ? rgbFromHex(gActivePal->primary)   : rgbOf(0, 220, 120);
  const LightRgb trkB  = gActivePal ? rgbFromHex(gActivePal->secondary) : rgbOf(255, 70, 0);
  const LightRgb trkBg = gActivePal ? rgbFromHex(gActivePal->bg)        : rgbOf(6, 12, 18);
  const LightRgb trkGlow = gActivePal ? trkB : rgbOf(0, 210, 255);
  for (uint8_t x = 0; x < 16; x++) {
    const float dx = fabsf(static_cast<float>(x) - 7.5f) / 7.5f;
    leds[idxFront(x)] = (dx <= speedNorm) ? mixf(trkA, trkB, dx) : trkBg;
  }
  float yawNorm = tel.yawRateDps / 180.0f;
  if (yawNorm > 1.0f) yawNorm = 1.0f;
  if (yawNorm < -1.0f) yawNorm = -1.0f;
  const float leftGain  = 0.28f + 0.72f * clamp01(-yawNorm);
  const float rightGain = 0.28f + 0.72f * clamp01(yawNorm);
  for (uint8_t y = 0; y < 16; y++) {
    leds[idxUnderL(y)] = mul1(trkGlow, leftGain);
    leds[idxUnderR(y)] = mul1(trkGlow, rightGain);
  }
  const float slipNorm = clamp01(fabsf(tel.slipEstDeg) / 45.0f);
  const LightRgb slipCol = mixf(rgbOf(130, 0, 10), rgbOf(255, 0, 210), slipNorm);
  const bool shiftFlash = (speedNorm > 0.90f) && (gClk.telemetryShift < 0.5f);
  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t c = 0; c < 18; c++) {
      if (r <= 1) {
        const float uc = fabsf(static_cast<float>(c) - 8.5f) / 8.5f;
        if (shiftFlash) leds[rearXY(c, r)] = rgbOf(255, 220, 80);
        else if (uc <= speedNorm) leds[rearXY(c, r)] = mixf(rgbOf(0, 230, 90), rgbOf(255, 40, 0), uc);
        else leds[rearXY(c, r)] = rgbOf(12, 4, 8);
      } else {
        leds[rearXY(c, r)] = mul1(slipCol, 0.35f + 0.65f * slipNorm);
      }
    }
  }
}

// L0.5 applyTailMatrixOverlay() is provided by lighting_matrix.h / lighting_matrix.cpp

// ---- L1: Forza Drift Chevrons ----
void applyDriftChevrons(LightRgb leds[LED_TOTAL_COUNT], float dt) {
  gClk.chevron = advancePhase(gClk.chevron, dt, 1.0f);
  const int off = static_cast<int>(gClk.chevron * 9.0f) % 9;
  const LightRgb CHEV[3] = { rgbOf(255, 130, 50), rgbOf(255, 45, 12), rgbOf(140, 8, 4) };
  for (uint8_t r = 0; r < 4; r++) {
    const int slide = (r == 1 || r == 2) ? 0 : 1;
    const int colL  = 7 - off - slide;
    const int colR  = 10 + off + slide;
    for (int k = 0; k < 3; k++) {
      const int cL = colL + k;
      const int cR = colR - k;
      if (cL >= 3 && cL <= 8)
        leds[rearXY(static_cast<uint8_t>(cL), r)] = addSat(leds[rearXY(static_cast<uint8_t>(cL), r)], CHEV[k]);
      if (cR >= 9 && cR <= 14)
        leds[rearXY(static_cast<uint8_t>(cR), r)] = addSat(leds[rearXY(static_cast<uint8_t>(cR), r)], CHEV[k]);
    }
  }
}

// ---- L2: Reverse Lamps ----
void applyReverseLamps(LightRgb leds[LED_TOTAL_COUNT]) {
  const LightRgb revCol = rgbOf(210, 240, 255);
  for (uint8_t r = 1; r <= 2; r++) {
    for (uint8_t c = 4; c <= 6; c++)   leds[rearXY(c, r)] = revCol;
    for (uint8_t c = 11; c <= 13; c++) leds[rearXY(c, r)] = revCol;
  }
}

// ---- L3: Turn Signals / Hazard ----
void applyAmberTurns(LightRgb leds[LED_TOTAL_COUNT], uint8_t turnSignal, bool hazard, float dt) {
  gClk.turnBlink = advancePhase(gClk.turnBlink, dt, 1.56f);
  gClk.turnFlow  = advancePhase(gClk.turnFlow, dt, 0.70f);
  const bool leftOn  = hazard || (turnSignal == 1);
  const bool rightOn = hazard || (turnSignal == 2);
  if (!leftOn && !rightOn) return;
  if (gClk.turnBlink >= 0.5f) return;

  const float ph = gClk.turnFlow * 4.0f;
  uint8_t lvl[4];
  for (int i = 0; i < 4; i++) {
    const float u = wrapf(3.0f - static_cast<float>(i) - ph, 4.0f);
    // 批次 7：4 颗灯的流水改成亚像素加权（0.22 + 0.78·g² 的 gamma 平方），
    // 避免整颗整颗跳亮；亮度曲线和其余层用同一套感知口径。
    const float g = 1.0f - u / 4.0f;
    lvl[i] = to8((0.22f + 0.78f * g * g) * 255.0f);
  }
  const LightRgb amber = rgbOf(255, 138, 0), amberHot = rgbOf(255, 196, 70);
  for (int i = 0; i < 4; i++) {
    const LightRgb c = mul1(mixf(amber, amberHot, (i == 0) ? 1.0f : 0.45f), lvl[i] / 255.0f);
    if (leftOn) {
      for (uint8_t r = 0; r < 4; r++) leds[rearXY(static_cast<uint8_t>(i), r)] = c;
      leds[idxFront(static_cast<uint8_t>(i))] = c;
    }
    if (rightOn) {
      for (uint8_t r = 0; r < 4; r++) leds[rearXY(static_cast<uint8_t>(17 - i), r)] = c;
      leds[idxFront(static_cast<uint8_t>(15 - i))] = c;
    }
  }
}

// ---- L4: Brake Override (yields outer 4 cols to active L3 turn/hazard) ----
void applyBrakeOverride(LightRgb leds[LED_TOTAL_COUNT], uint8_t turnSignal, bool hazard) {
  const bool yieldL = hazard || (turnSignal == 1);
  const bool yieldR = hazard || (turnSignal == 2);
  for (uint8_t r = 0; r < 4; r++) {
    const LightRgb red = (r == 0) ? rgbOf(255, 0, 0) : rgbOf(215, 0, 0);
    for (uint8_t c = 0; c < 18; c++) {
      if (yieldL && c < 4) continue;
      if (yieldR && c >= 14) continue;
      leds[rearXY(c, r)] = red;
    }
  }
}

// ---- L4b: Handbrake Overlay (v2.3.0 批次 7) ----
// FLAG_HANDBRAKE 是"后轮锁住"的机械动作，不是网络软刹（STATE_SOFT_BRAKE）。
// 视觉上做成后排中下一条脉动的琥珀，而不是整片大红：一是和脚刹区分，
// 二是琥珀在夜间同样醒目却不至于让后车误判成急停。L3 转向灯优先级更高，
// 所以外侧 4 列（左 c<4 / 右 c>=14）照样让位。
void applyHandbrakeOverlay(LightRgb leds[LED_TOTAL_COUNT], uint8_t turnSignal, bool hazard, float dt) {
  gClk.hbPulse = advancePhase(gClk.hbPulse, dt, 1.60f);
  const float pulse = 0.55f + 0.45f * (0.5f - 0.5f * cosf(TWO_PI_F * gClk.hbPulse));
  const bool yieldL = hazard || (turnSignal == 1);
  const bool yieldR = hazard || (turnSignal == 2);
  const LightRgb amber = rgbOf(255, 150, 0);
  for (uint8_t r = 2; r < 4; r++) {
    for (uint8_t c = 6; c <= 11; c++) {
      if (yieldL && c < 4) continue;
      if (yieldR && c >= 14) continue;
      leds[rearXY(c, r)] = mul1(amber, pulse);
    }
  }
}

// ---- L6: Low-Battery Corner Warning ----
void applyLowBatteryCorners(LightRgb leds[LED_TOTAL_COUNT], float dt) {
  gClk.lowBatBlink = advancePhase(gClk.lowBatBlink, dt, 1.20f);
  if (gClk.lowBatBlink >= 0.5f) return;
  const LightRgb warnRed = rgbOf(255, 20, 0);
  leds[idxFront(0)] = warnRed;  leds[idxFront(1)] = warnRed;
  leds[idxFront(14)] = warnRed; leds[idxFront(15)] = warnRed;
  leds[rearXY(0, 0)] = warnRed; leds[rearXY(0, 3)] = warnRed;
  leds[rearXY(17, 0)] = warnRed; leds[rearXY(17, 3)] = warnRed;
}

// ---- L7: Fault Latched / E-Stop Strobe ----
void applyFaultStrobe(LightRgb leds[LED_TOTAL_COUNT], float dt) {
  gClk.faultBlink = advancePhase(gClk.faultBlink, dt, 2.0f);
  fillSolid(leds, (gClk.faultBlink < 0.40f) ? rgbOf(255, 0, 0) : rgbOf(18, 0, 0));
}

// ---- L5b: Locked Ambient (STATE_LOCKED) ----
// The deliberate opposite of the L7 strobe: one full breath every 4 s (0.25 Hz), deep
// cool blue, an almost black floor with a gentle peak. A locked/parked car must read as
// "asleep" - quiet, clearly non-alerting, and drawing very little current - while the
// 2 Hz full-red L7 fault flash stays unmistakable.
constexpr float   LOCK_AMBIENT_BREATH_HZ  = 0.25f; // 4 s per breath (slow, never a blink)
constexpr float   LOCK_AMBIENT_OFFLINE_HZ = 0.125f; // v2.3.2-rc5 断连：8 s per breath
constexpr uint8_t LOCK_AMBIENT_MAX_BRIGHT = 45;    // hard ceiling on the returned brightness
constexpr float   LOCK_AMBIENT_FLOOR      = 0.035f; // near-black at the bottom of the breath
constexpr float   LOCK_AMBIENT_SWING      = 0.300f; // gentle peak gain on top of the floor

// T-002: appLinked 由统一状态字显式传入（覆盖层可以只改这一帧的配色，不改 gAppLinked）。
// 默认调用方传的就是 lightingSetAppLinked 的值，故既有行为逐像素不变。
void applyLockedAmbient(LightRgb leds[LED_TOTAL_COUNT], float dt, bool appLinked) {
  // v2.3.2-rc5: 同一套亮度曲线换色——冷蓝 = App 还连着，暖橙 = App 已断开。
  // 两套配色的峰值都压在 LOCK_AMBIENT_MAX_BRIGHT 以下，功耗与该亮度观感保持一致。
  const float hz = appLinked ? LOCK_AMBIENT_BREATH_HZ : LOCK_AMBIENT_OFFLINE_HZ;
  gClk.breath = advancePhase(gClk.breath, dt, hz);
  const float breath = 0.5f - 0.5f * cosf(gClk.breath * TWO_PI_F); // 0..1 sinusoid
  const float amp    = LOCK_AMBIENT_FLOOR + LOCK_AMBIENT_SWING * breath;

  const LightRgb deep = appLinked ? rgbOf(0, 10, 34)   : rgbOf(12, 7, 2);    // sleep blue / ember
  const LightRgb tip  = appLinked ? rgbOf(0, 105, 230) : rgbOf(110, 58, 10); // peak tint

  // Front signature bar: brightest in the middle, fading towards both ends.
  for (uint8_t x = 0; x < 16; x++) {
    const uint8_t d = (x < 8) ? static_cast<uint8_t>(7 - x) : static_cast<uint8_t>(x - 8);
    const float e = static_cast<float>(d) / 7.0f;
    leds[idxFront(x)] = mul1(mixf(tip, deep, e), amp * (1.0f - 0.45f * e));
  }

  // Underglow: symmetric left/right swell, no chase and no direction.
  const LightRgb under = mixf(deep, tip, 0.55f);
  for (uint8_t y = 0; y < 16; y++) {
    const float g = static_cast<float>(y) / 15.0f;
    const float sinc = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.breath + g * 3.14159265f);
    const float v = amp * (0.72f + 0.28f * sinc);
    leds[idxUnderL(y)] = mul1(under, v);
    leds[idxUnderR(y)] = mul1(under, v);
  }

  // Rear 4x18 panel: flat dim wash so the tail stays uniformly asleep.
  const LightRgb rear = mul1(mixf(deep, tip, 0.22f), amp * 1.10f);
  for (uint8_t col = 0; col < 18; col++) {
    for (uint8_t row = 0; row < 4; row++) leds[rearXY(col, row)] = rear;
  }
}

// ============================================================================
//  内部公共只读遥测归一化辅助函数（纯函数、无跨帧状态）
// ============================================================================

static inline float telMeanSignedRpm(const CarTelemetry& tel) {
  return 0.25f * (tel.wheelRpm[0] + tel.wheelRpm[1] +
                  tel.wheelRpm[2] + tel.wheelRpm[3]);
}

static inline float telMeanAbsRpm(const CarTelemetry& tel) {
  return 0.25f * (fabsf(tel.wheelRpm[0]) + fabsf(tel.wheelRpm[1]) +
                  fabsf(tel.wheelRpm[2]) + fabsf(tel.wheelRpm[3]));
}

static inline float telSpeedNorm(const CarTelemetry& tel, float maxRpm = 450.0f) {
  return clamp01(telMeanAbsRpm(tel) / maxRpm);
}

static inline float telYawNorm(const CarTelemetry& tel, float maxDps = 180.0f) {
  float v = tel.yawRateDps / maxDps;
  if (v > 1.0f) v = 1.0f;
  if (v < -1.0f) v = -1.0f;
  return v;
}

static inline float telSlipNorm(const CarTelemetry& tel, float maxDeg = 40.0f) {
  return clamp01(fabsf(tel.slipEstDeg) / maxDeg);
}

// 左右轮差速归一化：正值表示左侧更快，负值表示右侧更快
static inline float telLrDiffNorm(const CarTelemetry& tel, float maxDiff = 200.0f) {
  const float leftAbs  = 0.5f * (fabsf(tel.wheelRpm[0]) + fabsf(tel.wheelRpm[2]));
  const float rightAbs = 0.5f * (fabsf(tel.wheelRpm[1]) + fabsf(tel.wheelRpm[3]));
  float d = (leftAbs - rightAbs) / maxDiff;
  if (d > 1.0f) d = 1.0f;
  if (d < -1.0f) d = -1.0f;
  return d;
}

// 确定性整数哈希 -> [0.0f, 1.0f)，用于像素/雨滴错相，绝不调用 random()
static inline float detHash01(uint32_t seed) {
  uint32_t x = seed * 747796405u + 2891336453u;
  x = ((x >> ((x >> 28u) + 4u)) ^ x) * 277803737u;
  x = (x >> 22u) ^ x;
  return static_cast<float>(x & 0xFFFFu) / 65536.0f;
}

// 统一三色解包：确保 bg/primary/secondary 严格对应底光/主光/高光
struct UnpackedPal {
  LightRgb bg;
  LightRgb pri;
  LightRgb sec;
};

static inline UnpackedPal unpackPalette(const LightModePalette& p) {
  return UnpackedPal{ rgbFromHex(p.bg), rgbFromHex(p.primary), rgbFromHex(p.secondary) };
}

// ============================================================================
//  一、已有灯效 Mode 0..7 改色清晰化 + 运动状态联动升级版
//  （均保留与 2.3.2-rc8 兼容的函数名与 gActivePal 接入方式）
// ============================================================================

// ---- Mode 0: 穹光呼吸（保留街车/漂移差异 + 速度加快呼吸 + 清晰三色分层）----
static void renderDomeBreathUpgraded(LightRgb leds[LED_TOTAL_COUNT],
                                     const CarTelemetry& tel,
                                     float dt) {
  const bool driftWarm = (tel.activeMode == MODE_DRIFT_NORMAL) ||
                         (tel.activeMode == MODE_DRIFT_FORZA);
  const LightModePalette p = gActivePal
      ? *gActivePal
      : (driftWarm ? LightModePalette{ 0x2A060Cu, 0xE8122Au, 0xFF8844u }
                   : kFactoryModePalettes[0]);
  const UnpackedPal c = unpackPalette(p);

  const float spd = telSpeedNorm(tel, 450.0f);
  const float yaw = telYawNorm(tel, 180.0f);
  gClk.breath    = advancePhase(gClk.breath, dt, (driftWarm ? 0.30f : 0.22f) + 0.35f * spd);
  gClk.domeFlow1 = advancePhase(gClk.domeFlow1, dt, (driftWarm ? 0.55f : 0.18f) + 0.55f * spd);
  gClk.domeFlow2 = advancePhase(gClk.domeFlow2, dt, (driftWarm ? 0.38f : 0.11f) + 0.35f * spd);

  const float breath = 0.5f - 0.5f * cosf(gClk.breath * TWO_PI_F);
  const float amp    = driftWarm ? (0.24f + 0.76f * breath) : (0.65f + 0.35f * breath);

  // 前脸 1x16：主光 primary 为 DRL 主体，中央高光由 secondary 点亮
  for (uint8_t x = 0; x < 16; x++) {
    const float ux = (static_cast<float>(x) - 7.5f) / 7.5f;
    const float e  = fabsf(ux);
    const LightRgb base = mixf(c.sec, c.pri, clamp01(e * 1.15f));
    leds[idxFront(x)] = mul1(mixf(c.bg, base, 0.85f - 0.35f * e), amp);
  }

  // 底盘 2x16：bg 作为清晰可见的常驻底光，primary 做纵向呼吸波，过弯外侧微增亮
  const float gainL = 0.85f + 0.15f * clamp01(-yaw);
  const float gainR = 0.85f + 0.15f * clamp01(yaw);
  for (uint8_t y = 0; y < 16; y++) {
    const float g = static_cast<float>(y) / 15.0f;
    const float wave = 0.5f + 0.5f * sinf(TWO_PI_F * (gClk.domeFlow1 - g * 0.65f));
    const float blend = (driftWarm || spd > 0.08f) ? (0.35f + 0.50f * wave) : (0.25f + 0.25f * (1.0f - g));
    const LightRgb col = mixf(c.bg, c.pri, blend);
    leds[idxUnderL(y)] = mul1(col, amp * gainL * (1.0f - 0.22f * g));
    leds[idxUnderR(y)] = mul1(col, amp * gainR * (1.0f - 0.22f * g));
  }

  // 尾矩阵 4x18：外框 primary 呼吸，内底 bg 清晰可见（0.55..0.80），双流光纯用 secondary（去硬混白）
  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t col = 0; col < 18; col++) {
      const bool frame = (r == 0 || r == 3 || col == 0 || col == 17);
      if (frame) {
        const float w = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.domeFlow1 - (r * 1.1f + col * 0.32f));
        leds[rearXY(col, r)] = mul1(mixf(c.bg, c.pri, 0.45f + 0.55f * w), amp * 0.85f);
      } else {
        leds[rearXY(col, r)] = mul1(c.bg, 0.55f + 0.25f * amp);
      }
    }
  }
  const float head1 = gClk.domeFlow1 * 18.0f;
  const float head2 = gClk.domeFlow2 * 18.0f;
  for (uint8_t r = 1; r <= 2; r++) {
    for (uint8_t col = 1; col <= 16; col++) {
      float d1 = fabsf(static_cast<float>(col) - head1);
      if (d1 > 9.0f) d1 = 18.0f - d1;
      float d2 = fabsf(static_cast<float>(col) - head2);
      if (d2 > 9.0f) d2 = 18.0f - d2;
      float g1 = clamp01(1.0f - d1 / 3.8f);
      float g2 = clamp01(1.0f - d2 / 5.2f);
      const float g = (g1 * g1 > g2 * g2 * 0.7f) ? (g1 * g1) : (g2 * g2 * 0.7f);
      if (g > 0.02f) {
        leds[rearXY(col, r)] = mixf(leds[rearXY(col, r)], c.sec, clamp01(g * amp * 0.92f));
      }
    }
  }
}

// ---- Mode 1: 星轨流光（三色驱动 + 转速控速与倒退反向 + 去硬混白）----
static void renderStarTrailUpgraded(LightRgb leds[LED_TOTAL_COUNT],
                                    const CarTelemetry& tel,
                                    float dt) {
  const UnpackedPal c = unpackPalette(gActivePal ? *gActivePal : kFactoryModePalettes[1]);
  const float meanRpm = telMeanSignedRpm(tel);
  const float spd     = telSpeedNorm(tel, 500.0f);
  const float dir     = (meanRpm < -15.0f) ? -1.0f : 1.0f;

  gClk.starFlow = advancePhase(gClk.starFlow, dt, 0.24f + 1.05f * spd);
  gClk.starHue  = advancePhase(gClk.starHue, dt, 0.12f);

  const float headPos = (dir > 0.0f ? gClk.starFlow : (1.0f - gClk.starFlow)) *
                        static_cast<float>(LED_TOTAL_COUNT);
  const float tailLen = 13.0f + 5.0f * spd;
  const float stride  = static_cast<float>(LED_TOTAL_COUNT) / 5.0f;

  for (uint16_t p = 0; p < LED_TOTAL_COUNT; p++) {
    float best = 0.0f;
    for (uint8_t k = 0; k < 5; k++) {
      const float d = wrapf(static_cast<float>(p) - headPos - static_cast<float>(k) * stride,
                            static_cast<float>(LED_TOTAL_COUNT));
      if (d < tailLen) {
        float f = 1.0f - d / tailLen;
        f *= f;
        if (f > best) best = f;
      }
    }
    const float bgBreath = 0.55f + 0.25f * sinf(TWO_PI_F * (gClk.starHue + static_cast<float>(p) / 40.0f));
    const LightRgb baseBg = mul1(c.bg, bgBreath);
    if (best <= 0.01f) {
      leds[loopLed(p)] = baseBg;
      continue;
    }
    // 尾迹用 primary，最亮头部平滑切到 secondary，彻底告别硬编码纯白
    const LightRgb comet = (best < 0.65f)
        ? mixf(baseBg, c.pri, best / 0.65f)
        : mixf(c.pri, c.sec, (best - 0.65f) / 0.35f);
    leds[loopLed(p)] = mul1(comet, 0.78f + 0.22f * spd);
  }
}

// ---- Mode 2: 夜雨烈焰（严格三色防泛白 + 车速/侧滑增强热核）----
static void renderNightFlameUpgraded(LightRgb leds[LED_TOTAL_COUNT],
                                     const CarTelemetry& tel,
                                     float dt) {
  const UnpackedPal c = unpackPalette(gActivePal ? *gActivePal : kFactoryModePalettes[2]);
  const float spd  = telSpeedNorm(tel, 450.0f);
  const float slip = telSlipNorm(tel, 35.0f);
  const float heatBoost = clamp01(0.55f * spd + 0.45f * slip);

  gClk.flameRise = advancePhase(gClk.flameRise, dt, 1.15f + 0.85f * heatBoost);
  gClk.flameHeat = advancePhase(gClk.flameHeat, dt, 0.55f + 0.45f * heatBoost);

  for (uint8_t x = 0; x < 16; x++) {
    const float w = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.flameHeat - static_cast<float>(x) * 0.42f);
    const LightRgb col = (w < 0.6f) ? mixf(c.bg, c.pri, w / 0.6f)
                                    : mixf(c.pri, c.sec, (w - 0.6f) / 0.4f);
    leds[idxFront(x)] = mul1(col, 0.65f + 0.35f * w);
  }
  for (uint8_t y = 0; y < 16; y++) {
    const float wL = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.flameHeat + static_cast<float>(y) * 0.34f);
    const float wR = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.flameHeat + static_cast<float>(y) * 0.34f + 0.9f);
    leds[idxUnderL(y)] = mul1(mixf(c.bg, mixf(c.pri, c.sec, 0.35f * wL), 0.35f + 0.65f * wL), 0.68f + 0.32f * wL);
    leds[idxUnderR(y)] = mul1(mixf(c.bg, mixf(c.pri, c.sec, 0.35f * wR), 0.35f + 0.65f * wR), 0.68f + 0.32f * wR);
  }
  const float cx = 8.5f, cy = 1.5f;
  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t col = 0; col < 18; col++) {
      const float dx = static_cast<float>(col) - cx;
      const float dy = (static_cast<float>(r) - cy) * 1.8f;
      const float dist = sqrtf(dx * dx + dy * dy);
      const float heat = clamp01(1.0f - dist / (9.5f + 2.0f * heatBoost));
      const float ring = 1.0f - wrapf(dist * 0.27f - gClk.flameRise, 1.0f);
      const float wave = ring * ring * ring * heat;
      const float core = expf(-dist * dist * (0.30f - 0.10f * heatBoost)) *
                         (0.60f + 0.40f * sinf(TWO_PI_F * gClk.flameRise * 2.0f));
      const float intensity = clamp01(0.22f + 0.55f * heat * 0.6f + 0.70f * wave + 0.55f * core);
      LightRgb out = (intensity < 0.55f)
          ? mixf(c.bg, c.pri, intensity / 0.55f)
          : mixf(c.pri, c.sec, (intensity - 0.55f) / 0.45f);
      // 确定性雨丝闪点也走 secondary，不再写死蓝点
      if (sinf(TWO_PI_F * gClk.flameRise + static_cast<float>(col) * 1.7f + static_cast<float>(r) * 2.3f) > 0.94f) {
        out = mixf(out, c.sec, 0.65f);
      }
      leds[rearXY(col, r)] = mul1(out, 0.85f);
    }
  }
}

// ---- Mode 3: 警灯双闪（bg 控间隙底光 + 速度加快追击节拍 + 过弯外侧底盘增亮）----
static void renderPoliceStrobeUpgraded(LightRgb leds[LED_TOTAL_COUNT],
                                       const CarTelemetry& tel,
                                       float dt) {
  const UnpackedPal c = unpackPalette(gActivePal ? *gActivePal : kFactoryModePalettes[3]);
  const float spd = telSpeedNorm(tel, 450.0f);
  const float yaw = telYawNorm(tel, 180.0f);

  gClk.strobe = advancePhase(gClk.strobe, dt, 0.85f + 0.80f * spd);
  const float ph = gClk.strobe;
  const bool burstL = (ph < 0.35f);
  const bool burstR = (ph >= 0.50f && ph < 0.85f);
  const bool onL = burstL && ((static_cast<int>(ph * 18.0f) & 1) == 0);
  const bool onR = burstR && ((static_cast<int>((ph - 0.50f) * 18.0f) & 1) == 0);

  const LightRgb dimL = addSat(mul1(c.bg, 0.65f), mul1(c.pri, 0.14f));
  const LightRgb dimR = addSat(mul1(c.bg, 0.65f), mul1(c.sec, 0.14f));
  const float underGainL = 0.48f + 0.32f * clamp01(-yaw);
  const float underGainR = 0.48f + 0.32f * clamp01(yaw);

  for (uint8_t x = 0; x < 16; x++) {
    const bool leftZone = (x < 8);
    leds[idxFront(x)] = (onL && leftZone) ? c.pri : ((onR && !leftZone) ? c.sec : (leftZone ? dimL : dimR));
  }
  for (uint8_t y = 0; y < 16; y++) {
    leds[idxUnderL(y)] = onL ? mul1(c.pri, underGainL) : dimL;
    leds[idxUnderR(y)] = onR ? mul1(c.sec, underGainR) : dimR;
  }
  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t col = 0; col < 18; col++) {
      const bool leftZone = (col < 9);
      leds[rearXY(col, r)] = (onL && leftZone) ? c.pri : ((onR && !leftZone) ? c.sec : (leftZone ? dimL : dimR));
    }
  }
}

// ---- Mode 4: 自定义（兼容单色 customRgb + 自定义三色板时升级双/三色 + 车速微加成）----
static void renderCustomEffectUpgraded(LightRgb leds[LED_TOTAL_COUNT],
                                       const CarTelemetry& tel,
                                       float dt,
                                       uint32_t rgb,
                                       uint8_t pattern,
                                       uint8_t speed) {
  const bool useTriPal = (gActivePal != nullptr);
  const LightRgb pri = useTriPal ? rgbFromHex(gActivePal->primary) : rgbFromHex(rgb);
  const LightRgb bg  = useTriPal ? rgbFromHex(gActivePal->bg)      : mul1(pri, 0.10f);
  const LightRgb sec = useTriPal ? rgbFromHex(gActivePal->secondary) : pri;

  const float spdSetting = static_cast<float>((speed < 1) ? 1 : (speed > 10 ? 10 : speed));
  const float carSpd = telSpeedNorm(tel, 450.0f);
  gClk.custom = advancePhase(gClk.custom, dt, 0.20f + spdSetting * 0.16f + 0.35f * carSpd);

  switch (pattern & 0x03u) {
    case 0:
      fillSolid(leds, useTriPal ? mixf(bg, pri, 0.85f) : pri);
      break;
    case 1: {
      const float wave = 0.5f - 0.5f * cosf(gClk.custom * TWO_PI_F);
      const LightRgb col = useTriPal
          ? ((wave < 0.7f) ? mixf(bg, pri, wave / 0.7f) : mixf(pri, sec, (wave - 0.7f) / 0.3f))
          : mul1(pri, 0.14f + 0.86f * wave);
      fillSolid(leds, col);
      break;
    }
    case 2: {
      const float head = gClk.custom * static_cast<float>(LED_TOTAL_COUNT);
      for (uint16_t p = 0; p < LED_TOTAL_COUNT; p++) {
        const float dist = wrapf(head - static_cast<float>(p), static_cast<float>(LED_TOTAL_COUNT));
        LightRgb col = bg;
        if (dist < 18.0f) {
          const float f = 1.0f - (dist / 18.0f);
          const float f2 = f * f;
          col = (f2 < 0.70f) ? mixf(bg, pri, f2 / 0.70f)
                             : mixf(pri, sec, (f2 - 0.70f) / 0.30f);
        }
        leds[loopLed(p)] = col;
      }
      break;
    }
    default: {
      const uint8_t shift = static_cast<uint8_t>(gClk.custom * 256.0f);
      for (uint16_t p = 0; p < LED_TOTAL_COUNT; p++) {
        const uint8_t hue = static_cast<uint8_t>((p * 256u) / LED_TOTAL_COUNT + shift);
        leds[loopLed(p)] = hsvToRgb(hue, 245, 235);
      }
      break;
    }
  }
}

// ---- Mode 5: 赛博脉冲（全车铺 bg 底场 + primary 扫描框 + secondary 波峰/内芯 + 转向偏斜）----
static void renderCyberPulseUpgraded(LightRgb leds[LED_TOTAL_COUNT],
                                     const CarTelemetry& tel,
                                     float dt) {
  const UnpackedPal c = unpackPalette(gActivePal ? *gActivePal : kFactoryModePalettes[5]);
  float normV = telMeanSignedRpm(tel) / 320.0f;
  if (normV > 1.0f) normV = 1.0f;
  if (normV < -1.0f) normV = -1.0f;
  const float yaw = telYawNorm(tel, 180.0f);

  gClk.cyberScan  = advancePhase(gClk.cyberScan, dt, 0.75f + 0.45f * fabsf(normV));
  gClk.cyberUnder = advancePhase(gClk.cyberUnder, dt, 0.35f + 1.15f * fabsf(normV));

  // 转向时扫描中心略向弯心偏移
  const float center = clamp01(0.5f + 0.42f * sinf(gClk.cyberScan * TWO_PI_F) + 0.22f * yaw);
  for (uint8_t x = 0; x < 16; x++) {
    const float ux = static_cast<float>(x) / 15.0f;
    const float d  = ux - center;
    const float i  = expf(-20.0f * d * d);
    leds[idxFront(x)] = mixf(mul1(c.bg, 0.75f), mixf(c.pri, c.sec, i * i), clamp01(0.25f + 0.75f * i));
  }
  const float dir = (normV < -0.05f) ? -1.0f : 1.0f;
  for (uint8_t y = 0; y < 16; y++) {
    const float uy = static_cast<float>(y) / 15.0f;
    const float ph = wrapf(gClk.cyberUnder * dir - uy, 1.0f);
    const float c0 = 0.5f + 0.5f * cosf(ph * TWO_PI_F);
    const float w  = c0 * c0;
    const LightRgb col = (w < 0.55f) ? mixf(mul1(c.bg, 0.75f), c.pri, w / 0.55f)
                                     : mixf(c.pri, c.sec, (w - 0.55f) / 0.45f);
    leds[idxUnderL(y)] = col;
    leds[idxUnderR(y)] = col;
  }
  for (uint8_t r = 0; r < 4; r++) {
    const bool outer = (r == 0 || r == 3);
    for (uint8_t col = 0; col < 18; col++) {
      const float uc = static_cast<float>(col) / 17.0f;
      const float d  = uc - center;
      const float i  = expf(-15.0f * d * d);
      if (outer) {
        leds[rearXY(col, r)] = mixf(mul1(c.bg, 0.65f), c.pri, 0.20f + 0.80f * i);
      } else {
        const float core = clamp01(1.0f - fabsf(uc - 0.5f) * 1.5f);
        leds[rearXY(col, r)] = mixf(mul1(c.bg, 0.55f), c.sec, 0.18f + 0.68f * core);
      }
    }
  }
}

// ---- Mode 6: 极光波浪（修复无视 bg / 饱和度写死 / 色相绕圈；三色平滑插值 + 车速/侧滑联动）----
static void renderAuroraWaveUpgraded(LightRgb leds[LED_TOTAL_COUNT],
                                     const CarTelemetry& tel,
                                     float dt) {
  const UnpackedPal c = unpackPalette(gActivePal ? *gActivePal : kFactoryModePalettes[6]);
  const float spd  = telSpeedNorm(tel, 450.0f);
  const float slip = telSlipNorm(tel, 40.0f);

  gClk.aurora1 = advancePhase(gClk.aurora1, dt, 0.18f + 0.40f * spd);
  gClk.aurora2 = advancePhase(gClk.aurora2, dt, 0.29f + 0.55f * spd);

  for (uint16_t p = 0; p < LED_TOTAL_COUNT; p++) {
    const float q  = static_cast<float>(p) / static_cast<float>(LED_TOTAL_COUNT);
    const float w1 = sinf(TWO_PI_F * (gClk.aurora1 + 2.0f * q));
    const float w2 = sinf(TWO_PI_F * (gClk.aurora2 - 3.0f * q));
    const float a  = clamp01(0.5f + 0.28f * w1 + 0.22f * w2 + 0.15f * slip);
    // 分段三色平滑过渡：0..0.5 走 bg->primary，0.5..1.0 走 primary->secondary
    const LightRgb col = (a < 0.5f)
        ? mixf(c.bg, c.pri, a * 2.0f)
        : mixf(c.pri, c.sec, (a - 0.5f) * 2.0f);
    const float luma = 0.35f + 0.65f * a;
    leds[loopLed(p)] = mul1(col, luma);
  }
}

// ---- Mode 7: 赛道遥测（全三色接管 + 静止怠速可预览三色 + RPM/Yaw/Slip 实时可视化）----
static void renderTrackTelemetryUpgraded(LightRgb leds[LED_TOTAL_COUNT],
                                         const CarTelemetry& tel,
                                         float dt) {
  const UnpackedPal c = unpackPalette(gActivePal ? *gActivePal : kFactoryModePalettes[7]);
  const float speedNorm = telSpeedNorm(tel, 450.0f);
  const float yawNorm   = telYawNorm(tel, 180.0f);
  const float slipNorm  = telSlipNorm(tel, 45.0f);

  gClk.telemetryShift = advancePhase(gClk.telemetryShift, dt, 1.2f + 4.3f * speedNorm);
  const float idlePulse = 0.5f + 0.5f * sinf(gClk.telemetryShift * TWO_PI_F);
  // 静止时保留 0.28 的怠速可见宽度，确保拿手机调色时立刻看到 primary 与 secondary
  const float activeBar = (speedNorm > 0.28f) ? speedNorm : (0.22f + 0.08f * idlePulse);

  for (uint8_t x = 0; x < 16; x++) {
    const float dx = fabsf(static_cast<float>(x) - 7.5f) / 7.5f;
    if (dx <= activeBar) {
      leds[idxFront(x)] = mixf(c.pri, c.sec, dx);
    } else {
      leds[idxFront(x)] = mul1(c.bg, 0.70f);
    }
  }
  const float leftGain  = 0.35f + 0.65f * clamp01(-yawNorm);
  const float rightGain = 0.35f + 0.65f * clamp01(yawNorm);
  for (uint8_t y = 0; y < 16; y++) {
    const float g = static_cast<float>(y) / 15.0f;
    const LightRgb uCol = mixf(c.bg, c.pri, 0.30f + 0.70f * (1.0f - g * 0.4f));
    leds[idxUnderL(y)] = mul1(mixf(uCol, c.sec, clamp01(-yawNorm) * 0.65f), leftGain);
    leds[idxUnderR(y)] = mul1(mixf(uCol, c.sec, clamp01(yawNorm) * 0.65f), rightGain);
  }
  const bool shiftFlash = (speedNorm > 0.90f) && (gClk.telemetryShift < 0.5f);
  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t col = 0; col < 18; col++) {
      if (r <= 1) {
        const float uc = fabsf(static_cast<float>(col) - 8.5f) / 8.5f;
        if (shiftFlash) {
          leds[rearXY(col, r)] = mul1(c.sec, 0.90f);
        } else if (uc <= activeBar) {
          leds[rearXY(col, r)] = mul1(mixf(c.pri, c.sec, uc), 0.72f);
        } else {
          leds[rearXY(col, r)] = mul1(c.bg, 0.65f);
        }
      } else {
        // 下两行展示侧滑热度，静止时保底显示 bg->secondary 柔光，克制亮度给 L1 留余量
        const float slipVis = 0.25f + 0.75f * slipNorm;
        leds[rearXY(col, r)] = mul1(mixf(c.bg, c.sec, slipVis), 0.55f);
      }
    }
  }
}

// ============================================================================
//  二、新增灯效 Mode 8..11（严格遵循规格 §7.1 纯函数签名 + 薄包装）
// ============================================================================

// ---- Mode 8: 参量像素 (Parametric Pixel) ----
// 灵感：IONIQ 5/6 参数化像素 + 数字 OLED 分段灯语
// 联动：activeProfile (麦轮规整 vs 漂移边缘增强)、wheelRpm 滚动+左右差速、slipEstDeg/yawRateDps 重心横移
static constexpr LightModePalette kFactoryPaletteForParametricPixel = kFactoryModePalettes[8];

static void renderParametricPixel(LightRgb* out,
                                  const CarTelemetry& tel,
                                  float t,
                                  const LightModePalette& pal) {
  const UnpackedPal c = unpackPalette(pal);
  const float spd    = telSpeedNorm(tel, 450.0f);
  const float lrDiff = telLrDiffNorm(tel, 200.0f);
  const float yaw    = telYawNorm(tel, 180.0f);
  const float slip   = telSlipNorm(tel, 35.0f);
  const bool  drift  = (tel.activeProfile == PROFILE_DRIFT);

  gClk.pixelPhase = advancePhase(gClk.pixelPhase, t, 0.37f + 0.75f * spd);

  // 1) 前脸 1x16：8 组双颗像素块（b=0..7）对称呼吸，漂移模式下边缘像素能量增强
  for (uint8_t x = 0; x < 16; x++) {
    const uint8_t blk = static_cast<uint8_t>(x / 2);
    const float symDist = fabsf(static_cast<float>(blk) - 3.5f) / 3.5f; // 0(中)..1(边)
    const float wave = 0.5f + 0.5f * sinf(TWO_PI_F * (gClk.pixelPhase - symDist * 0.45f));
    const float edgeBoost = drift ? (0.35f * symDist) : 0.0f;
    const float level = clamp01(0.28f + 0.58f * wave + edgeBoost);
    const LightRgb col = (level < 0.72f)
        ? mixf(c.bg, c.pri, level / 0.72f)
        : mixf(c.pri, c.sec, (level - 0.72f) / 0.28f);
    out[idxFront(x)] = mul1(col, 0.45f + 0.55f * level);
  }

  // 2) 底盘 2x16：每 2 颗为一格的像素光栅向后滚动，左右轮差速调明暗
  const float gainL = clamp01(0.82f + 0.18f * lrDiff);
  const float gainR = clamp01(0.82f - 0.18f * lrDiff);
  for (uint8_t y = 0; y < 16; y++) {
    const uint8_t seg = static_cast<uint8_t>(y / 2); // 0..7
    const float ph = wrapf(static_cast<float>(seg) / 8.0f - gClk.pixelPhase, 1.0f);
    const float pulse = 0.5f + 0.5f * cosf(ph * TWO_PI_F);
    const float cell = pulse * pulse;
    const LightRgb col = (cell < 0.70f)
        ? mixf(c.bg, c.pri, 0.20f + 0.80f * (cell / 0.70f))
        : mixf(c.pri, c.sec, (cell - 0.70f) / 0.30f);
    out[idxUnderL(y)] = mul1(col, (0.40f + 0.60f * cell) * gainL);
    out[idxUnderR(y)] = mul1(col, (0.40f + 0.60f * cell) * gainR);
  }

  // 3) 尾矩阵 4x18：9 组 2x2 参数化像素块（colGrp=0..8, rowGrp=0..1）错落明灭
  //    侧滑/偏航时高亮重心向甩尾外侧横移，亮度克制在 <=0.75 给 L1/L0.5 留余量
  const float focusGrp = clamp01(0.5f + 0.38f * yaw) * 8.0f;
  for (uint8_t r = 0; r < 4; r++) {
    const uint8_t rGrp = static_cast<uint8_t>(r / 2);
    for (uint8_t col = 0; col < 18; col++) {
      const uint8_t cGrp = static_cast<uint8_t>(col / 2);
      const float seed = detHash01(static_cast<uint32_t>(cGrp * 7u + rGrp * 31u + 13u));
      const float w = 0.5f + 0.5f * sinf(TWO_PI_F * (gClk.pixelPhase + seed));
      const float distFocus = fabsf(static_cast<float>(cGrp) - focusGrp) / 8.0f;
      const float bias = clamp01(1.0f - distFocus * (0.65f + 0.55f * slip));
      const float lvl = clamp01(0.22f + 0.55f * w + 0.32f * bias * (0.35f + 0.65f * slip));
      const LightRgb blkCol = (lvl < 0.72f)
          ? mixf(c.bg, c.pri, lvl / 0.72f)
          : mixf(c.pri, c.sec, (lvl - 0.72f) / 0.28f);
      out[rearXY(col, r)] = mul1(blkCol, 0.74f);
    }
  }
}

static void renderParametricPixelFrame(LightRgb leds[LED_TOTAL_COUNT],
                                       const CarTelemetry& tel,
                                       float dt) {
  const LightModePalette p = gActivePal ? *gActivePal : kFactoryPaletteForParametricPixel;
  renderParametricPixel(leds, tel, dt, p);
}

// ---- Mode 9: 矩阵微雨 (Cyber Rain) ----
// 灵感：4x18 专属 2D 数字微雨 + 雨夜水洼反光
// 联动：wheelRpm 加快雨落并拉长底盘反光流线、yawRateDps 引发尾部雨丝微倾
static constexpr LightModePalette kFactoryPaletteForCyberRain = kFactoryModePalettes[9];

static void renderCyberRain(LightRgb* out,
                            const CarTelemetry& tel,
                            float t,
                            const LightModePalette& pal) {
  const UnpackedPal c = unpackPalette(pal);
  const float spd = telSpeedNorm(tel, 450.0f);
  const float yaw = telYawNorm(tel, 180.0f);

  gClk.rainPhase = advancePhase(gClk.rainPhase, t, 0.53f + 0.85f * spd);

  // 1) 前脸 1x16：柔和雾灯底光 bg/primary + 确定性雨丝高光点滑过
  for (uint8_t x = 0; x < 16; x++) {
    const float ux = static_cast<float>(x) / 15.0f;
    const float w = 0.5f + 0.5f * sinf(TWO_PI_F * (gClk.rainPhase * 0.5f + ux * 2.0f));
    const float dropPos = wrapf(gClk.rainPhase * 2.0f + detHash01(x * 19u + 3u), 1.0f);
    const float glint = (dropPos < 0.14f) ? (1.0f - dropPos / 0.14f) : 0.0f;
    LightRgb col = mixf(c.bg, c.pri, 0.30f + 0.45f * w);
    col = mixf(col, c.sec, glint * glint * 0.85f);
    out[idxFront(x)] = mul1(col, 0.55f + 0.45f * clamp01(w * 0.5f + glint));
  }

  // 2) 底盘 2x16：静止呈水洼反光涟漪，行驶时随 wheelRpm 拉长成向后流动的雨夜光带
  const float freqY = 2.6f - 1.4f * spd;
  for (uint8_t y = 0; y < 16; y++) {
    const float uy = static_cast<float>(y) / 15.0f;
    const float rL = 0.5f + 0.5f * sinf(TWO_PI_F * (uy * freqY - gClk.rainPhase * 2.0f));
    const float rR = 0.5f + 0.5f * sinf(TWO_PI_F * (uy * freqY - gClk.rainPhase * 2.0f + 0.37f));
    const float pL = rL * rL;
    const float pR = rR * rR;
    const LightRgb colL = (pL < 0.72f) ? mixf(c.bg, c.pri, pL / 0.72f)
                                       : mixf(c.pri, c.sec, (pL - 0.72f) / 0.28f);
    const LightRgb colR = (pR < 0.72f) ? mixf(c.bg, c.pri, pR / 0.72f)
                                       : mixf(c.pri, c.sec, (pR - 0.72f) / 0.28f);
    out[idxUnderL(y)] = mul1(colL, 0.38f + 0.62f * pL);
    out[idxUnderR(y)] = mul1(colR, 0.38f + 0.62f * pR);
  }

  // 3) 尾矩阵 4x18：18 列确定性错相雨滴（无 random()），亮头 secondary + 尾迹 primary + 暗底 bg
  //    转向时用 yaw 对不同行施加轻微横向斜移；row 1..2 适度克制避免冲淡 L2 倒车白灯
  for (uint8_t r = 0; r < 4; r++) {
    const float rowScale = (r == 1 || r == 2) ? 0.72f : 0.85f;
    for (uint8_t col = 0; col < 18; col++) {
      // 随偏航产生轻微横向倾斜的虚拟列号
      const float skewCol = wrapf(static_cast<float>(col) + yaw * static_cast<float>(r) * 0.65f, 18.0f);
      const uint32_t colKey = static_cast<uint32_t>(skewCol);
      const float offset = detHash01(colKey * 37u + 11u);
      const float colSpd = 1.0f + detHash01(colKey * 53u + 7u); // 1.0..2.0 倍频
      // 每列雨头在 [0, 5.5) 间循环（4 行可见 + 1.5 行间隔）
      const float head = wrapf(gClk.rainPhase * colSpd + offset, 1.0f) * 5.5f;
      const float dist = head - static_cast<float>(r);
      LightRgb px = mul1(c.bg, 0.65f);
      if (dist >= 0.0f && dist < 2.6f) {
        const float tail = clamp01(1.0f - dist / 2.6f);
        if (dist < 0.65f) {
          px = mixf(c.pri, c.sec, 1.0f - dist / 0.65f);
        } else {
          px = mixf(mul1(c.bg, 0.65f), c.pri, tail * tail);
        }
      }
      out[rearXY(col, r)] = mul1(px, rowScale);
    }
  }
}

static void renderCyberRainFrame(LightRgb leds[LED_TOTAL_COUNT],
                                 const CarTelemetry& tel,
                                 float dt) {
  const LightModePalette p = gActivePal ? *gActivePal : kFactoryPaletteForCyberRain;
  renderCyberRain(leds, tel, dt, p);
}

// ---- Mode 10: 骑士扫描 (Knight Scanner) ----
// 灵感：经典 KITT 往复扫描灯条 + 概念车入弯偏视眼神（熔岩琥珀金避开刹车红）
// 联动：wheelRpm 加速扫频并把底盘切为向后地面流线（倒退反向）、yawRateDps 让前脸扫描中心向弯心偏移
static constexpr LightModePalette kFactoryPaletteForKnightScanner = kFactoryModePalettes[10];

static void renderKnightScanner(LightRgb* out,
                                const CarTelemetry& tel,
                                float t,
                                const LightModePalette& pal) {
  const UnpackedPal c = unpackPalette(pal);
  const float meanRpm = telMeanSignedRpm(tel);
  const float spd     = telSpeedNorm(tel, 450.0f);
  const float yaw     = telYawNorm(tel, 180.0f);
  const float dir     = (meanRpm < -15.0f) ? -1.0f : 1.0f;

  gClk.scannerPhase = advancePhase(gClk.scannerPhase, t, 0.47f + 0.90f * spd);

  // 解析式往复扫描位置与运动方向（用于构造无状态指数拖尾）
  const float angle = gClk.scannerPhase * TWO_PI_F;
  const float rawPos = 0.5f - 0.5f * cosf(angle); // 0..1 往复
  const float scanPos = clamp01(rawPos * 0.84f + 0.08f + 0.14f * yaw);
  const float scanVel = sinf(angle); // >0 向右，<0 向左

  // 1) 前脸 1x16：高辨识度扫描核（secondary）+ 方向性拖尾（primary）+ 暗底（bg）
  for (uint8_t x = 0; x < 16; x++) {
    const float ux = static_cast<float>(x) / 15.0f;
    const float delta = ux - scanPos;
    // 运动后方拖尾更长，前方收束更利落
    const bool trailing = (scanVel >= 0.0f) ? (delta <= 0.0f) : (delta >= 0.0f);
    const float decay = trailing ? 14.0f : 42.0f;
    const float beam = expf(-decay * delta * delta);
    const LightRgb col = (beam < 0.65f)
        ? mixf(mul1(c.bg, 0.72f), c.pri, beam / 0.65f)
        : mixf(c.pri, c.sec, (beam - 0.65f) / 0.35f);
    out[idxFront(x)] = mul1(col, 0.35f + 0.65f * beam);
  }

  // 2) 底盘 2x16：静止为沉稳呼吸，起步后切换为沿车身方向掠过的速度流线
  const float breath = 0.5f + 0.5f * cosf(angle);
  for (uint8_t y = 0; y < 16; y++) {
    const float uy = static_cast<float>(y) / 15.0f;
    const float flowPh = wrapf(uy - gClk.scannerPhase * 2.0f * dir, 1.0f);
    const float streak = expf(-18.0f * (flowPh - 0.25f) * (flowPh - 0.25f));
    const float motionMix = clamp01(spd * 2.5f);
    const float lvl = (1.0f - motionMix) * (0.25f + 0.35f * breath) +
                      motionMix * (0.18f + 0.82f * streak);
    const LightRgb col = (lvl < 0.72f)
        ? mixf(mul1(c.bg, 0.75f), c.pri, lvl / 0.72f)
        : mixf(c.pri, c.sec, (lvl - 0.72f) / 0.28f);
    out[idxUnderL(y)] = col;
    out[idxUnderR(y)] = col;
  }

  // 3) 尾矩阵 4x18：row 1..2 对称双光点反向巡航，row 0/3 为暗底镶边，不抢刹车/转向
  const float leftOrb  = 0.08f + 0.38f * rawPos;
  const float rightOrb = 0.92f - 0.38f * rawPos;
  for (uint8_t r = 0; r < 4; r++) {
    const bool midRow = (r == 1 || r == 2);
    for (uint8_t col = 0; col < 18; col++) {
      const float uc = static_cast<float>(col) / 17.0f;
      if (!midRow) {
        const float edge = 0.35f + 0.25f * breath;
        out[rearXY(col, r)] = mul1(mixf(c.bg, c.pri, 0.20f), edge);
      } else {
        const float dL = uc - leftOrb;
        const float dR = uc - rightOrb;
        const float iL = expf(-38.0f * dL * dL);
        const float iR = expf(-38.0f * dR * dR);
        const float peak = (iL > iR) ? iL : iR;
        const LightRgb px = (peak < 0.65f)
            ? mixf(mul1(c.bg, 0.65f), c.pri, peak / 0.65f)
            : mixf(c.pri, c.sec, (peak - 0.65f) / 0.35f);
        out[rearXY(col, r)] = mul1(px, 0.78f);
      }
    }
  }
}

static void renderKnightScannerFrame(LightRgb leds[LED_TOTAL_COUNT],
                                     const CarTelemetry& tel,
                                     float dt) {
  const LightModePalette p = gActivePal ? *gActivePal : kFactoryPaletteForKnightScanner;
  renderKnightScanner(leds, tel, dt, p);
}

// ---- Mode 11: 离心光翼 (G-Force Horizon) ----
// 灵感：超跑动态底盘荷载转移 + 战斗机水平仪 HUD
// 联动：yawRateDps/slipEstDeg 驱动左右底盘荷载转移与前后光翼横移；wheelRpm 驱动纵向涌动
// 约束：尾矩阵亮度严格克制在 <=0.60，为 L1 漂移箭头 addSat 饱和叠加留足余量
static constexpr LightModePalette kFactoryPaletteForGForceHorizon = kFactoryModePalettes[11];

static void renderGForceHorizon(LightRgb* out,
                                const CarTelemetry& tel,
                                float t,
                                const LightModePalette& pal) {
  const UnpackedPal c = unpackPalette(pal);
  const float meanRpm = telMeanSignedRpm(tel);
  const float spd     = telSpeedNorm(tel, 450.0f);
  const float yaw     = telYawNorm(tel, 180.0f);
  const float slip    = telSlipNorm(tel, 35.0f);
  const float latLoad = clamp01(0.60f * fabsf(yaw) + 0.40f * slip);
  const float dir     = (meanRpm < -15.0f) ? -1.0f : 1.0f;

  gClk.gforcePhase = advancePhase(gClk.gforcePhase, t, 0.31f + 0.85f * spd);
  const float pulse = 0.5f + 0.5f * sinf(gClk.gforcePhase * TWO_PI_F);

  // 光核横向偏移：正 yaw/右转时重心左甩（离心侧），静止时在正中微呼吸
  const float center = clamp01(0.5f - 0.36f * yaw);

  // 1) 前脸 1x16：水平光核（secondary）向离心侧滑动并拉出 primary 渐消尾翼
  for (uint8_t x = 0; x < 16; x++) {
    const float ux = static_cast<float>(x) / 15.0f;
    const float d  = fabsf(ux - center);
    const float wing = expf(-(7.5f - 2.5f * latLoad) * d * d);
    const float core = expf(-30.0f * d * d);
    LightRgb col = mixf(mul1(c.bg, 0.72f), c.pri, wing);
    col = mixf(col, c.sec, clamp01(core * (0.55f + 0.45f * latLoad)));
    out[idxFront(x)] = mul1(col, 0.45f + 0.55f * clamp01(wing + 0.20f * pulse));
  }

  // 2) 底盘 2x16（核心高光爆发区）：左右荷载转移 + 纵向加速涌动
  const float loadL = clamp01(0.45f + 0.55f * clamp01(-yaw) + 0.25f * slip);
  const float loadR = clamp01(0.45f + 0.55f * clamp01(yaw)  + 0.25f * slip);
  for (uint8_t y = 0; y < 16; y++) {
    const float uy = static_cast<float>(y) / 15.0f;
    const float surge = 0.5f + 0.5f * sinf(TWO_PI_F * (uy * 1.25f - gClk.gforcePhase * dir));
    const float intensityL = clamp01(loadL * (0.55f + 0.45f * surge));
    const float intensityR = clamp01(loadR * (0.55f + 0.45f * surge));

    const LightRgb colL = (intensityL < 0.62f)
        ? mixf(mul1(c.bg, 0.75f), c.pri, intensityL / 0.62f)
        : mixf(c.pri, c.sec, (intensityL - 0.62f) / 0.38f);
    const LightRgb colR = (intensityR < 0.62f)
        ? mixf(mul1(c.bg, 0.75f), c.pri, intensityR / 0.62f)
        : mixf(c.pri, c.sec, (intensityR - 0.62f) / 0.38f);

    out[idxUnderL(y)] = colL;
    out[idxUnderR(y)] = colR;
  }

  // 3) 尾矩阵 4x18：战斗机水平仪光翼，亮度硬限 <=0.60 给 L1 漂移箭头 addSat 留足余量
  for (uint8_t r = 0; r < 4; r++) {
    const float rowWeight = (r == 1 || r == 2) ? 1.0f : 0.42f;
    for (uint8_t col = 0; col < 18; col++) {
      const float uc = static_cast<float>(col) / 17.0f;
      const float d  = fabsf(uc - center);
      const float wing = expf(-8.5f * d * d) * rowWeight;
      const float core = expf(-28.0f * d * d) * rowWeight;
      LightRgb px = mixf(mul1(c.bg, 0.60f), c.pri, wing);
      px = mixf(px, c.sec, clamp01(core * (0.50f + 0.50f * latLoad)));
      out[rearXY(col, r)] = mul1(px, 0.58f);
    }
  }
}

static void renderGForceHorizonFrame(LightRgb leds[LED_TOTAL_COUNT],
                                     const CarTelemetry& tel,
                                     float dt) {
  const LightModePalette p = gActivePal ? *gActivePal : kFactoryPaletteForGForceHorizon;
  renderGForceHorizon(leds, tel, dt, p);
}

// ============================================================================
//  T-002: 单一状态字 + 单一优先级分派
// ----------------------------------------------------------------------------
//  这里刻意保留「低优先级先画、高优先级后画 / 提前返回」的原绘制顺序，而不是按
//  优先级字面重排语句：
//    L8/L7/L5b 提前返回 → L0 → L0.5 → L2去抖 → L1 → L2灯 → L4b → L4 → L3 → L6
//  L3 必须在 L4/L4b 之后绘制；applyBrakeOverride / applyHandbrakeOverlay 的
//  c<4 / c>=14 让位逻辑原样不动（B-003 防线：双闪绝不能被刹车/基灯覆盖）。
//  语义无法安全等价的层（App 独有 FORWARD/STANDBY、无固件对应层）保留字段但不渲染。
// ============================================================================
struct LightFrameState {
  bool     fault       = false;
  bool     locked      = false;
  bool     unlockActive = false;  // L8 在 LOCKED 全画 / FAULT 只画地灯+尾底行
  int      unlockProgress = -1;
  bool     lowBattery  = false;
  uint8_t  turnSignal  = 0;
  bool     hazard      = false;
  bool     softBrake   = false;
  bool     realBrake   = false;
  bool     handbrake   = false;
  bool     reverse     = false;
  bool     driftSlip   = false;
  bool     forward     = false;  // 无固件灯层：只记录，不渲染
  bool     appLinked   = true;
  uint8_t  lightMode   = 0;
  uint8_t  brightness  = 0;
  uint32_t customRgb   = 0;
  uint8_t  customPattern = 0;
  uint8_t  customSpeed = 0;
  const LightMatrixOverlay* matrix = nullptr;
  float    dt          = 0.0f;
};

static uint8_t dispatchLightingLayers(LightRgb outLeds[LED_TOTAL_COUNT],
                                      const CarTelemetry& tel,
                                      const LightFrameState& s) {
  const float dt = s.dt;

  // ---- L7 FAULT：最高优先级，提前返回（红闪绝不能被覆盖层稀释）----
  if (s.fault) {
    applyFaultStrobe(outLeds, dt);
    if (s.unlockActive) {
      // L8-on-FAULT：只覆盖地灯 + 尾灯底行，前灯红闪保留（原路径，逐字保留）
      applyUnlockProgressOnFault(outLeds, s.unlockProgress);
      const uint8_t cap = mapPerceptualBrightness(s.brightness);
      return (cap > UNLOCK_PROGRESS_BRIGHT_CAP) ? UNLOCK_PROGRESS_BRIGHT_CAP : cap;
    }
    return mapPerceptualBrightness(s.brightness);
  }

  // ---- L8 解锁进度（LOCKED 全画）：原 :1724-1745 的提前返回分支 ----
  if (s.unlockActive && s.locked) {
    applyUnlockProgress(outLeds, s.unlockProgress);
    const uint8_t cap = mapPerceptualBrightness(s.brightness);
    return (cap > UNLOCK_PROGRESS_BRIGHT_CAP) ? UNLOCK_PROGRESS_BRIGHT_CAP : cap;
  }

  // ---- L5b LOCKED：提前返回，仍叠 L3/L6，硬顶 45 ----
  if (s.locked) {
    applyLockedAmbient(outLeds, dt, s.appLinked);
    applyAmberTurns(outLeds, s.turnSignal, s.hazard, dt);      // L3
    if (s.lowBattery) applyLowBatteryCorners(outLeds, dt);     // L6
    const uint8_t cap = mapPerceptualBrightness(s.brightness);
    return (cap > LOCK_AMBIENT_MAX_BRIGHT) ? LOCK_AMBIENT_MAX_BRIGHT : cap;
  }

  uint8_t effBright = s.brightness;
  if (s.lowBattery && effBright > 100) effBright = 100;

  // ---- L0 基灯：12 个渲染函数一律不动 ----
  gActivePal = (s.lightMode < LIGHT_MODE_COUNT && gModePalCustom[s.lightMode])
                   ? &gModePal[s.lightMode]
                   : nullptr;
  switch (s.lightMode) {
    case 0:  renderDomeBreathUpgraded(outLeds, tel, dt); break;
    case 1:  renderStarTrailUpgraded(outLeds, tel, dt); break;
    case 2:  renderNightFlameUpgraded(outLeds, tel, dt); break;
    case 3:  renderPoliceStrobeUpgraded(outLeds, tel, dt); break;
    case 4:  renderCustomEffectUpgraded(outLeds, tel, dt, s.customRgb, s.customPattern, s.customSpeed); break;
    case 5:  renderCyberPulseUpgraded(outLeds, tel, dt); break;
    case 6:  renderAuroraWaveUpgraded(outLeds, tel, dt); break;
    case 7:  renderTrackTelemetryUpgraded(outLeds, tel, dt); break;
    case 8:  renderParametricPixelFrame(outLeds, tel, dt); break;
    case 9:  renderCyberRainFrame(outLeds, tel, dt); break;
    case 10: renderKnightScannerFrame(outLeds, tel, dt); break;
    case 11: renderGForceHorizonFrame(outLeds, tel, dt); break;
    default: renderDomeBreathUpgraded(outLeds, tel, dt); break;
  }

  // ---- L0.5 尾矩阵字模 ----
  if (s.matrix != nullptr && s.matrix->enabled) {
    applyTailMatrixOverlay(outLeds, *s.matrix);
  }

  // 提前返回后这里只可能是 ARMED / SOFT_BRAKE；保留 L5 Guard 语义（恒为 true，
  // 但显式写出条件，避免把安全门改成无条件绘制）。
  const bool motionAllowed = !s.locked && !s.fault;

  // ---- L2 去抖（原样，gClk.reverseHoldMs 不动）----
  if (motionAllowed && s.reverse) {
    const uint32_t addMs = static_cast<uint32_t>(dt * 1000.0f + 0.5f);
    if (gClk.reverseHoldMs < 1000u) gClk.reverseHoldMs += addMs;
    if (gClk.reverseHoldMs >= 100u) gClk.reverseActive = true;
  } else {
    gClk.reverseHoldMs = 0;
    gClk.reverseActive = false;
  }

  // ---- L1 漂移箭阵 ----
  if (motionAllowed && s.driftSlip) applyDriftChevrons(outLeds, dt);

  // ---- L2 倒车灯 ----
  if (gClk.reverseActive) applyReverseLamps(outLeds);

  // ---- L4b 真刹车 / 手刹：让位逻辑保持原样 ----
  if (s.realBrake) {
    applyBrakeOverride(outLeds, s.turnSignal, s.hazard);
  } else if (s.handbrake) {
    applyHandbrakeOverlay(outLeds, s.turnSignal, s.hazard, dt);
  }

  // ---- L4 网络软刹 ----
  if (s.softBrake) applyBrakeOverride(outLeds, s.turnSignal, s.hazard);

  // ---- L3 转向 / 双闪：必须在 L4/L4b 之后；双闪永不被覆盖 ----
  applyAmberTurns(outLeds, s.turnSignal, s.hazard, dt);

  // ---- L6 低电四角 ----
  if (s.lowBattery) applyLowBatteryCorners(outLeds, dt);

  return mapPerceptualBrightness(effBright);
}

} // namespace

// ---- v2.3.1 解锁进度：公共设置入口（外部链接，供 net_ota.cpp 调用）----
void lightingSetUnlockProgress(int pct) {
  if (pct < 0) {
    gUnlockProgress = -1;
    gUnlockProgressStartState = 0xFF;
  } else {
    gUnlockProgress = (pct > 100) ? 100 : pct;
  }
  gUnlockProgressHoldSec = 0.0f;
}

int lightingGetUnlockProgress() { return gUnlockProgress; }

// ---- v2.3.2-rc5 锁车在线态：主循环每帧写入「App 是否还连着」----
void lightingSetAppLinked(bool linked) { gAppLinked = linked; }
bool lightingGetAppLinked() { return gAppLinked; }

// ---- T-002 全灯光状态字 ----
// 这是「额外输入」，不是对 lightingComputeFrame 参数的替换：gStateOverlay 的零值
// 缺省让每一帧都精确回落到重构前的 tel/参数组合（见 4.4 的 6 个往返单测）。
// 只改本文件内的内存副本：绝不写 NVS、绝不改 uiCfg.lightMode、绝不改 12 个基灯函数。
//
// 以下几层保留原代码路径，未强行改写成覆盖层驱动，原因逐条列明：
//  * L0 12 个基灯渲染函数：它们读 tel 的内部运动量（加速度/陀螺/轮速）做逐像素
//    动画，用一个 18 字段的状态字无法逐像素等价，故原 switch 与参数原样调用；
//    lightMode / brightness / custom* 仍走函数入参，覆盖层不介入。
//  * L0.5 尾矩阵字模：由独立的 LightMatrixOverlay 参数承载，已是一套独立通道，
//    并入状态字会改变调用方的 NVS/UI 语义，故保持原路径。
//  * L2 倒车去抖（100ms/1000ms）：依赖 gClk 跨帧历史，不能由单帧布尔重建；
//    覆盖层 reverse 只作为「是否进入去抖」的输入，去抖状态机逐字保留。
//  * L8 gUnlockProgress 超时/进入 FAULT 收层：超时清理依赖 gUnlockProgress 与
//    gUnlockProgressStartState 的历史，故仍由 lightingSetUnlockProgress 驱动；
//    覆盖层 unlockProgress 仅改变显示值，超时清理照旧执行。
//  * L7/L5b 的提前返回与三类亮度硬顶（LOCKED 45 / 解锁 96 / 低电非锁车 100）：
//    提前返回是「Fault/Lock 独占整屏」的安全语义，不能靠后续层覆盖实现，故保留。
//  * L3 outer-4 让位由 applyBrakeOverride/applyHandbrakeOverlay 内部的 c<4/c>=14
//    分支完成（B-003 老 bug 防线），分派只保证 L3 在 L4/L4b 之后绘制，不动其内部。
//  * forward 是 App 独有状态（倒计秒/跟车距离），固件没有对应灯层，只存不画；
//    避免凭空新增灯效造成 App 与固件行为不一致。
void lightingSetStateOverlay(const LightStateOverlay& s) {
  // 同一个 unlockProgress 值重发不算「新进度」；变化了才解除超时闩锁。
  if (s.unlockProgress != gLastOverlayUnlockPct) {
    gLastOverlayUnlockPct = s.unlockProgress;
    gOverlayUnlockExpired = false;
    gUnlockProgressHoldSec = 0.0f;       // 新进度开启新的 2s 窗口（与旧 setter 一致）
    gUnlockProgressStartState = 0xFF;
  }
  gStateOverlay = s;
}

void lightingResetClock() {
  gClk = LightingClockState{};
}

uint8_t lightingComputeFrame(LightRgb outLeds[LED_TOTAL_COUNT],
                             const CarTelemetry& tel,
                             float dtSec,
                             uint8_t lightMode,
                             uint8_t brightness,
                             uint8_t turnSignal,
                             uint32_t customRgb,
                             uint8_t customPattern,
                             uint8_t customSpeed,
                             const LightMatrixOverlay* matrix) {
  float dt = dtSec;
  if (dt <= 0.0f) dt = 0.001f;
  if (dt > 0.10f) dt = 0.10f;

  // Low-battery hysteresis (ignores USB bench 0V) —— 原路径逐字保留
  if (tel.vbatV > 1.0f) {
    if (!gClk.lowBatLatched && tel.vbatV < 10.2f) gClk.lowBatLatched = true;
    else if (gClk.lowBatLatched && tel.vbatV >= 10.6f) gClk.lowBatLatched = false;
  } else {
    gClk.lowBatLatched = false;
  }

  // L8 状态机（2s / 满格 0.8s / 转故障立刻收层）原样保留；只是显示值允许来自覆盖层。
  // gUnlockProgress 的超时清理照旧执行，保证 App 崩溃/断连后进度条不会留在车上。
  const bool usingOverlayUnlock = (gStateOverlay.unlockProgress >= 0);
  const int unlockPct = (usingOverlayUnlock && !gOverlayUnlockExpired)
                            ? gStateOverlay.unlockProgress
                            : gUnlockProgress;
  bool unlockActive = false;
  if (unlockPct >= 0) {
    if (gUnlockProgressStartState == 0xFF) gUnlockProgressStartState = tel.safetyState;
    gUnlockProgressHoldSec += dt;
    const float holdLimit = (unlockPct >= 100) ? UNLOCK_PROGRESS_HOLD_DONE_SEC
                                               : UNLOCK_PROGRESS_HOLD_SEC;
    const bool faultEntered = (tel.safetyState == STATE_FAULT_LATCHED &&
                               gUnlockProgressStartState != STATE_FAULT_LATCHED);
    if (gUnlockProgressHoldSec > holdLimit || faultEntered ||
        (tel.safetyState != STATE_LOCKED && tel.safetyState != STATE_FAULT_LATCHED)) {
      gUnlockProgress = -1;
      gUnlockProgressStartState = 0xFF;
      if (usingOverlayUnlock) gOverlayUnlockExpired = true;  // 防止同值重入造成单帧闪烁
    } else {
      unlockActive = true;  // LOCKED 全画 / FAULT 只画地灯+尾底行，由分派函数决定
    }
  }

  // ---- 单一状态字：tel 派生值 OR 覆盖层显式置位 ----
  // 覆盖层缺省时下面每一行都精确回落到重构前的条件（逐项在 4.4 单测里钉住）。
  LightFrameState s;
  s.dt = dt;
  s.fault        = (tel.safetyState == STATE_FAULT_LATCHED) || gStateOverlay.fault;
  s.locked       = (tel.safetyState == STATE_LOCKED)        || gStateOverlay.locked;
  s.unlockActive = unlockActive;
  s.unlockProgress = unlockPct;
  s.lowBattery   = gClk.lowBatLatched || gStateOverlay.lowBattery;
  s.turnSignal   = (gStateOverlay.turnSignal != 0) ? gStateOverlay.turnSignal : turnSignal;
  s.hazard       = (s.turnSignal == 3) || gStateOverlay.hazard;
  const bool armed = (tel.safetyState == STATE_ARMED);
  s.softBrake    = (tel.safetyState == STATE_SOFT_BRAKE) || gStateOverlay.softBrake;
  // L4b/L2 的 ARMED 安全门必须保留：锁车/故障时的旧包不得点亮刹车/倒车灯。
  s.realBrake    = armed && (tel.brakeRaw > 50u || gStateOverlay.realBrake);
  s.handbrake    = armed && (tel.handbrakeOn || gStateOverlay.handbrake);
  const float meanRpm = 0.25f * (tel.wheelRpm[0] + tel.wheelRpm[1] +
                                 tel.wheelRpm[2] + tel.wheelRpm[3]);
  s.reverse      = armed && (meanRpm < -20.0f || gStateOverlay.reverse);
  s.driftSlip    = ((tel.activeProfile == PROFILE_DRIFT) &&
                    (tel.activeMode == MODE_DRIFT_FORZA) &&
                    ((fabsf(tel.yawRateDps) > 25.0f) ||
                     (fabsf(tel.slipEstDeg) > 8.0f))) || gStateOverlay.driftSlip;
  s.forward      = gStateOverlay.forward;  // App 独有态，固件无对应灯层：只记录
  s.appLinked    = gAppLinked && gStateOverlay.appLinked;
  s.lightMode    = lightMode;
  s.brightness   = brightness;
  s.customRgb    = customRgb;
  s.customPattern = customPattern;
  s.customSpeed  = customSpeed;
  s.matrix       = matrix;

  return dispatchLightingLayers(outLeds, tel, s);
}

// ---- v2.3.2-rc7: 每灯效配色的读写（RAM；是否落盘由 net_ota 决定） ----
LightModePalette lightingGetModePalette(uint8_t mode) {
  return (mode < LIGHT_MODE_COUNT) ? gModePal[mode] : LightModePalette{};
}

bool lightingModePaletteCustomized(uint8_t mode) {
  return (mode < LIGHT_MODE_COUNT) ? gModePalCustom[mode] : false;
}

void lightingSetModePalette(uint8_t mode, uint32_t bg, uint32_t primary, uint32_t secondary) {
  if (mode >= LIGHT_MODE_COUNT) return;
  gModePal[mode] = LightModePalette{bg & 0xFFFFFFu, primary & 0xFFFFFFu, secondary & 0xFFFFFFu};
  gModePalCustom[mode] = true;
  gActivePal = nullptr;  // 下一帧按新值重新取
}

void lightingResetModePalette(uint8_t mode) {
  if (mode >= LIGHT_MODE_COUNT) return;
  gModePal[mode] = kFactoryModePalettes[mode];
  gModePalCustom[mode] = false;
  gActivePal = nullptr;
}

void lightingResetModePalettes() {
  for (uint8_t m = 0; m < LIGHT_MODE_COUNT; m++) {
    gModePal[m] = kFactoryModePalettes[m];
    gModePalCustom[m] = false;
  }
  gActivePal = nullptr;
}

#if defined(ARDUINO) || defined(ESP_PLATFORM)
void lightingInit() {
  FastLED.addLeds<WS2812B, PIN_LED_DATA, GRB>(gHwLeds, LED_TOTAL_COUNT);
  FastLED.setMaxPowerInVoltsAndMilliamps(5, LED_MAX_MA);
  FastLED.setBrightness(180);
  FastLED.clear(true);
}

void lightingRenderFrame(const CarTelemetry& tel,
                         uint8_t lightMode,
                         uint8_t brightness,
                         uint8_t turnSignal,
                         uint32_t customRgb,
                         uint8_t customPattern,
                         uint8_t customSpeed,
                         const LightMatrixOverlay* matrix) {
  const uint32_t nowUs = micros();
  float dt = (gClk.lastFrameUs == 0) ? 0.020f
                                     : static_cast<float>(nowUs - gClk.lastFrameUs) * 1e-6f;
  gClk.lastFrameUs = nowUs;

  LightRgb frame[LED_TOTAL_COUNT];
  const uint8_t mappedBright = lightingComputeFrame(
      frame, tel, dt, lightMode, brightness, turnSignal, customRgb, customPattern, customSpeed, matrix);

  for (uint16_t i = 0; i < LED_TOTAL_COUNT; i++) {
    gHwLeds[i] = CRGB(frame[i].r, frame[i].g, frame[i].b);
  }
  FastLED.setBrightness(mappedBright);
  FastLED.show();
}
#endif
