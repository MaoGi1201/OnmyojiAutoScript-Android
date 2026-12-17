"""Check whether oas-runtime.zip still matches the current OAS source tree.

Exit code 0 = fresh, 1 = stale/missing (reasons on stderr), 2 = bad usage.
Used by build.ps1 (auto re-export) and CI (fail the build on stale snapshots).
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import sys

PROJECT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(PROJECT / 'tools'))
from runtime_source import collect_entries, entries_digest  # noqa: E402

RUNTIME = PROJECT / 'app/src/main/assets/runtime'
DEFAULT_SOURCE = os.environ.get('OASA_OAS_SOURCE') or 'D:/PythonProgram/OnmyojiAutoScript'


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument('--source', type=Path, default=Path(DEFAULT_SOURCE))
    parser.add_argument('--json', action='store_true')
    parser.add_argument('--quiet', action='store_true')
    args = parser.parse_args()

    zip_path = RUNTIME / 'oas-runtime.zip'
    source_json = RUNTIME / 'source.json'
    problems: list[str] = []

    if not zip_path.is_file():
        problems.append(f'缺少运行时包: {zip_path}')
    if not source_json.is_file():
        problems.append(f'缺少运行时元数据: {source_json}')

    recorded: dict = {}
    if source_json.is_file():
        try:
            recorded = json.loads(source_json.read_text(encoding='utf-8'))
        except Exception as error:  # noqa: BLE001 - report any parse problem
            problems.append(f'source.json 无法解析: {error}')

    if zip_path.is_file() and recorded.get('archiveSha256'):
        actual_sha = hashlib.sha256(zip_path.read_bytes()).hexdigest()
        if actual_sha != recorded['archiveSha256']:
            problems.append('oas-runtime.zip 与 source.json 的 archiveSha256 不一致（包被替换或损坏）')

    current_digest = ''
    if not args.source.is_dir():
        problems.append(f'OAS 源目录不存在: {args.source}')
    else:
        current_digest = entries_digest(collect_entries(args.source))
        expected = recorded.get('inputDigest') or recorded.get('source', {}).get('inputDigest')
        if not expected:
            problems.append('source.json 缺少 inputDigest（旧版导出产物，需要重新导出）')
        elif expected != current_digest:
            problems.append('OAS 源文件已变化（inputDigest 不一致），运行时包已过期')

    fresh = not problems
    if args.json:
        print(json.dumps(dict(
            fresh=fresh,
            source=str(args.source),
            recordedDigest=recorded.get('inputDigest') or recorded.get('source', {}).get('inputDigest', ''),
            currentDigest=current_digest,
            recordedSource=recorded.get('source', {}),
            problems=problems,
        ), ensure_ascii=False, indent=2))
    elif fresh:
        if not args.quiet:
            commit = recorded.get('source', {}).get('sourceCommit', '?')
            print(f'运行时包已是最新（{commit}，digest {current_digest[:12]}）')
    else:
        for problem in problems:
            print(f'[stale] {problem}', file=sys.stderr)
        print('请运行: python tools/export-runtime.py --source ' + str(args.source), file=sys.stderr)
    return 0 if fresh else 1


if __name__ == '__main__':
    raise SystemExit(main())
