#include "lighting_engine.h"
#include "car_config.h"
#include <Arduino.h>
#include <FastLED.h>
#include <math.h>

// ============================================================================
//  UI v2.0「灯效·风扇」抽屉 · 4 套独立灯效
//    lightMode 0 = 穹光呼吸 (Dome breathing)
//    lightMode 1 = 星轨流光 (Star-trail chase, speed follows wheel RPM)
//    lightMode 2 = 夜雨烈焰 (Night-rain flame, centre-out pulse ripples)
//    lightMode 3 = 警灯双闪 (Police dual-zone red/blue strobe)
//  Overlay priority (highest last):
//    brake red wash  ->  Forza drift chevrons  ->  hazard / turn amber
//  Power safety: FastLED.setMaxPowerInVoltsAndMilliamps(5V, LED_MAX_MA=1500)
// ============================================================================

namespace {
CRGB leds[LED_TOTAL_COUNT];

// ---- effect clocks (frame-rate independent) ----
uint32_t gLastFrameUs = 0;
float    gTimeSec     = 0.0f;  // monotonic effect clock, seconds
float    gChasePhase  = 0.0f;  // Mode 1: comet head in virtual-loop units (0..120)

// Physical 120-LED mapping verified on welded strips (v3.4):
//   Front DRL 0..15: Right -> Left (x=0 is physical LEFT -> LED 15, x=15 is RIGHT -> LED 0)
inline uint16_t idxFront(uint8_t x)  { return (x < 16) ? (15 - x) : 0; }
//   Left underglow 16..31: Front -> Back
inline uint16_t idxUnderL(uint8_t y) { return (y < 16) ? (16 + y) : 16; }
//   Right underglow 32..47: Back -> Front
inline uint16_t idxUnderR(uint8_t y) { return (y < 16) ? (47 - y) : 32; }
//   Rear 4x18 serpentine pixel mapping (LEDs 48..119, col 0=left..17=right, row 0=top..3=bottom)
#ifndef REAR_SERPENTINE
#define REAR_SERPENTINE 1
#endif
inline uint16_t rearXY(uint8_t col, uint8_t row) {
  if (row >= 4 || col >= 18) return 48;
  uint8_t invRow = 3 - row; // bottom row (row=3) starts at LED 48 (bottom-right)
  uint16_t offset = (REAR_SERPENTINE && (invRow % 2 == 1))
      ? (invRow * 18 + col)
      : (invRow * 18 + (17 - col));
  return 48 + offset;
}

// ---------------------------------------------------------------------------
//  Mode 1 virtual loop (closed ring around the car, 120 positions):
//    0..15    front strip          physical LEFT -> RIGHT
//    16..31   right underglow      front -> back
//    32..103  rear 4x18, column-major boustrophedon:
//             col 17 bottom->top, col 16 top->bottom, ... col 0 top->bottom
//             => enters at bottom-right, exits at bottom-left (seamless)
//    104..119 left underglow       back -> front
//  The ring closes front-left -> wrap, so one chase phase drives all 120 LEDs.
// ---------------------------------------------------------------------------
inline uint16_t loopLed(uint16_t p) {
  if (p < 16) return idxFront(static_cast<uint8_t>(p));
  if (p < 32) return idxUnderR(static_cast<uint8_t>(p - 16));
  if (p < 104) {
    uint16_t k   = static_cast<uint16_t>(p - 32);
    uint8_t  colIdx = static_cast<uint8_t>(k / 4);       // 0..17
    uint8_t  step   = static_cast<uint8_t>(k % 4);       // 0..3 inside the column
    uint8_t  col    = static_cast<uint8_t>(17 - colIdx);
    uint8_t  row    = (colIdx & 1u) ? step : static_cast<uint8_t>(3 - step);
    return rearXY(col, row);
  }
  return idxUnderL(static_cast<uint8_t>(15 - (p - 104)));
}

// ---- tiny float/colour helpers (no lib8tion fixed-point surprises) ----
inline float wrapf(float v, float m) { float r = fmodf(v, m); return (r < 0.0f) ? (r + m) : r; }
inline float fractf(float v) { return v - floorf(v); }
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
inline CRGB mul1(const CRGB& c, float f) { // f is a 0..1 fraction
  if (f <= 0.0f) return CRGB(0, 0, 0);
  if (f > 1.0f) f = 1.0f;
  return CRGB(static_cast<uint8_t>(c.r * f + 0.5f),
              static_cast<uint8_t>(c.g * f + 0.5f),
              static_cast<uint8_t>(c.b * f + 0.5f));
}
inline CRGB addSat(const CRGB& a, const CRGB& b) {
  return CRGB(qadd8(a.r, b.r), qadd8(a.g, b.g), qadd8(a.b, b.b));
}
inline uint32_t hash3(uint32_t a, uint32_t b, uint32_t c) {
  uint32_t h = a * 73856093u ^ b * 19349663u ^ c * 83492791u;
  h ^= h >> 13;
  h *= 0x5bd1e995u;
  h ^= h >> 15;
  return h;
}

// ===========================================================================
//  Mode 0 — 穹光呼吸 Dome breathing
//  Ice-blue (Mecanum) / crimson (Drift) breathing gradient underglow,
//  breathing tail frame, and two counter-drifting centre light comets.
// ===========================================================================
void renderDomeBreath(const CarTelemetry& tel, float t) {
  const bool ice  = (tel.activeProfile == PROFILE_MECANUM);
  const CRGB deep = ice ? CRGB(0, 26, 92)  : CRGB(110, 0, 26);
  const CRGB halo = ice ? CRGB(22, 118, 226) : CRGB(232, 18, 42);
  const CRGB glow = ice ? CRGB(126, 216, 255) : CRGB(255, 88, 66);

  // 3.4 s breath envelope: 0.16 .. 1.0 (never fully dark, keeps a floor glow)
  const float breath = 0.5f - 0.5f * cosf(t * 1.8479f);
  const float amp    = 0.16f + 0.84f * breath;

  // Front 1x16: symmetric gradient, centre hottest
  for (uint8_t x = 0; x < 16; x++) {
    const uint8_t d = (x < 8) ? static_cast<uint8_t>(7 - x) : static_cast<uint8_t>(x - 8);
    const float   e = static_cast<float>(d) / 7.0f; // 0 centre .. 1 edge
    CRGB c = mixf(glow, deep, e);
    leds[idxFront(x)] = mul1(c, amp * (0.95f - 0.45f * e));
  }

  // Underglow 2x16: front -> back theme gradient + slow soft ripple
  for (uint8_t y = 0; y < 16; y++) {
    const float g = static_cast<float>(y) / 15.0f;
    const float ripple = 0.5f + 0.5f * sinf(t * 2.1f - y * 0.52f);
    CRGB c = mixf(halo, deep, g);
    c = mixf(c, glow, 0.28f * ripple);
    const CRGB out = mul1(c, amp * (1.0f - 0.30f * g));
    leds[idxUnderL(y)] = out;
    leds[idxUnderR(y)] = out;
  }

  // Rear 4x18: dim base + breathing outer frame
  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t c = 0; c < 18; c++) {
      const bool frame = (r == 0 || r == 3 || c == 0 || c == 17);
      CRGB col;
      if (frame) {
        const float wave = 0.5f + 0.5f * sinf(t * 1.35f - (r * 1.15f + c * 0.34f));
        col = mixf(halo, glow, wave);
        col = mul1(col, amp * (0.55f + 0.45f * wave));
      } else {
        col = mul1(deep, 0.22f * amp);
      }
      leds[rearXY(c, r)] = col;
    }
  }

  // Centre flowing light: two comets drifting left->right at different rates
  const float head1 = wrapf(t * 0.55f, 1.0f) * 18.0f;
  const float head2 = wrapf(t * 0.38f + 0.5f, 1.0f) * 18.0f;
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
//  Mode 1 — 星轨流光 Star-trail chase
//  Single continuous chase over the 120-position ring (front -> right
//  underglow -> rear 4x18 -> left underglow -> wrap). Five comets with
//  exponential-ish tails; ring speed follows mean |wheelRpm|.
// ===========================================================================
void renderStarTrail(const CarTelemetry& tel, float dt) {
  float rpm = 0.25f * (fabsf(tel.wheelRpm[0]) + fabsf(tel.wheelRpm[1]) +
                       fabsf(tel.wheelRpm[2]) + fabsf(tel.wheelRpm[3]));
  if (rpm > 520.0f) rpm = 520.0f;                     // clamp for stable visuals
  const float speed = 24.0f + rpm * 0.26f;            // 24 .. 159 virtual-LED / s
  gChasePhase = wrapf(gChasePhase + speed * dt, 120.0f);
  const float boost = 0.70f + 0.30f * (rpm / 520.0f); // faster => brighter

  const float TAIL = 11.0f;
  for (uint16_t p = 0; p < LED_TOTAL_COUNT; p++) {
    float best = 0.0f;
    for (uint8_t k = 0; k < 5; k++) {
      const float d = wrapf(static_cast<float>(p) - gChasePhase - k * 24.0f, 120.0f);
      if (d < TAIL) {
        float f = 1.0f - d / TAIL;
        f *= f;
        if (f > best) best = f;
      }
    }
    // Hue sweeps ice blue -> violet along the ring, so the ring reads as one flow
    const uint8_t hue = static_cast<uint8_t>(140 + (p * 68) / 120);
    CRGB c = CHSV(hue, 236, 255);
    if (best <= 0.01f) {
      leds[loopLed(p)] = mul1(c, 0.05f);              // faint rail, never black
      continue;
    }
    const CRGB head = mixf(c, CRGB(240, 250, 255), best * best * best);
    leds[loopLed(p)] = mul1(head, (0.10f + 0.90f * best) * boost);
  }
}

