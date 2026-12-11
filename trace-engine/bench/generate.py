import argparse
import json
import math
import pathlib
import sys

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "conformance"))

import generate_inputs as gi

SET_DIR = HERE / "set"
SET_FILE = HERE / "set.json"
LUMA_TABLE = [
    16, 11, 10, 16, 24, 40, 51, 61,
    12, 12, 14, 19, 26, 58, 60, 55,
    14, 13, 16, 24, 40, 57, 69, 56,
    14, 17, 22, 29, 51, 87, 80, 62,
    18, 22, 37, 56, 68, 109, 103, 77,
    24, 35, 55, 64, 81, 104, 113, 92,
    49, 64, 78, 87, 103, 121, 120, 101,
    72, 92, 95, 98, 112, 100, 103, 99,
]
VARIANTS = [
    ("clean", None),
    ("gauss-5", ("gauss", 5.0)),
    ("gauss-10", ("gauss", 10.0)),
    ("gauss-20", ("gauss", 20.0)),
    ("poisson", ("poisson", 0.5)),
    ("jpeg-30", ("jpeg", 30)),
    ("jpeg-50", ("jpeg", 50)),
    ("jpeg-70", ("jpeg", 70)),
    ("chroma-10", ("chroma", 10.0)),
    ("light-gradient", ("light", 0.5)),
]


def lines():
    c = gi.Canvas(256, 192, gi.PAPER)
    gi.sketch(c)
    return c, "ink"


def motif():
    c = gi.Canvas(240, 220, (236, 222, 196))
    gi.motif(c, 10, 5, 1.0)
    return c, "boundary"


def texture():
    c = gi.Canvas(256, 256, (0, 0, 0))
    rng = gi.Rng(131)
    phase = [rng.uniform() * 6.28 for _ in range(4)]

    def grain(x, y, r, g, b):
        warp = 9.0 * math.sin(y / 23.0 + phase[0]) + 4.0 * math.sin(y / 7.0 + phase[1])
        ring = math.sin((x + warp) / 5.5 + phase[2])
        knot = math.exp(-(((x - 170) ** 2 + (y - 90) ** 2) / 700.0))
        base = 150 + 38 * ring - 60 * knot
        return (base * 1.15, base * 0.85, base * 0.55)

    c.each(grain)
    c.ink = bytearray(c.width * c.height)
    gi.sketch(c, scale=0.9, ox=12, oy=40, width=3.2)
    return c, "ink"


FAMILIES = [("lines", lines, 1), ("motif", motif, 2), ("texture", texture, 3)]
LABELLED = ("motif",)


def poisson(rng, lam):
    if lam <= 0.0:
        return 0.0
    if lam < 30.0:
        limit = math.exp(-lam)
        k = 0
        p = rng.uniform()
        while p > limit:
            k += 1
            p *= rng.uniform()
        return float(k)
    return max(0.0, math.floor(lam + math.sqrt(lam) * rng.gauss() + 0.5))


def add_poisson(canvas, rng, scale):
    canvas.each(lambda x, y, r, g, b: tuple(poisson(rng, max(0.0, v) * scale) / scale for v in (r, g, b)))


def add_chroma(canvas, rng, sigma):
    def tint(x, y, r, g, b):
        cb = sigma * rng.gauss()
        cr = sigma * rng.gauss()
        return (r + 1.402 * cr, g - 0.344136 * cb - 0.714136 * cr, b + 1.772 * cb)

    canvas.each(tint)


def add_light_gradient(canvas, low):
    span = max(1, canvas.width - 1)
    canvas.each(lambda x, y, r, g, b: tuple(v * (1.0 - (1.0 - low) * x / span) for v in (r, g, b)))


