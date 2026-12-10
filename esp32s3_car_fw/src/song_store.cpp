#include <Arduino.h>
#include <nvs.h>
#include <nvs_flash.h>
#include <cstring>
#include "car_config.h"
#include "song_store.h"

namespace {

constexpr const char* NVS_NAMESPACE = "sc_songs";
constexpr uint8_t  BLOB_VERSION = 1;
constexpr size_t   BLOB_HEADER  = 8;                                  // magic(2)+ver(1)+id(1)+count(2)+crc(2)
constexpr size_t   BLOB_MAX     = BLOB_HEADER + SONG_STORE_MAX_NOTES * 4 + SONG_STORE_MAX_NAME + 1;

bool s_open = false;
nvs_handle_t s_handle = 0;

// CRC-16/CCITT-FALSE，和 tools/ 里的 Python 参考实现一致
uint16_t crc16(const uint8_t* data, size_t len) {
  uint16_t crc = 0xFFFF;
  for (size_t i = 0; i < len; ++i) {
    crc ^= static_cast<uint16_t>(data[i]) << 8;
    for (int b = 0; b < 8; ++b) {
      crc = (crc & 0x8000) ? static_cast<uint16_t>((crc << 1) ^ 0x1021) : static_cast<uint16_t>(crc << 1);
    }
  }
  return crc;
}

void keyFor(uint8_t id, char* out, size_t cap) {
  snprintf(out, cap, "s%u", static_cast<unsigned>(id));
}

bool keyIsValid(uint8_t id) { return id >= 1 && id <= SONG_STORE_MAX_SONGS; }

bool ensureOpen() {
  if (s_open) return true;
  esp_err_t err = nvs_open(NVS_NAMESPACE, NVS_READWRITE, &s_handle);
  if (err == ESP_ERR_NVS_NOT_INITIALIZED) {
    if (nvs_flash_init() != ESP_OK) return false;
    err = nvs_open(NVS_NAMESPACE, NVS_READWRITE, &s_handle);
  }
  s_open = (err == ESP_OK);
  return s_open;
}

}  // namespace

bool songStoreBegin() { return ensureOpen(); }

int songStoreSave(uint8_t id, const char* name, const BuzzerNote* notes, uint16_t count) {
  if (!ensureOpen()) return -2;
  if (!keyIsValid(id) || !notes || count == 0 || count > SONG_STORE_MAX_NOTES) return -1;

  uint8_t blob[BLOB_MAX];
  size_t  pos = 0;
  blob[pos++] = 'S';
  blob[pos++] = 'C';
  blob[pos++] = BLOB_VERSION;
  blob[pos++] = id;
  const size_t countAt = pos;
  pos += 2;  // count 占位
  const size_t crcAt = pos;
  pos += 2;  // crc 占位
  const size_t notesAt = pos;
  for (uint16_t i = 0; i < count; ++i) {
    blob[pos++] = static_cast<uint8_t>(notes[i].freq & 0xFF);
    blob[pos++] = static_cast<uint8_t>(notes[i].freq >> 8);
    blob[pos++] = static_cast<uint8_t>(notes[i].durMs & 0xFF);
    blob[pos++] = static_cast<uint8_t>(notes[i].durMs >> 8);
  }
  const uint16_t crc = crc16(&blob[notesAt], static_cast<size_t>(count) * 4);
  blob[countAt]     = static_cast<uint8_t>(count & 0xFF);
  blob[countAt + 1] = static_cast<uint8_t>(count >> 8);
  blob[crcAt]       = static_cast<uint8_t>(crc & 0xFF);
  blob[crcAt + 1]   = static_cast<uint8_t>(crc >> 8);

  const size_t nameCap = BLOB_MAX - pos;
  if (name && name[0]) {
    strncpy(reinterpret_cast<char*>(&blob[pos]), name, nameCap - 1);
    blob[pos + nameCap - 1] = 0;
    pos += strnlen(reinterpret_cast<const char*>(&blob[pos]), nameCap - 1) + 1;
  } else {
    blob[pos++] = 0;
  }

  char key[8];
  keyFor(id, key, sizeof(key));
  if (nvs_set_blob(s_handle, key, blob, pos) != ESP_OK) return -2;
  return nvs_commit(s_handle) == ESP_OK ? 0 : -2;
}

