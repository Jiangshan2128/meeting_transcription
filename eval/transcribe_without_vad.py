"""Directly decode a 16 kHz mono 16-bit WAV with the same offline X-ASR model, without Silero VAD.

Usage:
  python eval/transcribe_without_vad.py --wav <file.wav> [--chunk-sec 0] [--out <result.json>]

--chunk-sec 0 feeds the whole file in one stream. A positive value splits the audio into
fixed, non-overlapping windows and decodes each window independently (diagnostic only;
window boundaries can cut words).
"""
import argparse
import json
import time
import wave
from pathlib import Path

import numpy as np
import sherpa_onnx


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--wav", required=True)
    parser.add_argument("--models", default="models/xasr-offline")
    parser.add_argument("--chunk-sec", type=float, default=0.0)
    parser.add_argument("--threads", type=int, default=2)
    parser.add_argument("--out", default="")
    args = parser.parse_args()

    wav_path = Path(args.wav)
    with wave.open(str(wav_path), "rb") as wf:
        if (wf.getnchannels(), wf.getsampwidth(), wf.getframerate()) != (1, 2, 16000):
            raise SystemExit(
                f"need 16 kHz mono 16-bit WAV, got rate={wf.getframerate()} "
                f"channels={wf.getnchannels()} samplewidth={wf.getsampwidth()}"
            )
        samples = np.frombuffer(wf.readframes(wf.getnframes()), dtype="<i2").astype(np.float32) / 32768.0

    models = Path(args.models)
    recognizer = sherpa_onnx.OfflineRecognizer.from_transducer(
        encoder=str(models / "encoder-epoch-99-avg-1.int8.onnx"),
        decoder=str(models / "decoder-epoch-99-avg-1.onnx"),
        joiner=str(models / "joiner-epoch-99-avg-1.int8.onnx"),
        tokens=str(models / "tokens.txt"),
        num_threads=args.threads,
        sample_rate=16000,
        feature_dim=80,
        decoding_method="greedy_search",
        provider="cpu",
        model_type="transducer",
    )

    t0 = time.perf_counter()
    segments = []
    chunk = int(args.chunk_sec * 16000) if args.chunk_sec > 0 else len(samples)
    chunk = max(1, chunk)
    for start in range(0, len(samples), chunk):
        window = samples[start : start + chunk]
        stream = recognizer.create_stream()
        stream.accept_waveform(16000, window)
        recognizer.decode_stream(stream)
        result = stream.result
        text = result.text.strip()
        segments.append(
            {
                "startSec": start / 16000.0,
                "endSec": (start + len(window)) / 16000.0,
                "text": text,
            }
        )
        print(
            f"[{start / 16000.0:7.2f}-{(start + len(window)) / 16000.0:7.2f}] "
            f"{text}",
            flush=True,
        )
    elapsed = time.perf_counter() - t0
    full_text = "".join(seg["text"] for seg in segments)
    print(f"\nchunks={len(segments)} elapsed={elapsed:.1f}s chars={len(full_text)}")
    if args.out:
        Path(args.out).write_text(
            json.dumps(
                {
                    "wav": str(wav_path),
                    "chunkSec": args.chunk_sec,
                    "elapsedSec": round(elapsed, 2),
                    "text": full_text,
                    "segments": segments,
                },
                ensure_ascii=False,
                indent=2,
            ),
            encoding="utf-8",
        )


if __name__ == "__main__":
    main()
