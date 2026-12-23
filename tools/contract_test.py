"""Contract tests for android_oas.oas_router (Step 1 acceptance).

Run with the embedded OAS Python (it already has pydantic/rich/numpy):

    D:/PythonProgram/OnmyojiAutoScript/toolkit/python.exe tools/contract_test.py

The script extracts app/src/main/assets/runtime/oas-runtime.zip into a temp
directory, seeds a template/android config from the local OAS repo, initialises
bootstrap with a fake host and exercises every route implemented in
android_oas/oas_router.py.
"""
from __future__ import annotations

import base64
import json
import os
import shutil
import sys
import tempfile
import time
import zipfile
from pathlib import Path

PROJECT = Path(__file__).resolve().parents[1]
OAS_REPO = Path(r'D:/PythonProgram/OnmyojiAutoScript')
RUNTIME_ZIP = PROJECT / 'app/src/main/assets/runtime/oas-runtime.zip'


class FakeHost:
    def gamePackage(self): return 'com.netease.onmyoji.na'
    def log(self, text): pass
    def notifyStateChanged(self): pass
    def publishState(self, json_text): pass
    def isRunning(self): return True
    def isPrimaryMode(self): return False
    def requireBridge(self): raise RuntimeError('no device bridge in contract tests')


def call(engine, method, path, query=None, body=None):
    request = {'method': method, 'path': path}
    if query is not None: request['query'] = query
    if body is not None: request['body'] = body
    reply = json.loads(engine.oas_call(json.dumps(request, ensure_ascii=False)))
    return reply


def ok(engine, method, path, query=None, body=None):
    reply = call(engine, method, path, query, body)
    assert reply.get('ok') is True, f'{method} {path} failed: {reply}'
    return reply['body']


def fail(engine, method, path, status, query=None, body=None):
    reply = call(engine, method, path, query, body)
    assert reply.get('ok') is False and reply.get('status') == status, \
        f'{method} {path} expected {status}, got {reply}'
    return reply.get('detail')


