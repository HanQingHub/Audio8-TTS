#!/usr/bin/env python3
"""Build the runtime model catalog from the pinned research metadata.

Inputs (all relative to the repository root unless overridden):
  .research/weights/01b.json   verified local weights for the 0.1B package
  .research/weights/06b.json   verified local weights for the 0.6B package
  .research/ms_01b.json        ModelScope listing for the 0.1B repository
  .research/ms_06b.json        ModelScope listing for the 0.6B repository

Output:
  core/src/main/resources/model_catalog.json  (checked into the repository;
  the application never reads .research at runtime)

The script verifies that
  * every weight is a safe relative path with a 64-char lowercase sha256;
  * ModelScope lists the same path, size and sha256, with a per-file revision;
  * the pinned Hugging Face revision in the research info JSON matches;
  * (when the local file exists) the bytes on disk really hash to sha256.

Usage:
  python scripts/build_model_catalog.py            # regenerate + verify
  python scripts/build_model_catalog.py --check    # fail if output is stale
  python scripts/build_model_catalog.py --require-local
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

HF_SOURCE = "https://huggingface.co/{repo}/resolve/{revision}/{path}"
HF_MIRROR_SOURCE = "https://hf-mirror.com/{repo}/resolve/{revision}/{path}"
MODELSCOPE_SOURCE = "https://www.modelscope.cn/models/{repo}/resolve/{revision}/{path}"

DEFAULT_SOURCE_ORDER = ["modelscope", "hf-mirror", "huggingface"]

PACKAGES = [
    {
        "id": "0.1B",
        "weights": "01b.json",
        "ms": "ms_01b.json",
        "displayName": "Audio8 TTS 0.1B · INT8（在线下载）",
        "bundled": False,
        "hf_repo": "Edge0/audio8-TTS-0.1B-ONNX-INT8",
        "hf_revision": "d38c63ae86141900b7dd1b8ca2f4a77efb547025",
        "hf_info": "audio8-TTS-0.1B-ONNX-INT8.info.json",
        "ms_repo": "Edge0/audio8-TTS-0.1B-ONNX-INT8",
        "expected_files": 12,
        "expected_bytes": 858_086_392,
    },
    {
        "id": "0.6B",
        "weights": "06b.json",
        "ms": "ms_06b.json",
        "displayName": "Audio8 TTS Preview 0.6B · INT4（在线下载）",
        "bundled": False,
        "hf_repo": "Edge0/Audio8-TTS-Preview-0.6B-ONNX-INT4",
        "hf_revision": "05a9558bb557e8a0fcf54422070d3daab4b379da",
        "hf_info": "Audio8-TTS-Preview-0.6B-ONNX-INT4.info.json",
        "ms_repo": "Edge0/Audio8-TTS-Preview-0.6B-ONNX-INT4",
        "expected_files": 11,
        "expected_bytes": 1_015_299_481,
    },
]

SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
REVISION_RE = re.compile(r"^[0-9a-f]{40}$")


def safe_relative_path(path: str) -> bool:
    if not isinstance(path, str) or not path or len(path) > 240:
        return False
    if path.startswith("/") or "\\" in path or ":" in path or "\x00" in path:
        return False
    if any(ord(ch) < 32 for ch in path):
        return False
    parts = path.split("/")
    return all(p and p not in (".", "..") for p in parts)


def sha256_file(path: Path, chunk: int = 4 * 1024 * 1024) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        while True:
            block = fh.read(chunk)
            if not block:
                break
            digest.update(block)
    return digest.hexdigest()


def load_json(path: Path):
    with path.open("r", encoding="utf-8") as fh:
        return json.load(fh)


def build_catalog(research: Path, verify_local: bool, require_local: bool) -> dict:
    errors: list[str] = []
    packages = []
    for spec in PACKAGES:
        weights = load_json(research / "weights" / spec["weights"])
        listing = load_json(research / "ms" / spec["ms"]) if (research / "ms" / spec["ms"]).exists() else load_json(research / spec["ms"])
        info_path = research / spec["hf_info"]
        if info_path.exists():
            info = load_json(info_path)
            if info.get("sha") != spec["hf_revision"]:
                errors.append(f"{spec['id']}: HF info sha {info.get('sha')} != pinned {spec['hf_revision']}")
            if info.get("id") != spec["hf_repo"]:
                errors.append(f"{spec['id']}: HF info repo {info.get('id')} != {spec['hf_repo']}")
        ms_by_path = {item["Path"]: item for item in listing if item.get("Type") == "blob"}

        files = []
        seen: set[str] = set()
        for w in weights:
            path = w["path"]
            size = w["size"]
            sha = w["sha256"]
            if not safe_relative_path(path):
                errors.append(f"{spec['id']}: unsafe path {path!r}")
            if path in seen:
                errors.append(f"{spec['id']}: duplicate path {path}")
            seen.add(path)
            if not isinstance(size, int) or isinstance(size, bool) or size <= 0:
                errors.append(f"{spec['id']}/{path}: invalid size {size!r}")
            if not isinstance(sha, str) or not SHA256_RE.match(sha):
                errors.append(f"{spec['id']}/{path}: invalid sha256 {sha!r}")
            ms = ms_by_path.get(path)
            if ms is None:
                errors.append(f"{spec['id']}/{path}: missing from ModelScope listing")
                continue
            if ms.get("Size") != size:
                errors.append(f"{spec['id']}/{path}: ModelScope size {ms.get('Size')} != {size}")
            ms_sha = (ms.get("Sha256") or "").lower()
            if ms_sha != sha:
                errors.append(f"{spec['id']}/{path}: ModelScope sha256 {ms_sha} != {sha}")
            ms_rev = ms.get("Revision") or ""
            if not REVISION_RE.match(ms_rev):
                errors.append(f"{spec['id']}/{path}: invalid ModelScope revision {ms_rev!r}")
            files.append(
                {
                    "path": path,
                    "size": size,
                    "sha256": sha,
                    "sourceRevisions": {
                        "modelscope": ms_rev,
                        "hf-mirror": spec["hf_revision"],
                        "huggingface": spec["hf_revision"],
                    },
                }
            )
            if verify_local:
                local = Path(w["local_src"])
                if not local.is_absolute():
                    local = ROOT / local
                if local.is_file():
                    if local.stat().st_size != size:
                        errors.append(f"{spec['id']}/{path}: local size {local.stat().st_size} != {size}")
                    else:
                        actual = sha256_file(local)
                        if actual != sha:
                            errors.append(f"{spec['id']}/{path}: local sha256 {actual} != {sha}")
                        else:
                            print(f"  local ok  {spec['id']}/{path}  {size} bytes  {actual[:16]}…", flush=True)
                elif require_local:
                    errors.append(f"{spec['id']}/{path}: local file missing: {local}")
                else:
                    print(f"  local skipped (missing)  {spec['id']}/{path}", flush=True)

        total = sum(f["size"] for f in files)
        if len(files) != spec["expected_files"]:
            errors.append(f"{spec['id']}: {len(files)} files != expected {spec['expected_files']}")
        if total != spec["expected_bytes"]:
            errors.append(f"{spec['id']}: total {total} != expected {spec['expected_bytes']}")

        sources = [
            {
                "id": "modelscope",
                "label": "ModelScope（国内主源）",
                "urlTemplate": MODELSCOPE_SOURCE,
                "domestic": True,
                "repo": spec["ms_repo"],
                "revision": "",
            },
            {
                "id": "hf-mirror",
                "label": "hf-mirror（国内备用）",
                "urlTemplate": HF_MIRROR_SOURCE,
                "domestic": True,
                "repo": spec["hf_repo"],
                "revision": spec["hf_revision"],
            },
            {
                "id": "huggingface",
                "label": "Hugging Face（官方直连）",
                "urlTemplate": HF_SOURCE,
                "domestic": False,
                "repo": spec["hf_repo"],
                "revision": spec["hf_revision"],
            },
        ]
        packages.append(
            {
                "id": spec["id"],
                "displayName": spec["displayName"],
                "bundled": spec["bundled"],
                "totalBytes": total,
                "files": files,
                "sources": sources,
            }
        )

    if errors:
        for e in errors:
            print("ERROR:", e, file=sys.stderr)
        raise SystemExit(1)
    return {"schemaVersion": 1, "defaultSourceOrder": list(DEFAULT_SOURCE_ORDER), "packages": packages}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--research", type=Path, default=ROOT / ".research")
    parser.add_argument("--out", type=Path, default=ROOT / "core" / "src" / "main" / "resources" / "model_catalog.json")
    parser.add_argument("--check", action="store_true", help="do not write; exit 1 if the committed catalog differs")
    parser.add_argument("--no-local-hash", action="store_true", help="skip hashing the local .research weight copies")
    parser.add_argument("--require-local", action="store_true", help="fail if a local weight copy is missing")
    args = parser.parse_args()

    verify_local = not args.no_local_hash
    if verify_local:
        print("Verifying metadata and local weight hashes…", flush=True)
    catalog = build_catalog(args.research, verify_local, args.require_local)
    text = json.dumps(catalog, ensure_ascii=False, indent=2) + "\n"
    if args.check:
        existing = args.out.read_text(encoding="utf-8") if args.out.exists() else ""
        if existing != text:
            print(f"STALE: {args.out} differs from generated catalog", file=sys.stderr)
            return 1
        print(f"OK: {args.out} is up to date")
        return 0
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(text, encoding="utf-8", newline="\n")
    for p in catalog["packages"]:
        print(f"{p['id']}: {len(p['files'])} files, {p['totalBytes']} bytes, bundled={p['bundled']}, sources={[s['id'] for s in p['sources']]}")
    print(f"Wrote {args.out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
