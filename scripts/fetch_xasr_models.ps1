# 下载 sherpa-onnx 流式 X-ASR 480ms-punct-int8 到本地 models/xasr
# 用法（在项目根目录）:
#   powershell -ExecutionPolicy Bypass -File scripts/fetch_xasr_models.ps1
# 推到设备:
#   adb push models/xasr/. /data/local/tmp/xasr/
#   adb shell run-as com.example.meetingrecording mkdir -p files/models/xasr
#   adb shell "run-as com.example.meetingrecording sh -c 'cp -r /data/local/tmp/xasr/* files/models/xasr/'"

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$OutDir = Join-Path $Root "models\xasr"
$Url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05.tar.bz2"
$Archive = Join-Path $env:TEMP "xasr-480ms.tar.bz2"
$ExtractPy = Join-Path $PSScriptRoot "extract_xasr.py"

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$needDownload = $true
if (Test-Path $Archive) {
  $len = (Get-Item $Archive).Length
  if ($len -gt 100MB) {
    Write-Host "reuse existing archive ($len bytes)"
    $needDownload = $false
  }
}
if ($needDownload) {
  Write-Host "Downloading $Url ..."
  Invoke-WebRequest -Uri $Url -OutFile $Archive
}

# Windows 自带 tar 对大 tar.bz2 常失败，改用 Python
Write-Host "Extracting with Python..."
python $ExtractPy
if ($LASTEXITCODE -ne 0) { throw "extract_xasr.py failed" }

Write-Host "Done. Models at $OutDir"
Get-ChildItem $OutDir | Format-Table Name, Length
