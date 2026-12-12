// ============================================================================
// ESP32-S3 4WD RC Lighting Engine — 2.3.2-rc8 Patch (Mode 0..7 Upgrade + Mode 8..11)
//
// 合并说明：
//   1. 本文件中的所有辅助函数与渲染函数均应放入 src/lighting_engine.cpp 的
//      匿名命名空间 namespace { ... } 内（lighting_engine.cpp:47..901）。
//   2. 严格遵循 2.3.2-rc8 规格：不修改 L0.5–L8 安全/覆盖层，不改变
//      include/lighting_engine.h 的对外 API 签名。
//   3. 全车统一「三色视觉分工」：
//      - bg        : 底光 / 氛围基底（底盘暗场 + 尾矩阵暗底，肉眼清晰可见）
//      - primary   : 主光 / 主体灯语（前脸 DRL 主体 + 主要动态光带/像素）
//      - secondary : 高光 / 亮点核（流光亮头、扫描光核、高亮像素、运动爆发色）
//   4. 全部 12 个模式均实现无跨帧状态的 CarTelemetry 运动状态联动与静止可预览。
// ============================================================================

#if 0
// ---- [片段 A] 在 include/car_config.h 紧邻 LED_TOTAL_COUNT 处新增 ----
constexpr uint8_t LIGHT_MODE_COUNT = 12;

// ---- [片段 B] 在 src/lighting_engine.cpp 的 LightingClockState 中新增 4 个相位 ----
// 每个新灯效仅 1 个 float 字段，初值 0.0f：
  float pixelPhase   = 0.0f;  // Mode 8:  参量像素
  float rainPhase    = 0.0f;  // Mode 9:  矩阵微雨
  float scannerPhase = 0.0f;  // Mode 10: 骑士扫描
  float gforcePhase  = 0.0f;  // Mode 11: 离心光翼
#endif

// ---- [片段 C] 12 项出厂三色表（gModePal 与 kDefault 必须保持逐值一致）----
// 合并时将 lighting_engine.cpp:227 的 gModePal[8] 和 :1086 的 kDefault[8]
// 同步替换为以下 LIGHT_MODE_COUNT (12) 项：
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

#if 0
// ============================================================================
//  [片段 D] lightingComputeFrame 注册片段（替换 lighting_engine.cpp:995-1008）
// ============================================================================
  gActivePal = (lightMode < LIGHT_MODE_COUNT && gModePalCustom[lightMode])
                   ? &gModePal[lightMode]
                   : nullptr;
  switch (lightMode) {
    case 0:  renderDomeBreathUpgraded(outLeds, tel, dt); break;
    case 1:  renderStarTrailUpgraded(outLeds, tel, dt); break;
    case 2:  renderNightFlameUpgraded(outLeds, tel, dt); break;
    case 3:  renderPoliceStrobeUpgraded(outLeds, tel, dt); break;
    case 4:  renderCustomEffectUpgraded(outLeds, tel, dt, customRgb, customPattern, customSpeed); break;
    case 5:  renderCyberPulseUpgraded(outLeds, tel, dt); break;
    case 6:  renderAuroraWaveUpgraded(outLeds, tel, dt); break;
    case 7:  renderTrackTelemetryUpgraded(outLeds, tel, dt); break;
    case 8:  renderParametricPixelFrame(outLeds, tel, dt); break;
    case 9:  renderCyberRainFrame(outLeds, tel, dt); break;
    case 10: renderKnightScannerFrame(outLeds, tel, dt); break;
    case 11: renderGForceHorizonFrame(outLeds, tel, dt); break;
    default: renderDomeBreathUpgraded(outLeds, tel, dt); break;
  }

// ---- [片段 E] 配色 API 统一上限判断（替换 lighting_engine.cpp:1068-1099）----
LightModePalette lightingGetModePalette(uint8_t mode) {
  return (mode < LIGHT_MODE_COUNT) ? gModePal[mode] : LightModePalette{};
}
void lightingSetModePalette(uint8_t mode, uint32_t bg, uint32_t primary, uint32_t secondary) {
  if (mode >= LIGHT_MODE_COUNT) return;
  gModePal[mode] = LightModePalette{ bg & 0xFFFFFFu, primary & 0xFFFFFFu, secondary & 0xFFFFFFu };
  gModePalCustom[mode] = true;
}
bool lightingModePaletteCustomized(uint8_t mode) {
  return (mode < LIGHT_MODE_COUNT) ? gModePalCustom[mode] : false;
}
void lightingResetModePalette(uint8_t mode) {
  if (mode >= LIGHT_MODE_COUNT) return;
  gModePal[mode] = kFactoryModePalettes[mode];
  gModePalCustom[mode] = false;
}
void lightingResetModePalettes() {
  for (uint8_t m = 0; m < LIGHT_MODE_COUNT; m++) {
    gModePal[m] = kFactoryModePalettes[m];
    gModePalCustom[m] = false;
  }
}
#endif
