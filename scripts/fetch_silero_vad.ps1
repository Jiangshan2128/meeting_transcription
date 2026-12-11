# 下载 Silero VAD 到 models/silero-vad/silero_vad.onnx
# 用法:
#   powershell -ExecutionPolicy Bypass -File scripts/fetch_silero_vad.ps1
# 推到设备:
#   adb push models/silero-vad/. /data/local/tmp/silero-vad/
#   adb shell run-as com.example.meetingrecording mkdir -p files/models/silero-vad
#   adb shell "run-as com.example.meetingrecording sh -c 'cp -r /data/local/tmp/silero-vad/* files/models/silero-vad/'"

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$OutDir = Join-Path $Root "models\silero-vad"
$OutFile = Join-Path $OutDir "silero_vad.onnx"
$Url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
$Hj01 = "E:\yang_x\workSpace\HJ01\SignalTrainingManager\feature-asr\.model-cache\silero-vad\silero_vad.onnx"

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

if ((Test-Path $OutFile) -and ((Get-Item $OutFile).Length -gt 1MB)) {
  Write-Host "Already ready: $OutFile ($((Get-Item $OutFile).Length) bytes)"
  exit 0
}

if (Test-Path $Hj01) {
  Write-Host "Copy from HJ01 cache: $Hj01"
  Copy-Item $Hj01 $OutFile -Force
} else {
  Write-Host "Downloading $Url ..."
  Invoke-WebRequest -Uri $Url -OutFile $OutFile
}

Write-Host "Done. $OutFile ($((Get-Item $OutFile).Length) bytes)"
