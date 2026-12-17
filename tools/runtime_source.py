"""Shared OAS runtime input collection + freshness digest.

`export-runtime.py` writes the snapshot and `check-runtime.py` verifies it, so
both must see exactly the same file set and digest. Keeping the rules in one
module prevents the checker from silently drifting away from the packer.
"""
from __future__ import annotations

from pathlib import Path
import hashlib

ALLOWED = {'.py', '.json', '.png', '.webp', '.jpg', '.jpeg', '.gif', '.yaml',
           '.yml', '.txt', '.ttf', '.otf', '.onnx', '.npy', '.npz', '.csv'}
EXCLUDED = {'__pycache__', '.git', 'log', 'logs', 'real_matches', 'records', 'captures'}
# 额外的单文件排除：百鬼夜行的桌面模型不随包（Android 用 assets/hyakkiyakou 的整帧模型）。
EXCLUDED_PATHS = {'tasks/Hyakkiyakou/model/tracker.onnx'}
TOP_FILES = ('LICENSE', 'LICENSE.txt', 'script.py', 'config/deploy.template.yaml')
DEV_TOOLS = ('dev_tools/assets_test.py',)
# ppocronnx 已不再随包（OCR 走 rapidocr + PP-OCRv6），留 paho/onepush 供推送与通知。
SITE_PACKAGES = ('paho', 'onepush', 'rapidocr', 'omegaconf', 'colorlog')
# six ships as a single module (omegaconf / rapidocr depend on it).
SINGLE_MODULES = ('six.py',)


def collect_entries(source: Path) -> dict[str, Path]:
    """Return {archive_path: source_path} in the deterministic packing order."""
    source = source.resolve()
    entries: dict[str, Path] = {}
    for folder in ('module', 'tasks', 'assets', 'deploy'):
        for path in sorted((source / folder).rglob('*')):
            rel = path.relative_to(source).as_posix()
            if (path.is_file() and path.suffix.lower() in ALLOWED
                    and rel not in EXCLUDED_PATHS
                    and not EXCLUDED.intersection(path.relative_to(source).parts)):
                entries[rel] = path
    for filename in TOP_FILES:
        if (source / filename).is_file():
            entries[filename] = source / filename
    for filename in DEV_TOOLS:
        if (source / filename).is_file():
            entries[filename] = source / filename
    site = source / 'toolkit/Lib/site-packages'
    for package in SITE_PACKAGES:
        for path in sorted((site / package).rglob('*')):
            if path.is_file() and path.suffix.lower() in ALLOWED and '__pycache__' not in path.parts:
                entries[path.relative_to(site).as_posix()] = path
    for filename in SINGLE_MODULES:
        if (site / filename).is_file():
            entries[filename] = site / filename
    return entries


def entries_digest(entries: dict[str, Path]) -> str:
    """SHA-256 over every input's archive path, size and mtime.

    Stat-only (no file reads), yet changes whenever an input is added, removed,
    resized or edited - including dirty working trees with no new commit.
    """
    digest = hashlib.sha256()
    for name in sorted(entries):
        stat = entries[name].stat()
        digest.update(f'{name}\0{stat.st_size}\0{stat.st_mtime_ns}\n'.encode('utf-8'))
    return digest.hexdigest()
