# 将 models/{xasr-offline,silero-vad} 推到应用 filesDir/models
# 用法: powershell -ExecutionPolicy Bypass -File scripts/push_offline_asr_models.ps1

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Pkg = "com.example.meetingrecording"

function Push-Tree($LocalDir, $TmpName, $RelDest) {
  if (-not (Test-Path $LocalDir)) { throw "missing $LocalDir" }
  Write-Host "push $LocalDir -> files/models/$RelDest"
  adb push "$LocalDir/." "/data/local/tmp/$TmpName/"
  if ($LASTEXITCODE -ne 0) { throw "adb push failed: $LocalDir" }
  adb shell "run-as $Pkg mkdir -p files/models/$RelDest"
  adb shell "run-as $Pkg sh -c 'cp -r /data/local/tmp/$TmpName/* files/models/$RelDest/'"
  if ($LASTEXITCODE -ne 0) { throw "copy into app files failed: $RelDest" }
}

Push-Tree (Join-Path $Root "models\xasr-offline") "xasr-offline" "xasr-offline"
Push-Tree (Join-Path $Root "models\silero-vad") "silero-vad" "silero-vad"

Write-Host "verify:"
adb shell "run-as $Pkg ls -la files/models/xasr-offline"
adb shell "run-as $Pkg ls -la files/models/silero-vad"
