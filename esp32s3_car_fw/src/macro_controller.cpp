#include "macro_controller.h"
#include "car_config.h"

namespace {
static inline float clampf(float v, float lo, float hi) {
  return (v < lo) ? lo : (v > hi ? hi : v);
}
} // namespace

bool evaluateMacroStep(TireProfile profile,
                       uint8_t macroId,
                       uint32_t elapsedMs,
                       float yawDeltaDeg,
                       bool imuOk,
                       float maxRpm,
                       float outTargetRpm[4],
                       bool& outUseRearBrake,
                       bool& outUseAllBrake) {
  outTargetRpm[0] = outTargetRpm[1] = outTargetRpm[2] = outTargetRpm[3] = 0.0f;
  outUseRearBrake = false;
  outUseAllBrake = false;

  if (profile == PROFILE_MECANUM) {
    switch (macroId) {
      case 1: { // 360-deg CCW spin
        if ((imuOk && yawDeltaDeg >= 358.0f) || elapsedMs >= 2400u) return false;
        const float spin = maxRpm * 0.55f;
        outTargetRpm[0] = -spin; outTargetRpm[1] = +spin;
        outTargetRpm[2] = -spin; outTargetRpm[3] = +spin;
        return true;
      }
      case 2: { // 90-deg left turn
        if ((imuOk && yawDeltaDeg >= 88.0f) || elapsedMs >= 1200u) return false;
        const float spin = maxRpm * 0.45f;
        outTargetRpm[0] = -spin; outTargetRpm[1] = +spin;
        outTargetRpm[2] = -spin; outTargetRpm[3] = +spin;
        return true;
      }
      case 3: { // 180-deg U-turn
        if ((imuOk && yawDeltaDeg >= 178.0f) || elapsedMs >= 1600u) return false;
        const float spin = maxRpm * 0.50f;
        outTargetRpm[0] = -spin; outTargetRpm[1] = +spin;
        outTargetRpm[2] = -spin; outTargetRpm[3] = +spin;
        return true;
      }
      case 4: { // Figure-8 demo (3.2s alternating arcs)
        if (elapsedMs >= 3200u) return false;
        const float dir = (elapsedMs < 1600u) ? 1.0f : -1.0f;
        const float fwd = maxRpm * 0.48f;
        const float yaw = maxRpm * 0.28f * dir;
        outTargetRpm[0] = fwd - yaw; outTargetRpm[1] = fwd + yaw;
        outTargetRpm[2] = fwd - yaw; outTargetRpm[3] = fwd + yaw;
        return true;
      }
      default:
        return false;
    }
  }

  // PROFILE_DRIFT macros (5..8)
  switch (macroId) {
    case 5: { // Drift Donut (2.5s)
      if (elapsedMs >= 2500u) return false;
      outTargetRpm[0] = maxRpm * 0.30f; outTargetRpm[1] = maxRpm * 0.58f;
      outTargetRpm[2] = maxRpm * 0.22f; outTargetRpm[3] = maxRpm * 0.85f;
      return true;
    }
    case 6: { // 180-deg J-Turn (1.5s)
      if (elapsedMs >= 1500u) return false;
      if (elapsedMs < HANDBRAKE_LOCK_MS) {
        outUseRearBrake = true;
        outTargetRpm[0] = maxRpm * 0.30f; outTargetRpm[1] = maxRpm * 0.55f;
      } else {
        outTargetRpm[0] = -maxRpm * 0.30f; outTargetRpm[1] = +maxRpm * 0.60f;
        outTargetRpm[2] = -maxRpm * 0.55f; outTargetRpm[3] = +maxRpm * 0.78f;
      }
      return true;
    }
    case 7: { // Launch Control (0.8s preheat hold + 1.2s full throttle)
      if (elapsedMs >= 2000u) return false;
      if (elapsedMs < 800u) {
        outUseAllBrake = true;
      } else {
        outTargetRpm[0] = maxRpm; outTargetRpm[1] = maxRpm;
        outTargetRpm[2] = maxRpm; outTargetRpm[3] = maxRpm;
      }
      return true;
    }
    case 8: { // Continuous Slalom Drift (3.0s)
      if (elapsedMs >= 3000u) return false;
      const float dir = (((elapsedMs / 750u) & 1u) == 0u) ? 1.0f : -1.0f;
      const float fwd = maxRpm * 0.72f;
      const float diff = maxRpm * 0.32f * dir;
      outTargetRpm[0] = clampf(fwd - diff * 0.6f, -maxRpm, maxRpm);
      outTargetRpm[1] = clampf(fwd + diff * 0.6f, -maxRpm, maxRpm);
      outTargetRpm[2] = clampf(fwd - diff * 1.1f, -maxRpm, maxRpm);
      outTargetRpm[3] = clampf(fwd + diff * 1.1f, -maxRpm, maxRpm);
      return true;
    }
    default:
      return false;
  }
}
