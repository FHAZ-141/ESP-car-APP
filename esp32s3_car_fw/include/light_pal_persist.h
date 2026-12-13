// light_pal_persist.h — 灯效三色（lm_col）的独立落盘闸门。
//
// 背景（rev-merge-app P1-1）：rc7 起 lm_col 与其它 uiCfg 共用一个 dirty 标志，
// 于是「预览」（set_light_pal persist=false）只改 RAM 的草稿会被之后任意一次
// set_light/set_mode_light/set_matrix 触发的落盘顺带写进 NVS —— 用户没点保存，
// 重启后却是预览色。这里把三色的落盘权收到单独闸门：只有面板自己的「保存 /
// 恢复默认」（persist=true）才置位，其余落盘时机一律跳过 lm_col。
//
// 与 light_persist.h 的分工：那个管 light* 五字段的会话/保存语义，
// 这个只管 lm_col 一整块三色表。
#pragma once

#include <cstdint>

namespace light_pal_persist {

// 进程内单实例闸门（vehicle 固件只有一个 NVS 写者线程，无需原子）。
struct Gate {
  bool dirty = false;
};

// set_light_pal(persist=true) 调用。
inline void markDirty(Gate& g) { g.dirty = true; }

// saveUiCfgToNvs() 每次落盘时调用：返回 true 表示本次要写 lm_col，
// 并自动消费掉标志（写成功或失败都消费，避免反复重试把 NVS 写坏）。
inline bool takeDirty(Gate& g) {
  if (!g.dirty) return false;
  g.dirty = false;
  return true;
}

}  // namespace light_pal_persist
