#!/usr/bin/env python3
"""Reproducible Supertonic 3 mobile exporter (LiteRT Hybrid + CoreML FP16, ADR-0016).

Subprocess isolation prevents LLVM CLI flag collisions between litert_torch,
coremltools, and TensorFlow when `--target all` is requested.
"""

from __future__ import annotations

import argparse
import hashlib
import importlib
import json
import os
import shutil
import subprocess
import sys
import urllib.request
import zipfile
from dataclasses import dataclass
from pathlib import Path
from typing import Any

SUPERTONIC3_PACK_ID = "tts-supertonic3-multilang-v1"
DEFAULT_RELEASE_TAG = "models-supertonic3-v1"
DEFAULT_RELEASE_REPO = "phantatdung233/Wordway"
DEFAULT_SAMPLE_RATE_HZ = 44_100
ANDROID_BUCKETS: tuple[int, ...] = (32, 64, 96, 160)
COREML_BUCKET = 160
MODEL_NAMES: tuple[str, ...] = (
    "duration_predictor",
    "text_encoder",
    "vector_estimator",
    "vocoder",
)
DETERMINISTIC_ZIP_DATE_TIME: tuple[int, int, int, int, int, int] = (1980, 1, 1, 0, 0, 0)
IOS_MAX_ZIP_ENTRIES = 512

# Pinned upstream HuggingFace Supertone/supertonic-3 resolve/main assets.
SUPERTONIC3_HF_BASE = "https://huggingface.co/Supertone/supertonic-3/resolve/main"
UPSTREAM_FILES: dict[str, tuple[int, str]] = {
    "onnx/duration_predictor.onnx": (
        3_700_147,
        "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db",
    ),
    "onnx/text_encoder.onnx": (
        36_416_150,
        "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff",
    ),
    "onnx/vector_estimator.onnx": (
        256_534_781,
        "883ac868ea0275ef0e991524dc64f16b3c0376efd7c320af6b53f5b780d7c61c",
    ),
    "onnx/vocoder.onnx": (
        101_424_195,
        "085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba",
    ),
    "onnx/tts.json": (
        8_253,
        "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09",
    ),
    "onnx/unicode_indexer.json": (
        277_676,
        "9bf7346e43883a81f8645c81224f786d43c5b57f3641f6e7671a7d6c493cb24f",
    ),
    "voice_styles/F1.json": (
        292_046,
        "bbdec6ee00231c2c742ad05483df5334cab3b52fda3ba38e6a07059c4563dbc2",
    ),
    "voice_styles/M1.json": (
        291_748,
        "e35604687f5d23694b8e91593a93eec0e4eca6c0b02bb8ed69139ab2ea6b0a5b",
    ),
}

ANDROID_RELEASE_ASSETS: dict[str, tuple[str, str]] = {
    "duration_predictor": (
        "litert/duration_predictor.tflite",
        "supertonic3-android-duration_predictor-int8.tflite",
    ),
    "text_encoder": (
        "litert/text_encoder.tflite",
        "supertonic3-android-text_encoder-int8.tflite",
    ),
    "vector_estimator": (
        "litert/vector_estimator.tflite",
        "supertonic3-android-vector_estimator-int8.tflite",
    ),
    "vocoder": (
        "litert/vocoder.tflite",
        "supertonic3-android-vocoder-fp16.tflite",
    ),
}

STATIC_SUPPORT_ASSET_MAP: tuple[tuple[str, str, str], ...] = (
    ("onnx/tts.json", "tts.json", "supertonic3-tts.json"),
    ("onnx/unicode_indexer.json", "unicode_indexer.json", "supertonic3-unicode_indexer.json"),
    ("voice_styles/F1.json", "voice_styles/F1.json", "supertonic3-voice-F1.json"),
    ("voice_styles/M1.json", "voice_styles/M1.json", "supertonic3-voice-M1.json"),
)

IOS_ZIP_ASSET_NAME = "supertonic3-ios-coreml-fp16-v1.zip"

COREML_INPUT_ORDER: dict[str, list[str]] = {
    "duration_predictor": ["text_ids", "style_dp", "text_mask"],
    "text_encoder": ["text_ids", "style_ttl", "text_mask"],
    "vector_estimator": [
        "noisy_latent",
        "text_emb",
        "style_ttl",
        "latent_mask",
        "text_mask",
        "current_step",
        "total_step",
    ],
    "vocoder": ["latent"],
}

COREML_OUTPUT_NAMES: dict[str, str] = {
    "duration_predictor": "duration",
    "text_encoder": "text_emb",
    "vector_estimator": "denoised_latent",
    "vocoder": "wav_tts",
}


@dataclass(frozen=True)
class ExportedRemoteFile:
    relative_path: str
    release_asset_name: str
    download_url: str
    size_bytes: int
    checksum_sha256: str


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        while chunk := handle.read(1024 * 1024):
            digest.update(chunk)
    return digest.hexdigest()


def compute_bundle_digest(entries: list[tuple[str, int, str]]) -> str:
    """Compute a deterministic bundle digest from (relative_path, size_bytes, sha256) tuples."""
    if not entries:
        raise ValueError("Cannot compute bundle digest over empty file list")
    lines = sorted(f"{rel}:{size}:{sha.lower()}" for rel, size, sha in entries)
    payload = ("\n".join(lines) + "\n").encode("utf-8")
    return hashlib.sha256(payload).hexdigest()


def release_download_url(repo: str, tag: str, asset_name: str) -> str:
    clean_repo = repo.strip().strip("/")
    clean_tag = tag.strip().strip("/")
    clean_asset = asset_name.strip().lstrip("/")
    return f"https://github.com/{clean_repo}/releases/download/{clean_tag}/{clean_asset}"


def build_speech_manifest(runtime: str, buckets: tuple[int, ...]) -> dict[str, Any]:
    if runtime == "litert":
        model_files = [
            "litert/duration_predictor.tflite",
            "litert/text_encoder.tflite",
            "litert/vector_estimator.tflite",
            "litert/vocoder.tflite",
        ]
        entry_model = "litert/text_encoder.tflite"
    elif runtime == "coreml":
        model_files = [
            "coreml/duration_predictor.mlmodelc",
            "coreml/text_encoder.mlmodelc",
            "coreml/vector_estimator.mlmodelc",
            "coreml/vocoder.mlmodelc",
        ]
        entry_model = "coreml/text_encoder.mlmodelc"
    else:
        raise ValueError(f"Unsupported runtime '{runtime}'")

    return {
        "pack_id": SUPERTONIC3_PACK_ID,
        "runtime": runtime,
        "model_files": model_files,
        "sample_rate_hz": DEFAULT_SAMPLE_RATE_HZ,
        "buckets": list(buckets),
        "tokens_file": "unicode_indexer.json",
        "entry_model": entry_model,
    }