// ===========================================================================
//  Mode 2 — 夜雨烈焰 Night-rain flame
//  Deep purple-red + amber gradient underglow, and centre-out expanding
//  flame fronts / pulse ripples on the rear matrix with a breathing hot core.
// ===========================================================================
void renderNightFlame(float t) {
  const CRGB violet(58, 0, 48);
  const CRGB ember(148, 12, 0);
  const CRGB amber(255, 116, 0);
  const CRGB hot(255, 196, 70);

  // Front + underglow: slow ember gradient with amber crests
  for (uint8_t x = 0; x < 16; x++) {
    const float w = 0.5f + 0.5f * sinf(t * 1.75f - x * 0.42f);
    CRGB c = mixf(violet, ember, w);
    c = mixf(c, amber, 0.32f * w * w);
    leds[idxFront(x)] = mul1(c, 0.62f + 0.38f * w);
  }
  for (uint8_t y = 0; y < 16; y++) {
    const float wL = 0.5f + 0.5f * sinf(t * 1.55f + y * 0.34f);
    CRGB cL = mixf(violet, ember, wL);
    cL = mixf(cL, amber, 0.30f * wL);
    leds[idxUnderL(y)] = mul1(cL, 0.65f + 0.35f * wL);

    const float wR = 0.5f + 0.5f * sinf(t * 1.55f + y * 0.34f + 0.9f);
    CRGB cR = mixf(violet, ember, wR);
    cR = mixf(cR, amber, 0.30f * wR);
    leds[idxUnderR(y)] = mul1(cR, 0.65f + 0.35f * wR);
  }

  // Rear 4x18: centre-out ripples.  dist is an elliptical radius from the
  // matrix centre, so the wavefronts expand outward evenly over 4 rows.
  const float cx = 8.5f;
  const float cy = 1.5f;
  const uint32_t rainBucket = static_cast<uint32_t>(t * 14.0f);
  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t c = 0; c < 18; c++) {
      const float dx = static_cast<float>(c) - cx;
      const float dy = (static_cast<float>(r) - cy) * 1.8f;
      const float dist = sqrtf(dx * dx + dy * dy);             // 0 .. ~9.8
      const float heat = (dist < 10.0f) ? (1.0f - dist / 10.0f) : 0.0f;

      CRGB col = mixf(violet, ember, 0.22f + 0.55f * heat);

      // Expanding flame front: ring==0 is the leading edge, moving outward
      const float ring  = fractf(dist * 0.27f - t * 1.10f);
      const float front = powf(1.0f - ring, 3.0f) * heat;
      col = addSat(col, mul1(mixf(ember, amber, 0.80f), front * 0.95f));

      // Breathing hot core pulse
      const float core = expf(-dist * dist * 0.32f) * (0.55f + 0.45f * sinf(t * 8.2f));
      col = addSat(col, mul1(amber, core * 0.60f));
      col = addSat(col, mul1(hot, core * core * 0.22f));

      // 夜雨: sparse cool sparks, re-seeded every ~70 ms
      if ((hash3(static_cast<uint32_t>(r * 31 + c), rainBucket, 0x9E3779B9u) % 173u) < 2u) {
        col = addSat(col, CRGB(26, 52, 86));
      }
      leds[rearXY(c, r)] = col;
    }
  }
}

