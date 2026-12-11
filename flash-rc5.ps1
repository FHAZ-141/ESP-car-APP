# 一键烧写 ESP32-S3 小车固件（factory 合并镜像，自动找 COM 口）
# 用法：车插好 USB 后，在 PowerShell 里执行  pwsh -File .\flash-rc5.ps1
#      或右键「使用 PowerShell 运行」
$ErrorActionPreference = 'Stop'
$py     = "C:\Users\19522\.platformio\penv\Scripts\python.exe"
$esptool= "C:\Users\19522\.platformio\packages\tool-esptoolpy\esptool.py"
$bin    = Join-Path $PSScriptRoot "esp32s3_car_fw\.pio\build\esp32s3_car\firmware.factory.bin"

if (-not (Test-Path $bin)) { throw "找不到固件：$bin（先编一次：cd esp32s3_car_fw; pio run -e esp32s3_car）" }

# 找 USB 串口（CH340 / CP210x / 通用 USB-SERIAL）
$pattern = 'CH340|CH341|CP210|USB-SERIAL|USB\s*Serial|Silicon Labs'
$ports = Get-CimInstance Win32_PnPEntity |
    Where-Object { $_.Name -match $pattern -and $_.Name -match '(COM\d+)' } |
    ForEach-Object { [pscustomobject]@{ Port = $Matches[1]; Name = $_.Name } }

if (-not $ports) {
    Write-Host "没找到 USB 串口设备。请确认：" -ForegroundColor Yellow
    Write-Host "  1) 数据线插的是小车 USB 口（不是充电线）"
    Write-Host "  2) 设备管理器里能看到 CH340/CP210x 端口"
    Write-Host "  3) 小车已上电"
    exit 1
}

$port = $null
if ($ports.Count -eq 1) { $port = $ports[0].Port }
else {
    Write-Host "检测到多个 USB 串口：" -ForegroundColor Yellow
    $ports | ForEach-Object { Write-Host ("  {0}  {1}" -f $_.Port, $_.Name) }
    $port = Read-Host "输入要烧写的端口（如 COM11）"
}

Write-Host ("烧写 {0} → {1}" -f (Split-Path $bin -Leaf), $port) -ForegroundColor Cyan
& $py $esptool --chip esp32s3 -p $port -b 460800 write_flash 0x0 $bin
if ($LASTEXITCODE -ne 0) { Write-Host "烧写失败（退出码 $LASTEXITCODE）" -ForegroundColor Red; exit $LASTEXITCODE }
Write-Host "烧写完成。小车会自动重启，App 重连后顶栏应显示 2.3.2-rc5。" -ForegroundColor Green
