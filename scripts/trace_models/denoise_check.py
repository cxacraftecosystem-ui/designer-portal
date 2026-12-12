import argparse
import io
import json
import logging
import sys
import time
import types
import zlib
import importlib.util
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[2]
BENCH = ROOT / "trace-engine" / "bench"
FORMAT = "trace-models-denoise-check@1"
BENCH_VARIANTS = ("clean", "gauss-5", "gauss-10", "gauss-20", "poisson", "jpeg-30", "jpeg-50", "jpeg-70", "chroma-10")
PHOTO_VARIANTS = (("clean", None, None), ("gauss-5", "gauss", 5.0), ("gauss-10", "gauss", 10.0), ("gauss-20", "gauss", 20.0), ("jpeg-30", "jpeg", 30), ("jpeg-50", "jpeg", 50), ("jpeg-70", "jpeg", 70))
PHOTOS = ("astronaut", "coffee", "chelsea")
TILINGS = ((256, 32), (256, 64), (256, 96), (256, 128), (384, 96), (512, 128))
TRAIN = 256
SSIM_WINDOW = 7
PSNR_CAP = 99.0
NAFNET_ARGS = dict(img_channel=3, width=32, middle_blk_num=12, enc_blk_nums=[2, 2, 4, 8], dec_blk_nums=[2, 2, 2, 2])


def stub(name: str, **attrs):
    module = types.ModuleType(name)
    for key, value in attrs.items():
        setattr(module, key, value)
    sys.modules[name] = module
    return module


