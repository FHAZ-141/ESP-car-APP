#include "lighting_engine.h"
#include "car_config.h"
#include <Arduino.h>
#include <FastLED.h>
#include <math.h>

// ============================================================================
//  ESP32-S3 4WD RC Lighting Engine v3.0 (Bounded-Phase + 8-Layer Compositor)
//
//  Base modes (L0):
//    0 = 穹光呼吸 (Dome Breathing)      - Mecanum Std default
//    1 = 星轨流光 (Star-Trail Chase)    - Drift Normal default
//    2 = 夜雨烈焰 (Night-Rain Flame)    - Drift Forza default
//    3 = 警灯双闪 (Police Strobe)
//    4 = 自定义   (Custom RGB/Pattern/Speed)
//    5 = 赛博脉冲 (Cyber Pulse)         - Mecanum Headless / Show default
//    6 = 极光波浪 (Aurora Wave)         - Dual-wave interference
//    7 = 赛道遥测 (Track Telemetry)     - Live RPM / Yaw / Slip visualizer
//
//  Strict State-Condition Priority (L0 -> L7, mutually exclusive masks):
//    L0: Base mode (0..7), capped to 40% brightness on low-battery warning
//    L1: Forza Drift Slip Chevrons (ARMED + DRIFT_FORZA + |yaw|>25 or |slip|>8)
//    L2: Reverse Lamps (ARMED + debounced mean wheelRpm < -20)
//    L3: Turn Signal / Hazard Amber Flow (outer 4 cols rear + outer 4 front)
//    L4: Brake Override (SOFT_BRAKE; dynamically yields outer 4 cols to active L3)
//    L5: Locked Guard (LOCKED suppresses motion-only L1/L2/L4 while keeping L0/L3)
//    L6: Low-Battery Corner Warning (1.0V < vbat < 10.2V w/ 10.6V hysteresis)
//    L7: Fault Latched / E-Stop Strobe (STATE_FAULT_LATCHED overrides all 120 LEDs)
//
//  All animations use bounded [0, 1) phase accumulators via advancePhase(),
//  eliminating long-runtime float mantissa loss and millis() wrap jumps.
// ============================================================================

namespace {
constexpr float TWO_PI_F = 6.2831853f;
CRGB leds[LED_TOTAL_COUNT];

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
  float chevron        = 0.0f;
  float turnBlink      = 0.0f;
  float turnFlow       = 0.0f;
  float faultBlink     = 0.0f;
  float lowBatBlink    = 0.0f;
  uint32_t reverseHoldMs = 0;
  bool reverseActive     = false;
  bool lowBatLatched     = false;
};

LightingClockState gClk;

// Physical 120-LED mapping verified on welded strips (v3.4):
inline uint16_t idxFront(uint8_t x)  { return (x < 16) ? (15 - x) : 0; }
inline uint16_t idxUnderL(uint8_t y) { return (y < 16) ? (16 + y) : 16; }
inline uint16_t idxUnderR(uint8_t y) { return (y < 16) ? (47 - y) : 32; }

