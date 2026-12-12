import json
import pathlib
import sys
import zlib

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "conformance"))

import generate_inputs as gi
from PIL import Image, ImageOps

LONG_EDGE = 768
NOISE_SIGMA = 10.0


def encode(image):
    width, height = image.size
    rgba = image.convert("RGBA").tobytes()
    return zlib.compress(gi.IMAGE_MAGIC + width.to_bytes(4, "little") + height.to_bytes(4, "little") + rgba, 6)


def noisy(image, seed):
    rng = gi.Rng(seed)
    data = bytearray(image.convert("RGB").tobytes())
    for i, value in enumerate(data):
        data[i] = gi.clamp_byte(value + NOISE_SIGMA * rng.gauss())
    return Image.frombytes("RGB", image.size, bytes(data))


def main():
    if len(sys.argv) != 3:
        print("usage: prepare_corpus.py <downloaded corpus> <prepared corpus>")
        return 2
    source = pathlib.Path(sys.argv[1])
    target = pathlib.Path(sys.argv[2])
    target.mkdir(parents=True, exist_ok=True)
    entries = []
    skipped = 0
    for path in sorted(p for p in source.rglob("*") if p.is_file()):
        try:
            with Image.open(path) as opened:
                image = ImageOps.exif_transpose(opened).convert("RGB")
        except Exception:
            skipped += 1
            continue
        image.thumbnail((LONG_EDGE, LONG_EDGE), Image.Resampling.LANCZOS)
        index = len(entries) + 1
        name = f"{index:04d}"
        (target / f"{name}.rgba.z").write_bytes(encode(image))
        (target / f"{name}.noisy.rgba.z").write_bytes(encode(noisy(image, index)))
        entries.append({"input": f"{name}.rgba.z", "noisy": f"{name}.noisy.rgba.z"})
    manifest = {"format": "trace-bench-corpus-set@1", "longEdge": LONG_EDGE, "noiseSigma": NOISE_SIGMA, "images": entries}
    (target / "corpus.json").write_text(json.dumps(manifest, indent=1) + "\n", encoding="utf8")
    print(f"prepared {len(entries)} images; {skipped} files were not images Pillow can open")
    return 0 if entries else 1


if __name__ == "__main__":
    sys.exit(main())