def load_module(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


def upstream_arch(src: Path):
    for name in ("basicsr", "basicsr.models", "basicsr.models.archs"):
        stub(name)
    stub("basicsr.utils", get_root_logger=lambda *a, **k: logging.getLogger("basicsr"))
    load_module("basicsr.models.archs.arch_util", src / "arch_util.py")
    load_module("basicsr.models.archs.local_arch", src / "local_arch.py")
    return load_module("basicsr.models.archs.NAFNet_arch", src / "NAFNet_arch.py")


def build_torch(arch, weights: Path, local: bool):
    import torch

    model = arch.NAFNetLocal(train_size=(1, 3, TRAIN, TRAIN), fast_imp=False, **NAFNET_ARGS) if local else arch.NAFNet(**NAFNET_ARGS)
    state = torch.load(weights, map_location="cpu", weights_only=True)
    if isinstance(state, dict) and "params" in state:
        state = state["params"]
    model.load_state_dict(state, strict=True)
    return model.eval()


def torch_run(model, rgb: np.ndarray) -> np.ndarray:
    import torch

    x = torch.from_numpy(np.ascontiguousarray(rgb.astype(np.float32).transpose(2, 0, 1)[None] / 255.0))
    with torch.inference_mode():
        y = model(x)
    return y[0].numpy().transpose(1, 2, 0).astype(np.float64)


def round_up(value: int, multiple: int) -> int:
    return -(-value // multiple) * multiple


def origins(length: int, tile: int, overlap: int) -> list[int]:
    if length <= tile:
        return [0]
    stride = tile - overlap
    out = []
    o = 0
    while True:
        if o + tile >= length:
            out.append(length - tile)
            return out
        out.append(o)
        o += stride


def axis(length: int, tile: int, overlap: int, multiple: int) -> dict:
    starts = origins(length, tile, overlap)
    size = min(length, tile)
    padded = round_up(length, multiple) if length <= tile else tile
    raw = []
    for i in range(len(starts)):
        t = np.arange(size, dtype=np.float64)
        v = np.ones(size)
        if i > 0:
            v = np.minimum(v, (t + 0.5) / overlap)
        if i < len(starts) - 1:
            v = np.minimum(v, (size - t - 0.5) / overlap)
        raw.append(v)
    total = np.zeros(length)
    for o, v in zip(starts, raw):
        total[o : o + size] += v
    weights = [v / total[o : o + size] for o, v in zip(starts, raw)]
    return {"origins": starts, "size": size, "padded": padded, "weights": weights}


def plan(width: int, height: int, tile: int, overlap: int, multiple: int) -> dict:
    return {"x": axis(width, tile, overlap, multiple), "y": axis(height, tile, overlap, multiple)}


def crop_edge(rgb: np.ndarray, x0: int, y0: int, width: int, height: int) -> np.ndarray:
    h, w, _ = rgb.shape
    ys = np.minimum(np.arange(y0, y0 + height), h - 1)
    xs = np.minimum(np.arange(x0, x0 + width), w - 1)
    return rgb[ys][:, xs]


class OrtNafnet:
    def __init__(self, path: Path):
        import onnxruntime as ort

        self.session = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"])
        self.input = self.session.get_inputs()[0].name
        self.output = self.session.get_outputs()[0].name

    def tensor(self, rgb: np.ndarray) -> np.ndarray:
        x = np.ascontiguousarray((rgb.astype(np.float64) / 255.0).astype(np.float32).transpose(2, 0, 1)[None])
        return self.session.run([self.output], {self.input: x})[0][0].transpose(1, 2, 0).astype(np.float64)

    def untiled(self, rgb: np.ndarray, multiple: int) -> np.ndarray:
        h, w, _ = rgb.shape
        padded = crop_edge(rgb, 0, 0, round_up(w, multiple), round_up(h, multiple))
        return self.tensor(padded)[:h, :w]

    def tiled(self, rgb: np.ndarray, tile: int, overlap: int, multiple: int) -> tuple[np.ndarray, int]:
        h, w, _ = rgb.shape
        p = plan(w, h, tile, overlap, multiple)
        out = np.zeros((h, w, 3))
        count = 0
        for row, y0 in enumerate(p["y"]["origins"]):
            for column, x0 in enumerate(p["x"]["origins"]):
                y = self.tensor(crop_edge(rgb, x0, y0, p["x"]["padded"], p["y"]["padded"]))
                sy, sx = p["y"]["size"], p["x"]["size"]
                weight = p["y"]["weights"][row][:, None] * p["x"]["weights"][column][None, :]
                out[y0 : y0 + sy, x0 : x0 + sx] += y[:sy, :sx] * weight[:, :, None]
                count += 1
        return out, count


def to_bytes(rgb01: np.ndarray) -> np.ndarray:
    return np.floor(np.clip(rgb01, 0.0, 1.0) * 255.0 + 0.5).astype(np.uint8)


def grey(rgb: np.ndarray) -> np.ndarray:
    r, g, b = (rgb[..., i].astype(np.float64) for i in range(3))
    return ((0.299 * r + 0.587 * g + 0.114 * b) / 255.0).astype(np.float32).astype(np.float64)


def psnr(a: np.ndarray, b: np.ndarray) -> float:
    mse = float(np.mean((a - b) ** 2))
    return PSNR_CAP if mse == 0 else round(min(PSNR_CAP, float(10 * np.log10(1 / mse))), 3)


def box(values: np.ndarray, k: int) -> np.ndarray:
    s = np.pad(values.cumsum(0).cumsum(1), ((1, 0), (1, 0)))
    return (s[k:, k:] - s[:-k, k:] - s[k:, :-k] + s[:-k, :-k]) / (k * k)


def ssim(a: np.ndarray, b: np.ndarray) -> float:
    c1, c2 = 0.01**2, 0.03**2
    ma, mb = box(a, SSIM_WINDOW), box(b, SSIM_WINDOW)
    va = box(a * a, SSIM_WINDOW) - ma * ma
    vb = box(b * b, SSIM_WINDOW) - mb * mb
    cov = box(a * b, SSIM_WINDOW) - ma * mb
    m = ((2 * ma * mb + c1) * (2 * cov + c2)) / ((ma * ma + mb * mb + c1) * (va + vb + c2))
    return round(float(m.mean()), 4)


def scores(clean_grey: np.ndarray, out_bytes: np.ndarray) -> dict:
    g = grey(out_bytes)
    return {"psnr": psnr(g, clean_grey), "ssim": ssim(g, clean_grey)}


def deviation(a01: np.ndarray, b01: np.ndarray) -> dict:
    d = np.abs(a01 - b01) * 255.0
    return {"maxLevels": round(float(d.max()), 3), "meanLevels": round(float(d.mean()), 4)}


def edge_share(clean_grey: np.ndarray, out_bytes: np.ndarray) -> float:
    gy, gx = np.gradient(clean_grey)
    mask = np.hypot(gx, gy) > 0.02
    grown = mask.copy()
    for dy in (-2, -1, 0, 1, 2):
        for dx in (-2, -1, 0, 1, 2):
            grown |= np.roll(np.roll(mask, dy, 0), dx, 1)
    se = (grey(out_bytes) - clean_grey) ** 2
    total = float(se.sum())
    return round(float(se[grown].sum()) / total, 4) if total > 0 else 0.0


def read_trc(path: Path) -> np.ndarray:
    raw = zlib.decompress(path.read_bytes())
    if raw[:4] != b"TRC1":
        raise SystemExit(f"{path} is not a TRC1 image")
    w = int.from_bytes(raw[4:8], "little")
    h = int.from_bytes(raw[8:12], "little")
    return np.frombuffer(raw[12:], dtype=np.uint8).reshape(h, w, 4)[..., :3].copy()


def degrade(rgb: np.ndarray, kind: str | None, amount, seed: int) -> np.ndarray:
    if kind is None:
        return rgb.copy()
    if kind == "gauss":
        rng = np.random.default_rng(seed)
        return np.clip(np.round(rgb.astype(np.float64) + rng.normal(0.0, amount, rgb.shape)), 0, 255).astype(np.uint8)
    from PIL import Image

    buffer = io.BytesIO()
    Image.fromarray(rgb).save(buffer, format="JPEG", quality=int(amount))
    return np.asarray(Image.open(io.BytesIO(buffer.getvalue())).convert("RGB")).copy()


def panel(images: list[np.ndarray], out: Path) -> None:
    from PIL import Image

    h = max(i.shape[0] for i in images)
    strip = np.full((h, sum(i.shape[1] for i in images) + 8 * (len(images) - 1), 3), 255, dtype=np.uint8)
    x = 0
    for i in images:
        strip[: i.shape[0], x : x + i.shape[1]] = i
        x += i.shape[1] + 8
    out.parent.mkdir(parents=True, exist_ok=True)
    Image.fromarray(strip).save(out)


def diff_image(a: np.ndarray, b: np.ndarray, gain: float) -> np.ndarray:
    d = np.abs(grey(a) - grey(b)) * 255.0 * gain
    v = 255 - np.clip(d, 0, 255).astype(np.uint8)
    return np.repeat(v[..., None], 3, axis=2)


def timed(fn):
    started = time.perf_counter()
    value = fn()
    return value, round((time.perf_counter() - started) * 1000)


def bench_section(base, local, onnx: OrtNafnet, spec: dict, shots: Path) -> list[dict]:
    multiple, tile, overlap = spec["multiple"], spec["tile"], spec["overlap"]
    images = json.loads((BENCH / "set.json").read_text(encoding="utf-8"))["images"]
    rows = []
    for family in sorted({i["family"] for i in images}):
        entries = {i["variant"]: i for i in images if i["family"] == family}
        clean = read_trc(BENCH / entries["clean"]["input"])
        clean_grey = grey(clean)
        for variant in BENCH_VARIANTS:
            if variant not in entries:
                continue
            rgb = read_trc(BENCH / entries[variant]["input"])
            pt = torch_run(base, rgb)
            pt_tlc = torch_run(local, rgb)
            pt_bgr = torch_run(base, rgb[..., ::-1].copy())[..., ::-1]
            ort_full = onnx.untiled(rgb, multiple)
            ort_tiled, tiles = onnx.tiled(rgb, tile, overlap, multiple)
            row = {
                "family": family,
                "variant": variant,
                "size": [int(rgb.shape[1]), int(rgb.shape[0])],
                "tilesAtSpec": tiles,
                "noisy": scores(clean_grey, rgb),
                "torchUntiled": scores(clean_grey, to_bytes(pt)),
                "torchTlcUntiled": scores(clean_grey, to_bytes(pt_tlc)),
                "torchBgrOrder": scores(clean_grey, to_bytes(pt_bgr)),
                "ortUntiled": scores(clean_grey, to_bytes(ort_full)),
                "ortTiledSpec": scores(clean_grey, to_bytes(ort_tiled)),
                "torchVsOrtUntiled": deviation(pt, ort_full),
                "torchVsTlc": deviation(pt, pt_tlc),
                "ortUntiledVsTiledSpec": deviation(ort_full, ort_tiled),
                "edgeShareOfError": edge_share(clean_grey, to_bytes(pt)),
            }
            rows.append(row)
            print(f"bench {family} {variant}: {json.dumps(row)}", flush=True)
            if variant in ("clean", "gauss-10"):
                panel([clean, rgb, to_bytes(pt), to_bytes(ort_tiled), diff_image(to_bytes(pt), clean, 4.0)], shots / f"bench-{family}-{variant}.png")
    return rows


def photo_section(base, local, onnx: OrtNafnet, spec: dict, shots: Path) -> list[dict]:
    from skimage import data

    multiple = spec["multiple"]
    rows = []
    for index, name in enumerate(PHOTOS):
        clean = np.ascontiguousarray(getattr(data, name)()[..., :3]).astype(np.uint8)
        clean_grey = grey(clean)
        for vindex, (variant, kind, amount) in enumerate(PHOTO_VARIANTS):
            rgb = degrade(clean, kind, amount, 1000 * index + vindex)
            pt, pt_ms = timed(lambda: torch_run(base, rgb))
            tlc, tlc_ms = timed(lambda: torch_run(local, rgb))
            full, full_ms = timed(lambda: onnx.untiled(rgb, multiple))
            row = {
                "photo": name,
                "variant": variant,
                "size": [int(rgb.shape[1]), int(rgb.shape[0])],
                "noisy": scores(clean_grey, rgb),
                "torchUntiledGlobal": {**scores(clean_grey, to_bytes(pt)), "ms": pt_ms},
                "torchUntiledTlc": {**scores(clean_grey, to_bytes(tlc)), "ms": tlc_ms},
                "ortUntiledGlobal": {**scores(clean_grey, to_bytes(full)), "ms": full_ms},
                "torchVsOrtUntiled": deviation(pt, full),
                "tiled": [],
            }
            kept = {}
            for tile, overlap in TILINGS:
                (out, count), ms = timed(lambda: onnx.tiled(rgb, tile, overlap, multiple))
                kept[(tile, overlap)] = out
                row["tiled"].append(
                    {
                        "tile": tile,
                        "overlap": overlap,
                        "tiles": count,
                        **scores(clean_grey, to_bytes(out)),
                        "ms": ms,
                        "vsTlc": deviation(out, tlc),
                        "vsUntiledGlobal": deviation(out, full),
                    }
                )
            rows.append(row)
            print(f"photo {name} {variant}: {json.dumps(row)}", flush=True)
            if variant in ("clean", "gauss-10") and name == "astronaut":
                spec_out = to_bytes(kept[(spec["tile"], spec["overlap"])])
                panel([rgb, spec_out, to_bytes(tlc), diff_image(spec_out, to_bytes(tlc), 8.0)], shots / f"photo-{name}-{variant}.png")
    return rows


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--nafnet-src", type=Path)
    parser.add_argument("--nafnet-weights", type=Path)
    parser.add_argument("--models", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--plan-only", action="store_true")
    args = parser.parse_args()
    spec = json.loads((ROOT / "trace-engine" / "spec.json").read_text(encoding="utf-8"))["learned"]["denoise"]
    tiles = json.loads((ROOT / "trace-engine" / "conformance" / "models" / "tiles.json").read_text(encoding="utf-8"))["plans"]
    for t in tiles:
        p = plan(t["width"], t["height"], t["tile"], t["overlap"], t["multiple"])
        for key in ("x", "y"):
            if p[key]["origins"] != t[key]["origins"] or p[key]["padded"] != t[key]["padded"] or p[key]["size"] != t[key]["size"]:
                raise SystemExit(f"the Python tile plan differs from tiles.json for {t}")
    print(f"tile plans match tiles.json ({len(tiles)} plans)", flush=True)
    if args.plan_only:
        return 0
    import torch

    torch.set_num_threads(max(1, torch.get_num_threads()))
    arch = upstream_arch(args.nafnet_src)
    base = build_torch(arch, args.nafnet_weights, local=False)
    local = build_torch(arch, args.nafnet_weights, local=True)
    onnx = OrtNafnet(args.models / spec["modelId"] / spec["fileName"])
    shots = args.out.parent / "shots"
    report = {
        "format": FORMAT,
        "spec": {k: spec[k] for k in ("modelId", "fileName", "tile", "overlap", "multiple")},
        "torch": torch.__version__,
        "contract": "RGB, 0-1 float32, NCHW; torch pads zeros to a multiple of 16 (upstream check_image_size), ORT pads by edge replication (the apps' wrappers); outputs clamped to 0-1 and rounded to bytes before scoring; grey = 0.299R + 0.587G + 0.114B; SSIM 7x7 uniform window",
        "bench": bench_section(base, local, onnx, spec, shots),
        "photos": photo_section(base, local, onnx, spec, shots),
    }
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(report, indent=1) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
