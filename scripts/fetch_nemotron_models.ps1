# 下载 Nemotron-3 Diarization LiteRT（low_latency + offline encoder）到 models/nemotron
# 注意：每个 encoder ~199MB，需能访问 Hugging Face。
# 用法：powershell -ExecutionPolicy Bypass -File scripts/fetch_nemotron_models.ps1

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$OutDir = Join-Path $Root "models\nemotron"
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$Base = "https://huggingface.co/litert-community/Nemotron-3-Diarization-LiteRT/resolve/main"
$Files = @(
  "nemotron3_diar_frontend.tflite",
  "nemotron3_diar_encoder_low_latency_fp16.tflite",
  "nemotron3_diar_encoder_offline_fp16.tflite",
  "assets/frontend_mel128_257.bin",
  "assets/hann400.bin",
  "assets/silence_embeds.bin"
)

foreach ($rel in $Files) {
  $name = Split-Path $rel -Leaf
  $dest = Join-Path $OutDir $name
  if (Test-Path $dest) {
    Write-Host "skip existing $name"
    continue
  }
  $url = "$Base/$rel"
  Write-Host "Downloading $url ..."
  Invoke-WebRequest -Uri $url -OutFile $dest
}

Write-Host "Done. Push to device:"
Write-Host "  adb push models/nemotron/. /data/local/tmp/nemotron/"
Write-Host "  adb shell run-as com.example.meetingrecording mkdir -p files/models/nemotron"
Write-Host "  adb shell `"run-as com.example.meetingrecording sh -c 'cp -r /data/local/tmp/nemotron/* files/models/nemotron/'`""
Get-ChildItem $OutDir | Format-Table Name, Length
