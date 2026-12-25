# Push FireRedASR2-AED int8 models from models\fire-red-asr2 to the app's filesDir.
# Manual download URL:
#   https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-fire-red-asr2-zh_en-int8-2026-02-26.tar.bz2
# Extract it, then put encoder.int8.onnx, decoder.int8.onnx and tokens.txt in models\fire-red-asr2.
# Usage (from repo root): powershell -ExecutionPolicy Bypass -File scripts/push_firered_asr2_models.ps1

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Pkg = "com.example.meetingrecording"
$LocalDir = Join-Path $Root "models\fire-red-asr2"
$Need = @("encoder.int8.onnx", "decoder.int8.onnx", "tokens.txt")
$Url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-fire-red-asr2-zh_en-int8-2026-02-26.tar.bz2"

foreach ($name in $Need) {
  $path = Join-Path $LocalDir $name
  if (-not (Test-Path $path) -or (Get-Item $path).Length -le 0) {
    Write-Host "Missing $path"
    Write-Host "Download: $Url"
    throw "FireRedASR2-AED model files are not ready"
  }
}

Write-Host "push $LocalDir -> files/models/fire-red-asr2"
adb push "$LocalDir/." "/data/local/tmp/fire-red-asr2/"
if ($LASTEXITCODE -ne 0) { throw "adb push failed" }

adb shell "run-as $Pkg mkdir -p files/models/fire-red-asr2"
adb shell "run-as $Pkg sh -c 'cp -r /data/local/tmp/fire-red-asr2/* files/models/fire-red-asr2/'"
if ($LASTEXITCODE -ne 0) { throw "copy into app files failed" }

Write-Host "verify:"
adb shell "run-as $Pkg ls -la files/models/fire-red-asr2"
