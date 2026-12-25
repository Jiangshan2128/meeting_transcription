"""Transcribe speech segments found by Silero VAD (app params) with the app's offline X-ASR model."""
import json
import time
import wave
from pathlib import Path

import numpy as np
import sherpa_onnx

WAV = Path("eval/wav/test_project_16k_mono.wav")
MODELS = Path("models/xasr-offline")
VAD = Path("models/silero-vad/silero_vad.onnx")
OUT = Path("eval/results/vad_segments.json")

with wave.open(str(WAV), "rb") as wf:
    samples = np.frombuffer(wf.readframes(wf.getnframes()), dtype="<i2").astype(np.float32) / 32768.0

recognizer = sherpa_onnx.OfflineRecognizer.from_transducer(
    encoder=str(MODELS / "encoder-epoch-99-avg-1.int8.onnx"),
    decoder=str(MODELS / "decoder-epoch-99-avg-1.onnx"),
    joiner=str(MODELS / "joiner-epoch-99-avg-1.int8.onnx"),
    tokens=str(MODELS / "tokens.txt"),
    num_threads=2,
    sample_rate=16000,
    feature_dim=80,
    decoding_method="greedy_search",
    provider="cpu",
    model_type="transducer",
)

cfg = sherpa_onnx.VadModelConfig()
cfg.silero_vad.model = str(VAD)
cfg.silero_vad.threshold = 0.5
cfg.silero_vad.min_silence_duration = 0.25
cfg.silero_vad.min_speech_duration = 0.25
cfg.silero_vad.window_size = 512
cfg.silero_vad.max_speech_duration = 5.0
cfg.sample_rate = 16000
cfg.num_threads = 1
cfg.provider = "cpu"
vad = sherpa_onnx.VadModel.create(cfg)
window = vad.window_size()

flags = []
for off in range(0, len(samples), window):
    chunk = samples[off : off + window]
    if len(chunk) < window:
        chunk = np.pad(chunk, (0, window - len(chunk)))
    flags.append(vad.is_speech(chunk.tolist()))

segments = []
start = None
for i, flag in enumerate(flags):
    if flag and start is None:
        start = i
    elif not flag and start is not None:
        segments.append((start * window, i * window))
        start = None
if start is not None:
    segments.append((start * window, len(flags) * window))

t0 = time.perf_counter()
out = []
for a, b in segments:
    stream = recognizer.create_stream()
    stream.accept_waveform(16000, samples[a:b])
    recognizer.decode_stream(stream)
    text = stream.result.text.strip()
    out.append({"startSec": a / 16000.0, "endSec": b / 16000.0, "text": text})
    print(f"[{a / 16000.0:7.2f}-{b / 16000.0:7.2f}] {text}", flush=True)

elapsed = time.perf_counter() - t0
full_text = "".join(s["text"] for s in out)
print(f"\nsegments={len(out)} elapsed={elapsed:.1f}s chars={len(full_text)}")
OUT.parent.mkdir(parents=True, exist_ok=True)
OUT.write_text(
    json.dumps(
        {"wav": str(WAV), "elapsedSec": round(elapsed, 2), "text": full_text, "segments": out},
        ensure_ascii=False,
        indent=2,
    ),
    encoding="utf-8",
)