#ifndef REAR_SERPENTINE
#define REAR_SERPENTINE 1
#endif
inline uint16_t rearXY(uint8_t col, uint8_t row) {
  if (row >= 4 || col >= 18) return 48;
  uint8_t invRow = 3 - row;
  uint16_t offset = (REAR_SERPENTINE && (invRow % 2 == 1))
      ? (invRow * 18 + col)
      : (invRow * 18 + (17 - col));
  return 48 + offset;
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

inline CRGB mixf(const CRGB& a, const CRGB& b, float f) {
  if (f <= 0.0f) return a;
  if (f >= 1.0f) return b;
  return CRGB(static_cast<uint8_t>(a.r + (b.r - a.r) * f + 0.5f),
              static_cast<uint8_t>(a.g + (b.g - a.g) * f + 0.5f),
              static_cast<uint8_t>(a.b + (b.b - a.b) * f + 0.5f));
}

inline CRGB mul1(const CRGB& c, float f) {
  if (f <= 0.0f) return CRGB(0, 0, 0);
  if (f > 1.0f) f = 1.0f;
  return CRGB(static_cast<uint8_t>(c.r * f + 0.5f),
              static_cast<uint8_t>(c.g * f + 0.5f),
              static_cast<uint8_t>(c.b * f + 0.5f));
}

inline CRGB addSat(const CRGB& a, const CRGB& b) {
  return CRGB(qadd8(a.r, b.r), qadd8(a.g, b.g), qadd8(a.b, b.b));
}

// ===========================================================================
//  Mode 0 — 穹光呼吸 (Dome Breathing)
// ===========================================================================
void renderDomeBreath(const CarTelemetry& tel, float dt) {
  gClk.breath    = advancePhase(gClk.breath, dt, 0.30f);
  gClk.domeFlow1 = advancePhase(gClk.domeFlow1, dt, 0.55f);
  gClk.domeFlow2 = advancePhase(gClk.domeFlow2, dt, 0.38f);

  const bool ice  = (tel.activeProfile == PROFILE_MECANUM);
  const CRGB deep = ice ? CRGB(0, 26, 92)    : CRGB(110, 0, 26);
  const CRGB halo = ice ? CRGB(22, 118, 226) : CRGB(232, 18, 42);
  const CRGB glow = ice ? CRGB(126, 216, 255): CRGB(255, 88, 66);

  const float breath = 0.5f - 0.5f * cosf(gClk.breath * TWO_PI_F);
  const float amp    = 0.18f + 0.82f * breath;

  for (uint8_t x = 0; x < 16; x++) {
    const uint8_t d = (x < 8) ? static_cast<uint8_t>(7 - x) : static_cast<uint8_t>(x - 8);
    const float   e = static_cast<float>(d) / 7.0f;
    CRGB c = mixf(glow, deep, e);
    leds[idxFront(x)] = mul1(c, amp * (0.95f - 0.45f * e));
  }

  for (uint8_t y = 0; y < 16; y++) {
    const float g = static_cast<float>(y) / 15.0f;
    const float ripple = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.breath - y * 0.52f);
    CRGB c = mixf(halo, deep, g);
    c = mixf(c, glow, 0.28f * ripple);
    const CRGB out = mul1(c, amp * (1.0f - 0.30f * g));
    leds[idxUnderL(y)] = out;
    leds[idxUnderR(y)] = out;
  }

  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t c = 0; c < 18; c++) {
      const bool frame = (r == 0 || r == 3 || c == 0 || c == 17);
      CRGB col;
      if (frame) {
        const float wave = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.domeFlow1 - (r * 1.15f + c * 0.34f));
        col = mixf(halo, glow, wave);
        col = mul1(col, amp * (0.55f + 0.45f * wave));
      } else {
        col = mul1(deep, 0.22f * amp);
      }
      leds[rearXY(c, r)] = col;
    }
  }

  const float head1 = gClk.domeFlow1 * 18.0f;
  const float head2 = gClk.domeFlow2 * 18.0f;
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
      const CRGB flow = mixf(glow, CRGB(235, 245, 255), g);
      leds[rearXY(c, r)] = addSat(leds[rearXY(c, r)], mul1(flow, g * amp * 1.15f));
    }
  }
}

// ===========================================================================
//  Mode 1 — 星轨流光 (Star-Trail Chase)
// ===========================================================================
void renderStarTrail(const CarTelemetry& tel, float dt) {
  float rpm = 0.25f * (fabsf(tel.wheelRpm[0]) + fabsf(tel.wheelRpm[1]) +
                       fabsf(tel.wheelRpm[2]) + fabsf(tel.wheelRpm[3]));
  if (rpm > 520.0f) rpm = 520.0f;
  const float freqHz = 0.22f + (rpm / 520.0f) * 1.10f;
  gClk.starFlow = advancePhase(gClk.starFlow, dt, freqHz);
  gClk.starHue  = advancePhase(gClk.starHue, dt, 0.06f);
  const float boost = 0.72f + 0.28f * (rpm / 520.0f);

  const float headPos = gClk.starFlow * 120.0f;
  const float TAIL    = 11.0f;
  for (uint16_t p = 0; p < LED_TOTAL_COUNT; p++) {
    float best = 0.0f;
    for (uint8_t k = 0; k < 5; k++) {
      const float d = wrapf(static_cast<float>(p) - headPos - k * 24.0f, 120.0f);
      if (d < TAIL) {
        float f = 1.0f - d / TAIL;
        f *= f;
        if (f > best) best = f;
      }
    }
    const uint8_t hue = static_cast<uint8_t>(wrapf(gClk.starHue * 256.0f + (p * 68.0f) / 120.0f, 256.0f));
    CRGB c = CHSV(hue, 236, 255);
    if (best <= 0.01f) {
      leds[loopLed(p)] = mul1(c, 0.06f);
      continue;
    }
    const CRGB head = mixf(c, CRGB(240, 250, 255), best * best * best);
    leds[loopLed(p)] = mul1(head, (0.10f + 0.90f * best) * boost);
  }
}

