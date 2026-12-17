"""Desktop golden fixture diff for android_oas.oas_router.

Usage (toolkit python, from the project root):

    D:/PythonProgram/OnmyojiAutoScript/toolkit/python.exe tools/golden_diff.py
    D:/PythonProgram/OnmyojiAutoScript/toolkit/python.exe tools/golden_diff.py --update

The normal run seeds a fresh runtime tree (tools/golden_seed.py), replays every
case through `bootstrap.oas_call` and compares status/body with the recorded
desktop OAS responses in tools/golden_fixtures/oas_golden.json.

`--update` regenerates the fixture by spawning this same script in a child
process whose cwd is the seeded runtime root and whose `module` package comes
from the local desktop OAS repo, so the golden file is produced by the real
FastAPI routes (no hand-written expectations).
"""
from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import tempfile
import urllib.parse
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS_DIR))

import golden_seed  # noqa: E402

PROJECT = golden_seed.PROJECT
OAS_REPO = Path(os.environ.get('OAS_REPO', r'D:/PythonProgram/OnmyojiAutoScript'))
FIXTURE_PATH = golden_seed.FIXTURE_PATH


# --------------------------------------------------------------------- desktop side
async def _asgi_call(app, method: str, path: str, query: dict) -> tuple[int, bytes, str]:
    query_string = urllib.parse.urlencode(query or {})
    scope = {
        'type': 'http',
        'asgi': {'version': '3.0', 'spec_version': '2.3'},
        'http_version': '1.1',
        'method': method,
        'scheme': 'http',
        'path': urllib.parse.unquote(path),
        'raw_path': urllib.parse.quote(path).encode('ascii'),
        'query_string': query_string.encode('ascii'),
        'headers': [(b'host', b'testserver')],
        'server': ('testserver', 80),
        'client': ('127.0.0.1', 12345),
        'root_path': '',
    }
    messages: list[dict] = []
    sent = False

    async def receive():
        nonlocal sent
        if not sent:
            sent = True
            return {'type': 'http.request', 'body': b'', 'more_body': False}
        return {'type': 'http.disconnect'}

    async def send(message):
        messages.append(message)

    await app(scope, receive, send)
    status = next(m['status'] for m in messages if m['type'] == 'http.response.start')
    headers = next((m.get('headers') for m in messages if m['type'] == 'http.response.start'), [])
    content_type = ''
    for name, value in headers or []:
        if name.lower() == b'content-type':
            content_type = value.decode('latin1')
    body = b''.join(m.get('body', b'') for m in messages if m['type'] == 'http.response.body')
    return status, body, content_type


def _desktop_generate(root: Path, out_path: Path) -> int:
    """Runs in a child process with cwd=root; imports desktop OAS routers."""
    import asyncio

    sys.path.insert(0, str(OAS_REPO))
    from module.server import log_service, log_stats
    from module import log_income
    log_service.LOG_ROOT = (root / 'log').resolve()
    log_service.ERROR_LOG_ROOT = (root / 'log' / 'error').resolve()
    log_stats.LOG_ROOT = (root / 'log').resolve()
    log_income.INCOME_LOG_DIR = (root / 'log').resolve()
    log_income.INCOME_STORE_DIR = (root / 'log' / 'income').resolve()

    from fastapi import FastAPI
    from module.server.script_router import script_app
    from module.server.stats_router import stats_app
    from module.server.log_router import log_app
    from module.server.income_router import income_app

    # module/logger.py chdir()s to the OAS repo root at import time; move back to
    # the seeded runtime root so ConfigManager / Config read the same files the
    # Android side reads.
    os.chdir(str(root))

    app = FastAPI()
    app.include_router(script_app)
    app.include_router(stats_app)
    app.include_router(log_app)
    app.include_router(income_app)

    today = golden_seed.today_text()
    recorded: dict[str, dict] = {}
    cases_out = []
    for case in golden_seed.golden_cases():
        query = golden_seed.resolve_query(case.get('query'), recorded, today)
        status, raw, content_type = asyncio.run(
            _asgi_call(app, case['method'], case['path'], query))
        text = raw.decode('utf-8', 'replace') if raw else ''
        if case['path'] in ('/config/export', '/config/task/export') and status < 400:
            # Desktop returns a JSON *text* Response (attachment); the Binder
            # contract carries the same text as a string, so compare it verbatim.
            body = text
        else:
            try:
                parsed = json.loads(text) if raw else None
            except json.JSONDecodeError:
                parsed = text
            if status >= 400 and isinstance(parsed, dict) and 'detail' in parsed:
                body = parsed['detail']
            else:
                body = parsed
        body = golden_seed.normalize(body, today)
        record = {
            'name': case['name'],
            'method': case['method'],
            'path': case['path'],
            'query': case.get('query') or {},
            'status': status,
            'body': body,
        }
        cases_out.append(record)
        recorded[case['name']] = {'status': status, 'body': body}

    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps({
        'meta': {
            'oas_repo': str(OAS_REPO),
            'generated_by': 'tools/golden_diff.py --update',
            'notes': 'Volatile values are normalized to {{today}} / {{modified_time}}.',
        },
        'cases': cases_out,
    }, ensure_ascii=False, indent=2), encoding='utf-8')
    return 0


