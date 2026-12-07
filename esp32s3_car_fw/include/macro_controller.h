#pragma once
#include <stdint.h>
#include "car_protocol.h"

// Pure closed-loop macro step evaluator (v2.2 macroId 1..8).
// Isolated from MotionSafetyEngine so future agents can tune or add macros
// without touching safety interlocks, PID, or cross-core locking.
//
// Returns true if the macro is still running; false when finished (caller clears activeMacroId_).
bool evaluateMacroStep(TireProfile profile,
                       uint8_t macroId,
                       uint32_t elapsedMs,
                       float yawDeltaDeg,
                       bool imuOk,
                       float maxRpm,
                       float outTargetRpm[4],
                       bool& outUseRearBrake,
                       bool& outUseAllBrake);
