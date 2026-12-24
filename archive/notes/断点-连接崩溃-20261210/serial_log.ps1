# 连续读取 COM11 串口到日志文件，用于捕获「网页点连接 -> 蜂鸣器两短音」期间的固件输出。
# 用法: powershell -NoProfile -File serial_log.ps1 -Port COM11 -Seconds 240 -Out _chk\serial.log
param(
  [string]$Port = "COM11",
  [int]$Seconds = 240,
  [string]$Out = "E:\esp32s3_car_fw_v1.6\_chk\serial.log",
  [int]$Baud = 115200
)

$ErrorActionPreference = "Stop"
$log = New-Object System.IO.StreamWriter($Out, $false, [System.Text.UTF8Encoding]::new($false))
$log.AutoFlush = $true

try {
  $sp = New-Object System.IO.Ports.SerialPort $Port, $Baud, "None", 8, "One"
  $sp.ReadTimeout = 800
  $sp.DtrEnable = $false
  $sp.RtsEnable = $false
  $sp.Open()
} catch {
  $log.WriteLine("[LOG] OPEN FAILED: $($_.Exception.Message)")
  $log.Close()
  exit 1
}

$start = Get-Date
$log.WriteLine("[LOG] opened $Port @ $Baud at $($start.ToString('HH:mm:ss'))")
$deadline = $start.AddSeconds($Seconds)
$buf = New-Object System.Text.StringBuilder

while ((Get-Date) -lt $deadline) {
  try {
    $chunk = $sp.ReadExisting()
    if ($chunk) {
      $log.Write($chunk)
    } else {
      Start-Sleep -Milliseconds 40
    }
  } catch {
    Start-Sleep -Milliseconds 80
  }
  if (-not $sp.IsOpen) { $log.WriteLine("[LOG] port closed unexpectedly"); break }
}

try { $sp.Close() } catch { }
$log.WriteLine("")
$log.WriteLine("[LOG] closed at $((Get-Date).ToString('HH:mm:ss'))")
$log.Close()