int songStorePlay(uint8_t id, uint16_t* countOut, uint32_t* totalMsOut) {
  if (!ensureOpen() || !keyIsValid(id)) return -1;
  char key[8];
  keyFor(id, key, sizeof(key));

  uint8_t blob[BLOB_MAX];
  size_t  len = sizeof(blob);
  if (nvs_get_blob(s_handle, key, blob, &len) != ESP_OK || len < BLOB_HEADER) return -1;
  if (blob[0] != 'S' || blob[1] != 'C' || blob[2] != BLOB_VERSION || blob[3] != id) return -1;

  const uint16_t count = static_cast<uint16_t>(blob[4] | (blob[5] << 8));
  const uint16_t crc   = static_cast<uint16_t>(blob[6] | (blob[7] << 8));
  if (count == 0 || count > SONG_STORE_MAX_NOTES) return -1;
  const size_t notesAt = BLOB_HEADER;
  if (notesAt + static_cast<size_t>(count) * 4 > len) return -1;
  if (crc16(&blob[notesAt], static_cast<size_t>(count) * 4) != crc) return -1;

  BuzzerNote buf[BUZZER_STREAM_APPEND];
  uint32_t totalMs = 0;
  hwBuzzerStreamBegin();
  for (uint16_t off = 0; off < count; off += BUZZER_STREAM_APPEND) {
    const uint16_t n = (count - off > BUZZER_STREAM_APPEND) ? BUZZER_STREAM_APPEND
                                                           : static_cast<uint16_t>(count - off);
    for (uint16_t i = 0; i < n; ++i) {
      const size_t p = notesAt + static_cast<size_t>(off + i) * 4;
      buf[i].freq = static_cast<uint16_t>(blob[p] | (blob[p + 1] << 8));
      buf[i].durMs  = static_cast<uint16_t>(blob[p + 2] | (blob[p + 3] << 8));
      totalMs += buf[i].durMs;
    }
    if (hwBuzzerStreamAppend(buf, n) != 0) {  // 250 ms 一首最多 6 批，正常不会满环
      hwBuzzerStreamAbort();
      return -2;
    }
  }
  hwBuzzerStreamEnd();
  if (countOut) *countOut = count;
  if (totalMsOut) *totalMsOut = totalMs;
  return 0;
}

int songStoreRemove(uint8_t id) {
  if (!ensureOpen() || !keyIsValid(id)) return -1;
  char key[8];
  keyFor(id, key, sizeof(key));
  if (nvs_erase_key(s_handle, key) != ESP_OK) return -1;
  nvs_commit(s_handle);
  return 0;
}

uint8_t songStoreList(SongMeta* out, uint8_t cap) {
  if (!ensureOpen() || !out || cap == 0) return 0;
  uint8_t n = 0;
  for (uint8_t id = 1; id <= SONG_STORE_MAX_SONGS && n < cap; ++id) {
    char key[8];
    keyFor(id, key, sizeof(key));
    uint8_t blob[BLOB_MAX];
    size_t  len = sizeof(blob);
    if (nvs_get_blob(s_handle, key, blob, &len) != ESP_OK || len < BLOB_HEADER) continue;
    if (blob[0] != 'S' || blob[1] != 'C' || blob[2] != BLOB_VERSION || blob[3] != id) continue;
    const uint16_t count = static_cast<uint16_t>(blob[4] | (blob[5] << 8));
    const size_t   notesEnd = BLOB_HEADER + static_cast<size_t>(count) * 4;
    if (count == 0 || count > SONG_STORE_MAX_NOTES || notesEnd > len) continue;
    out[n].id    = id;
    out[n].count = count;
    out[n].name[0] = 0;
    // 只从 blob 里实际存在的字节读名字，避免损坏记录把栈上垃圾读出来
    if (notesEnd < len) {
      const size_t room = len - notesEnd;
      const size_t cap  = room < SONG_STORE_MAX_NAME + 1 ? room : SONG_STORE_MAX_NAME + 1;
      strncpy(out[n].name, reinterpret_cast<const char*>(&blob[notesEnd]), cap - 1);
      out[n].name[cap - 1] = 0;
    }
    ++n;
  }
  return n;
}
