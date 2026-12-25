import json
import wave
from pathlib import Path

import numpy as np
import sherpa_onnx

WAV = Path("eval/wav/test_project_16k_mono.wav")
MODELS = Path("models/fire-red-asr2")
with wave.open(str(WAV), "rb") as wf:
    samples = np.frombuffer(wf.readframes(wf.getnframes()), dtype="<i2").astype(np.float32) / 32768.0

recognizer = sherpa_onnx.OfflineRecognizer.from_fire_red_asr(
    encoder=str(MODELS / "encoder.int8.onnx"),
    decoder=str(MODELS / "decoder.int8.onnx"),
    tokens=str(MODELS / "tokens.txt"),
    num_threads=2,
    provider="cpu",
)
vad = json.loads(Path("eval/results/vad_segments.json").read_text(encoding="utf-8"))
for seg in vad["segments"][:8]:
    a = int(seg["startSec"] * 16000)
    b = int(seg["endSec"] * 16000)
    stream = recognizer.create_stream()
    stream.accept_waveform(16000, samples[a:b])
    recognizer.decode_stream(stream)
    r = stream.result
    print(f"{seg['startSec']:.2f}-{seg['endSec']:.2f} text={r.text!r} tokens={r.tokens[:12]}")