// ===========================================================================
//  Mode 2 — 夜雨烈焰 (Night-Rain Flame)
// ===========================================================================
void renderNightFlame(float dt) {
  gClk.flameRise = advancePhase(gClk.flameRise, dt, 1.35f);
  gClk.flameHeat = advancePhase(gClk.flameHeat, dt, 0.65f);

  const CRGB violet(58, 0, 48);
  const CRGB ember(148, 12, 0);
  const CRGB amber(255, 116, 0);
  const CRGB hot(255, 196, 70);

  for (uint8_t x = 0; x < 16; x++) {
    const float w = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.flameHeat - x * 0.42f);
    CRGB c = mixf(violet, ember, w);
    c = mixf(c, amber, 0.32f * w * w);
    leds[idxFront(x)] = mul1(c, 0.62f + 0.38f * w);
  }
  for (uint8_t y = 0; y < 16; y++) {
    const float wL = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.flameHeat + y * 0.34f);
    CRGB cL = mixf(violet, ember, wL);
    cL = mixf(cL, amber, 0.30f * wL);
    leds[idxUnderL(y)] = mul1(cL, 0.65f + 0.35f * wL);

    const float wR = 0.5f + 0.5f * sinf(TWO_PI_F * gClk.flameHeat + y * 0.34f + 0.9f);
    CRGB cR = mixf(violet, ember, wR);
    cR = mixf(cR, amber, 0.30f * wR);
    leds[idxUnderR(y)] = mul1(cR, 0.65f + 0.35f * wR);
  }

  const float cx = 8.5f;
  const float cy = 1.5f;
  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t c = 0; c < 18; c++) {
      const float dx = static_cast<float>(c) - cx;
      const float dy = (static_cast<float>(r) - cy) * 1.8f;
      const float dist = sqrtf(dx * dx + dy * dy);
      const float heat = (dist < 10.0f) ? (1.0f - dist / 10.0f) : 0.0f;

      CRGB col = mixf(violet, ember, 0.22f + 0.55f * heat);
      const float ring  = wrapf(dist * 0.27f - gClk.flameRise, 1.0f);
      const float front = powf(1.0f - ring, 3.0f) * heat;
      col = addSat(col, mul1(mixf(ember, amber, 0.80f), front * 0.95f));

      const float core = expf(-dist * dist * 0.32f) * (0.55f + 0.45f * sinf(TWO_PI_F * gClk.flameRise * 2.0f));
      col = addSat(col, mul1(amber, core * 0.60f));
      col = addSat(col, mul1(hot, core * core * 0.22f));

      // Deterministic cool rain shimmer without unbounded millis/time
      const float rain = sinf(TWO_PI_F * gClk.flameRise + c * 1.7f + r * 2.3f);
      if (rain > 0.94f) {
        col = addSat(col, CRGB(32, 68, 110));
      }
      leds[rearXY(c, r)] = col;
    }
  }
}

