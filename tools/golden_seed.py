"""Shared seeding + case list for the desktop golden fixture diff.

Both sides must see a byte-identical runtime tree:
  * tools/golden_diff.py --update   seeds it, then asks the desktop OAS FastAPI
    app (local OAS repo, same config/log files) for the golden responses;
  * tools/golden_diff.py            seeds it and compares android_oas.oas_router
    replies against tools/golden_fixtures/oas_golden.json.

Volatile values (today's date, file mtimes) are replaced by {{placeholders}}
before recording/comparing; `{{cursor:...}}` pulls a cursor from an earlier case.
"""
from __future__ import annotations

import base64
import datetime
import json
import sys
import time
import zipfile
from pathlib import Path

PROJECT = Path(__file__).resolve().parents[1]
RUNTIME_ZIP = PROJECT / 'app/src/main/assets/runtime/oas-runtime.zip'
FIXTURE_PATH = PROJECT / 'tools/golden_fixtures/oas_golden.json'
ERROR_DIR_NAME = 'android_1700000000000'
ERROR_DIR_TIMESTAMP_MS = 1700000000000
LOG_LINE_COUNT = 30


def today_text() -> str:
    return time.strftime('%Y-%m-%d')


def yesterday_text() -> str:
    return time.strftime('%Y-%m-%d', time.localtime(time.time() - 86400))


class FakeHost:
    def gamePackage(self): return 'com.netease.onmyoji.na'
    def log(self, text): pass
    def notifyStateChanged(self): pass
    def publishState(self, json_text): pass
    def isRunning(self): return False
    def isPrimaryMode(self): return False
    def requireBridge(self): raise RuntimeError('no device bridge in golden diff')


def seed_files(root: Path) -> None:
    """Extracts the bundled runtime and writes deterministic logs/configs."""
    with zipfile.ZipFile(RUNTIME_ZIP) as archive:
        archive.extractall(root)
    # TaskEngine.ensureLocked writes the asset manifest next to the unpacked tree.
    (root / 'runtime-manifest.json').write_bytes(
        (PROJECT / 'app/src/main/assets/runtime/manifest.json').read_bytes())
    (root / 'config').mkdir(exist_ok=True)
    (root / 'log').mkdir(exist_ok=True)
    (root / 'log' / 'error').mkdir(parents=True, exist_ok=True)

    today = today_text()
    lines = [f'{today} 01:00:{index:02d}.000 | INFO | golden line {index}'
             for index in range(1, LOG_LINE_COUNT + 1)]
    (root / 'log' / f'{today}_android.txt').write_text('\n'.join(lines) + '\n', encoding='utf-8')
    yesterday = yesterday_text()
    (root / 'log' / f'{yesterday}_android.txt').write_text(
        f'{yesterday} 23:59:59.000 | INFO | old day line\n', encoding='utf-8')

    error_dir = root / 'log' / 'error' / ERROR_DIR_NAME
    error_dir.mkdir(parents=True, exist_ok=True)
    (error_dir / 'log.txt').write_text('golden boom\n', encoding='utf-8')
    (error_dir / 'shot.png').write_bytes(b'\x89PNG\r\n\x1a\nfakepng')

    # Income (asset) snapshots: fixed dates so the fixture never depends on today.
    income_fields = (
        'gold', 'jade', 'ap', 'soul_jade', 'mystery_amulet', 'present_amulet',
        'gold_ofuda', 'ofuda', 'sca_orochi_scales', 'sca_reverse_scale',
        'sca_demon_souls', 'sca_picture_book', 'spirit_key', 'obsession_ticket',
        'sakura_mochi', 'hyakki_ticket',
    )
    income_dir = root / 'log' / 'income'
    income_dir.mkdir(parents=True, exist_ok=True)
    store_lines = []
    # Fixed dates + one day with two snapshots (same-day baseline), so the fixture
    # never depends on today and covers same-day deltas.
    snapshots = (
        ('2026-01-04', '2026-01-04 08:00:00', 0),
        ('2026-01-05', '2026-01-05 12:00:00', 1),
        ('2026-01-06', '2026-01-06 09:00:00', 2),
        ('2026-01-06', '2026-01-06 18:30:00', 3),
    )
    for day, dt, offset in snapshots:
        values = {field: 100 + index + offset for index, field in enumerate(income_fields)}
        store_lines.append(json.dumps(
            {'date': day, 'dt': dt, 'values': values},
            ensure_ascii=False, sort_keys=True))
    (income_dir / 'android.jsonl').write_text('\n'.join(store_lines) + '\n', encoding='utf-8')


