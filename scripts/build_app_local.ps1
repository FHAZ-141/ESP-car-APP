# App 本地编译/单测门禁（2026-12-14 起，改 App 必须先在本地过这一步）
#
# 依赖（不进同步树，已装好，路径固定）：
#   E:\AgentLocal\android\jdk17              JDK 17.0.13
#   E:\AgentLocal\android\gradle-8.9         Gradle 8.9（与 CI 同版本）
#   E:\AgentLocal\android\android-sdk        cmdline-tools + platform-tools + platforms;android-35 + build-tools;35.0.0
#
# 用法（在仓库根目录或任意目录）：
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build_app_local.ps1            # 编 debug APK
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build_app_local.ps1 -Task test # 跑 JVM 单测
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build_app_local.ps1 -Task both # 先单测再编译
#
# 说明：
# - 与 CI（compile-check.yml）同版本工具链，失败信息一致，能在 push 前抓到 Kotlin 编译错误。
# - 首次运行要下依赖（Google Maven ~200MB），之后走本地缓存（$env:USERPROFILE\.gradle）。
# - 需要能访问 dl.google.com / maven.google.com；本机走 127.0.0.1:7890 代理。
param(
    [ValidateSet("assemble", "test", "both")]
    [string]$Task = "assemble",
    [string]$RepoRoot = (Resolve-Path "$PSScriptRoot\..").Path
)

$ErrorActionPreference = "Stop"
$root = "E:\AgentLocal\android"
if (-not (Test-Path "$root\jdk17\bin\java.exe")) { throw "缺 JDK：$root\jdk17（先跑 get_android_toolchain.ps1）" }
if (-not (Test-Path "$root\gradle-8.9\bin\gradle.bat")) { throw "缺 Gradle：$root\gradle-8.9" }
if (-not (Test-Path "$root\android-sdk\platforms")) { throw "缺 Android SDK：$root\android-sdk" }

$env:JAVA_HOME        = "$root\jdk17"
$env:ANDROID_HOME     = "$root\android-sdk"
$env:ANDROID_SDK_ROOT = "$root\android-sdk"
$env:HTTP_PROXY       = "http://127.0.0.1:7890"
$env:HTTPS_PROXY      = "http://127.0.0.1:7890"
$env:PATH             = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:PATH"

$gradle = "$root\gradle-8.9\bin\gradle.bat"
# Gradle 不读 HTTP_PROXY 环境变量，走 JVM 系统属性（首次拉依赖必需）
$env:GRADLE_OPTS = "-Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=7890 -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=7890"
$logDir = Join-Path $RepoRoot "build-logs"
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

function Run-Gradle([string[]]$GradleArgs, [string]$Name) {
    $log = Join-Path $logDir "$Name.log"
    Write-Host "=== gradle $($GradleArgs -join ' ') ==="
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    & $gradle "-p" $RepoRoot @GradleArgs --console=plain --stacktrace *>&1 | Tee-Object -FilePath $log | Select-Object -Last 40
    $code = $LASTEXITCODE
    $sw.Stop()
    Write-Host ("--- {0}: exit={1}  {2:n1}s  log={3}" -f $Name, $code, $sw.Elapsed.TotalSeconds, $log)
    if ($code -ne 0) {
        Write-Host "--- 失败摘要（编译错误行） ---"
        Select-String -Path $log -Pattern '^e: |error:|FAILURE:|> Task .* FAILED' |
            Select-Object -First 25 | ForEach-Object { $_.Line }
        throw "$Name failed (exit $code)"
    }
}

if ($Task -eq "test" -or $Task -eq "both") {
    Run-Gradle @("testDebugUnitTest") "app-unit-test"
}

if ($Task -eq "assemble" -or $Task -eq "both") {
    Run-Gradle @("assembleDebug") "app-assemble-debug"
    $apk = Get-ChildItem (Join-Path $RepoRoot "app\build\outputs\apk\debug") -Filter *.apk -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($apk) {
        Write-Host ("APK: {0}  {1:n0} B  {2}" -f $apk.FullName, $apk.Length, $apk.LastWriteTime)
    }
}

Write-Host "=== ALL GREEN ==="