// ===========================================================================
//  Mode 3 — 警灯双闪 (Patrol Strobe)
// ===========================================================================
void renderPoliceStrobe(float dt) {
  gClk.strobe = advancePhase(gClk.strobe, dt, 0.85f);
  const float ph = gClk.strobe;
  const bool burstL = (ph < 0.35f);
  const bool burstR = (ph >= 0.50f && ph < 0.85f);
  const bool onL = burstL && ((static_cast<int>(ph * 18.0f) & 1) == 0);
  const bool onR = burstR && ((static_cast<int>((ph - 0.50f) * 18.0f) & 1) == 0);

  const CRGB redC(255, 0, 8);
  const CRGB blueC(0, 28, 255);
  const CRGB dimRed  = mul1(redC, 0.10f);
  const CRGB dimBlue = mul1(blueC, 0.10f);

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

// ===========================================================================
//  Mode 4 — 自定义 (Custom Effect)
// ===========================================================================
void renderCustomEffect(float dt, uint32_t rgb, uint8_t pattern, uint8_t speed) {
  const CRGB base(static_cast<uint8_t>((rgb >> 16) & 0xFFu),
                  static_cast<uint8_t>((rgb >> 8) & 0xFFu),
                  static_cast<uint8_t>(rgb & 0xFFu));
  const float spd = static_cast<float>((speed < 1) ? 1 : (speed > 10 ? 10 : speed));
  const float freqHz = 0.20f + spd * 0.16f;
  gClk.custom = advancePhase(gClk.custom, dt, freqHz);

  switch (pattern & 0x03u) {
    case 0:
      fill_solid(leds, LED_TOTAL_COUNT, base);
      break;
    case 1: {
      const float wave = 0.5f - 0.5f * cosf(gClk.custom * TWO_PI_F);
      fill_solid(leds, LED_TOTAL_COUNT, mul1(base, 0.14f + 0.86f * wave));
      break;
    }
    case 2: {
      const float head = gClk.custom * static_cast<float>(LED_TOTAL_COUNT);
      const CRGB dimBase = mul1(base, 0.08f);
      for (uint16_t p = 0; p < LED_TOTAL_COUNT; p++) {
        float dist = wrapf(head - static_cast<float>(p), static_cast<float>(LED_TOTAL_COUNT));
        CRGB c = dimBase;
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
        leds[loopLed(p)] = CHSV(hue, 245, 235);
      }
      break;
    }
  }
}

// ===========================================================================
//  Mode 5 — 赛博脉冲 (Cyber Pulse — Mecanum Headless / Show)
// ===========================================================================
void renderCyberPulse(const CarTelemetry& tel, float dt) {
  float avgRpm = 0.25f * (tel.wheelRpm[0] + tel.wheelRpm[1] + tel.wheelRpm[2] + tel.wheelRpm[3]);
  float normV = avgRpm / 320.0f;
  if (normV > 1.0f) normV = 1.0f;
  if (normV < -1.0f) normV = -1.0f;

  gClk.cyberScan  = advancePhase(gClk.cyberScan, dt, 0.80f);
  gClk.cyberUnder = advancePhase(gClk.cyberUnder, dt, 0.35f + 1.15f * fabsf(normV));

  const CRGB cyan(0, 228, 255);
  const CRGB magenta(235, 0, 175);
  const CRGB deepBg(8, 14, 34);

  const float center = 0.5f + 0.5f * sinf(gClk.cyberScan * TWO_PI_F);
  for (uint8_t x = 0; x < 16; x++) {
    const float ux = static_cast<float>(x) / 15.0f;
    const float d  = ux - center;
    const float i  = expf(-22.0f * d * d);
    leds[idxFront(x)] = mixf(mul1(deepBg, 0.5f), mixf(cyan, magenta, 0.35f * (1.0f - i)), i);
  }

  const float dir = (normV < -0.05f) ? -1.0f : 1.0f;
  for (uint8_t y = 0; y < 16; y++) {
    const float uy = static_cast<float>(y) / 15.0f;
    const float ph = wrapf(gClk.cyberUnder * dir - uy, 1.0f);
    const float w  = powf(0.5f + 0.5f * cosf(ph * TWO_PI_F), 2.5f);
    const CRGB col = mixf(mul1(cyan, 0.16f), mixf(cyan, magenta, w), 0.20f + 0.80f * w);
    leds[idxUnderL(y)] = col;
    leds[idxUnderR(y)] = col;
  }

  for (uint8_t r = 0; r < 4; r++) {
    const bool outer = (r == 0 || r == 3);
    for (uint8_t c = 0; c < 18; c++) {
      const float uc = static_cast<float>(c) / 17.0f;
      const float d  = uc - center;
      const float i  = expf(-16.0f * d * d);
      CRGB base = outer ? mul1(cyan, 0.18f + 0.82f * i)
                        : mul1(magenta, 0.15f + 0.75f * (1.0f - fabsf(uc - 0.5f) * 1.4f));
      leds[rearXY(c, r)] = base;
    }
  }
}

// ===========================================================================
//  Mode 6 — 极光波浪 (Aurora Wave — Dual-Wave Interference)
// ===========================================================================
void renderAuroraWave(float dt) {
  gClk.aurora1 = advancePhase(gClk.aurora1, dt, 0.18f);
  gClk.aurora2 = advancePhase(gClk.aurora2, dt, 0.29f);

  for (uint16_t p = 0; p < LED_TOTAL_COUNT; p++) {
    const float q  = static_cast<float>(p) / static_cast<float>(LED_TOTAL_COUNT);
    const float w1 = sinf(TWO_PI_F * (gClk.aurora1 + 2.0f * q));
    const float w2 = sinf(TWO_PI_F * (gClk.aurora2 - 3.0f * q));
    const float a  = clamp01(0.5f + 0.28f * w1 + 0.22f * w2);
    const uint8_t hue = static_cast<uint8_t>(106.0f + 92.0f * a); // Emerald -> Aurora Violet
    const uint8_t val = to8((0.28f + 0.72f * a * a) * 255.0f);
    leds[loopLed(p)] = CHSV(hue, 225, val);
  }
}

// ===========================================================================
//  Mode 7 — 赛道遥测 (Track Telemetry — Live RPM / Yaw / Slip)
// ===========================================================================
void renderTrackTelemetry(const CarTelemetry& tel, float dt) {
  gClk.telemetryShift = advancePhase(gClk.telemetryShift, dt, 5.5f);

  const float avgAbsRpm = 0.25f * (fabsf(tel.wheelRpm[0]) + fabsf(tel.wheelRpm[1]) +
                                   fabsf(tel.wheelRpm[2]) + fabsf(tel.wheelRpm[3]));
  const float speedNorm = clamp01(avgAbsRpm / 450.0f);

  // Front 1x16: symmetric speed bar from center outward
  for (uint8_t x = 0; x < 16; x++) {
    const float dx = fabsf(static_cast<float>(x) - 7.5f) / 7.5f;
    if (dx <= speedNorm) {
      CRGB bar = mixf(CRGB(0, 220, 120), CRGB(255, 70, 0), dx);
      leds[idxFront(x)] = bar;
    } else {
      leds[idxFront(x)] = CRGB(6, 12, 18);
    }
  }

  // Underglow: yawRateDps left/right load indicator
  float yawNorm = tel.yawRateDps / 180.0f;
  if (yawNorm > 1.0f) yawNorm = 1.0f;
  if (yawNorm < -1.0f) yawNorm = -1.0f;
  const float leftGain  = 0.28f + 0.72f * clamp01(-yawNorm);
  const float rightGain = 0.28f + 0.72f * clamp01(yawNorm);
  for (uint8_t y = 0; y < 16; y++) {
    leds[idxUnderL(y)] = mul1(CRGB(0, 210, 255), leftGain);
    leds[idxUnderR(y)] = mul1(CRGB(0, 210, 255), rightGain);
  }

  // Rear: top rows = RPM shift bar, bottom rows = slip heat
  const float slipNorm = clamp01(fabsf(tel.slipEstDeg) / 45.0f);
  const CRGB slipCol = mixf(CRGB(130, 0, 10), CRGB(255, 0, 210), slipNorm);
  const bool shiftFlash = (speedNorm > 0.90f) && (gClk.telemetryShift < 0.5f);

  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t c = 0; c < 18; c++) {
      if (r <= 1) {
        const float uc = fabsf(static_cast<float>(c) - 8.5f) / 8.5f;
        if (shiftFlash) {
          leds[rearXY(c, r)] = CRGB(255, 220, 80);
        } else if (uc <= speedNorm) {
          leds[rearXY(c, r)] = mixf(CRGB(0, 230, 90), CRGB(255, 40, 0), uc);
        } else {
          leds[rearXY(c, r)] = CRGB(12, 4, 8);
        }
      } else {
        leds[rearXY(c, r)] = mul1(slipCol, 0.35f + 0.65f * slipNorm);
      }
    }
  }
}

