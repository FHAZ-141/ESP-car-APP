# 全仓同步修改清单与合并验收指南（Mode 0..11，`LIGHT_MODE_COUNT = 12`）

本清单严格对齐 `灯效开发规格-外部生成器版.md` §4.3 与 §8，确保固件、NVS、Android App、接口文档与契约测试一次性同步，不遗漏任何 `0..7` / `& 0x07u` 旧上限。

## 1. 必须同步修改的常量与代码位置（§4.3 完整逐项对照表）

| 位置（文件:行） | 当前写法（rc8） | 必须改成（`LIGHT_MODE_COUNT = 12`） | 
| ----- | ----- | ----- | 
| `include/car_config.h`（紧邻 `LED_TOTAL_COUNT`） | 无 `LIGHT_MODE_COUNT` | 新增 `constexpr uint8_t LIGHT_MODE_COUNT = 12;` | 
| `src/lighting_engine.cpp:50-77` | `LightingClockState` 无新相位 | 新增 `float pixelPhase = 0.0f; float rainPhase = 0.0f; float scannerPhase = 0.0f; float gforcePhase = 0.0f;` | 
| `src/lighting_engine.cpp:227,237` | `gModePal[8]` / `gModePalCustom[8]` | 改为 `gModePal[LIGHT_MODE_COUNT]` / `gModePalCustom[LIGHT_MODE_COUNT]`，初值拷贝 `kFactoryModePalettes[12]` | 
| `src/lighting_engine.cpp:997` | `gModePalCustom[lightMode & 0x07u]` | 改为 `(lightMode < LIGHT_MODE_COUNT && gModePalCustom[lightMode]) ? &gModePal[lightMode] : nullptr` | 
| `src/lighting_engine.cpp:998-1008` | `switch (lightMode)` `case 0..7` + `default` | 替换为 `lighting_modes_rc8_patch.cpp` 片段 D（`case 0..11` + `default` 回落 Mode 0） | 
| `src/lighting_engine.cpp:1070,1074,1078,1085` | `mode & 0x07u` | 全部改为 `mode < LIGHT_MODE_COUNT` 边界判断（见片段 E） | 
| `src/lighting_engine.cpp:1086-1091,1097-1099` | `kDefault[8]`、循环 `< 8` | 改为复用 `kFactoryModePalettes[LIGHT_MODE_COUNT]`、循环 `< LIGHT_MODE_COUNT` | 
| `src/net_ota.cpp:178,531,583,588` | `constrain(..., 0, 7)` | 全部改为 `constrain(..., 0, LIGHT_MODE_COUNT - 1)`（即 `0..11`） | 
| `src/net_ota.cpp:44-49,199-207,255-264,309-321` | `ModePalBlob` 三个 `[8]` 数组、`custom[8]`、循环 `< 8` | 全部扩为 `[LIGHT_MODE_COUNT]` 与 `< LIGHT_MODE_COUNT`（旧机升级因定长 blob 长度不匹配会自动安全回退到出厂色） | 
| `src/net_ota.cpp:137,165,298,618,1028,1052` | `modeLightBind[i] > 5` | 改为 `modeLightBind[i] >= LIGHT_MODE_COUNT`（**注意：数组长度 `8` 是驾驶模式数量，保持不变**） | 
| `include/net_ota.h:18` | 注释 `lightMode; // 0..7` | 更新为 `lightMode; // 0..11` | 
| `app/.../protocol/CarProtocolConfig.kt:64-73` | 8 项 `LIGHT_MODE_NAMES` | 追加 `"8 参量像素"`, `"9 矩阵微雨"`, `"10 骑士扫描"`, `"11 离心光翼"` | 
| `app/.../ui/CockpitDrawer.kt:384-392` | 8 项 `BuiltinModeColors`（`[主, 辅, 底]`） | 追加 4 项（见下节 Kotlin 片段） | 
| `docs/CAR_INTERFACE_AND_FEATURES.md:99,221,241,271` | `0..7` 文案 | 全部更新为 `0..11` | 
| `scripts/test_app_fw_contract.py:212` | `check('0..7' in doc, ...)` | 同步改为 `check('0..11' in doc, ...)` | 

## 2. Android App 同步片段与一键主题预设建议

### 2.1 `CarProtocolConfig.kt`（`LIGHT_MODE_NAMES` 追加项）

```
"8 参量像素",
"9 矩阵微雨",
"10 骑士扫描",
"11 离心光翼"

```

### 2.2 `CockpitDrawer.kt`（`BuiltinModeColors` 追加项，顺序为 `[主, 辅, 底]`）

```
intArrayOf(0xE6A83A, 0xFFF2CC, 0x120C04), // 8 参量像素
intArrayOf(0x00E676, 0xB8FFE0, 0x021008), // 9 矩阵微雨
intArrayOf(0xFF9E00, 0xFFF0B3, 0x140A00), // 10 骑士扫描
intArrayOf(0x9EFF00, 0x00E5FF, 0x081018), // 11 离心光翼

```

### 2.3 改善调色体验的零协议改动 App 建议

建议将配色面板的三个色槽文案明确标为 **「底光 (bg) / 主光 (primary) / 高光 (secondary)」**，并附带以下 6 套一键主题预设（点击直接调现有 `set_light_pal` 一次性下发）：

| 预设名 | 底光 `bg` | 主光 `primary` | 高光 `secondary` | 
| ----- | ----- | ----- | ----- | 
| 香槟 OLED | `#120C04` | `#E6A83A` | `#FFF2CC` | 
| 极寒冰蓝 | `#041428` | `#18B8FF` | `#D6F6FF` | 
| 东京霓虹 | `#160422` | `#00E5FF` | `#FF2A9D` | 
| 矩阵翠绿 | `#021008` | `#00E676` | `#B8FFE0` | 
| 日落熔岩 | `#1A0604` | `#FF6A00` | `#FFE082` | 
| 幽灵电紫 | `#0C0820` | `#8E44FF` | `#00F5D4` | 

## 3. 合并与真机验收 Checklist（§8）

1. \[ \] **编译**：`pio run` 在 `esp32s3_car` 环境下无新警告通过，`include/lighting_engine.h` API 签名未变。

2. \[ \] **主机单测**：将 `test_lighting_modes_8_11_snippet.cpp` 追加至 `test/test_firmware_host.cpp` 并全绿通过。

3. \[ \] **契约测试**：`python scripts/test_app_fw_contract.py` 全绿（已同步更新第 212 行 `0..11`）。

4. \[ \] **NVS 迁移**：旧固件升新固件后，确认 `lm_col` 扩容自动安全回退到 12 项出厂色，不发生内存越界或乱码。

5. \[ \] **真机肉眼**：50 Hz 无掉帧；L0.5 字模、L1 漂移箭头（`addSat` 不过曝）、L2 倒车、L3 转向、L4/L4b 刹车、L6 低电、L7 故障均正常覆盖。

6. \[ \] **静止调色验证**：小车静止在桌面时，在 App 中分别拖动「底光 / 主光 / 高光」，确认 Mode 0..11 均能立刻看到明显且独立的视觉变化。
