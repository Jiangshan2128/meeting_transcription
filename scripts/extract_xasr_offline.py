# 解压 TEMP 中的 xasr-offline.tar.bz2 到 models/xasr-offline
import os
import shutil
import tarfile
from pathlib import Path

archive = Path(os.environ["TEMP"]) / "xasr-offline.tar.bz2"
out = Path(__file__).resolve().parents[1] / "models" / "xasr-offline"
extract = Path(os.environ["TEMP"]) / "xasr-offline-py"

names = [
    "encoder-epoch-99-avg-1.int8.onnx",
    "decoder-epoch-99-avg-1.onnx",
    "joiner-epoch-99-avg-1.int8.onnx",
    "tokens.txt",
]

out.mkdir(parents=True, exist_ok=True)
if extract.exists():
    shutil.rmtree(extract)
extract.mkdir(parents=True)

print(f"extracting {archive} size={archive.stat().st_size}")
with tarfile.open(archive, "r:bz2") as tf:
    print("sample:", tf.getnames()[:8])
    tf.extractall(extract)

# 归档内可能套一层目录
candidates = [extract] + [p for p in extract.rglob("*") if p.is_dir()]
inner = None
for d in candidates:
    if all((d / n).is_file() for n in names):
        inner = d
        break
if inner is None:
    raise SystemExit(f"cannot find offline model files under {extract}")

for name in names:
    src = inner / name
    dst = out / name
    shutil.copy2(src, dst)
    print(f"copied {name} -> {dst.stat().st_size}")
print("done", out)
