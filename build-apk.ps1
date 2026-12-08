param(
  [ValidateSet('Debug', 'Release')]
  [string]$BuildType = 'Release'
)

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path

Write-Host "=== 检查本机 Java 与 Android SDK 环境 ===" -ForegroundColor Cyan
$JavaCmd = Get-Command java -ErrorAction SilentlyContinue
if (-not $JavaCmd) {
  throw "未检测到 Java 环境，请安装 JDK 17+。"
}
Write-Host "Java: $($JavaCmd.Source)"

$SdkPath = $env:ANDROID_HOME
if (-not $SdkPath) { $SdkPath = $env:ANDROID_SDK_ROOT }
if (-not $SdkPath) {
  $Candidate = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
  if (Test-Path $Candidate) { $SdkPath = $Candidate }
}

if (-not $SdkPath -or -not (Test-Path $SdkPath)) {
  Write-Host ""
  Write-Host "[提示] 本机尚未安装 Android SDK，无法在离线命令行直接编译 .apk。" -ForegroundColor Yellow
  Write-Host "推荐编译方式（二选一）：" -ForegroundColor Green
  Write-Host "1. 使用 Android Studio 打开目录: $Root -> 等待 Gradle Sync -> Build -> Build APK(s)"
  Write-Host "2. 上传本目录至 GitHub 仓库，自动触发 .github/workflows/build-apk.yml 在云端免费下载输出 APK"
  exit 2
}

$GradleCmd = Get-Command gradle -ErrorAction SilentlyContinue
$GradlewPath = Join-Path $Root 'gradlew.bat'

Push-Location $Root
try {
  $Task = if ($BuildType -eq 'Debug') { 'assembleDebug' } else { 'assembleRelease' }
  if (Test-Path $GradlewPath) {
    & $GradlewPath $Task --no-daemon
  } elseif ($GradleCmd) {
    & $GradleCmd.Source $Task --no-daemon
  } else {
    throw "未找到 gradlew.bat 或全局 gradle 命令，请使用 Android Studio 打开工程构建。"
  }

  $ApkOut = Join-Path $Root "app\build\outputs\apk\$($BuildType.ToLowerInvariant())"
  Write-Host "构建完成！APK 输出目录: $ApkOut" -ForegroundColor Green
}
finally {
  Pop-Location
}
