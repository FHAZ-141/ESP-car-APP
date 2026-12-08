#pragma once
/**
 * @file light_persist.h
 * @brief v2.3.0 批次 9：set_light 的 persist 语义（纯逻辑，可在主机单测里直接跑）
 *
 * 背景：
 *   车端 `uiCfg` 既是渲染源也是 NVS 落盘源。App 切驾驶模式时下发的推荐灯效
 *   应当是「会话主题」——只改 RAM、不写 `car_ui`，重启后回到用户保存的设定；
 *   而用户在界面上点「应用推荐灯效 / 保存为默认灯效」时才显式持久化。
 *
 * 规则（与 net_ota.cpp 的 set_light 实现保持一致）：
 *   - `persist` 字段缺省：兼容现役 App，按用户设定持久化；
 *   - `persist = false`：只改 RAM；落盘时用 saved 覆盖 light* 字段；
 *   - `persist = true`：显式持久化，saved 跟上当前值并触发去抖落盘。
 *
 * 注意：安全覆盖层（故障 / 锁车 / 刹车 / 转向 / 低电）不属于 uiCfg.light*，
 * 由 lightingComputeFrame 每帧现算，永远不经过这里，也就不可能被写进 NVS。
 */

#include <stdint.h>

namespace light_persist {

/** 与 NetRuntimeConfig 里参与持久化的灯效字段一一对应（turn 不持久化，故意不在此） */
struct LightCfg {
  uint8_t  mode       = 0;
  uint8_t  brightness = 180;
  uint32_t color      = 0x00D4FFu;
  uint8_t  pattern    = 1;
  uint8_t  speed      = 5;
};

/** 持久化基线 + 当前是否存在未持久化的会话主题 */
struct SavedLight {
  LightCfg saved;
  bool     sessionActive = false;
};

/**
 * 本次 set_light 是否要落盘。
 * @param hasField   JSON 里是否出现 persist 字段
 * @param persistVal 该字段的布尔值（hasField 为 false 时忽略）
 */
inline bool lightPersistRequested(bool hasField, bool persistVal) {
  return !hasField || persistVal;
}

/** 落盘时该写哪一份灯效：会话主题生效期间一律回退到已保存基线 */
inline LightCfg lightCfgToSave(const LightCfg& live, const SavedLight& st) {
  return st.sessionActive ? st.saved : live;
}

/** persist = true 分支：基线跟上当前值，退出会话主题状态 */
inline void lightOnPersist(SavedLight& st, const LightCfg& live) {
  st.saved         = live;
  st.sessionActive = false;
}

/** persist = false 分支：只标记存在会话主题，基线保持不变 */
inline void lightOnSession(SavedLight& st) {
  st.sessionActive = true;
}

}  // namespace light_persist