def verify_upstream_raw_files(raw_dir: Path, *, skip_download: bool = False) -> dict[str, Path]:
    """Ensure all 8 pinned upstream Supertone/supertonic-3 assets match exact size and SHA-256."""
    verified: dict[str, Path] = {}
    for rel_path, (expected_size, expected_sha) in UPSTREAM_FILES.items():
        local_path = raw_dir / rel_path
        needs_fetch = (
            not local_path.is_file()
            or local_path.stat().st_size != expected_size
            or sha256_file(local_path) != expected_sha
        )
        if needs_fetch:
            if skip_download:
                raise RuntimeError(
                    f"Missing or checksum-mismatched upstream asset under {raw_dir}: {rel_path}"
                )
            _download_upstream_file(rel_path, local_path)

        actual_size = local_path.stat().st_size
        actual_sha = sha256_file(local_path)
        if actual_size != expected_size or actual_sha != expected_sha:
            raise RuntimeError(
                f"Upstream checksum/size mismatch for {rel_path}: "
                f"size={actual_size} (expected {expected_size}), "
                f"sha256={actual_sha} (expected {expected_sha})"
            )
        verified[rel_path] = local_path
    return verified


def _download_upstream_file(rel_path: str, dest_path: Path) -> None:
    url = f"{SUPERTONIC3_HF_BASE}/{rel_path}"
    dest_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = dest_path.with_suffix(dest_path.suffix + ".tmp")
    try:
        with urllib.request.urlopen(url, timeout=120) as response, tmp_path.open("wb") as out:
            shutil.copyfileobj(response, out, length=1024 * 1024)
        tmp_path.replace(dest_path)
    finally:
        if tmp_path.exists():
            tmp_path.unlink()


def write_deterministic_zip(
    source_root: Path,
    zip_path: Path,
    *,
    max_entries: int = IOS_MAX_ZIP_ENTRIES,
) -> tuple[int, int, str]:
    """Create a byte-deterministic ZIP from source_root and return (zip_bytes, extracted_bytes, sha256)."""
    if not source_root.is_dir():
        raise FileNotFoundError(f"ZIP source root missing: {source_root}")

    collected: list[tuple[str, Path]] = []
    for entry in sorted(source_root.rglob("*")):
        if entry.is_symlink():
            raise ValueError(f"Refusing to archive symlink: {entry}")
        if entry.is_file():
            rel = entry.relative_to(source_root).as_posix()
            if rel.startswith("/") or ".." in rel.split("/"):
                raise ValueError(f"Unsafe archive relative path: {rel}")
            collected.append((rel, entry))

    if not collected:
        raise ValueError(f"Archive root contains no files: {source_root}")
    if len(collected) > max_entries:
        raise ValueError(f"Archive entry count {len(collected)} exceeds safety limit {max_entries}")

    collected.sort(key=lambda item: item[0])
    zip_path.parent.mkdir(parents=True, exist_ok=True)
    extracted_bytes = 0
    with zipfile.ZipFile(zip_path, mode="w", compression=zipfile.ZIP_DEFLATED) as zf:
        for rel, file_path in collected:
            raw_bytes = file_path.read_bytes()
            extracted_bytes += len(raw_bytes)
            info = zipfile.ZipInfo(filename=rel, date_time=DETERMINISTIC_ZIP_DATE_TIME)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            zf.writestr(info, raw_bytes)

    zip_bytes = zip_path.stat().st_size
    zip_sha = sha256_file(zip_path)
    return zip_bytes, extracted_bytes, zip_sha


def write_android_release_manifest(
    output_dir: Path,
    remote_files: list[ExportedRemoteFile],
    bundle_sha256: str,
    release_repo: str,
    release_tag: str,
) -> Path:
    manifest_doc = {
        "pack_id": SUPERTONIC3_PACK_ID,
        "runtime": "litert",
        "release_repo": release_repo,
        "release_tag": release_tag,
        "bundle_checksum_sha256": bundle_sha256,
        "total_size_bytes": sum(item.size_bytes for item in remote_files),
        "speech_manifest": build_speech_manifest("litert", ANDROID_BUCKETS),
        "remote_files": [
            {
                "relative_path": item.relative_path,
                "release_asset_name": item.release_asset_name,
                "download_url": item.download_url,
                "size_bytes": item.size_bytes,
                "checksum_sha256": item.checksum_sha256,
            }
            for item in remote_files
        ],
    }
    target = output_dir / "android-release-manifest.json"
    target.write_text(json.dumps(manifest_doc, indent=2) + "\n", encoding="utf-8")
    return target


def write_ios_release_manifest(
    output_dir: Path,
    zip_asset_name: str,
    download_url: str,
    zip_size_bytes: int,
    extracted_size_bytes: int,
    zip_sha256: str,
    release_repo: str,
    release_tag: str,
) -> Path:
    manifest_doc = {
        "pack_id": SUPERTONIC3_PACK_ID,
        "runtime": "coreml",
        "release_repo": release_repo,
        "release_tag": release_tag,
        "asset_name": zip_asset_name,
        "download_url": download_url,
        "size_bytes": zip_size_bytes,
        "extracted_size_bytes": extracted_size_bytes,
        "checksum_sha256": zip_sha256,
        "speech_manifest": build_speech_manifest("coreml", (COREML_BUCKET,)),
    }
    target = output_dir / "ios-release-manifest.json"
    target.write_text(json.dumps(manifest_doc, indent=2) + "\n", encoding="utf-8")
    return target


# ---------------------------------------------------------------------------
# Lazy ML Conversion Pipeline (ONNX Fold -> onnxsim -> onnx2torch)
# ---------------------------------------------------------------------------


def _fold_onnx_models(verified_raw: dict[str, Path], folded_dir: Path) -> dict[str, Path]:
    onnx = importlib.import_module("onnx")
    gs = importlib.import_module("onnx_graphsurgeon")

    folded_dir.mkdir(parents=True, exist_ok=True)
    out: dict[str, Path] = {}
    for name in MODEL_NAMES:
        src = verified_raw[f"onnx/{name}.onnx"]
        dst = folded_dir / f"{name}.onnx"
        model = onnx.load(str(src))
        graph = gs.import_onnx(model)
        graph.fold_constants().cleanup()
        exported = gs.export_onnx(graph)
        onnx.save(exported, str(dst))
        out[name] = dst
    return out