// ===========================================================================
//  Mode 3 — 警灯双闪 Police strobe
//  Front strip + rear matrix split left/right; 4 hard strobe flashes per side
//  (62 ms cadence) alternating red / blue. Underglow gets a low-level side wash.
// ===========================================================================
void renderPoliceStrobe() {
  const uint32_t cyc = millis() % 1200u;
  const bool burstL = (cyc < 260u);
  const bool burstR = (cyc >= 600u) && (cyc < 860u);
  const bool onL = burstL && (((cyc / 62u) & 1u) == 0u);
  const bool onR = burstR && ((((cyc - 600u) / 62u) & 1u) == 0u);

  const CRGB redC(255, 0, 8);
  const CRGB blueC(0, 28, 255);
  const CRGB dimRed  = mul1(redC, 0.10f);
  const CRGB dimBlue = mul1(blueC, 0.10f);

  // Front 1x16: physical left 8 red / right 8 blue
  for (uint8_t x = 0; x < 16; x++) {
    const bool leftZone = (x < 8);
    CRGB c;
    if (onL && leftZone)       c = redC;
    else if (onR && !leftZone) c = blueC;
    else                       c = leftZone ? dimRed : dimBlue;
    leds[idxFront(x)] = c;
  }

  // Underglow: deliberate low-level side wash (keeps LED_MAX_MA headroom)
  for (uint8_t y = 0; y < 16; y++) {
    leds[idxUnderL(y)] = onL ? mul1(redC, 0.42f) : dimRed;
    leds[idxUnderR(y)] = onR ? mul1(blueC, 0.42f) : dimBlue;
  }

  // Rear 4x18: left 9 columns red, right 9 columns blue
  for (uint8_t r = 0; r < 4; r++) {
    for (uint8_t c = 0; c < 18; c++) {
      const bool leftZone = (c < 9);
      CRGB col;
      if (onL && leftZone)       col = redC;
      else if (onR && !leftZone) col = blueC;
      else                       col = leftZone ? dimRed : dimBlue;
      leds[rearXY(c, r)] = col;
    }
  }
}