def quant_table(quality):
    scale = 5000 / quality if quality < 50 else 200 - 2 * quality
    return [min(255, max(1, (q * scale + 50) // 100)) for q in LUMA_TABLE]


def jpeg_like(canvas, quality):
    m = gi.dct_matrix()
    table = quant_table(quality)
    for channel in (canvas.r, canvas.g, canvas.b):
        for i, v in enumerate(channel):
            channel[i] = float(gi.clamp_byte(v))
        for by in range(0, canvas.height - canvas.height % 8, 8):
            for bx in range(0, canvas.width - canvas.width % 8, 8):
                block = [[channel[(by + y) * canvas.width + bx + x] - 128.0 for x in range(8)] for y in range(8)]
                rows = [[sum(m[k][n] * block[y][n] for n in range(8)) for k in range(8)] for y in range(8)]
                coef = [[sum(m[k][n] * rows[n][u] for n in range(8)) for u in range(8)] for k in range(8)]
                for v in range(8):
                    for u in range(8):
                        step = float(table[v * 8 + u])
                        coef[v][u] = round(coef[v][u] / step) * step
                cols = [[sum(m[k][n] * coef[k][u] for k in range(8)) for u in range(8)] for n in range(8)]
                for y in range(8):
                    for x in range(8):
                        channel[(by + y) * canvas.width + bx + x] = sum(m[k][x] * cols[y][k] for k in range(8)) + 128.0


def degrade(canvas, kind, amount, seed):
    rng = gi.Rng(seed)
    if kind == "gauss":
        gi.add_gauss(canvas, rng, amount)
    elif kind == "poisson":
        add_poisson(canvas, rng, amount)
    elif kind == "jpeg":
        jpeg_like(canvas, amount)
    elif kind == "chroma":
        add_chroma(canvas, rng, amount)
    elif kind == "light":
        add_light_gradient(canvas, amount)


def build():
    files = {}
    images = []
    for family, make, family_seed in FAMILIES:
        truth_name = None
        for index, (variant, noise) in enumerate(VARIANTS):
            canvas, truth_kind = make()
            if noise is not None:
                degrade(canvas, noise[0], noise[1], family_seed * 100 + index)
            image_id = f"{family}-{variant}"
            blob = gi.encode(gi.IMAGE_MAGIC, canvas.width, canvas.height, canvas.rgba())
            files[f"{image_id}.rgba.z"] = blob
            if truth_name is None:
                truth_name = f"{family}.truth.z"
                files[truth_name] = gi.encode(gi.TRUTH_MAGIC, canvas.width, canvas.height, bytes(canvas.ink))
                if family in LABELLED:
                    files[f"{family}.labels.z"] = gi.encode(gi.TRUTH_MAGIC, canvas.width, canvas.height, bytes(canvas.labels))
            images.append(
                {
                    "id": image_id,
                    "family": family,
                    "variant": variant,
                    "noise": None if noise is None else {"kind": noise[0], "amount": noise[1]},
                    "width": canvas.width,
                    "height": canvas.height,
                    "input": f"set/{image_id}.rgba.z",
                    "clean": f"{family}-clean",
                    "truth": f"set/{truth_name}",
                    "truthKind": truth_kind,
                    **({"labels": f"set/{family}.labels.z"} if family in LABELLED else {}),
                    "inputSha256": gi.payload_digest(blob),
                }
            )
    manifest = {
        "format": "trace-bench-set@1",
        "generator": "trace-engine/bench/generate.py",
        "licence": "Generated procedurally by the script above; no third-party content.",
        "presets": {"style": "default", "subjects": "all"},
        "toleranceMarginPx": 2,
        "images": images,
    }
    return json.dumps(manifest, indent=2) + "\n", files


def main():
    parser = argparse.ArgumentParser(description="Write or check the synthetic benchmark set.")
    parser.add_argument("--check", action="store_true", help="fail if the committed set differs from a fresh generation")
    args = parser.parse_args()
    text, files = build()
    if args.check:
        problems = []
        current = SET_FILE.read_text(encoding="utf-8").replace("\r\n", "\n") if SET_FILE.exists() else ""
        if current != text:
            problems.append("set.json differs from a fresh generation")
        for name, blob in files.items():
            path = SET_DIR / name
            if not path.exists() or gi.payload_digest(path.read_bytes()) != gi.payload_digest(blob):
                problems.append(f"set/{name} differs from a fresh generation")
        for problem in problems:
            print(problem)
        if problems:
            print("Run python trace-engine/bench/generate.py and commit the result.")
            return 1
        print(f"{len(files)} benchmark files match their generator.")
        return 0
    SET_DIR.mkdir(parents=True, exist_ok=True)
    for stale in SET_DIR.glob("*.z"):
        if stale.name not in files:
            stale.unlink()
    for name, blob in files.items():
        (SET_DIR / name).write_bytes(blob)
    SET_FILE.write_text(text, encoding="utf-8", newline="\n")
    print(f"Wrote {len(images_of(text))} images and {len(files) - len(images_of(text))} truth masks to {SET_DIR}.")
    return 0


def images_of(text):
    return json.loads(text)["images"]


if __name__ == "__main__":
    sys.exit(main())