def _bucket_input_shapes(name: str, bucket: int) -> dict[str, list[int]]:
    if name == "duration_predictor":
        return {"text_ids": [1, bucket], "style_dp": [1, 8, 16], "text_mask": [1, 1, bucket]}
    if name == "text_encoder":
        return {"text_ids": [1, bucket], "style_ttl": [1, 50, 256], "text_mask": [1, 1, bucket]}
    if name == "vector_estimator":
        return {
            "noisy_latent": [1, 144, bucket],
            "text_emb": [1, 256, bucket],
            "style_ttl": [1, 50, 256],
            "latent_mask": [1, 1, bucket],
            "text_mask": [1, 1, bucket],
            "current_step": [1],
            "total_step": [1],
        }
    if name == "vocoder":
        return {"latent": [1, 144, bucket]}
    raise ValueError(f"Unknown model name '{name}'")


def _simplify_onnx_for_bucket(folded_onnx: Path, name: str, bucket: int, out_onnx: Path) -> Path:
    onnx = importlib.import_module("onnx")
    onnxsim = importlib.import_module("onnxsim")
    out_onnx.parent.mkdir(parents=True, exist_ok=True)
    model = onnx.load(str(folded_onnx))
    simplified, ok = onnxsim.simplify(
        model, overwrite_input_shapes=_bucket_input_shapes(name, bucket)
    )
    if not ok:
        raise RuntimeError(f"onnxsim.simplify failed for {name} bucket={bucket}")
    onnx.save(simplified, str(out_onnx))
    return out_onnx


_ONNX2TORCH_PATCHED = False