// ===========================================================================
//  Safety / driving-state overlays (applied after the base effect)
// ===========================================================================

// Soft / hard brake: full bright red wash over the whole 4x18 tail matrix.
void applyBrakeOverride() {
  for (uint16_t i = 48; i < LED_TOTAL_COUNT; i++) leds[i] = CRGB(255, 0, 0);
}

// Forza drift (|yawRate| > 25 dps): red-hot chevrons expanding outward from
// the centre of the tail, two 3-pixel tails trailing back toward the centre.
void applyDriftChevrons(float t) {
  const float pos = wrapf(t * 9.0f, 9.0f);
  const int   off = static_cast<int>(pos);
  // tip -> tail: hot red-orange so the arrows stay readable on a brake-red tail
  const CRGB CHEV[3] = { CRGB(255, 120, 70), CRGB(255, 40, 18), CRGB(140, 8, 4) };

  for (uint8_t r = 0; r < 4; r++) {
    const int slide = (r == 1 || r == 2) ? 0 : 1; // outer rows lead by one column
    const int colL  = 7 - off - slide;            // travels 7 -> -2
    const int colR  = 10 + off + slide;           // travels 10 -> 19

    for (int k = 0; k < 3; k++) {
      const int  cL = colL + k;
      const int  cR = colR - k;
      if (cL >= 0 && cL < 18)
        leds[rearXY(static_cast<uint8_t>(cL), r)] =
            addSat(leds[rearXY(static_cast<uint8_t>(cL), r)], CHEV[k]);
      if (cR >= 0 && cR < 18)
        leds[rearXY(static_cast<uint8_t>(cR), r)] =
            addSat(leds[rearXY(static_cast<uint8_t>(cR), r)], CHEV[k]);
    }
  }
}

