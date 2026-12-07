#pragma once
#include <stddef.h>
#include <stdint.h>
#include "car_protocol.h"

// Compute 12-byte (96-bit) truncated HMAC-SHA256 over `data[0..len-1]`.
// Target (ESP32-S3): uses hardware-accelerated mbedTLS.
// Host (Linux/Windows unit tests): uses self-contained RFC 2104 SHA-256 (bit-exact).
void computeUdpMacTag(const uint8_t key[SESSION_KEY_LEN],
                      const uint8_t* data,
                      size_t len,
                      uint8_t outTag[UDP_MAC_BYTES]);
