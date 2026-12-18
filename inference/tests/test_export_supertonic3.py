from __future__ import annotations

import hashlib
import importlib.util
import json
import sys
import zipfile
from pathlib import Path
from types import ModuleType

import pytest

REPO_ROOT = Path(__file__).resolve().parents[2]
EXPORT_SCRIPT = REPO_ROOT / "scripts" / "export-supertonic3-mobile.py"


def _load_exporter() -> ModuleType:
    spec = importlib.util.spec_from_file_location("export_supertonic3_mobile", EXPORT_SCRIPT)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


def test_verify_upstream_raw_files_fails_closed_on_missing_and_tamper(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    exp = _load_exporter()
    sample_a = b"alpha-weights"
    sample_b = b"beta-config"
    fake_upstream = {
        "onnx/a.onnx": (len(sample_a), hashlib.sha256(sample_a).hexdigest()),
        "voice_styles/F1.json": (len(sample_b), hashlib.sha256(sample_b).hexdigest()),
    }
    monkeypatch.setattr(exp, "UPSTREAM_FILES", fake_upstream)

    with pytest.raises(RuntimeError, match="Missing or checksum-mismatched"):
        exp.verify_upstream_raw_files(tmp_path, skip_download=True)

    (tmp_path / "onnx").mkdir(parents=True)
    (tmp_path / "voice_styles").mkdir(parents=True)
    (tmp_path / "onnx/a.onnx").write_bytes(sample_a)
    (tmp_path / "voice_styles/F1.json").write_bytes(sample_b)

    verified = exp.verify_upstream_raw_files(tmp_path, skip_download=True)
    assert set(verified) == {"onnx/a.onnx", "voice_styles/F1.json"}

    # Tamper bytes while keeping identical size -> must still fail closed.
    (tmp_path / "onnx/a.onnx").write_bytes(b"X" + sample_a[1:])
    with pytest.raises(RuntimeError, match="Missing or checksum-mismatched"):
        exp.verify_upstream_raw_files(tmp_path, skip_download=True)


def test_deterministic_zip_and_manifest_contracts(tmp_path: Path) -> None:
    exp = _load_exporter()
    src = tmp_path / "bundle"
    (src / "coreml/vocoder.mlmodelc").mkdir(parents=True)
    (src / "voice_styles").mkdir(parents=True)
    (src / "manifest.json").write_text(
        json.dumps(exp.build_speech_manifest("coreml", (160,)), indent=2),
        encoding="utf-8",
    )
    (src / "unicode_indexer.json").write_text("[0, 1, 2]", encoding="utf-8")
    (src / "voice_styles/F1.json").write_text("{}", encoding="utf-8")
    (src / "coreml/vocoder.mlmodelc/model.mil").write_bytes(b"mil-payload")

    zip1 = tmp_path / "out1.zip"
    zip2 = tmp_path / "out2.zip"
    sz1, ex1, sha1 = exp.write_deterministic_zip(src, zip1)
    sz2, ex2, sha2 = exp.write_deterministic_zip(src, zip2)
    assert (sz1, ex1, sha1) == (sz2, ex2, sha2)
    assert zip1.read_bytes() == zip2.read_bytes()

    with zipfile.ZipFile(zip1, "r") as zf:
        names = zf.namelist()
        assert names == sorted(names)
        assert "manifest.json" in names
        assert "coreml/vocoder.mlmodelc/model.mil" in names

    # Bundle digest order independence and Android/iOS manifest generation.
    d1 = exp.compute_bundle_digest([("b.tflite", 20, "b" * 64), ("a.tflite", 10, "a" * 64)])
    d2 = exp.compute_bundle_digest([("a.tflite", 10, "A" * 64), ("b.tflite", 20, "b" * 64)])
    assert d1 == d2

    android_manifest = exp.build_speech_manifest("litert", exp.ANDROID_BUCKETS)
    assert android_manifest["runtime"] == "litert"
    assert android_manifest["buckets"] == [32, 64, 96, 160]
    assert all(p.endswith(".tflite") for p in android_manifest["model_files"])

    coreml_manifest = exp.build_speech_manifest("coreml", (160,))
    assert coreml_manifest["runtime"] == "coreml"
    assert coreml_manifest["buckets"] == [160]
    assert all(p.endswith(".mlmodelc") for p in coreml_manifest["model_files"])

    remote = exp.ExportedRemoteFile(
        relative_path="litert/duration_predictor.tflite",
        release_asset_name="supertonic3-android-duration_predictor-int8.tflite",
        download_url=exp.release_download_url(
            "phantatdung233/Wordway",
            "models-supertonic3-v1",
            "supertonic3-android-duration_predictor-int8.tflite",
        ),
        size_bytes=1234,
        checksum_sha256="a" * 64,
    )
    a_path = exp.write_android_release_manifest(
        output_dir=tmp_path,
        remote_files=[remote],
        bundle_sha256=d1,
        release_repo="phantatdung233/Wordway",
        release_tag="models-supertonic3-v1",
    )
    i_path = exp.write_ios_release_manifest(
        output_dir=tmp_path,
        zip_asset_name=exp.IOS_ZIP_ASSET_NAME,
        download_url=exp.release_download_url(
            "phantatdung233/Wordway", "models-supertonic3-v1", exp.IOS_ZIP_ASSET_NAME
        ),
        zip_size_bytes=sz1,
        extracted_size_bytes=ex1,
        zip_sha256=sha1,
        release_repo="phantatdung233/Wordway",
        release_tag="models-supertonic3-v1",
    )
    a_doc = json.loads(a_path.read_text(encoding="utf-8"))
    i_doc = json.loads(i_path.read_text(encoding="utf-8"))
    assert a_doc["remote_files"][0]["download_url"].startswith(
        "https://github.com/phantatdung233/Wordway/releases/download/models-supertonic3-v1/"
    )
    assert i_doc["extracted_size_bytes"] == ex1
    assert i_doc["checksum_sha256"] == sha1