// Turn signals / hazard: amber flow over the outer 4 columns of the tail plus
// the outer 4 front LEDs, gated by the classic 320 ms blink. Highest priority.
void applyAmberTurns(uint8_t turnSignal, bool hazard, float t) {
  const bool leftOn  = hazard || (turnSignal == 1);
  const bool rightOn = hazard || (turnSignal == 2);
  if (!leftOn && !rightOn) return;
  if (((millis() / 320u) & 1u) != 0u) return; // off half of the blink

  // Level per outward index i (0 = outermost, 3 = innermost). The bright band
  // travels i=3 -> i=0, i.e. it flows toward the outside of the car.
  const float ph = wrapf(t * 2.4f, 4.0f);
  uint8_t lvl[4];
  for (int i = 0; i < 4; i++) {
    const float u = wrapf(3.0f - static_cast<float>(i) - ph, 4.0f);
    lvl[i] = to8((0.28f + 0.72f * (1.0f - u / 4.0f)) * 255.0f);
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
      for (uint8_t r = 0; r < 4; r++)
        leds[rearXY(static_cast<uint8_t>(17 - i), r)] = c;
      leds[idxFront(static_cast<uint8_t>(15 - i))] = c;
    }
  }
}

void renderCustomEffect(float t, uint32_t rgb, uint8_t pattern, uint8_t speed) {
  const CRGB base(static_cast<uint8_t>((rgb >> 16) & 0xFFu),
                  static_cast<uint8_t>((rgb >> 8) & 0xFFu),
                  static_cast<uint8_t>(rgb & 0xFFu));
  const float spd = static_cast<float>((speed < 1) ? 1 : (speed > 10 ? 10 : speed));

  switch (pattern & 0x03u) {
    case 0: { // Solid
      fill_solid(leds, LED_TOTAL_COUNT, base);
      break;
    }
    case 1: { // Breathing
      const float freq = 0.25f + spd * 0.12f;
      const float wave = 0.5f - 0.5f * cosf(t * freq * 6.2831853f);
      const CRGB c = mul1(base, 0.12f + 0.88f * wave);
      fill_solid(leds, LED_TOTAL_COUNT, c);
      break;
    }
    case 2: { // Comet chase around virtual loop
      const float head = wrapf(t * (10.0f + spd * 7.5f), static_cast<float>(LED_TOTAL_COUNT));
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
    default: { // Flowing rainbow
      const uint8_t shift = static_cast<uint8_t>(wrapf(t * spd * 18.0f, 256.0f));
      for (uint16_t p = 0; p < LED_TOTAL_COUNT; p++) {
        const uint8_t hue = static_cast<uint8_t>((p * 256u) / LED_TOTAL_COUNT + shift);
        leds[loopLed(p)] = CHSV(hue, 245, 235);
      }
      break;
    }
  }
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
  // ---- frame clock ----
  const uint32_t nowUs = micros();
  float dt = (gLastFrameUs == 0) ? 0.008f
                                 : static_cast<float>(nowUs - gLastFrameUs) * 1e-6f;
  gLastFrameUs = nowUs;
  if (dt <= 0.0f) dt = 0.001f;
  if (dt > 0.10f) dt = 0.10f;   // clamp after a long stall
  gTimeSec += dt;
  const float t = gTimeSec;

  FastLED.setBrightness(brightness);

  // ---- base effect selected by the UI v2.0 drawer (+ mode 4 custom) ----
  switch (lightMode) {
    case 0:  renderDomeBreath(tel, t); break;   // 穹光呼吸
    case 1:  renderStarTrail(tel, dt); break;   // 星轨流光
    case 2:  renderNightFlame(t); break;        // 夜雨烈焰
    case 3:  renderPoliceStrobe();     break;   // 警灯双闪
    case 4:  renderCustomEffect(t, customRgb, customPattern, customSpeed); break;
    default: renderDomeBreath(tel, t); break;
  }

  // ---- safety / driving-state overrides (unchanged priority) ----
  const bool driftChevron = (tel.activeProfile == PROFILE_DRIFT) &&
                            (tel.activeMode == MODE_DRIFT_FORZA) &&
                            (fabsf(tel.yawRateDps) > 25.0f);
  const bool hazard = (tel.safetyState == STATE_FAULT_LATCHED) || (turnSignal == 3);

  if (tel.safetyState == STATE_SOFT_BRAKE) applyBrakeOverride();
  if (driftChevron) applyDriftChevrons(t);
  applyAmberTurns(turnSignal, hazard, t);

  FastLED.show();
}