def seed_android_config(root: Path):
    """Seeds config/android.json + config/template.json through the Android engine.

    Returns the initialized android_oas.bootstrap module so the caller can reuse it.
    """
    sys.path.insert(0, str(PROJECT / 'app/src/main/python'))
    import android_oas.bootstrap as engine
    engine.initialize(str(root), FakeHost())
    engine._load_config('android')
    engine._load_config('template')
    return engine


def golden_cases() -> list[dict]:
    return [
        {'name': 'script_menu', 'method': 'GET', 'path': '/script_menu'},
        {'name': 'config_list', 'method': 'GET', 'path': '/config_list'},
        {'name': 'config_new_name', 'method': 'GET', 'path': '/config_new_name'},
        {'name': 'config_all', 'method': 'GET', 'path': '/config_all'},
        {'name': 'config_export_android', 'method': 'GET', 'path': '/config/export',
         'query': {'name': 'android'}},
        {'name': 'task_export_orochi', 'method': 'GET', 'path': '/config/task/export',
         'query': {'config_name': 'android', 'task_name': 'Orochi'}},
        {'name': 'task_copy_json_orochi', 'method': 'GET', 'path': '/config/task/copy-json',
         'query': {'config_name': 'android', 'task_name': 'Orochi'}},
        {'name': 'args_orochi', 'method': 'GET', 'path': '/android/Orochi/args'},
        {'name': 'args_activity', 'method': 'GET', 'path': '/android/ActivityShikigami/args'},
        {'name': 'args_script', 'method': 'GET', 'path': '/android/Script/args'},
        {'name': 'logs_window', 'method': 'GET', 'path': '/logs/android',
         'query': {'limit_lines': '10'}},
        {'name': 'logs_window_older', 'method': 'GET', 'path': '/logs/android',
         'query': {'limit_lines': '10', 'cursor': '{{cursor:logs_window.older_cursor}}'}},
        {'name': 'logs_errors', 'method': 'GET', 'path': '/logs/errors',
         'query': {'limit': '10'}},
        {'name': 'logs_error_detail', 'method': 'GET',
         'path': f'/logs/errors/{ERROR_DIR_NAME}'},
        {'name': 'stats_dates', 'method': 'GET', 'path': '/stats/android/dates'},
        {'name': 'stats_day', 'method': 'GET', 'path': '/stats/android',
         'query': {'date': '{{today}}'}},
        {'name': 'error_logs_bad_limit', 'method': 'GET', 'path': '/logs/android',
         'query': {'limit_lines': '0'}, 'status': 422},
        {'name': 'error_stats_bad_date', 'method': 'GET', 'path': '/stats/android',
         'query': {'date': '2026/01/01'}, 'status': 422},
        {'name': 'error_export_missing', 'method': 'GET', 'path': '/config/export',
         'query': {'name': 'missing'}, 'status': 404},
        {'name': 'income_dates', 'method': 'GET', 'path': '/income/android/dates'},
        {'name': 'income_day', 'method': 'GET', 'path': '/income/android',
         'query': {'date': '2026-01-06'}},
        {'name': 'income_day_cross_day', 'method': 'GET', 'path': '/income/android',
         'query': {'date': '2026-01-05'}},
        {'name': 'income_day_first', 'method': 'GET', 'path': '/income/android',
         'query': {'date': '2026-01-04'}},
        {'name': 'income_history', 'method': 'GET', 'path': '/income/android/history',
         'query': {'days': '7', 'end': '2026-01-06'}},
        {'name': 'income_delete_day', 'method': 'DELETE', 'path': '/income/android/2026-01-05'},
        {'name': 'income_delete_missing', 'method': 'DELETE', 'path': '/income/android/2026-01-05',
         'status': 404},
        {'name': 'income_delete_records', 'method': 'DELETE', 'path': '/income/android',
         'query': {'dates': '2026-01-06'}},
        {'name': 'income_delete_all', 'method': 'DELETE', 'path': '/income/android'},
        {'name': 'error_income_bad_date', 'method': 'GET', 'path': '/income/android',
         'query': {'date': '2026/01/01'}, 'status': 422},
        {'name': 'error_income_missing_date', 'method': 'GET', 'path': '/income/android',
         'status': 422},
        {'name': 'error_income_bad_days', 'method': 'GET', 'path': '/income/android/history',
         'query': {'days': '0'}, 'status': 422},
    ]