def main() -> int:
    root = Path(tempfile.mkdtemp(prefix='oasa-contract-'))
    try:
        with zipfile.ZipFile(RUNTIME_ZIP) as archive:
            archive.extractall(root)
        # TaskEngine.ensureLocked writes the asset manifest next to the unpacked tree;
        # mirror it so routes that read runtime-manifest.json (catalog/dashboard) work.
        shutil.copyfile(PROJECT / 'app/src/main/assets/runtime/manifest.json',
                        root / 'runtime-manifest.json')
        (root / 'config').mkdir(exist_ok=True)
        (root / 'log').mkdir(exist_ok=True)

        sys.path.insert(0, str(PROJECT / 'app/src/main/python'))
        os.chdir(root)
        import android_oas.bootstrap as engine
        engine.initialize(str(root), FakeHost())
        # Fresh install: config/ is empty, yet the UI's default preset is "android".
        # schedule_view must materialize config/android.json instead of failing.
        assert not (root / 'config/android.json').is_file()
        fresh_view = json.loads(engine.schedule_view('android'))
        assert set(fresh_view) == {'running', 'pending', 'waiting'}, fresh_view
        assert (root / 'config/android.json').is_file()
        # An arbitrary missing preset is still rejected.
        try:
            engine.config('does-not-exist')
            raise AssertionError('missing preset should raise')
        except ValueError as error:
            assert '预设不存在' in str(error), error
        engine._load_config('template')

        passed = ['fresh default preset materialized']

        # ---- script_menu / config_list / config_new_name / config_all
        menu = ok(engine, 'GET', '/script_menu')
        assert isinstance(menu, dict) and 'Script' in menu and 'TaskList' not in menu, menu.keys()
        passed.append('GET /script_menu')
        assert ok(engine, 'GET', '/config_list') == ['android']
        passed.append('GET /config_list')
        assert ok(engine, 'GET', '/config_new_name') == 'oas1'
        passed.append('GET /config_new_name')
        assert ok(engine, 'GET', '/config_all') == ['template', 'android']
        passed.append('GET /config_all')

        # ---- config_copy + copy duplicate + missing template
        copied = ok(engine, 'POST', '/config_copy', query={'file': 'oas1', 'template': 'template'})
        assert 'oas1' in copied and 'android' in copied, copied
        assert (root / 'config/oas1.json').is_file()
        assert ok(engine, 'GET', '/config_new_name') == 'oas2'
        ok(engine, 'POST', '/config_copy', query={'file': 'oas1', 'template': 'template'})  # idempotent
        passed.append('POST /config_copy')

        # ---- config export redacts secrets, config import + errors
        exported_text = ok(engine, 'GET', '/config/export', query={'name': 'android'})
        exported = json.loads(exported_text)
        assert exported.get('script', {}).get('device', {}).get('serial') == 'XXX', exported.get('script', {}).get('device')
        passed.append('GET /config/export (redaction)')
        imported = ok(engine, 'POST', '/config/import', body={'name': 'imp1', 'file_text': exported_text})
        assert imported == {'name': 'imp1', 'file': 'imp1.json'}, imported
        detail = fail(engine, 'POST', '/config/import', 409, body={'name': 'imp1', 'file_text': exported_text})
        assert 'already exists' in str(detail).lower(), detail
        detail = fail(engine, 'POST', '/config/import', 400, body={'name': 'bad1', 'file_text': '{not json'})
        assert 'parse failed' in str(detail).lower(), detail
        fail(engine, 'GET', '/config/export', 404, query={'name': 'missing'})
        passed.append('POST /config/import + error shapes')

        # ---- rename / delete
        assert ok(engine, 'PUT', '/config', query={'old_name': 'oas1', 'new_name': 'oas1r'}) is True
        assert (root / 'config/oas1r.json').is_file() and not (root / 'config/oas1.json').exists()
        assert json.loads((root / 'config/oas1r.json').read_text(encoding='utf-8'))['config_name'] == 'oas1r'
        assert ok(engine, 'PUT', '/config', query={'old_name': 'oas1r', 'new_name': 'oas1r'}) is False
        fail(engine, 'PUT', '/config', 400, query={'old_name': 'oas1r', 'new_name': 'android'})
        assert ok(engine, 'DELETE', '/config', query={'name': 'oas1r'}) is True
        fail(engine, 'DELETE', '/config', 400, query={'name': 'template'})
        fail(engine, 'DELETE', '/config', 400, query={'name': 'missing'})
        passed.append('PUT/DELETE /config')

        # ---- task export / copy-json / import
        task_export = ok(engine, 'GET', '/config/task/export', query={'config_name': 'android', 'task_name': 'Orochi'})
        task_payload = json.loads(task_export)
        assert isinstance(task_payload, dict) and len(task_payload) == 1, list(task_payload)
        task_key = next(iter(task_payload))
        copied_json = ok(engine, 'GET', '/config/task/copy-json', query={'config_name': 'android', 'task_name': 'Orochi'})
        assert isinstance(copied_json, dict) and task_key in copied_json
        passed.append('GET /config/task/export + copy-json')
        imported_task = ok(engine, 'POST', '/config/task/import',
                           body={'config_name': 'imp1', 'task_name': 'Orochi', 'json_text': task_export})
        assert imported_task['config_name'] == 'imp1' and imported_task['task_name'] == task_key and imported_task['updated'] is True, imported_task
        fail(engine, 'POST', '/config/task/import', 400,
             body={'config_name': 'imp1', 'task_name': 'Orochi', 'json_text': '{}'})
        fail(engine, 'GET', '/config/task/export', 400,
             query={'config_name': 'android', 'task_name': 'NotATask'})
        fail(engine, 'GET', '/config/task/export', 404,
             query={'config_name': 'missing', 'task_name': 'Orochi'})
        passed.append('POST /config/task/import + errors')

        # ---- task copy / group copy
        assert ok(engine, 'PUT', '/config/task/copy',
                  query={'task_name': 'Orochi', 'dest_config_name': 'imp1', 'source_config_name': 'android'}) is True
        assert ok(engine, 'PUT', '/config/task/copy',
                  query={'task_name': 'Orochi', 'dest_config_name': 'missing', 'source_config_name': 'android'}) is False
        passed.append('PUT /config/task/copy')

        # ---- args GET shape
        args = ok(engine, 'GET', '/android/Orochi/args')
        assert isinstance(args, dict) and 'scheduler' in args, list(args)
        scheduler = {item['name']: item for item in args['scheduler']}
        assert scheduler['enable']['type'] == 'boolean'
        assert scheduler['next_run']['type'] == 'date_time'
        assert 'value' in scheduler['next_run'] and 'default' in scheduler['next_run']
        assert 'desktop' not in args
        passed.append('GET /{script}/{task}/args')

        # ---- per-field PUT value (scheduler + normal + errors)
        assert ok(engine, 'PUT', '/android/Orochi/scheduler/enable/value',
                  query={'types': 'boolean', 'value': 'true'}) is True
        args2 = ok(engine, 'GET', '/android/Orochi/args')
        assert {i['name']: i for i in args2['scheduler']}['enable']['value'] is True
        fail(engine, 'PUT', '/android/Orochi/scheduler/enable/value', 400,
             query={'types': 'integer', 'value': 'abc'})
        # normal arg round-trip: pick the first boolean field of the first non-scheduler group
        group_name, field = next((g, f) for g, items in args.items() if g != 'scheduler'
                                 for f in items if f.get('type') == 'boolean')
        old_value = field['value']
        assert ok(engine, 'PUT', f'/android/Orochi/{group_name}/{field["name"]}/value',
                  query={'types': 'boolean', 'value': 'false' if old_value else 'true'}) is True
        args3 = ok(engine, 'GET', '/android/Orochi/args')
        new_value = next(i for i in args3[group_name] if i['name'] == field['name'])['value']
        assert new_value is (not old_value), (group_name, field['name'], old_value, new_value)
        passed.append('PUT /{script}/{task}/{group}/{arg}/value')

        # ---- per-field PUT value: every argument type the UI renders
        def put_value(path, types, value):
            return ok(engine, 'PUT', path, query={'types': types, 'value': value})

        assert put_value('/android/Orochi/scheduler/next_run/value', 'date_time',
                         '2030-02-03 04:05:06') is True
        assert put_value('/android/Orochi/orochi_config/layer/value', 'enum', '悲鸣') is True
        assert put_value('/android/Orochi/orochi_config/limit_time/value', 'time', '00:40:00') is True
        assert put_value('/android/Orochi/scheduler/success_interval/value', 'time_delta',
                         '01 02:30:00') is True
        assert put_value('/android/Orochi/general_battle_config/preset_group/value', 'integer', '2') is True
        assert put_value('/android/ActivityShikigami/general_config/task_sequence/value',
                         'multi_enum', json.dumps(['爬塔', '探索'], ensure_ascii=False)) is True
        typed = ok(engine, 'GET', '/android/Orochi/args')
        flat = {(g, i['name']): i['value'] for g, items in typed.items() for i in items}
        assert flat[('scheduler', 'next_run')] == '2030-02-03 04:05:06'
        assert flat[('orochi_config', 'layer')] == '悲鸣'
        assert flat[('orochi_config', 'limit_time')] == '00:40:00'
        assert flat[('scheduler', 'success_interval')] == '01 02:30:00'
        assert flat[('general_battle_config', 'preset_group')] == 2
        multi = ok(engine, 'GET', '/android/ActivityShikigami/args')
        assert next(i for i in multi['general_config'] if i['name'] == 'task_sequence')['value'] == ['爬塔', '探索']
        fail(engine, 'PUT', '/android/Orochi/scheduler/next_run/value', 400,
             query={'types': 'date_time', 'value': '2030/02/03'})
        passed.append('PUT value types (date_time/enum/time/time_delta/integer/multi_enum)')

        # ---- task scheduling ops used by the task page (enable / quick-run / quick-wait)
        assert put_value('/android/Orochi/scheduler/enable/value', 'boolean', 'true') is True
        assert put_value('/android/Orochi/scheduler/enable/value', 'boolean', 'false') is True
        sched = ok(engine, 'GET', '/android/Orochi/args')['scheduler']
        assert {i['name']: i['value'] for i in sched}['enable'] is False
        yesterday = time.strftime('%Y-%m-%d %H:%M:%S', time.localtime(time.time() - 86400))
        assert put_value('/android/Orochi/scheduler/next_run/value', 'date_time', yesterday) is True
        sched = ok(engine, 'GET', '/android/Orochi/args')['scheduler']
        assert {i['name']: i['value'] for i in sched}['next_run'] == yesterday
        # quick-wait: PUT /{script}/{task}/sync_next_run?target_dt= (empty -> task_delay)
        assert ok(engine, 'PUT', '/android/Orochi/sync_next_run', query={'target_dt': ''}) is True
        sched = ok(engine, 'GET', '/android/Orochi/args')['scheduler']
        assert {i['name']: i['value'] for i in sched}['next_run'] != yesterday
        passed.append('task scheduling (enable / quick run / quick wait)')

        # ---- sync_next_run (task_delay applies server_update rules, so assert change only)
        before_next = {i['name']: i for i in args3['scheduler']}['next_run']['value']
        target = '2030-01-02 03:04:05'
        assert ok(engine, 'PUT', '/android/Orochi/sync_next_run', query={'target_dt': target}) is True
        args4 = ok(engine, 'GET', '/android/Orochi/args')
        after_next = {i['name']: i for i in args4['scheduler']}['next_run']['value']
        assert after_next and after_next != before_next, (before_next, after_next)
        fail(engine, 'PUT', '/android/Orochi/sync_next_run', 422, query={'target_dt': 'not-a-date'})
        passed.append('PUT /{script}/{task}/sync_next_run')

        # ---- local read adapters feeding the OASX task page model
        catalog = json.loads(engine.task_catalog())
        by_id = {item['id']: item for item in catalog}
        assert by_id['Orochi']['runnable'] is True and by_id['Orochi']['hasScheduler'] is True
        assert by_id['Orochi']['groupId'] != '' and by_id['Orochi']['groupLabel'] != ''
        assert by_id['Script']['runnable'] is False and by_id['Script']['hasScheduler'] is False
        view = json.loads(engine.schedule_view('android'))
        assert set(view) == {'running', 'pending', 'waiting'}, view.keys()
        assert view['running'] == {}, view
        names = [item['name'] for item in view['pending'] + view['waiting']]
        assert 'Orochi' not in names, names  # disabled above
        assert put_value('/android/Orochi/scheduler/enable/value', 'boolean', 'true') is True
        view = json.loads(engine.schedule_view('android'))
        queued = {item['name']: item['next_run'] for item in view['pending'] + view['waiting']}
        assert 'Orochi' in queued and queued['Orochi'], view
        assert put_value('/android/Orochi/scheduler/enable/value', 'boolean', 'false') is True
        presets = json.loads(engine.list_presets('android'))
        by_preset = {item['name']: item for item in presets}
        assert by_preset['android']['active'] is True and by_preset['imp1']['active'] is False
        assert set(by_preset['android']['preview']) == {'type', 'id', 'title', 'time'}
        passed.append('local task_catalog / schedule_view / list_presets')

        # ---- logs window + cursor + error logs
        today = time.strftime('%Y-%m-%d')
        log_file = root / 'log' / f'{today}_android.txt'
        log_file.write_text('\n'.join(f'{today} 01:00:{i:02d}.000 | INFO | line {i}' for i in range(1, 31)) + '\n',
                            encoding='utf-8')
        window = ok(engine, 'GET', '/logs/android', query={'limit_lines': '10'})
        assert window['script_name'] == 'android' and len(window['lines']) == 10
        assert window['lines'][-1]['line_no'] == 30 and window['lines'][0]['line_no'] == 21
        assert window['has_older'] is True and window['older_cursor']
        older = ok(engine, 'GET', '/logs/android', query={'limit_lines': '10', 'cursor': window['older_cursor']})
        assert older['lines'][-1]['line_no'] == 20
        fail(engine, 'GET', '/logs/android', 422, query={'limit_lines': '0'})
        passed.append('GET /logs/{script} (cursor window)')

        # ---- logs stream poll (Binder form of GET /logs/{script}/stream SSE)
        poll0 = ok(engine, 'GET', '/logs/android/stream')
        assert poll0['events'][0]['event'] == 'ready' and poll0['cursor'], poll0
        assert not any(e['event'] == 'append' for e in poll0['events'])
        with log_file.open('a', encoding='utf-8') as handle:
            handle.write(f'{today} 01:01:00.000 | INFO | live tail line\n')
        poll1 = ok(engine, 'GET', '/logs/android/stream', query={'cursor': poll0['cursor']})
        appends = [e for e in poll1['events'] if e['event'] == 'append']
        assert len(appends) == 1, poll1
        assert appends[0]['data']['lines'][0]['text'].endswith('live tail line')
        assert poll1['cursor'] == appends[0]['data']['next_cursor']
        poll2 = ok(engine, 'GET', '/logs/android/stream', query={'cursor': poll1['cursor']})
        assert not any(e['event'] == 'append' for e in poll2['events'])
        bad_cursor = ok(engine, 'GET', '/logs/android/stream', query={'cursor': 'not-a-cursor'})
        assert bad_cursor['events'][0]['event'] == 'error'
        passed.append('GET /logs/{script}/stream (poll events)')

        err_dir = root / 'log' / 'error' / f'android_{int(time.time() * 1000)}'
        err_dir.mkdir(parents=True)
        (err_dir / 'log.txt').write_text('boom\n', encoding='utf-8')
        (err_dir / 'shot.png').write_bytes(b'\x89PNG\r\n\x1a\nfakepng')
        err_list = ok(engine, 'GET', '/logs/errors', query={'limit': '10'})
        assert err_list['items'] and err_list['items'][0]['id'] == err_dir.name, err_list
        detail = ok(engine, 'GET', f'/logs/errors/{err_dir.name}')
        assert detail['id'] == err_dir.name and detail['log']['content'].strip() == 'boom' and len(detail['images']) == 1, detail
        image_b64 = ok(engine, 'GET', f'/logs/errors/{err_dir.name}/images/shot.png')
        assert base64.b64decode(image_b64).startswith(b'\x89PNG')
        fail(engine, 'GET', '/logs/errors/missing', 404)
        passed.append('GET /logs/errors*')

        # ---- error log meta (Android extension route: meta.json task label + summary)
        (err_dir / 'meta.json').write_text(json.dumps({
            'id': err_dir.name, 'timestampMs': 0, 'timeText': '12-17 10:00:00',
            'config': 'android', 'task': 'Orochi', 'taskLabel': 'Orochi',
            'summary': '画面卡死', 'errorType': 'GameStuckError', 'message': '',
            'finishedAt': '2026-12-17T10:00:00', 'imageCount': 1,
        }, ensure_ascii=False), encoding='utf-8')
        meta_list = ok(engine, 'GET', '/android/logs/errors/meta')
        meta_item = meta_list['items'].get(err_dir.name)
        assert meta_item and meta_item['task'] == 'Orochi', meta_list
        assert meta_item['taskLabel'] == engine.task_label('Orochi') and meta_item['taskLabel'] != 'Orochi', meta_item
        assert meta_item['summary'] == '画面卡死' and meta_item['config'] == 'android', meta_item
        assert meta_item['imageCount'] == 1 and meta_item['errorType'] == 'GameStuckError', meta_item
        # A directory without meta.json is simply absent from the meta map.
        no_meta_dir = root / 'log' / 'error' / f'android_{int(time.time() * 1000) + 2}'
        no_meta_dir.mkdir(parents=True)
        (no_meta_dir / 'log.txt').write_text('no meta\n', encoding='utf-8')
        assert no_meta_dir.name not in ok(engine, 'GET', '/android/logs/errors/meta')['items']
        passed.append('GET /android/logs/errors/meta (android extension)')

        # ---- error log delete (Android extension routes; desktop has no delete route)
        err_dir2 = root / 'log' / 'error' / f'android_{int(time.time() * 1000) + 1}'
        err_dir2.mkdir(parents=True)
        (err_dir2 / 'log.txt').write_text('boom2\n', encoding='utf-8')
        # Chinese taskLabel written by the new runtime is preserved as-is.
        (err_dir2 / 'meta.json').write_text(json.dumps({
            'id': err_dir2.name, 'config': 'android', 'task': 'Orochi',
            'taskLabel': '八岐大蛇', 'summary': '任务异常', 'imageCount': 0,
        }, ensure_ascii=False), encoding='utf-8')
        meta2 = ok(engine, 'GET', '/android/logs/errors/meta')['items'].get(err_dir2.name)
        assert meta2 and meta2['taskLabel'] == '八岐大蛇', meta2
        remaining = ok(engine, 'DELETE', f'/logs/errors/{err_dir2.name}')
        assert all(item['id'] != err_dir2.name for item in remaining['items']), remaining
        assert not err_dir2.exists()
        fail(engine, 'DELETE', '/logs/errors/missing', 404)
        cleared = ok(engine, 'DELETE', '/logs/errors')
        assert cleared['items'] == [], cleared
        assert not err_dir.exists()
        assert ok(engine, 'GET', '/android/logs/errors/meta') == {'items': {}}
        passed.append('DELETE /logs/errors* (android extension)')

        # ---- income routes (module/server/income_router.py: /income/*)
        import datetime as _dt
        from module import log_income as _li
        _li.INCOME_LOG_DIR = root / 'log'
        _li.INCOME_STORE_DIR = root / 'log' / 'income'
        base_values = {field: 100 + index for index, field in enumerate(_li.INCOME_FIELDS)}
        _li.write_income_day('android', _dt.date(2026, 1, 4),
                             {'dt': '2026-01-04 08:00:00', 'values': base_values})
        next_values = {field: value + 1 for field, value in base_values.items()}
        _li.write_income_day('android', _dt.date(2026, 1, 5),
                             {'dt': '2026-01-05 12:00:00', 'values': next_values})
        # Same day executed twice: both snapshots are appended, the last one is the day's value.
        mid_values = {field: value + 1 for field, value in next_values.items()}
        _li.write_income_day('android', _dt.date(2026, 1, 6),
                             {'dt': '2026-01-06 09:00:00', 'values': mid_values})
        last_values = {field: value + 1 for field, value in mid_values.items()}
        _li.write_income_day('android', _dt.date(2026, 1, 6),
                             {'dt': '2026-01-06 18:30:00', 'values': last_values})

        income_dates = ok(engine, 'GET', '/income/android/dates')
        assert income_dates == {
            'script_name': 'android',
            'dates': ['2026-01-06', '2026-01-05', '2026-01-04'],
        }, income_dates
        income_day = ok(engine, 'GET', '/income/android', query={'date': '2026-01-06'})
        assert income_day['date'] == '2026-01-06', income_day
        assert income_day['collected_at'] == '2026-01-06 18:30:00', income_day
        assert income_day['baseline_date'] == '2026-01-06', income_day
        assert income_day['baseline_collected_at'] == '2026-01-06 09:00:00', income_day
        assert len(income_day['items']) == len(_li.INCOME_FIELDS)
        assert all(item['delta'] == 1 for item in income_day['items']), income_day['items'][:2]
        cross_day = ok(engine, 'GET', '/income/android', query={'date': '2026-01-05'})
        assert cross_day['baseline_date'] == '2026-01-04', cross_day
        assert cross_day['baseline_collected_at'] == '2026-01-04 08:00:00', cross_day
        first_day = ok(engine, 'GET', '/income/android', query={'date': '2026-01-04'})
        assert first_day['baseline_date'] == '' and first_day['baseline_collected_at'] == '', first_day
        assert all(item['delta'] is None for item in first_day['items']), first_day['items'][:2]
        fail(engine, 'GET', '/income/android', 422, query={'date': '2026/01/01'})
        fail(engine, 'GET', '/income/android', 422, query={})
        missing_day = fail(engine, 'GET', '/income/android', 404, query={'date': '2026-01-01'})
        assert missing_day == 'No income snapshot on 2026-01-01', missing_day
        income_history = ok(engine, 'GET', '/income/android/history', query={'days': '7', 'end': '2026-01-06'})
        assert income_history['days'] == 7 and income_history['start'] == '2025-12-31', income_history
        assert [record['date'] for record in income_history['records']] == ['2026-01-04', '2026-01-05', '2026-01-06']
        assert income_history['records'][-1]['values'] == last_values, income_history['records'][-1]
        fail(engine, 'GET', '/income/android/history', 422, query={'days': '0'})
        fail(engine, 'GET', '/income/android/history', 422, query={'end': 'bad'})
        deleted_one = ok(engine, 'DELETE', '/income/android/2026-01-05')
        assert deleted_one == {'script_name': 'android', 'deleted': ['2026-01-05'], 'remaining': 2}, deleted_one
        fail(engine, 'DELETE', '/income/android/2026-01-05', 404)
        fail(engine, 'DELETE', '/income/android/bad', 422)
        deleted_many = ok(engine, 'DELETE', '/income/android', query={'dates': '2026-01-06'})
        assert deleted_many == {'script_name': 'android', 'deleted': ['2026-01-06'], 'remaining': 1}, deleted_many
        deleted_all = ok(engine, 'DELETE', '/income/android')
        assert deleted_all == {'script_name': 'android', 'deleted': ['2026-01-04'], 'remaining': 0}, deleted_all
        assert ok(engine, 'GET', '/income/android/dates')['dates'] == []
        passed.append('income routes (/income/*)')

        # ---- stats routes
        dates = ok(engine, 'GET', '/stats/android/dates')
        assert dates['script_name'] == 'android' and today in dates['dates'], dates
        day = ok(engine, 'GET', '/stats/android', query={'date': today})
        assert day['script_name'] == 'android' and 'tasks' in day and 'total_runtime_seconds' in day
        assert 'date' not in day
        fail(engine, 'GET', '/stats/android', 422, query={'date': '2026/01/01'})
        passed.append('GET /stats/{script}*')

        # ---- stats stream poll (snapshot + update frames)
        stream0 = ok(engine, 'GET', '/stats/android/stream', query={'date': today, 'reset': '1'})
        assert stream0['events'][0]['event'] == 'snapshot'
        assert stream0['events'][0]['data']['script_name'] == 'android'
        assert 'tasks' in stream0['events'][0]['data']
        unchanged = ok(engine, 'GET', '/stats/android/stream', query={'date': today})
        assert unchanged['events'] == [], unchanged
        with log_file.open('a', encoding='utf-8') as handle:
            handle.write(f'{today} 01:02:00.000 | INFO | extra\n')
        stream1 = ok(engine, 'GET', '/stats/android/stream', query={'date': today})
        assert isinstance(stream1['events'], list)
        fail(engine, 'GET', '/stats/android/stream', 400, query={'date': '2020-01-01'})
        fail(engine, 'GET', '/stats/android/stream', 422, query={})
        passed.append('GET /stats/{script}/stream (poll events)')

        # ---- single log writer (no RichFileHandler double write) + preset gate
        import logging as _logging
        from module.logger import logger as oas_logger
        assert not any(isinstance(h, _logging.FileHandler) for h in oas_logger.handlers), oas_logger.handlers
        android_log = root / 'log' / f'{today}_android.txt'
        before_text = android_log.read_text(encoding='utf-8')
        # :config process (no preset activated): OAS config logs stay out of preset logs.
        oas_logger.info('config-process probe line')
        assert 'config-process probe line' not in android_log.read_text(encoding='utf-8')
        # :script process: set_active_config activates the preset log; one line per record.
        engine.set_active_config('android')
        oas_logger.info('script-process probe A')
        oas_logger.set_file_logger('android', do_cleanup=False)
        oas_logger.info('script-process probe B')
        after_text = android_log.read_text(encoding='utf-8')
        assert after_text.count('script-process probe A') == 1, after_text[-400:]
        assert after_text.count('script-process probe B') == 1, after_text[-400:]
        assert not any(isinstance(h, _logging.FileHandler) for h in oas_logger.handlers)
        assert oas_logger.log_file.endswith(f'{today}_android.txt'), oas_logger.log_file
        passed.append('single log writer + preset log gate')

        # ---- runner-state guard (cross-process task lock)
        engine._write_runner_state('Orochi', 'android')
        assert engine._task_is_running('android', 'Orochi') is True
        assert engine._task_is_running('android', 'EvoZone') is False
        assert engine._task_is_running('other', 'Orochi') is False
        # Notifications read the Chinese name from runner-state / task_label();
        # the schedule frame keeps the English task id (desktop contract).
        state = json.loads((root / 'state' / 'runner-state.json').read_text(encoding='utf-8'))
        assert state.get('task') == 'Orochi' and state.get('label'), state
        assert any('\u4e00' <= ch <= '\u9fff' for ch in state['label']), state
        assert engine.task_label('Orochi') == state['label']
        assert engine.task_label('NotATask') == 'NotATask'
        assert engine.task_label('') == ''
        engine._write_runner_state('', '')
        assert engine._task_is_running('android', 'Orochi') is False
        (root / 'state').mkdir(exist_ok=True)
        (root / 'state' / 'runner-state.json').write_text(json.dumps(
            {'task': 'Orochi', 'preset': 'android', 'at': time.time(), 'pid': 999999}), encoding='utf-8')
        assert engine._task_is_running('android', 'Orochi') is False  # dead pid no longer blocks
        passed.append('runner-state running guard + task label')

        # ---- result channel payload (TaskEnd carries only the task id, no English message)
        import types
        from android_oas import android_host
        class TaskEnd(Exception):
            pass
        class GameStuckError(Exception):
            pass
        class _ResultHost:
            def __init__(self): self.frames = []
            def publishState(self, text): self.frames.append(text)
            def notifyStateChanged(self): pass
        class _FakeScript:
            def run(self, command, *args, **kwargs): return command
            def save_error_log(self, *args, **kwargs): return None
            def _handle_task_exception(self, e, command): return 'original'
            def get_next_task(self): return None
        result_host = _ResultHost()
        result_module = types.SimpleNamespace(Script=_FakeScript)
        install_state = android_host.install(result_module, result_host)
        result_script = _FakeScript()
        install_state(result_script)
        assert result_script._handle_task_exception(TaskEnd('TalismanPass'), 'TalismanPass') == 'original'
        done = json.loads(result_host.frames[-1])['result']
        assert done['status'] == 'finished' and done['error'] == 'TaskEnd', done
        assert done['taskLabel'] == engine.task_label('TalismanPass') != 'TalismanPass', done
        assert done.get('message') == '', done
        result_script._handle_task_exception(GameStuckError('画面卡住'), 'Orochi')
        stuck = json.loads(result_host.frames[-1])['result']
        assert stuck['status'] == 'game_stuck' and stuck['error'] == 'GameStuckError', stuck
        assert stuck['taskLabel'] == engine.task_label('Orochi') and stuck['message'] == '画面卡住', stuck
        # GotoMain (返回庭院) is scheduler idle housekeeping: a successful run must not
        # publish a result frame, otherwise it overwrites the task's completion notice.
        frames_before = len(result_host.frames)
        assert result_script._handle_task_exception(TaskEnd('GotoMain'), 'GotoMain') == 'original'
        assert len(result_host.frames) == frames_before, result_host.frames[frames_before:]
        result_script._handle_task_exception(GameStuckError('画面卡住'), 'GotoMain')
        gm = json.loads(result_host.frames[-1])['result']
        assert gm['status'] == 'game_stuck' and gm['task'] == 'GotoMain', gm
        passed.append('result channel payload (TaskEnd message cleared, GotoMain success silent)')

        # ---- task translation coverage (runtime assets/i18n/zh-CN.json + static tables)
        labels = json.loads(engine.labels())
        menu_tasks = []
        for names in menu.values():
            for name in names if isinstance(names, list) else []:
                if isinstance(name, str):
                    menu_tasks.append(name)
        missing_keys = {}
        # OAS 会把 config 目录下的实例配置名动态注入这两个字段的 enumEnum（下拉选择），
        # 选项来自用户的配置名而不是翻译表，不能要求它们出现在 zh-CN labels 里。
        dynamic_enum_fields = {'instance', 'cooperation_script'}
        for task in dict.fromkeys(menu_tasks):
            groups = ok(engine, 'GET', f'/android/{task}/args')
            for group, items in groups.items():
                keys = [group]
                for item in items or []:
                    keys.append(item.get('name'))
                    if item.get('description'):
                        keys.append(item['description'])
                    if item.get('name') not in dynamic_enum_fields:
                        keys.extend(item.get('enumEnum') or [])
                for key in keys:
                    if not key:
                        continue
                    text = str(key)
                    if any('\u4e00' <= ch <= '\u9fff' for ch in text) or text.isdigit():
                        continue
                    if text not in labels:
                        missing_keys.setdefault(text, task)
        assert not missing_keys, f'untranslated task keys: {missing_keys}'
        passed.append('task translations (runtime zh-CN coverage)')

        # ---- unimplemented / unknown
        fail(engine, 'GET', '/android/start', 501)
        fail(engine, 'GET', '/no/such/route', 404)
        passed.append('error mapping')

        print(f'CONTRACT TESTS PASSED: {len(passed)} groups')
        for name in passed:
            print('  OK', name)
        return 0
    finally:
        shutil.rmtree(root, ignore_errors=True)


if __name__ == '__main__':
    raise SystemExit(main())
