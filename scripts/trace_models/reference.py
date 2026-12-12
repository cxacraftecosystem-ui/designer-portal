import argparse
import base64
import hashlib
import importlib.util
import json
import platform
import sys
from pathlib import Path

import numpy as np
import onnxruntime as ort
import torch

FORMAT = "trace-models-reference@1"
FORMULA = "v(c,y,x) = (37x + 91y + 53c + 3((x*y) mod 61)) mod 256"
SIZES = ((64, 64), (96, 128))
ROOT = Path(__file__).resolve().parents[2]


def load_export(path: Path):
    spec = importlib.util.spec_from_file_location("trace_models_export", path)
    module = importlib.util.module_from_spec(spec)
    sys.modules["trace_models_export"] = module
    spec.loader.exec_module(module)
    return module


def pattern(height: int, width: int) -> np.ndarray:
    c, y, x = np.meshgrid(np.arange(3), np.arange(height), np.arange(width), indexing="ij")
    return (x * 37 + y * 91 + c * 53 + ((x * y) % 61) * 3) % 256


def teed_input(height: int, width: int, means: tuple[float, float, float]) -> np.ndarray:
    v = pattern(height, width).astype(np.float64)
    shifted = v - np.asarray(means, dtype=np.float64)[:, None, None]
    return shifted.astype(np.float32)[None]


def nafnet_input(height: int, width: int) -> np.ndarray:
    return (pattern(height, width).astype(np.float64) / 255.0).astype(np.float32)[None]


def le_bytes(array: np.ndarray) -> bytes:
    return np.ascontiguousarray(array, dtype="<f4").tobytes()


def digest(array: np.ndarray) -> str:
    return hashlib.sha256(le_bytes(array)).hexdigest()


def deviation(reference: np.ndarray, actual: np.ndarray) -> dict:
    diff = np.abs(reference.astype(np.float64) - actual.astype(np.float64))
    return {"maxAbs": float(diff.max()), "meanAbs": float(diff.mean())}


def checked_model(directory: Path, entry: dict, sha256_of) -> Path:
    path = directory / entry["modelId"] / entry["fileName"]
    if path.stat().st_size != entry["bytes"] or sha256_of(path) != entry["sha256"]:
        raise SystemExit(f"{path} does not match the pinned size {entry['bytes']} and SHA-256 {entry['sha256']}")
    return path


def case(role: str, model, onnx_path: Path, sample: np.ndarray, run_ort) -> dict:
    with torch.no_grad():
        reference = model(torch.from_numpy(sample)).numpy().astype(np.float32)
    runtime = run_ort(onnx_path, sample).astype(np.float32)
    return {
        "model": role,
        "height": int(sample.shape[2]),
        "width": int(sample.shape[3]),
        "inputShape": list(sample.shape),
        "inputSha256": digest(sample),
        "outputShape": list(reference.shape),
        "referenceSha256": digest(reference),
        "reference": base64.b64encode(le_bytes(reference)).decode("ascii"),
        "pythonOrt": deviation(reference, runtime),
    }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--teed-src", type=Path, required=True)
    parser.add_argument("--teed-weights", type=Path, required=True)
    parser.add_argument("--teed-sha256", required=True)
    parser.add_argument("--nafnet-src", type=Path, required=True)
    parser.add_argument("--nafnet-weights", type=Path, required=True)
    parser.add_argument("--nafnet-sha256", required=True)
    parser.add_argument("--models", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()

    export = load_export(Path(__file__).resolve().with_name("export.py"))
    for weights, expected in ((args.teed_weights, args.teed_sha256), (args.nafnet_weights, args.nafnet_sha256)):
        actual = export.sha256_of(weights)
        if actual != expected:
            print(f"::error::{weights.name} hashes to {actual}, pinned {expected}")
            return 1

    learned = json.loads((ROOT / "trace-engine" / "spec.json").read_text(encoding="utf-8"))["learned"]
    edge = learned["edge"]
    denoise = learned["denoise"]
    means = (edge["meanB"], edge["meanG"], edge["meanR"])
    if means != tuple(export.TEED_MEAN_BGR):
        print(f"::error::spec.json means {means} differ from the export's {export.TEED_MEAN_BGR}")
        return 1

    torch.manual_seed(0)
    torch.set_grad_enabled(False)
    teed_onnx = checked_model(args.models, edge, export.sha256_of)
    nafnet_onnx = checked_model(args.models, denoise, export.sha256_of)
    teed = export.build_teed(args.teed_src, args.teed_weights)
    nafnet = export.build_nafnet(args.nafnet_src, args.nafnet_weights)

    cases = []
    for height, width in SIZES:
        cases.append(case("edge", teed, teed_onnx, teed_input(height, width, means), export.run_ort))
    for height, width in SIZES:
        cases.append(case("denoise", nafnet, nafnet_onnx, nafnet_input(height, width), export.run_ort))

    body = {
        "format": FORMAT,
        "generator": "scripts/trace_models/reference.py",
        "formula": FORMULA,
        "inputs": {
            "edge": "float32(v - mean[c]) computed in double, channels B, G, R, means from spec.json learned.edge",
            "denoise": "float32(v / 255) computed in double, channels R, G, B",
            "bytes": "float32 little-endian, NCHW",
        },
        "toolchain": {
            "python": platform.python_version(),
            "torch": torch.__version__,
            "onnxruntime": ort.__version__,
            "numpy": np.__version__,
            "ortOptimisation": "basic",
        },
        "models": {
            "edge": {
                "modelId": edge["modelId"],
                "fileName": edge["fileName"],
                "sha256": edge["sha256"],
                "checkpointSha256": args.teed_sha256,
                "input": "image_bgr",
                "output": "edge_probability",
                "reference": "PyTorch fp32 (TEED, sigmoid of the fused output)",
            },
            "denoise": {
                "modelId": denoise["modelId"],
                "fileName": denoise["fileName"],
                "sha256": denoise["sha256"],
                "checkpointSha256": args.nafnet_sha256,
                "input": "image_rgb",
                "output": "denoised_rgb",
                "reference": "PyTorch fp32 (NAFNet-SIDD-width32); the shipped file stores FP16 weights",
            },
        },
        "cases": cases,
    }
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(body, indent=1) + "\n", encoding="utf-8")
    for row in cases:
        print(f"{row['model']} {row['height']}x{row['width']} input {row['inputSha256'][:16]} python ORT {row['pythonOrt']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