def _replace_dates(text: str, today: str, yesterday: str) -> str:
    return text.replace(today, '{{today}}').replace(yesterday, '{{yesterday}}')


def _normalize_cursor(text: str, today: str, yesterday: str) -> str:
    """Log cursors are urlsafe-base64 JSON carrying the log file name (with its date).

    Normalize the date *inside* the payload so a fixture recorded on one day still
    matches on the next day; re-encode the modified bytes verbatim (no re-dump) to
    keep the exact separators the backend used.
    """
    if not text or len(text) < 16 or not text.replace('-', '').replace('_', '').isalnum():
        return text
    try:
        raw = base64.urlsafe_b64decode(text + '=' * (-len(text) % 4))
        decoded = raw.decode('utf-8')
        payload = json.loads(decoded)
    except Exception:
        return text
    if not isinstance(payload, dict) or 'file_name' not in payload:
        return text
    updated = _replace_dates(decoded, today, yesterday)
    if updated == decoded:
        return text
    return base64.urlsafe_b64encode(updated.encode('utf-8')).decode('ascii').rstrip('=')


def normalize(value, today: str):
    yesterday = (datetime.date.fromisoformat(today) - datetime.timedelta(days=1)).isoformat()
    if isinstance(value, dict):
        out = {}
        for key, item in value.items():
            if key == 'modified_time':
                out[key] = '{{modified_time}}'
            elif key == 'url' and isinstance(item, str) and item.startswith('https://errors.pydantic.dev'):
                continue  # pydantic docs link depends on the installed pydantic version
            else:
                out[key] = normalize(item, today)
        return out
    if isinstance(value, list):
        return [normalize(item, today) for item in value]
    if isinstance(value, str):
        return _normalize_cursor(_replace_dates(value, today, yesterday), today, yesterday)
    return value


def _denormalize_cursor(text: str, today: str, yesterday: str) -> str:
    """Inverse of _normalize_cursor: put the real dates back before replaying a query."""
    if not text or '{{' not in text:
        return text
    try:
        raw = base64.urlsafe_b64decode(text + '=' * (-len(text) % 4))
        decoded = raw.decode('utf-8')
    except Exception:
        return text
    restored = decoded.replace('{{today}}', today).replace('{{yesterday}}', yesterday)
    if restored == decoded:
        return text
    return base64.urlsafe_b64encode(restored.encode('utf-8')).decode('ascii').rstrip('=')


def resolve_query(query: dict | None, recorded: dict, today: str) -> dict:
    """Expands {{today}} and {{cursor:<case>.<field>}} against recorded cases."""
    yesterday = (datetime.date.fromisoformat(today) - datetime.timedelta(days=1)).isoformat()
    resolved = {}
    for key, value in (query or {}).items():
        if value == '{{today}}':
            resolved[key] = today
        elif isinstance(value, str) and value.startswith('{{cursor:'):
            case_name, _, field = value[len('{{cursor:'):-2].partition('.')
            case_body = recorded.get(case_name, {}).get('body') or {}
            cursor = case_body
            for part in field.split('.'):
                cursor = cursor.get(part) if isinstance(cursor, dict) else None
            if not cursor:
                raise RuntimeError(f'cannot resolve {value}: missing {case_name}.{field}')
            resolved[key] = _denormalize_cursor(cursor, today, yesterday)
        else:
            resolved[key] = value
    return resolved
