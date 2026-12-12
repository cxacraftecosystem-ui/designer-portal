import argparse
import hashlib
import importlib.util
import json
import sys
import types
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
import torch
import torch.nn as nn
from onnx import TensorProto, helper, numpy_helper
from onnxruntime.quantization import QuantType, quantize_dynamic

OPSET = 17
TEED_ID = "teed-biped-5-opset17"
NAFNET_ID = "nafnet-sidd-width32-opset17"
TEED_MEAN_BGR = (104.007, 116.669, 122.679)
INT8_MAX_LOSS_DB = 0.3
FP16_STORED_MIN_ELEMENTS = 16

TEED_LICENCE = (
    "TEED code MIT (xavysp/TEED). Weights checkpoints/BIPED/5/5_model.pth: MIT under the BIPED "
    "licensor's written exception for released checkpoints (xavysp/MBIPED DATASET_LICENSE.md at "
    "90927a3c). Owner confirmation pending (risk R2)."
)
NAFNET_LICENCE = (
    "NAFNet code MIT, BasicSR portions Apache-2.0 (megvii-research/NAFNet). Weights NAFNet-SIDD-width32 "
    "carry no separate licence and are treated as MIT; trained from scratch on SIDD (MIT). Owner "
    "confirmation pending (risk R3)."
)


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        while chunk := handle.read(1 << 20):
            digest.update(chunk)
    return digest.hexdigest()


