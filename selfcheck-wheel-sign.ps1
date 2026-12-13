# ============================================================
#  ESP32 四轮符号自检（固件 rc40+，bench 键 e）
#  双击「跑四轮自检.cmd」即可运行
# ============================================================
$ErrorActionPreference = "Stop"
Write-Host ""
Write-Host "==== ESP32 四轮符号自检 ====" -ForegroundColor Cyan
Write-Host "前置条件：车上电、USB 数据线插电脑、App 显示【已锁定】（先不要解锁）" -ForegroundColor DarkGray
Write-Host ""

# 只认 USB 转串口芯片，跳过蓝牙虚拟串口（蓝牙口一 Open 就会卡住）
$cands = Get-CimInstance Win32_PnPEntity |
  Where-Object { $_.Name -match '\(COM(\d+)\)' -and $_.DeviceID -notmatch 'BTHENUM' } |
  Where-Object { $_.Name -match 'CH34|CH9102|CP210|USB-SERIAL|USB-Enhanced|Silicon Labs|wch' }
if (-not $cands) {
  Write-Host "没找到 USB 串口。检查：数据线是不是只能充电的线？设备管理器里有没有「USB-Enhanced-SERIAL CH343」？" -ForegroundColor Red
  exit 1
}
$port = ([regex]::Match(($cands | Select-Object -First 1).Name, '\(COM(\d+)\)')).Groups[1].Value
$port = "COM$port"
Write-Host "小车串口：$port" -ForegroundColor Green

# 用一次 i 指令确认对面真是这块板子
$sp = New-Object System.IO.Ports.SerialPort $port,115200,None,8,one
$sp.DtrEnable = $false; $sp.RtsEnable = $false
$sp.Open(); Start-Sleep -Milliseconds 300; $null = $sp.ReadExisting()
$sp.Write("i`n"); Start-Sleep -Milliseconds 1500
$probe = $sp.ReadExisting(); $sp.Close()
if ($probe -notmatch 'BENCH') {
  Write-Host "这个串口没回固件自检信息：可能串口被别的程序占用（串口助手 / VSCode / PlatformIO 监视器），关掉再试。" -ForegroundColor Red
  Write-Host ("收到的内容片段：" + ($probe.Substring(0, [Math]::Min(120, $probe.Length)))) -ForegroundColor DarkGray
  exit 1
}
Write-Host "固件在线，自检指令可用。" -ForegroundColor Green
Write-Host ""
Write-Host "倒数 3 秒后开始采样 2 秒。请在这 2 秒里把小车【连续往前推 20~40 cm】。" -ForegroundColor Yellow
Write-Host ""
for ($i = 3; $i -ge 1; $i--) { Write-Host ("  {0} ..." -f $i) -ForegroundColor Cyan; Start-Sleep -Seconds 1 }
Write-Host "  >>> 推！ <<<" -ForegroundColor Black -BackgroundColor Green

$sp2 = New-Object System.IO.Ports.SerialPort $port,115200,None,8,one
$sp2.DtrEnable = $false; $sp2.RtsEnable = $false
$sp2.Open(); $sp2.Write("e`n")
$sb = New-Object Text.StringBuilder
$deadline = (Get-Date).AddSeconds(7)
while ((Get-Date) -lt $deadline) { $sb.Append($sp2.ReadExisting()) | Out-Null; Start-Sleep -Milliseconds 100 }
$sp2.Close()

Write-Host ""
Write-Host "---- 固件输出 ----" -ForegroundColor DarkGray
$lines = ($sb.ToString() -split "`r?`n") | Where-Object { $_ -match "Sign check|delta|4x Enc" }
if ($lines) { $lines | ForEach-Object { Write-Host $_ } } else { Write-Host "(空)" -ForegroundColor DarkGray }
Write-Host ""

$verdict = ($lines | Where-Object { $_ -match "Sign check:" } | Select-Object -Last 1)
if (-not $verdict) {
  Write-Host "没拿到判定：串口可能被占用，或车不在锁定状态。再跑一次。" -ForegroundColor Red
} elseif ($verdict -match "PASS") {
  Write-Host "结论 PASS：四轮同号，极性正确。这项可以划线关闭。" -ForegroundColor Green
} elseif ($verdict -match "FAIL") {
  Write-Host "结论 FAIL：有一组轮子反号。把上面 delta 那行发我，我按 ENC_DIR_SIGN / 线序定位。" -ForegroundColor Red
} elseif ($verdict -match "IDLE") {
  Write-Host "结论 IDLE：采样窗口里轮子没动够。倒计时一结束就推，动作连续一点，再跑一次。" -ForegroundColor Yellow
} elseif ($verdict -match "skipped") {
  Write-Host "结论 被拒绝：车没锁。先在 App 里锁车（或断开 App）再跑。" -ForegroundColor Yellow
} else {
  Write-Host "结论未识别，把上面的输出发我。" -ForegroundColor Yellow
}