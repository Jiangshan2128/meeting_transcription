"""Probe Silero VAD speech windows using the same params as the Android app."""
import wave
from pathlib import Path

import numpy as np
import sherpa_onnx

wav_path = Path("eval/wav/test_project_16k_mono.wav")
vad_model = Path("models/silero-vad/silero_vad.onnx")

with wave.open(str(wav_path), "rb") as wf:
    samples = np.frombuffer(wf.readframes(wf.getnframes()), dtype="<i2").astype(np.float32) / 32768.0

cfg = sherpa_onnx.VadModelConfig()
cfg.silero_vad.model = str(vad_model)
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

# raw true runs
runs = []
start = None
for i, flag in enumerate(flags):
    if flag and start is None:
        start = i
    elif not flag and start is not None:
        runs.append((start * window / 16000, i * window / 16000))
        start = None
if start is not None:
    runs.append((start * window / 16000, len(flags) * window / 16000))
print("window", window, "frames", len(flags), "true", sum(flags), "runs", len(runs))
for a, b in runs:
    print(f"{a:.2f}-{b:.2f} ({b-a:.2f}s)")