def load_module(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


def plain_smish(x):
    return x * torch.tanh(torch.log(1 + torch.sigmoid(x)))


class PlainSmish(nn.Module):
    def forward(self, x):
        return plain_smish(x)


class ScaledLayerNorm2d(nn.Module):
    def __init__(self, channels, eps=1e-6):
        super().__init__()
        self.register_parameter("weight", nn.Parameter(torch.ones(channels)))
        self.register_parameter("bias", nn.Parameter(torch.zeros(channels)))
        self.eps = eps

    def forward(self, x):
        scaled = x / 128.0
        mu = scaled.mean(1, keepdim=True)
        centred = scaled - mu
        var = (centred * centred).mean(1, keepdim=True)
        y = centred / torch.sqrt(var + self.eps / (128.0 * 128.0))
        return self.weight.view(1, -1, 1, 1) * y + self.bias.view(1, -1, 1, 1)


class LocalBase:
    pass


def stub(name: str, **attrs):
    module = types.ModuleType(name)
    for key, value in attrs.items():
        setattr(module, key, value)
    sys.modules[name] = module
    return module


def build_teed(source_dir: Path, weights: Path) -> nn.Module:
    stub("utils")
    stub("utils.AF")
    stub("utils.AF.Fsmish", smish=plain_smish)
    stub("utils.AF.Xsmish", Smish=PlainSmish)
    stub("utils.img_processing", count_parameters=lambda model: 0)
    ted = load_module("teed_ted", source_dir / "ted.py")
    model = ted.TED()
    state = torch.load(weights, map_location="cpu", weights_only=True)
    if isinstance(state, dict) and "state_dict" in state:
        state = state["state_dict"]
    model.load_state_dict(state)
    model.block_cat.PSconv1 = nn.Identity()
    model.eval()

    class TeedFused(nn.Module):
        def __init__(self, inner):
            super().__init__()
            self.inner = inner

        def forward(self, x):
            return torch.sigmoid(self.inner(x)[-1])

    return TeedFused(model).eval()


def build_nafnet(source_dir: Path, weights: Path) -> nn.Module:
    stub("basicsr")
    stub("basicsr.models")
    stub("basicsr.models.archs")
    stub("basicsr.models.archs.arch_util", LayerNorm2d=ScaledLayerNorm2d)
    stub("basicsr.models.archs.local_arch", Local_Base=LocalBase)
    arch = load_module("nafnet_arch", source_dir / "NAFNet_arch.py")
    model = arch.NAFNet(
        img_channel=3,
        width=32,
        middle_blk_num=12,
        enc_blk_nums=[2, 2, 4, 8],
        dec_blk_nums=[2, 2, 2, 2],
    )
    state = torch.load(weights, map_location="cpu", weights_only=True)
    if isinstance(state, dict) and "params" in state:
        state = state["params"]
    model.load_state_dict(state)
    model.check_image_size = lambda x: x
    return model.eval()


def export_onnx(model: nn.Module, sample: torch.Tensor, out: Path, input_name: str, output_name: str) -> str:
    axes = {input_name: {2: "height", 3: "width"}, output_name: {2: "height", 3: "width"}}
    try:
        torch.onnx.export(
            model,
            (sample,),
            str(out),
            input_names=[input_name],
            output_names=[output_name],
            opset_version=OPSET,
            dynamic_axes=axes,
            do_constant_folding=True,
            dynamo=False,
        )
        route = "torchscript"
    except Exception as error:
        print(f"torchscript exporter unavailable ({type(error).__name__}: {error}); using dynamo")
        dims = {
            input_name: {2: torch.export.Dim("height", min=16, max=8192), 3: torch.export.Dim("width", min=16, max=8192)}
        }
        program = torch.onnx.export(
            model,
            (sample,),
            input_names=[input_name],
            output_names=[output_name],
            opset_version=OPSET,
            dynamic_shapes=dims,
            dynamo=True,
            external_data=False,
        )
        program.save(str(out), external_data=False)
        route = "dynamo"
    proto = onnx.load(str(out))
    opsets = {entry.domain or "ai.onnx": entry.version for entry in proto.opset_import}
    if opsets.get("ai.onnx") != OPSET:
        converted = onnx.version_converter.convert_version(proto, OPSET)
        onnx.save(converted, str(out))
        proto = converted
    onnx.checker.check_model(proto, full_check=True)
    return route


def fp16_stored(src: Path, dst: Path) -> None:
    proto = onnx.load(str(src))
    graph = proto.graph
    kept = []
    casts = []
    for init in graph.initializer:
        array = numpy_helper.to_array(init)
        if init.data_type == TensorProto.FLOAT and array.size >= FP16_STORED_MIN_ELEMENTS:
            stored = numpy_helper.from_array(array.astype(np.float16), name=f"{init.name}__fp16")
            kept.append(stored)
            casts.append(helper.make_node("Cast", [stored.name], [init.name], to=TensorProto.FLOAT, name=f"{init.name}__cast"))
        else:
            kept.append(init)
    del graph.initializer[:]
    graph.initializer.extend(kept)
    nodes = list(graph.node)
    del graph.node[:]
    graph.node.extend(casts + nodes)
    onnx.checker.check_model(proto, full_check=True)
    onnx.save(proto, str(dst))


def session(path: Path) -> ort.InferenceSession:
    options = ort.SessionOptions()
    options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
    options.intra_op_num_threads = 2
    return ort.InferenceSession(str(path), options, providers=["CPUExecutionProvider"])


def run_ort(path: Path, array: np.ndarray) -> np.ndarray:
    sess = session(path)
    return sess.run(None, {sess.get_inputs()[0].name: array})[0]


def compare(reference: np.ndarray, actual: np.ndarray) -> dict:
    diff = np.abs(reference.astype(np.float64) - actual.astype(np.float64))
    return {"maxAbs": float(diff.max()), "meanAbs": float(diff.mean())}


def psnr(clean: np.ndarray, test: np.ndarray) -> float:
    mse = float(np.mean((np.clip(test, 0, 1).astype(np.float64) - clean.astype(np.float64)) ** 2))
    return float(10 * np.log10(1.0 / mse))


def teed_inputs() -> list[np.ndarray]:
    rng = np.random.default_rng(20261212)
    out = []
    for h, w in ((64, 64), (96, 128)):
        bgr = rng.uniform(0, 255, size=(1, 3, h, w)).astype(np.float32)
        for c, mean in enumerate(TEED_MEAN_BGR):
            bgr[:, c] -= mean
        out.append(bgr)
    return out


def nafnet_tile() -> tuple[np.ndarray, np.ndarray]:
    size = 256
    y, x = np.mgrid[0:size, 0:size].astype(np.float32) / size
    clean = np.stack(
        [
            0.5 + 0.35 * np.sin(2 * np.pi * (3 * x + 2 * y)),
            0.5 + 0.3 * np.cos(2 * np.pi * 5 * x) * np.sin(2 * np.pi * 4 * y),
            np.clip(0.2 + 0.6 * ((x * 8).astype(int) % 2 ^ (y * 8).astype(int) % 2), 0, 1),
        ]
    )[None].astype(np.float32)
    rng = np.random.default_rng(20261212)
    noisy = np.clip(clean + rng.normal(0, 25 / 255, clean.shape), 0, 1).astype(np.float32)
    return clean, noisy


def io_shapes(path: Path) -> dict:
    proto = onnx.load(str(path))

    def describe(values):
        rows = []
        for value in values:
            dims = [d.dim_param if d.dim_param else d.dim_value for d in value.type.tensor_type.shape.dim]
            rows.append({"name": value.name, "dtype": TensorProto.DataType.Name(value.type.tensor_type.elem_type).lower(), "shape": dims})
        return rows

    initializer_names = {init.name for init in proto.graph.initializer}
    inputs = [v for v in proto.graph.input if v.name not in initializer_names]
    return {"inputs": describe(inputs), "outputs": describe(proto.graph.output)}


def ops_config(paths: list[Path], out: Path) -> list[str]:
    found: dict[tuple[str, int], set[str]] = {}
    for path in paths:
        proto = onnx.load(str(path))
        versions = {entry.domain or "ai.onnx": entry.version for entry in proto.opset_import}
        for node in proto.graph.node:
            domain = node.domain or "ai.onnx"
            found.setdefault((domain, versions[domain]), set()).add(node.op_type)
    lines = [f"{domain};{version};{','.join(sorted(ops))}" for (domain, version), ops in sorted(found.items())]
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return lines


def artifact_row(artifact_id: str, path: Path, precision: str, source_sha: str, licence: str, check: dict) -> dict:
    return {
        "artifactId": artifact_id,
        "fileName": path.name,
        "key": f"model-artifacts/{artifact_id}/{path.name}",
        "bytes": path.stat().st_size,
        "sha256": sha256_of(path),
        "opset": OPSET,
        "precision": precision,
        **io_shapes(path),
        "sourceSha256": source_sha,
        "licence": licence,
        "check": check,
    }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--teed-src", type=Path, required=True)
    parser.add_argument("--teed-weights", type=Path, required=True)
    parser.add_argument("--teed-sha256", required=True)
    parser.add_argument("--nafnet-src", type=Path, required=True)
    parser.add_argument("--nafnet-weights", type=Path, required=True)
    parser.add_argument("--nafnet-sha256", required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()

    for weights, expected in ((args.teed_weights, args.teed_sha256), (args.nafnet_weights, args.nafnet_sha256)):
        actual = sha256_of(weights)
        if actual != expected:
            print(f"::error::{weights.name} hashes to {actual}, pinned {expected}")
            return 1

    torch.manual_seed(0)
    torch.set_grad_enabled(False)
    teed_dir = args.out / TEED_ID
    nafnet_dir = args.out / NAFNET_ID
    build_dir = args.out / "trace-models-opset17"
    for d in (teed_dir, nafnet_dir, build_dir):
        d.mkdir(parents=True, exist_ok=True)

    failures: list[str] = []
    rows: list[dict] = []

    teed = build_teed(args.teed_src, args.teed_weights)
    teed_fp32 = teed_dir / "model.fp32.onnx"
    teed_route = export_onnx(teed, torch.from_numpy(teed_inputs()[0]), teed_fp32, "image_bgr", "edge_probability")
    teed_checks = []
    for sample in teed_inputs():
        ref = teed(torch.from_numpy(sample)).numpy()
        got = run_ort(teed_fp32, sample)
        row = {"input": list(sample.shape), **compare(ref, got)}
        teed_checks.append(row)
        if row["maxAbs"] > 2e-3:
            failures.append(f"TEED fp32 vs PyTorch at {sample.shape}: max {row['maxAbs']:.3g}")
    rows.append(artifact_row(TEED_ID, teed_fp32, "fp32", args.teed_sha256, TEED_LICENCE, {"tolerance": {"maxAbs": 2e-3}, "cases": teed_checks}))

    nafnet = build_nafnet(args.nafnet_src, args.nafnet_weights)
    clean, noisy = nafnet_tile()
    ref = nafnet(torch.from_numpy(noisy)).numpy()
    naf_fp32 = nafnet_dir / "model.fp32.onnx"
    naf_route = export_onnx(nafnet, torch.from_numpy(noisy), naf_fp32, "image_rgb", "denoised_rgb")
    out_fp32 = run_ort(naf_fp32, noisy)
    fp32_check = compare(ref, out_fp32)
    if fp32_check["maxAbs"] > 1e-3:
        failures.append(f"NAFNet fp32 vs PyTorch: max {fp32_check['maxAbs']:.3g}")
    quality = {
        "tile": "synthetic 256x256 RGB pattern, Gaussian noise sigma 25/255, seed 20261212",
        "psnrNoisy": psnr(clean, noisy),
        "psnrPyTorch": psnr(clean, ref),
        "psnrFp32": psnr(clean, out_fp32),
    }
    rows.append(artifact_row(NAFNET_ID, naf_fp32, "fp32", args.nafnet_sha256, NAFNET_LICENCE, {"tolerance": {"maxAbs": 1e-3}, **fp32_check}))

    naf_fp16 = nafnet_dir / "model.fp16.onnx"
    fp16_stored(naf_fp32, naf_fp16)
    out_fp16 = run_ort(naf_fp16, noisy)
    fp16_check = compare(ref, out_fp16)
    quality["psnrFp16Stored"] = psnr(clean, out_fp16)
    if fp16_check["maxAbs"] > 2 / 255 or fp16_check["meanAbs"] > 0.25 / 255:
        failures.append(f"NAFNet fp16-stored vs PyTorch: max {fp16_check['maxAbs']:.3g}, mean {fp16_check['meanAbs']:.3g}")
    rows.append(artifact_row(NAFNET_ID, naf_fp16, "fp16-stored weights, fp32 compute", args.nafnet_sha256, NAFNET_LICENCE, {"tolerance": {"maxAbs": 2 / 255, "meanAbs": 0.25 / 255}, **fp16_check}))

    naf_int8 = nafnet_dir / "model.int8.onnx"
    staged = build_dir / "nafnet.int8.candidate.onnx"
    quantize_dynamic(str(naf_fp32), str(staged), weight_type=QuantType.QUInt8)
    int8_note: dict = {"maxLossDb": INT8_MAX_LOSS_DB}
    try:
        out_int8 = run_ort(staged, noisy)
        int8_note["psnrInt8"] = psnr(clean, out_int8)
        int8_note["lossDb"] = quality["psnrFp32"] - int8_note["psnrInt8"]
        int8_note["accepted"] = int8_note["lossDb"] < INT8_MAX_LOSS_DB
        int8_note.update({"vsPyTorch": compare(ref, out_int8)})
    except Exception as error:
        int8_note.update({"accepted": False, "error": f"{type(error).__name__}: {error}"})
    int8_note["candidateBytes"] = staged.stat().st_size
    if int8_note["accepted"]:
        staged.replace(naf_int8)
        rows.append(artifact_row(NAFNET_ID, naf_int8, "int8 dynamic (QUInt8 weights)", args.nafnet_sha256, NAFNET_LICENCE, {"psnrLossDb": int8_note["lossDb"]}))
    else:
        staged.unlink()

    shipped = [teed_fp32, naf_fp16] + ([naf_int8] if int8_note["accepted"] else [])
    config_path = build_dir / "required-operators.config"
    config_lines = ops_config(shipped + [naf_fp32], config_path)

    manifest = {
        "schema": 1,
        "opset": OPSET,
        "packages": {
            "python": sys.version.split()[0],
            "torch": torch.__version__,
            "onnx": onnx.__version__,
            "onnxruntime": ort.__version__,
            "numpy": np.__version__,
        },
        "exporter": {"teed": teed_route, "nafnet": naf_route},
        "sources": [
            {"id": "teed-biped-5", "fileName": args.teed_weights.name, "bytes": args.teed_weights.stat().st_size, "sha256": args.teed_sha256, "licence": TEED_LICENCE},
            {"id": "nafnet-sidd-width32", "fileName": args.nafnet_weights.name, "bytes": args.nafnet_weights.stat().st_size, "sha256": args.nafnet_sha256, "licence": NAFNET_LICENCE},
        ],
        "artifacts": rows,
        "nafnetQuality": quality,
        "int8": int8_note,
        "opsConfig": {"fileName": config_path.name, "sha256": sha256_of(config_path), "lines": config_lines},
        "failures": failures,
    }
    (build_dir / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(manifest, indent=2))
    if failures:
        for failure in failures:
            print(f"::error::{failure}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
