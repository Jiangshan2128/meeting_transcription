# 下载 sherpa-onnx 非流式 X-ASR（offline）到本地 models/xasr-offline
# 用法（项目根目录）:
#   powershell -ExecutionPolicy Bypass -File scripts/fetch_xasr_offline_models.ps1
# 推到设备:
#   adb push models/xasr-offline/. /data/local/tmp/xasr-offline/
#   adb shell run-as com.example.meetingrecording mkdir -p files/models/xasr-offline
#   adb shell "run-as com.example.meetingrecording sh -c 'cp -r /data/local/tmp/xasr-offline/* files/models/xasr-offline/'"

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$OutDir = Join-Path $Root "models\xasr-offline"
$Url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03.tar.bz2"
$Archive = Join-Path $env:TEMP "xasr-offline.tar.bz2"
$ExtractPy = Join-Path $PSScriptRoot "extract_xasr_offline.py"

# 优先复用 HJ01 本地缓存（若存在）
$Hj01Cache = "E:\yang_x\workSpace\HJ01\SignalTrainingManager\feature-asr\.model-cache\asr-offline"
$NeedNames = @(
  "encoder-epoch-99-avg-1.int8.onnx",
  "decoder-epoch-99-avg-1.onnx",
  "joiner-epoch-99-avg-1.int8.onnx",
  "tokens.txt"
)

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$ready = $true
foreach ($n in $NeedNames) {
  if (-not (Test-Path (Join-Path $OutDir $n))) { $ready = $false; break }
}
if ($ready) {
  Write-Host "Already ready: $OutDir"
  Get-ChildItem $OutDir | Format-Table Name, Length
  exit 0
}

if (Test-Path $Hj01Cache) {
  $hjOk = $true
  foreach ($n in $NeedNames) {
    if (-not (Test-Path (Join-Path $Hj01Cache $n))) { $hjOk = $false; break }
  }
  if ($hjOk) {
    Write-Host "Copy from HJ01 cache: $Hj01Cache"
    foreach ($n in $NeedNames) {
      Copy-Item (Join-Path $Hj01Cache $n) (Join-Path $OutDir $n) -Force
    }
    Get-ChildItem $OutDir | Format-Table Name, Length
    exit 0
  }
}

$needDownload = $true
if (Test-Path $Archive) {
  $len = (Get-Item $Archive).Length
  if ($len -gt 50MB) {
    Write-Host "reuse existing archive ($len bytes)"
    $needDownload = $false
  }
}
if ($needDownload) {
  Write-Host "Downloading $Url ..."
  Invoke-WebRequest -Uri $Url -OutFile $Archive
}

Write-Host "Extracting with Python..."
python $ExtractPy
if ($LASTEXITCODE -ne 0) { throw "extract_xasr_offline.py failed" }

Write-Host "Done. Models at $OutDir"
Get-ChildItem $OutDir | Format-Table Name, Length