def _ensure_static_onnx2torch_patches() -> None:
    global _ONNX2TORCH_PATCHED
    if _ONNX2TORCH_PATCHED:
        return

    torch = importlib.import_module("torch")
    nn = importlib.import_module("torch.nn")
    onnx_mod = importlib.import_module("onnx")
    reg_mod = importlib.import_module("onnx2torch.node_converters.registry")
    common_mod = importlib.import_module("onnx2torch.utils.common")
    sq_mod = importlib.import_module("onnx2torch.node_converters.squeeze")
    unsq_mod = importlib.import_module("onnx2torch.node_converters.unsqueeze")

    registry = reg_mod._CONVERTER_REGISTRY
    op_desc_cls = reg_mod.OperationDescription
    onnx_to_torch_cls = common_mod.OnnxToTorchModule
    onnx_mapping_cls = common_mod.OnnxMapping
    conv_result_cls = common_mod.OperationConverterResult
    get_const_value = common_mod.get_const_value

    def _make_static_class(cls_name: str, init_fn: Any, forward_fn: Any) -> Any:
        def _init(self: Any, *args: Any, **kwargs: Any) -> None:
            nn.Module.__init__(self)
            init_fn(self, *args, **kwargs)

        return type(
            cls_name, (nn.Module, onnx_to_torch_cls), {"__init__": _init, "forward": forward_fn}
        )

    def _init_clip(
        self: Any,
        has_min: bool,
        has_max: bool,
        min_val: float | None = None,
        max_val: float | None = None,
    ) -> None:
        self.has_min = has_min
        self.has_max = has_max
        self.min_val = min_val
        self.max_val = max_val

    def _fwd_clip(self: Any, input_tensor: Any, *bounds: Any) -> Any:
        out = input_tensor
        idx = 0
        if self.min_val is not None:
            out = torch.clamp(out, min=self.min_val)
        elif self.has_min:
            out = torch.maximum(out, bounds[idx].to(out.dtype))
            idx += 1
        if self.max_val is not None:
            out = torch.clamp(out, max=self.max_val)
        elif self.has_max:
            out = torch.minimum(out, bounds[idx].to(out.dtype))
        return out

    _DynamicClip = _make_static_class("_DynamicClip", _init_clip, _fwd_clip)

    def _clip_conv(node: Any, graph: Any) -> Any:
        min_name = (
            node.input_values[1] if len(node.input_values) > 1 and node.input_values[1] else None
        )
        max_name = (
            node.input_values[2] if len(node.input_values) > 2 and node.input_values[2] else None
        )
        min_val: float | None = None
        max_val: float | None = None
        dyn_inputs: list[str] = [node.input_values[0]]
        has_min = False
        has_max = False
        if min_name is not None:
            try:
                min_val = float(get_const_value(min_name, graph))
            except KeyError:
                has_min = True
                dyn_inputs.append(min_name)
        if max_name is not None:
            try:
                max_val = float(get_const_value(max_name, graph))
            except KeyError:
                has_max = True
                dyn_inputs.append(max_name)
        if not has_min and not has_max:
            if min_val == 0 and max_val is None:
                mod: Any = nn.ReLU()
            elif min_val == 0 and max_val == 6:
                mod = nn.ReLU6()
            elif min_val is None and max_val is None:
                mod = nn.Identity()
            else:
                mod = _DynamicClip(False, False, min_val=min_val, max_val=max_val)
        else:
            mod = _DynamicClip(has_min, has_max, min_val=min_val, max_val=max_val)
        return conv_result_cls(
            torch_module=mod,
            onnx_mapping=onnx_mapping_cls(inputs=tuple(dyn_inputs), outputs=node.output_values),
        )

    for op in (
        "Cast",
        "Equal",
        "Pad",
        "Reshape",
        "Shape",
        "Split",
        "Resize",
        "LayerNormalization",
        "PRelu",
        "Where",
        "Squeeze",
    ):
        for max_opset in (18, 19):
            try:
                sv = onnx_mod.defs.get_schema(
                    op, domain="", max_inclusive_version=max_opset
                ).since_version
            except Exception:
                continue
            desc = op_desc_cls(domain="", operation_type=op, version=sv)
            if desc not in registry:
                avail = sorted(
                    k.version for k in registry if k.operation_type == op and k.domain == ""
                )
                if avail:
                    registry[desc] = registry[
                        op_desc_cls(domain="", operation_type=op, version=avail[-1])
                    ]

    for ver in (11, 12, 13):
        registry[op_desc_cls(domain="", operation_type="Clip", version=ver)] = _clip_conv

    np = importlib.import_module("numpy")

    def _init_reshape(self: Any, target_shape: list[int]) -> None:
        self.target_shape = list(target_shape)

    def _fwd_reshape(self: Any, x: Any) -> Any:
        shape = [x.shape[i] if d == 0 else d for i, d in enumerate(self.target_shape)]
        return torch.reshape(x, shape)

    def _init_pad(self: Any, torch_pads: list[int], pad_kind: str, val: float) -> None:
        self.torch_pads = list(torch_pads)
        self.pad_kind = pad_kind
        self.val = val

    def _fwd_pad(self: Any, x: Any) -> Any:
        if self.pad_kind in ("replicate", "reflect") and x.ndim == 3:
            return torch.nn.functional.pad(x, self.torch_pads[:2], mode=self.pad_kind)
        return torch.nn.functional.pad(x, self.torch_pads, mode=self.pad_kind, value=self.val)

    def _init_tile(self: Any, repeats: list[int]) -> None:
        self.repeats = list(repeats)

    def _fwd_tile(self: Any, x: Any) -> Any:
        return x.repeat(self.repeats)

    def _init_expand(self: Any, target_shape: list[int]) -> None:
        self.target_shape = tuple(int(v) for v in target_shape)

    def _fwd_expand(self: Any, x: Any) -> Any:
        return x * torch.ones(self.target_shape, dtype=x.dtype, device=x.device)

    def _init_slice(
        self: Any,
        starts: list[int],
        ends: list[int],
        axes: list[int] | None,
        steps: list[int] | None,
    ) -> None:
        self.starts = list(starts)
        self.ends = list(ends)
        self.axes = list(axes) if axes is not None else list(range(len(starts)))
        self.steps = list(steps) if steps is not None else [1] * len(starts)

    def _fwd_slice(self: Any, x: Any) -> Any:
        ndim = x.ndim
        norm_axes = [a + ndim if a < 0 else a for a in self.axes]
        slices: list[slice] = [slice(None)] * ndim
        out = x
        for s, e, a, st in zip(self.starts, self.ends, norm_axes, self.steps, strict=True):
            if st < 0:
                dim_len = int(out.shape[a])
                idx = list(range(dim_len))[slice(s, e, st)]
                out = torch.index_select(
                    out, a, torch.tensor(idx, dtype=torch.int64, device=out.device)
                )
            else:
                e_val = None if e >= 2**31 - 1 else e
                slices[a] = slice(s, e_val, st)
        return out[tuple(slices)]

    def _init_split(self: Any, axis: int, num_splits: int, split_sizes: list[int] | None) -> None:
        self.axis = axis
        self.num_splits = num_splits
        self.split_sizes = list(split_sizes) if split_sizes is not None else None

    def _fwd_split(self: Any, x: Any) -> tuple[Any, ...]:
        if self.split_sizes is None:
            size = int(x.shape[self.axis]) // self.num_splits
            return tuple(torch.split(x, size, dim=self.axis))
        return tuple(torch.split(x, self.split_sizes, dim=self.axis))

    _StaticReshape = _make_static_class("_StaticReshape", _init_reshape, _fwd_reshape)
    _StaticPad = _make_static_class("_StaticPad", _init_pad, _fwd_pad)
    _StaticTile = _make_static_class("_StaticTile", _init_tile, _fwd_tile)
    _StaticExpand = _make_static_class("_StaticExpand", _init_expand, _fwd_expand)
    _StaticSlice = _make_static_class("_StaticSlice", _init_slice, _fwd_slice)
    _StaticSplit = _make_static_class("_StaticSplit", _init_split, _fwd_split)

    orig_reshape = (
        registry.get(op_desc_cls("", "Reshape", 19)) or registry[op_desc_cls("", "Reshape", 14)]
    )
    orig_pad = registry.get(op_desc_cls("", "Pad", 19)) or registry[op_desc_cls("", "Pad", 13)]
    orig_tile = registry[op_desc_cls("", "Tile", 13)]
    orig_expand = registry[op_desc_cls("", "Expand", 13)]
    orig_slice = registry[op_desc_cls("", "Slice", 13)]
    orig_split = (
        registry.get(op_desc_cls("", "Split", 18)) or registry[op_desc_cls("", "Split", 13)]
    )
    orig_squeeze = (
        registry.get(op_desc_cls("", "Squeeze", 19)) or registry[op_desc_cls("", "Squeeze", 13)]
    )
    orig_unsqueeze = registry[op_desc_cls("", "Unsqueeze", 13)]

    def _reshape_conv(node: Any, graph: Any) -> Any:
        try:
            vals = [
                int(v)
                for v in np.asarray(get_const_value(node.input_values[1], graph))
                .reshape(-1)
                .tolist()
            ]
            return conv_result_cls(
                _StaticReshape(vals), onnx_mapping_cls((node.input_values[0],), node.output_values)
            )
        except Exception:
            return orig_reshape(node, graph)

    def _pad_conv(node: Any, graph: Any) -> Any:
        try:
            pads = [
                int(v)
                for v in np.asarray(get_const_value(node.input_values[1], graph))
                .reshape(-1)
                .tolist()
            ]
            pad_kind = {"constant": "constant", "reflect": "reflect", "edge": "replicate"}[
                node.attributes.get("mode", "constant")
            ]
            val = (
                float(np.asarray(get_const_value(node.input_values[2], graph)).reshape(-1)[0])
                if len(node.input_values) > 2 and node.input_values[2]
                else 0.0
            )
            mid = len(pads) // 2
            tpads: list[int] = []
            for b, e in zip(pads[:mid][::-1], pads[mid:][::-1], strict=True):
                tpads.extend([b, e])
            return conv_result_cls(
                _StaticPad(tpads, pad_kind, val),
                onnx_mapping_cls((node.input_values[0],), node.output_values),
            )
        except Exception:
            return orig_pad(node, graph)

    def _tile_conv(node: Any, graph: Any) -> Any:
        try:
            reps = [
                int(v)
                for v in np.asarray(get_const_value(node.input_values[1], graph))
                .reshape(-1)
                .tolist()
            ]
            return conv_result_cls(
                _StaticTile(reps), onnx_mapping_cls((node.input_values[0],), node.output_values)
            )
        except Exception:
            return orig_tile(node, graph)

    def _expand_conv(node: Any, graph: Any) -> Any:
        try:
            shp = [
                int(v)
                for v in np.asarray(get_const_value(node.input_values[1], graph))
                .reshape(-1)
                .tolist()
            ]
            return conv_result_cls(
                _StaticExpand(shp), onnx_mapping_cls((node.input_values[0],), node.output_values)
            )
        except Exception:
            return orig_expand(node, graph)

    def _slice_conv(node: Any, graph: Any) -> Any:
        try:
            starts = [
                int(v)
                for v in np.asarray(get_const_value(node.input_values[1], graph))
                .reshape(-1)
                .tolist()
            ]
            ends = [
                int(v)
                for v in np.asarray(get_const_value(node.input_values[2], graph))
                .reshape(-1)
                .tolist()
            ]
            axes = (
                [
                    int(v)
                    for v in np.asarray(get_const_value(node.input_values[3], graph))
                    .reshape(-1)
                    .tolist()
                ]
                if len(node.input_values) > 3 and node.input_values[3]
                else None
            )
            steps = (
                [
                    int(v)
                    for v in np.asarray(get_const_value(node.input_values[4], graph))
                    .reshape(-1)
                    .tolist()
                ]
                if len(node.input_values) > 4 and node.input_values[4]
                else None
            )
            return conv_result_cls(
                _StaticSlice(starts, ends, axes, steps),
                onnx_mapping_cls((node.input_values[0],), node.output_values),
            )
        except Exception:
            return orig_slice(node, graph)

    def _split_conv(node: Any, graph: Any) -> Any:
        axis = int(node.attributes.get("axis", 0))
        num_splits = len(node.output_values)
        if len(node.input_values) > 1 and node.input_values[1]:
            try:
                sizes = [
                    int(v)
                    for v in np.asarray(get_const_value(node.input_values[1], graph))
                    .reshape(-1)
                    .tolist()
                ]
                return conv_result_cls(
                    _StaticSplit(axis, num_splits, sizes),
                    onnx_mapping_cls((node.input_values[0],), node.output_values),
                )
            except Exception:
                return orig_split(node, graph)
        return conv_result_cls(
            _StaticSplit(axis, num_splits, None),
            onnx_mapping_cls((node.input_values[0],), node.output_values),
        )

    def _squeeze_conv(node: Any, graph: Any) -> Any:
        axes = node.attributes.get("axes")
        if axes is None and len(node.input_values) > 1 and node.input_values[1]:
            try:
                axes = [
                    int(v)
                    for v in np.asarray(get_const_value(node.input_values[1], graph))
                    .reshape(-1)
                    .tolist()
                ]
                return conv_result_cls(
                    sq_mod.OnnxSqueezeStaticAxes(axes=axes),
                    onnx_mapping_cls((node.input_values[0],), node.output_values),
                )
            except Exception:
                return orig_squeeze(node, graph)
        return orig_squeeze(node, graph)

    def _unsqueeze_conv(node: Any, graph: Any) -> Any:
        axes = node.attributes.get("axes")
        if axes is None and len(node.input_values) > 1 and node.input_values[1]:
            try:
                axes = [
                    int(v)
                    for v in np.asarray(get_const_value(node.input_values[1], graph))
                    .reshape(-1)
                    .tolist()
                ]
                return conv_result_cls(
                    unsq_mod.OnnxUnsqueezeStaticAxes(axes=axes),
                    onnx_mapping_cls((node.input_values[0],), node.output_values),
                )
            except Exception:
                return orig_unsqueeze(node, graph)
        return orig_unsqueeze(node, graph)

    for ver in (5, 13, 14, 19):
        registry[op_desc_cls("", "Reshape", ver)] = _reshape_conv
    for ver in (11, 13, 19):
        registry[op_desc_cls("", "Pad", ver)] = _pad_conv
    for ver in (6, 13):
        registry[op_desc_cls("", "Tile", ver)] = _tile_conv
    for ver in (8, 13):
        registry[op_desc_cls("", "Expand", ver)] = _expand_conv
    for ver in (10, 11, 13):
        registry[op_desc_cls("", "Slice", ver)] = _slice_conv
    for ver in (13, 18):
        registry[op_desc_cls("", "Split", ver)] = _split_conv
    for ver in (13, 19):
        registry[op_desc_cls("", "Squeeze", ver)] = _squeeze_conv
    registry[op_desc_cls("", "Unsqueeze", 13)] = _unsqueeze_conv
    _ONNX2TORCH_PATCHED = True


