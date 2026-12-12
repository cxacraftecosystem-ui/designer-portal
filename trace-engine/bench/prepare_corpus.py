import hashlib
import io
import json
import pathlib
import sys
import zlib
from collections import Counter

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "conformance"))

import generate_inputs as gi
from PIL import Image, ImageOps

BRIGHTNESS = 1.03
JPEG_QUALITY = 90
CROP = 512
ID_HEX = 12


def encode(image):
    width, height = image.size
    rgba = image.convert("RGBA").tobytes()
    return zlib.compress(gi.IMAGE_MAGIC + width.to_bytes(4, "little") + height.to_bytes(4, "little") + rgba, 1)


def perturb(image):
    brighter = image.point(lambda v: min(255, int(v * BRIGHTNESS + 0.5)))
    buffer = io.BytesIO()
    brighter.save(buffer, format="JPEG", quality=JPEG_QUALITY, subsampling=2, optimize=False)
    buffer.seek(0)
    with Image.open(buffer) as reopened:
        return reopened.convert("RGB")


def centre_crop(image):
    width, height = image.size
    side = min(CROP, width, height)
    left = (width - side) // 2
    top = (height - side) // 2
    return image.crop((left, top, left + side, top + side))


def kinds(source):
    manifest = source / "manifest.json"
    if not manifest.is_file():
        return {}
    listed = json.loads(manifest.read_text(encoding="utf8")).get("images", [])
    out = {}
    for item in listed:
        name = str(item.get("file", ""))
        out[name] = str(item.get("kind", "unknown"))
        out[pathlib.PurePosixPath(name).name] = str(item.get("kind", "unknown"))
    return out


def main():
    if len(sys.argv) != 3:
        print("usage: prepare_corpus.py <downloaded corpus> <prepared corpus>")
        return 2
    source = pathlib.Path(sys.argv[1])
    target = pathlib.Path(sys.argv[2])
    target.mkdir(parents=True, exist_ok=True)
    kind_of = kinds(source)
    entries = []
    skipped = 0
    for path in sorted(p for p in source.rglob("*") if p.is_file() and p.name != "manifest.json"):
        data = path.read_bytes()
        try:
            with Image.open(io.BytesIO(data)) as opened:
                image = ImageOps.exif_transpose(opened).convert("RGB")
        except Exception:
            skipped += 1
            continue
        image_id = hashlib.sha256(data).hexdigest()[:ID_HEX]
        relative = path.relative_to(source).as_posix()
        kind = kind_of.get(relative, kind_of.get(path.name, "unknown"))
        (target / f"{image_id}.rgba.z").write_bytes(encode(image))
        (target / f"{image_id}.perturbed.rgba.z").write_bytes(encode(perturb(image)))
        (target / f"{image_id}.crop.rgba.z").write_bytes(encode(centre_crop(image)))
        entries.append({
            "id": image_id,
            "kind": kind,
            "width": image.size[0],
            "height": image.size[1],
            "input": f"{image_id}.rgba.z",
            "perturbed": f"{image_id}.perturbed.rgba.z",
            "crop": f"{image_id}.crop.rgba.z",
        })
    manifest = {
        "format": "trace-bench-corpus-set@2",
        "perturbation": {"brightness": BRIGHTNESS, "jpegQuality": JPEG_QUALITY, "subsampling": "4:2:0"},
        "crop": CROP,
        "images": entries,
    }
    (target / "corpus.json").write_text(json.dumps(manifest, indent=1) + "\n", encoding="utf8")
    by_kind = Counter(e["kind"] for e in entries)
    print(f"prepared {len(entries)} images ({', '.join(f'{k} {n}' for k, n in sorted(by_kind.items()))}); {skipped} files were not images Pillow can open")
    return 0 if entries else 1


if __name__ == "__main__":
    sys.exit(main())