// ===========================================================================
//  L1..L7 Priority Compositor Overlays (mutually exclusive zone masks)
// ===========================================================================

// L1: Forza Drift chevrons (inner cols 3..14, yields outer 4 cols to turn signals)
void applyDriftChevrons(float dt) {
  gClk.chevron = advancePhase(gClk.chevron, dt, 1.0f);
  const int off = static_cast<int>(gClk.chevron * 9.0f) % 9;
  const CRGB CHEV[3] = { CRGB(255, 130, 50), CRGB(255, 45, 12), CRGB(140, 8, 4) };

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

// L2: Reverse lamps (inner windows col 4..6 & 11..13, row 1..2)
void applyReverseLamps() {
  const CRGB revCol(210, 240, 255);
  for (uint8_t r = 1; r <= 2; r++) {
    for (uint8_t c = 4; c <= 6; c++)  leds[rearXY(c, r)] = revCol;
    for (uint8_t c = 11; c <= 13; c++) leds[rearXY(c, r)] = revCol;
  }
}

// L3: Turn signals / hazard (outer 4 cols of rear + outer 4 of front)
void applyAmberTurns(uint8_t turnSignal, bool hazard, float dt) {
  gClk.turnBlink = advancePhase(gClk.turnBlink, dt, 1.56f); // ~320ms half-period
  gClk.turnFlow  = advancePhase(gClk.turnFlow, dt, 0.70f);
  const bool leftOn  = hazard || (turnSignal == 1);
  const bool rightOn = hazard || (turnSignal == 2);
  if (!leftOn && !rightOn) return;
  if (gClk.turnBlink >= 0.5f) return;

  const float ph = gClk.turnFlow * 4.0f;
  uint8_t lvl[4];
  for (int i = 0; i < 4; i++) {
    const float u = wrapf(3.0f - static_cast<float>(i) - ph, 4.0f);
    lvl[i] = to8((0.30f + 0.70f * (1.0f - u / 4.0f)) * 255.0f);
  }
  const CRGB amber(255, 138, 0);
  const CRGB amberHot(255, 196, 70);

  for (int i = 0; i < 4; i++) {
    const CRGB c = mul1(mixf(amber, amberHot, (i == 0) ? 1.0f : 0.45f), lvl[i] / 255.0f);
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

// L4: Brake override (dynamically yields outer 4 cols to active L3 turn signals)
void applyBrakeOverride(uint8_t turnSignal, bool hazard) {
  const bool yieldL = hazard || (turnSignal == 1);
  const bool yieldR = hazard || (turnSignal == 2);
  for (uint8_t r = 0; r < 4; r++) {
    const CRGB red = (r == 0) ? CRGB(255, 0, 0) : CRGB(215, 0, 0);
    for (uint8_t c = 0; c < 18; c++) {
      if (yieldL && c < 4) continue;
      if (yieldR && c >= 14) continue;
      leds[rearXY(c, r)] = red;
    }
  }
}

// L6: Low-battery corner warning (hysteresis 10.2V / 10.6V, ignores USB bench 0V)
void applyLowBatteryCorners(float dt) {
  gClk.lowBatBlink = advancePhase(gClk.lowBatBlink, dt, 1.20f);
  if (gClk.lowBatBlink >= 0.5f) return;
  const CRGB warnRed(255, 20, 0);
  leds[idxFront(0)] = warnRed;  leds[idxFront(1)] = warnRed;
  leds[idxFront(14)] = warnRed; leds[idxFront(15)] = warnRed;
  leds[rearXY(0, 0)] = warnRed; leds[rearXY(0, 3)] = warnRed;
  leds[rearXY(17, 0)] = warnRed; leds[rearXY(17, 3)] = warnRed;
}

// L7: Fault latched / E-Stop absolute override (2.0 Hz full-car crisp red strobe)
void applyFaultStrobe(float dt) {
  gClk.faultBlink = advancePhase(gClk.faultBlink, dt, 2.0f);
  const CRGB out = (gClk.faultBlink < 0.40f) ? CRGB(255, 0, 0) : CRGB(18, 0, 0);
  fill_solid(leds, LED_TOTAL_COUNT, out);
}

} // namespace

void lightingInit() {
  FastLED.addLeds<WS2812B, PIN_LED_DATA, GRB>(leds, LED_TOTAL_COUNT);
  FastLED.setMaxPowerInVoltsAndMilliamps(5, LED_MAX_MA);
  FastLED.setBrightness(180);
  FastLED.clear(true);
}

void lightingRenderFrame(const CarTelemetry& tel, uint8_t lightMode, uint8_t brightness,
                         uint8_t turnSignal, uint32_t customRgb,
                         uint8_t customPattern, uint8_t customSpeed) {
  const uint32_t nowUs = micros();
  float dt = (gClk.lastFrameUs == 0) ? 0.008f
                                     : static_cast<float>(nowUs - gClk.lastFrameUs) * 1e-6f;
  gClk.lastFrameUs = nowUs;
  if (dt <= 0.0f) dt = 0.001f;
  if (dt > 0.10f) dt = 0.10f;

  // Low-battery hysteresis (ignore USB bench power where vbatV <= 1.0V)
  if (tel.vbatV > 1.0f) {
    if (!gClk.lowBatLatched && tel.vbatV < 10.2f) gClk.lowBatLatched = true;
    else if (gClk.lowBatLatched && tel.vbatV >= 10.6f) gClk.lowBatLatched = false;
  } else {
    gClk.lowBatLatched = false;
  }

  auto mapPerceptual = [](uint8_t b) -> uint8_t {
    if (b == 0) return 0;
    const float x = static_cast<float>(b) / 255.0f;
    const float y = 0.04f * x + 0.96f * x * x;
    const int v = static_cast<int>(4.0f + 251.0f * y + 0.5f);
    return static_cast<uint8_t>(v > 255 ? 255 : v);
  };

  // L7: Fault latched / E-Stop takes absolute priority over everything
  if (tel.safetyState == STATE_FAULT_LATCHED) {
    FastLED.setBrightness(mapPerceptual(brightness));
    applyFaultStrobe(dt);
    FastLED.show();
    return;
  }

  // Power protection: cap base brightness on low battery, then apply perceptual curve
  uint8_t effBright = brightness;
  if (gClk.lowBatLatched && effBright > 100) effBright = 100;
  FastLED.setBrightness(mapPerceptual(effBright));

  // L0: Base effect (kept visible in LOCKED too so user can preview in Settings)
  switch (lightMode) {
    case 0:  renderDomeBreath(tel, dt); break;
    case 1:  renderStarTrail(tel, dt); break;
    case 2:  renderNightFlame(dt); break;
    case 3:  renderPoliceStrobe(dt); break;
    case 4:  renderCustomEffect(dt, customRgb, customPattern, customSpeed); break;
    case 5:  renderCyberPulse(tel, dt); break;
    case 6:  renderAuroraWave(dt); break;
    case 7:  renderTrackTelemetry(tel, dt); break;
    default: renderDomeBreath(tel, dt); break;
  }

  // L5 Guard: When LOCKED, suppress motion-triggered overlays (L1/L2/L4)
  // to avoid sensor zero-drift artifacts; only L3 turn/hazard & L6 low-bat apply.
  const bool motionAllowed = (tel.safetyState != STATE_LOCKED);
  const bool hazard = (turnSignal == 3);

  // L2: Reverse lamp debounce (ARMED only, mean RPM < -20 for >= 100ms)
  const float meanRpm = 0.25f * (tel.wheelRpm[0] + tel.wheelRpm[1] +
                                 tel.wheelRpm[2] + tel.wheelRpm[3]);
  if (motionAllowed && tel.safetyState == STATE_ARMED && meanRpm < -20.0f) {
    const uint32_t addMs = static_cast<uint32_t>(dt * 1000.0f + 0.5f);
    if (gClk.reverseHoldMs < 1000u) gClk.reverseHoldMs += addMs;
    if (gClk.reverseHoldMs >= 100u) gClk.reverseActive = true;
  } else {
    gClk.reverseHoldMs = 0;
    gClk.reverseActive = false;
  }

  // L1: Forza Drift Chevrons
  const bool driftChevron = motionAllowed &&
                            (tel.activeProfile == PROFILE_DRIFT) &&
                            (tel.activeMode == MODE_DRIFT_FORZA) &&
                            ((fabsf(tel.yawRateDps) > 25.0f) || (fabsf(tel.slipEstDeg) > 8.0f));
  if (driftChevron) applyDriftChevrons(dt);

  // L2: Reverse Lamps (higher than L1, lower than L4 brake)
  if (gClk.reverseActive) applyReverseLamps();

  // L4: Brake Override (yields outer 4 cols when L3 turn/hazard is active)
  if (motionAllowed && tel.safetyState == STATE_SOFT_BRAKE) {
    applyBrakeOverride(turnSignal, hazard);
  }

  // L3: Turn Signals / Hazard
  applyAmberTurns(turnSignal, hazard, dt);

  // L6: Low-Battery Corner Warning
  if (gClk.lowBatLatched) applyLowBatteryCorners(dt);

  FastLED.show();
}