# --------------------------------------------------------------------- android side
def _first_difference(expected, actual, path: str = '$') -> str | None:
    if type(expected) is not type(actual):
        # int/float equivalence for JSON numbers (0 vs 0.0)
        if isinstance(expected, (int, float)) and isinstance(actual, (int, float)) \
                and not isinstance(expected, bool) and not isinstance(actual, bool):
            if float(expected) == float(actual):
                return None
        return f'{path}: type {type(expected).__name__} != {type(actual).__name__} ({expected!r} != {actual!r})'
    if isinstance(expected, dict):
        expected_keys = set(expected)
        actual_keys = set(actual)
        if expected_keys != actual_keys:
            missing = sorted(expected_keys - actual_keys)
            extra = sorted(actual_keys - expected_keys)
            return f'{path}: keys missing={missing} extra={extra}'
        for key in expected:
            diff = _first_difference(expected[key], actual[key], f'{path}.{key}')
            if diff:
                return diff
        return None
    if isinstance(expected, list):
        if len(expected) != len(actual):
            return f'{path}: length {len(expected)} != {len(actual)}'
        for index, (left, right) in enumerate(zip(expected, actual)):
            diff = _first_difference(left, right, f'{path}[{index}]')
            if diff:
                return diff
        return None
    if expected != actual:
        return f'{path}: {expected!r} != {actual!r}'
    return None


def _update_fixture() -> int:
    root = Path(tempfile.mkdtemp(prefix='oasa-golden-gen-'))
    try:
        golden_seed.seed_files(root)
        golden_seed.seed_android_config(root)
        env = dict(os.environ)
        env['PYTHONPATH'] = str(TOOLS_DIR) + os.pathsep + env.get('PYTHONPATH', '')
        result = subprocess.run(
            [sys.executable, str(Path(__file__).resolve()), '--desktop-generate',
             str(root), str(FIXTURE_PATH)],
            cwd=str(root), env=env, capture_output=True, text=True, encoding='utf-8', errors='replace')
        if result.returncode != 0:
            sys.stderr.write(result.stdout)
            sys.stderr.write(result.stderr)
            return result.returncode or 1
        print(f'golden fixture updated: {FIXTURE_PATH}')
        return 0
    finally:
        shutil.rmtree(root, ignore_errors=True)


def _diff_against_fixture() -> int:
    if not FIXTURE_PATH.is_file():
        print(f'missing fixture {FIXTURE_PATH}; run with --update first')
        return 2
    fixture = json.loads(FIXTURE_PATH.read_text(encoding='utf-8'))
    cases = fixture.get('cases') or []
    root = Path(tempfile.mkdtemp(prefix='oasa-golden-diff-'))
    try:
        golden_seed.seed_files(root)
        engine = golden_seed.seed_android_config(root)
        today = golden_seed.today_text()
        recorded = {case['name']: case for case in cases}
        failed = []
        for case in cases:
            query = golden_seed.resolve_query(case.get('query'), recorded, today)
            request = {'method': case['method'], 'path': case['path']}
            if query:
                request['query'] = {key: str(value) for key, value in query.items()}
            reply = json.loads(engine.oas_call(json.dumps(request, ensure_ascii=False)))
            if reply.get('ok'):
                status = reply.get('status', 200)
                body = reply.get('body')
            else:
                status = reply.get('status', 500)
                body = reply.get('detail')
            body = golden_seed.normalize(body, today)
            if status != case['status']:
                failed.append((case['name'], f'status {case["status"]} != {status}'))
                continue
            diff = _first_difference(case['body'], body)
            if diff:
                failed.append((case['name'], diff))
        if failed:
            print(f'GOLDEN DIFF FAILED: {len(failed)}/{len(cases)} cases differ')
            for name, diff in failed:
                print(f'  DIFF {name}: {diff[:400]}')
            return 1
        print(f'GOLDEN DIFF PASSED: {len(cases)} cases match desktop OAS fixtures')
        for case in cases:
            print('  OK', case['name'])
        return 0
    finally:
        shutil.rmtree(root, ignore_errors=True)


def main(argv: list[str]) -> int:
    if len(argv) >= 2 and argv[1] == '--desktop-generate':
        root = Path(argv[2]).resolve()
        out_path = Path(argv[3]).resolve()
        return _desktop_generate(root, out_path)
    if '--update' in argv[1:]:
        return _update_fixture()
    return _diff_against_fixture()


if __name__ == '__main__':
    raise SystemExit(main(sys.argv))