def _load_static_pytorch_module(static_onnx: Path, model_name: str, *, int32_text: bool) -> Any:
    _ensure_static_onnx2torch_patches()
    onnx2torch = importlib.import_module("onnx2torch")
    nn = importlib.import_module("torch.nn")
    torch = importlib.import_module("torch")
    inner = onnx2torch.convert(str(static_onnx)).eval()

    def _make_named_wrapper(cls_name: str, fwd_fn: Any) -> Any:
        def _init(self: Any, mod: Any) -> None:
            nn.Module.__init__(self)
            self.inner = mod

        cls = type(cls_name, (nn.Module,), {"__init__": _init, "forward": fwd_fn})
        return cls(inner).eval()

    def _fwd_dp(self: Any, text_ids: Any, style_dp: Any, text_mask: Any) -> Any:
        ids = text_ids.to(torch.int64) if int32_text else text_ids
        return self.inner(ids, style_dp, text_mask)

    def _fwd_enc(self: Any, text_ids: Any, style_ttl: Any, text_mask: Any) -> Any:
        ids = text_ids.to(torch.int64) if int32_text else text_ids
        return self.inner(ids, style_ttl, text_mask)

    def _fwd_vec(
        self: Any,
        noisy_latent: Any,
        text_emb: Any,
        style_ttl: Any,
        latent_mask: Any,
        text_mask: Any,
        current_step: Any,
        total_step: Any,
    ) -> Any:
        return self.inner(
            noisy_latent, text_emb, style_ttl, latent_mask, text_mask, current_step, total_step
        )

    def _fwd_voc(self: Any, latent: Any) -> Any:
        return self.inner(latent)

    wrapper_map = {
        "duration_predictor": ("_NamedDurationPredictor", _fwd_dp),
        "text_encoder": ("_NamedTextEncoder", _fwd_enc),
        "vector_estimator": ("_NamedVectorEstimator", _fwd_vec),
        "vocoder": ("_NamedVocoder", _fwd_voc),
    }
    cls_name, fwd_fn = wrapper_map[model_name]
    return _make_named_wrapper(cls_name, fwd_fn)


