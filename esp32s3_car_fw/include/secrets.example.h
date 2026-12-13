#pragma once
// 复制本文件为 secrets.h 并填入真实值（secrets.h 已被 .gitignore 忽略，不会被提交）。
// 发版流水线不用这个文件：CI 会从 GitHub Secrets 生成 include/car_secrets.h。
#define CAR_SECRETS_PROVIDED 1
#define DEFAULT_AP_SSID  "ESP32-RC-Car-DEV"
#define DEFAULT_AP_PASS  "your-wifi-password"   // WPA2 要求 >= 8 位
#define DEFAULT_PAIR_PIN "000000"
