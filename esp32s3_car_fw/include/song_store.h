// v2.3.1 车端歌单（NVS）——docs/蜂鸣器-歌曲导入方案-v2.md §5.4「车端歌单」
//
// 存在 NVS 的 blob 里（每首一个 key，单 blob ≤1024 B）：
//   'S''C' | ver=1 | id | count(LE16) | crc16(LE16, 覆盖 notes 字节) | notes[count] (f:LE16, ms:LE16) | name[NUL]
// 240 音 × 4 B + 8 B 头 + 32 B 名 = 1000 B，正好在 1024 B 内。
// 播放走 buzzer_stream 环形缓冲（非阻塞，自动受 ESTOP 静音保护）。
#pragma once

#include <stdint.h>
#include <stddef.h>
#include "hw_drivers.h"

constexpr uint8_t  SONG_STORE_MAX_SONGS = 6;    // 歌单槽位 id 1..6
constexpr uint16_t SONG_STORE_MAX_NOTES = 240;  // 单首最多音数（NVS blob 上限决定）
constexpr size_t   SONG_STORE_MAX_NAME  = 31;

struct SongMeta {
  uint8_t  id;
  uint16_t count;
  char     name[SONG_STORE_MAX_NAME + 1];
};

// 幂等；失败返回 false（NVS 未初始化时内部会 init 一次）
bool songStoreBegin();

// 0 ok；-1 参数非法；-2 NVS 写失败
int songStoreSave(uint8_t id, const char* name, const BuzzerNote* notes, uint16_t count);

// 读出并立即以流式方式播放。0 ok；-1 不存在或 CRC 错；-2 播放缓冲拒收
int songStorePlay(uint8_t id, uint16_t* countOut, uint32_t* totalMsOut);

// 0 ok；-1 不存在
int songStoreRemove(uint8_t id);

// 返回列出的条数（按 id 升序）
uint8_t songStoreList(SongMeta* out, uint8_t cap);