def _share_params_and_buffers(mods_by_bucket: dict[int, Any], buckets: tuple[int, ...]) -> None:
    ref = mods_by_bucket[buckets[0]]
    ref_params = dict(ref.named_parameters())
    ref_bufs = dict(ref.named_buffers())
    for bucket in buckets[1:]:
        mod = mods_by_bucket[bucket]
        for key, param in list(mod.named_parameters()):
            if key in ref_params and ref_params[key].shape == param.shape:
                parts = key.split(".")
                parent = mod
                for attr in parts[:-1]:
                    parent = getattr(parent, attr)
                setattr(parent, parts[-1], ref_params[key])
        for key, buf in list(mod.named_buffers()):
            if key in ref_bufs and ref_bufs[key].shape == buf.shape:
                parts = key.split(".")
                parent = mod
                for attr in parts[:-1]:
                    parent = getattr(parent, attr)
                setattr(parent, parts[-1], ref_bufs[key])


def _load_f1_styles(f1_path: Path) -> tuple[Any, Any]:
    np = importlib.import_module("numpy")
    f1 = json.loads(f1_path.read_text(encoding="utf-8"))
    ttl = np.asarray(f1["style_ttl"]["data"], dtype=np.float32).reshape(f1["style_ttl"]["dims"])
    dp = np.asarray(f1["style_dp"]["data"], dtype=np.float32).reshape(f1["style_dp"]["dims"])
    return ttl, dp


def _sample_torch_kwargs(
    name: str, bucket: int, style_ttl: Any, style_dp: Any, *, int32_text: bool
) -> dict[str, Any]:
    np = importlib.import_module("numpy")
    torch = importlib.import_module("torch")
    rng = np.random.default_rng(7)
    id_dtype = np.int32 if int32_text else np.int64
    ids = np.ones((1, bucket), dtype=id_dtype)
    tmask = np.ones((1, 1, bucket), dtype=np.float32)
    z_lat = rng.standard_normal((1, 144, bucket)).astype(np.float32)
    z_emb = rng.standard_normal((1, 256, bucket)).astype(np.float32)
    lmask = np.ones((1, 1, bucket), dtype=np.float32)
    cur_s = np.asarray([0.0], dtype=np.float32)
    tot_s = np.asarray([4.0], dtype=np.float32)
    np_map: dict[str, dict[str, Any]] = {
        "duration_predictor": {"text_ids": ids, "style_dp": style_dp.copy(), "text_mask": tmask},
        "text_encoder": {"text_ids": ids, "style_ttl": style_ttl.copy(), "text_mask": tmask},
        "vector_estimator": {
            "noisy_latent": z_lat,
            "text_emb": z_emb,
            "style_ttl": style_ttl.copy(),
            "latent_mask": lmask,
            "text_mask": tmask,
            "current_step": cur_s,
            "total_step": tot_s,
        },
        "vocoder": {"latent": z_lat},
    }
    return {k: torch.from_numpy(np.ascontiguousarray(v)) for k, v in np_map[name].items()}


def _verify_android_tflite_signatures(
    tflite_path: Path,
    static_onnx_by_bucket: dict[int, Path],
    name: str,
    style_ttl: Any,
    style_dp: Any,
) -> None:
    np = importlib.import_module("numpy")
    ort = importlib.import_module("onnxruntime")
    interp_cls = importlib.import_module("ai_edge_litert.interpreter").Interpreter

    interp = interp_cls(model_path=str(tflite_path), num_threads=4)
    sigs = interp.get_signature_list()
    for bucket in ANDROID_BUCKETS:
        sig_name = f"b{bucket}"
        if sig_name not in sigs:
            raise RuntimeError(f"{tflite_path.name} missing signature '{sig_name}': {sigs}")
        runner = interp.get_signature_runner(sig_name)
        kwargs = _sample_torch_kwargs(name, bucket, style_ttl, style_dp, int32_text=True)
        input_details = runner.get_input_details()
        if "text_ids" in input_details and input_details["text_ids"]["dtype"] != np.int32:
            raise RuntimeError(
                f"{tflite_path.name} signature {sig_name} text_ids dtype "
                f"{input_details['text_ids']['dtype']} != np.int32"
            )
        feed_np = {k: v.detach().cpu().numpy() for k, v in kwargs.items()}
        out_dict = runner(**feed_np)
        out_arr = np.asarray(next(iter(out_dict.values())), dtype=np.float32)
        if np.isnan(out_arr).any() or np.isinf(out_arr).any():
            raise RuntimeError(f"{tflite_path.name} signature {sig_name} produced NaN/Inf")

        ort_sess = ort.InferenceSession(
            str(static_onnx_by_bucket[bucket]), providers=["CPUExecutionProvider"]
        )
        ort_feed = {k: (v.astype(np.int64) if k == "text_ids" else v) for k, v in feed_np.items()}
        ort_out = np.asarray(ort_sess.run(None, ort_feed)[0], dtype=np.float32)
        # Hybrid INT8 weights allow slight weight quantization drift vs FP32 (~0.05..0.5);
        # FP16 vocoder stays tighter (~0.01). Fail closed on zero-variance or catastrophic divergence.
        denom = float(np.linalg.norm(out_arr.reshape(-1)) * np.linalg.norm(ort_out.reshape(-1)))
        cos = float(np.dot(out_arr.reshape(-1), ort_out.reshape(-1)) / denom) if denom > 0 else 0.0
        min_cos = 0.999 if name == "vocoder" else 0.95
        if cos < min_cos:
            raise RuntimeError(
                f"{tflite_path.name} signature {sig_name} cosine similarity {cos:.4f} < {min_cos}"
            )


def _run_tflite_analyzer_subprocess(tflite_path: Path) -> None:
    code = (
        "import contextlib, io, json, sys, tensorflow as tf\n"
        "p = sys.argv[1]\n"
        "buf = io.StringIO()\n"
        "with contextlib.redirect_stdout(buf):\n"
        "    tf.lite.experimental.Analyzer.analyze(model_path=p, gpu_compatibility=False)\n"
        "lines = buf.getvalue().splitlines()\n"
        "bad = [line.strip() for line in lines if 'Flex' in line or 'CUSTOM' in line]\n"
        "print(json.dumps(bad))\n"
    )
    proc = subprocess.run(
        [sys.executable, "-c", code, str(tflite_path)], capture_output=True, text=True, check=True
    )
    bad = json.loads(proc.stdout.strip().splitlines()[-1])
    if bad:
        raise RuntimeError(f"Unsupported Flex/CUSTOM ops in {tflite_path.name}: {bad[:10]}")


