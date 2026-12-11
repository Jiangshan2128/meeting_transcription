# 解压 TEMP 中的 xasr-480ms.tar.bz2 到 models/xasr
import os
import shutil
import tarfile
from pathlib import Path

archive = Path(os.environ["TEMP"]) / "xasr-480ms.tar.bz2"
out = Path(__file__).resolve().parents[1] / "models" / "xasr"
extract = Path(os.environ["TEMP"]) / "xasr-480ms-py"

out.mkdir(parents=True, exist_ok=True)
if extract.exists():
    shutil.rmtree(extract)
extract.mkdir(parents=True)

print(f"extracting {archive} size={archive.stat().st_size}")
with tarfile.open(archive, "r:bz2") as tf:
    print("sample:", tf.getnames()[:8])
    tf.extractall(extract)

inner = next(p for p in extract.iterdir() if p.is_dir())
for name in ["encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "tokens.txt"]:
    src = inner / name
    dst = out / name
    shutil.copy2(src, dst)
    print(f"copied {name} -> {dst.stat().st_size}")
print("done", out)