def export_android_target(args: argparse.Namespace) -> Path:
    litert_torch = importlib.import_module("litert_torch")
    quant_mod = importlib.import_module("litert_quantizer")
    quantizer_cls = quant_mod.Quantizer
    recipe = quant_mod.recipe

    raw_dir = Path(args.raw_dir).resolve()
    output_dir = Path(args.output_dir).resolve()
    verified_raw = verify_upstream_raw_files(raw_dir, skip_download=args.skip_download)
    style_ttl, style_dp = _load_f1_styles(verified_raw["voice_styles/F1.json"])

    work_dir = output_dir / "_work_android"
    release_assets_dir = output_dir / "release_assets" / "android"
    local_pack_dir = output_dir / "local_pack" / "android"
    for d in (work_dir, release_assets_dir, local_pack_dir):
        if d.exists():
            shutil.rmtree(d)
        d.mkdir(parents=True, exist_ok=True)

    folded = _fold_onnx_models(verified_raw, work_dir / "folded_onnx")
    remote_files: list[ExportedRemoteFile] = []

    for name in MODEL_NAMES:
        print(f"[Android LiteRT] Exporting multi-signature {name} for buckets {ANDROID_BUCKETS}...")
        static_by_bucket: dict[int, Path] = {}
        mods_by_bucket: dict[int, Any] = {}
        for bucket in ANDROID_BUCKETS:
            static_p = _simplify_onnx_for_bucket(
                folded[name], name, bucket, work_dir / "static_onnx" / f"{name}_b{bucket}.onnx"
            )
            static_by_bucket[bucket] = static_p
            # litert-torch traces PyTorch int64 text_ids and lowers exported TFLite inputs to INT32
            mods_by_bucket[bucket] = _load_static_pytorch_module(static_p, name, int32_text=False)

        _share_params_and_buffers(mods_by_bucket, ANDROID_BUCKETS)

        converter = litert_torch.signature(
            f"b{ANDROID_BUCKETS[0]}",
            mods_by_bucket[ANDROID_BUCKETS[0]],
            sample_kwargs=_sample_torch_kwargs(
                name, ANDROID_BUCKETS[0], style_ttl, style_dp, int32_text=False
            ),
        )
        for bucket in ANDROID_BUCKETS[1:]:
            converter = converter.signature(
                f"b{bucket}",
                mods_by_bucket[bucket],
                sample_kwargs=_sample_torch_kwargs(
                    name, bucket, style_ttl, style_dp, int32_text=False
                ),
            )
        edge_model = converter.convert()
        fp32_path = work_dir / f"{name}_fp32.tflite"
        edge_model.export(str(fp32_path))

        rel_path, asset_name = ANDROID_RELEASE_ASSETS[name]
        asset_path = release_assets_dir / asset_name
        if name == "vocoder":
            quantizer = quantizer_cls(fp32_path)
            quantizer.add_weight_only_config(
                regex=".*",
                operation_name=recipe.TFLOperationName.ALL_SUPPORTED,
                num_bits=16,
                granularity=recipe.QuantGranularity.TENSORWISE,
                algorithm_key=recipe.AlgorithmName.FLOAT_CASTING,
            )
        else:
            quantizer = quantizer_cls(fp32_path, quantization_recipe=recipe.dynamic_wi8_afp32())
        quantized_bytes = bytes(quantizer.quantize().quantized_model)
        asset_path.write_bytes(quantized_bytes)

        _verify_android_tflite_signatures(asset_path, static_by_bucket, name, style_ttl, style_dp)
        if args.verify_analyzer:
            _run_tflite_analyzer_subprocess(asset_path)

        local_file = local_pack_dir / rel_path
        local_file.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(asset_path, local_file)

        size_bytes = asset_path.stat().st_size
        checksum = sha256_file(asset_path)
        remote_files.append(
            ExportedRemoteFile(
                relative_path=rel_path,
                release_asset_name=asset_name,
                download_url=release_download_url(args.release_repo, args.release_tag, asset_name),
                size_bytes=size_bytes,
                checksum_sha256=checksum,
            )
        )
        print(f"  OK {asset_name}: {size_bytes / 1048576:.2f} MB (sha256={checksum})")

    for raw_rel, local_rel, asset_name in STATIC_SUPPORT_ASSET_MAP:
        src = verified_raw[raw_rel]
        asset_path = release_assets_dir / asset_name
        shutil.copy2(src, asset_path)
        local_file = local_pack_dir / local_rel
        local_file.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, local_file)
        remote_files.append(
            ExportedRemoteFile(
                relative_path=local_rel,
                release_asset_name=asset_name,
                download_url=release_download_url(args.release_repo, args.release_tag, asset_name),
                size_bytes=asset_path.stat().st_size,
                checksum_sha256=sha256_file(asset_path),
            )
        )

    speech_manifest = build_speech_manifest("litert", ANDROID_BUCKETS)
    (local_pack_dir / "manifest.json").write_text(
        json.dumps(speech_manifest, indent=2) + "\n", encoding="utf-8"
    )
    bundle_sha = compute_bundle_digest(
        [(item.relative_path, item.size_bytes, item.checksum_sha256) for item in remote_files]
    )
    out_manifest = write_android_release_manifest(
        output_dir=output_dir,
        remote_files=remote_files,
        bundle_sha256=bundle_sha,
        release_repo=args.release_repo,
        release_tag=args.release_tag,
    )
    if work_dir.exists() and not args.keep_work_dir:
        shutil.rmtree(work_dir)
    print(f"[Android LiteRT] Done -> {out_manifest} (bundle_sha256={bundle_sha})")
    return out_manifest


def export_ios_target(args: argparse.Namespace) -> Path:
    np = importlib.import_module("numpy")
    ort = importlib.import_module("onnxruntime")
    torch = importlib.import_module("torch")
    ct = importlib.import_module("coremltools")

    raw_dir = Path(args.raw_dir).resolve()
    output_dir = Path(args.output_dir).resolve()
    verified_raw = verify_upstream_raw_files(raw_dir, skip_download=args.skip_download)
    style_ttl, style_dp = _load_f1_styles(verified_raw["voice_styles/F1.json"])

    work_dir = output_dir / "_work_ios"
    bundle_dir = output_dir / "local_pack" / "ios"
    release_assets_dir = output_dir / "release_assets" / "ios"
    for d in (work_dir, bundle_dir):
        if d.exists():
            shutil.rmtree(d)
        d.mkdir(parents=True, exist_ok=True)
    release_assets_dir.mkdir(parents=True, exist_ok=True)

    folded = _fold_onnx_models(verified_raw, work_dir / "folded_onnx")
    coreml_out_dir = bundle_dir / "coreml"
    coreml_out_dir.mkdir(parents=True, exist_ok=True)

    for name in MODEL_NAMES:
        print(f"[iOS CoreML FP16] Exporting {name} (bucket={COREML_BUCKET}, iOS 17+)...")
        static_onnx = _simplify_onnx_for_bucket(
            folded[name],
            name,
            COREML_BUCKET,
            work_dir / "static_onnx" / f"{name}_b{COREML_BUCKET}.onnx",
        )
        pt_mod = _load_static_pytorch_module(static_onnx, name, int32_text=True)
        kwargs = _sample_torch_kwargs(name, COREML_BUCKET, style_ttl, style_dp, int32_text=True)
        ordered_in = [kwargs[k] for k in COREML_INPUT_ORDER[name]]
        traced = torch.jit.trace(pt_mod, tuple(ordered_in))
        ct_inputs = [
            ct.TensorType(
                name=k, shape=tuple(kwargs[k].shape), dtype=kwargs[k].detach().cpu().numpy().dtype
            )
            for k in COREML_INPUT_ORDER[name]
        ]
        ct_outputs = [ct.TensorType(name=COREML_OUTPUT_NAMES[name])]
        mlmodel = ct.convert(
            traced,
            convert_to="mlprogram",
            inputs=ct_inputs,
            outputs=ct_outputs,
            minimum_deployment_target=ct.target.iOS17,
            compute_precision=ct.precision.FLOAT16,
            compute_units=ct.ComputeUnit.ALL,
        )
        pkg_dir = work_dir / "mlpackages"
        pkg_dir.mkdir(parents=True, exist_ok=True)
        pkg_path = pkg_dir / f"{name}.mlpackage"
        mlmodel.save(str(pkg_path))
        subprocess.run(
            ["xcrun", "coremlcompiler", "compile", str(pkg_path), str(coreml_out_dir)],
            check=True,
            capture_output=True,
            text=True,
        )
        comp_path = coreml_out_dir / f"{name}.mlmodelc"
        comp_model = ct.models.CompiledMLModel(str(comp_path), compute_units=ct.ComputeUnit.ALL)
        cm_feed = {k: kwargs[k].detach().cpu().numpy() for k in COREML_INPUT_ORDER[name]}
        cm_out = np.asarray(
            comp_model.predict(cm_feed)[COREML_OUTPUT_NAMES[name]], dtype=np.float32
        )
        if np.isnan(cm_out).any() or np.isinf(cm_out).any():
            raise RuntimeError(f"CoreML {comp_path.name} produced NaN/Inf")

        ort_sess = ort.InferenceSession(str(static_onnx), providers=["CPUExecutionProvider"])
        ort_feed = {k: (v.astype(np.int64) if k == "text_ids" else v) for k, v in cm_feed.items()}
        ort_out = np.asarray(ort_sess.run(None, ort_feed)[0], dtype=np.float32)
        max_diff = float(np.max(np.abs(cm_out - ort_out)))
        print(f"  OK {name}.mlmodelc max_diff_vs_fp32={max_diff:.4e}")

    for raw_rel, local_rel, _asset_name in STATIC_SUPPORT_ASSET_MAP:
        dest = bundle_dir / local_rel
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(verified_raw[raw_rel], dest)

    speech_manifest = build_speech_manifest("coreml", (COREML_BUCKET,))
    (bundle_dir / "manifest.json").write_text(
        json.dumps(speech_manifest, indent=2) + "\n", encoding="utf-8"
    )

    zip_path = release_assets_dir / IOS_ZIP_ASSET_NAME
    zip_bytes, extracted_bytes, zip_sha = write_deterministic_zip(bundle_dir, zip_path)
    out_manifest = write_ios_release_manifest(
        output_dir=output_dir,
        zip_asset_name=IOS_ZIP_ASSET_NAME,
        download_url=release_download_url(args.release_repo, args.release_tag, IOS_ZIP_ASSET_NAME),
        zip_size_bytes=zip_bytes,
        extracted_size_bytes=extracted_bytes,
        zip_sha256=zip_sha,
        release_repo=args.release_repo,
        release_tag=args.release_tag,
    )
    if work_dir.exists() and not args.keep_work_dir:
        shutil.rmtree(work_dir)
    print(
        f"[iOS CoreML FP16] Done -> {out_manifest} (zip={zip_bytes / 1048576:.2f} MB, sha256={zip_sha})"
    )
    return out_manifest


def _run_child_target(target: str, args: argparse.Namespace) -> None:
    cmd = [
        sys.executable,
        os.fspath(Path(__file__).resolve()),
        "--raw-dir",
        str(args.raw_dir),
        "--output-dir",
        str(args.output_dir),
        "--target",
        target,
        "--release-repo",
        str(args.release_repo),
        "--release-tag",
        str(args.release_tag),
    ]
    if args.skip_download:
        cmd.append("--skip-download")
    if args.verify_analyzer:
        cmd.append("--verify-analyzer")
    if args.keep_work_dir:
        cmd.append("--keep-work-dir")
    subprocess.run(cmd, check=True)


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Export Supertonic 3 mobile weights (LiteRT & CoreML)"
    )
    parser.add_argument(
        "--raw-dir", required=True, help="Directory holding pinned Supertone/supertonic-3 files"
    )
    parser.add_argument(
        "--output-dir", required=True, help="Output directory for generated assets & manifests"
    )
    parser.add_argument("--target", choices=("android", "ios", "all"), default="all")
    parser.add_argument("--release-repo", default=DEFAULT_RELEASE_REPO)
    parser.add_argument("--release-tag", default=DEFAULT_RELEASE_TAG)
    parser.add_argument("--skip-download", action="store_true")
    parser.add_argument("--verify-analyzer", action="store_true")
    parser.add_argument("--keep-work-dir", action="store_true")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    if args.target == "all":
        _run_child_target("android", args)
        _run_child_target("ios", args)
        return 0
    if args.target == "android":
        export_android_target(args)
        return 0
    if args.target == "ios":
        export_ios_target(args)
        return 0
    raise ValueError(f"Unsupported target: {args.target}")


if __name__ == "__main__":
    raise SystemExit(main())
