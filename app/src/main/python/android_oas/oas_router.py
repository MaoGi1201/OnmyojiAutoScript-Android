"""Route-identical adapter for the OAS FastAPI contract on Android.

See docs/oasx-contract.md. Every route here mirrors one route in
D:/PythonProgram/oas_openapi.json and calls the original OAS implementation
(ConfigModel.script_task / script_set_arg / ConfigManager / log_service /
log_stats_service) instead of re-implementing its rules.

Transport (Binder cannot carry HTTP, so the request/response is JSON):
    request  = {"method": "GET|PUT|POST|DELETE", "path": "/...", "query": {...}, "body": ...}
    response = {"ok": true,  "status": 200, "body": <json value>}
             | {"ok": false, "status": 4xx, "detail": <str | object>}

Two transport conventions replace HTTP-only features:
  * multipart form uploads (config/task import) pass their fields in `body`:
    {"name": "...", "file_text": "..."} / {"config_name": ..., "task_name": ...,
    "json_text": ... | "file_text": ...};
  * binary image responses (logs/errors/{id}/images/{name}) return base64 text.
"""
from __future__ import annotations

import base64
import copy
import json
import re
import shutil
from datetime import datetime
from pathlib import Path
from typing import Any
from urllib.parse import unquote


class OasHttpError(Exception):
    """Mirror of fastapi.HTTPException for the local JSON transport."""

    def __init__(self, status: int, detail: Any) -> None:
        super().__init__(str(detail))
        self.status = int(status)
        self.detail = detail


def _bootstrap():
    # Imported lazily: bootstrap imports this module from oas_call().
    from android_oas import bootstrap
    return bootstrap


def _root() -> Path:
    return Path(str(_bootstrap()._root))


def _q(query: Any, key: str, default: Any = None) -> Any:
    if not isinstance(query, dict) or key not in query or query[key] is None:
        return default
    value = query[key]
    return default if value == '' and default is not None else value


def _required(query: Any, key: str) -> str:
    value = _q(query, key)
    if value is None or str(value).strip() == '':
        raise OasHttpError(422, [{'type': 'missing', 'loc': ['query', key],
                                  'msg': 'Field required', 'input': None}])
    return str(value)


def _int_query(query: Any, key: str, default: int, *, ge: int | None = None,
               le: int | None = None) -> int:
    """FastAPI Query(int, ge=, le=) validation with the same 422 error shape.

    Pydantic v2 reports out-of-range/parse failures as a loc list; the `url`
    field (docs link tied to the installed pydantic version) is omitted.
    """
    raw = _q(query, key, None)
    if raw is None:
        return default
    if isinstance(raw, int) and not isinstance(raw, bool):
        value = raw
    else:
        text = str(raw).strip()
        try:
            value = int(text)
        except (TypeError, ValueError):
            raise OasHttpError(422, [{
                'type': 'int_parsing',
                'loc': ['query', key],
                'msg': 'Input should be a valid integer, unable to parse string as an integer',
                'input': raw,
            }]) from None
    if ge is not None and value < ge:
        raise OasHttpError(422, [{
            'type': 'greater_than_equal',
            'loc': ['query', key],
            'msg': f'Input should be greater than or equal to {ge}',
            'input': raw,
            'ctx': {'ge': ge},
        }])
    if le is not None and value > le:
        raise OasHttpError(422, [{
            'type': 'less_than_equal',
            'loc': ['query', key],
            'msg': f'Input should be less than or equal to {le}',
            'input': raw,
            'ctx': {'le': le},
        }])
    return value


def _androidize_config_data(data: Any, name: str) -> dict:
    """Normalise a desktop/imported config to the device fields this build accepts.

    Mirrors bootstrap._normalize_android_device, in memory, before ConfigModel
    validation (Config() would otherwise reject desktop-only enum values).
    """
    out = copy.deepcopy(data) if isinstance(data, dict) else {}
    out['config_name'] = name
    script = out.get('script')
    if not isinstance(script, dict):
        script = out['script'] = {}
    device = script.get('device')
    if not isinstance(device, dict):
        device = script['device'] = {}
    b = _bootstrap()
    host = getattr(b, '_host', None)
    try:
        package = str(host.gamePackage()) if host is not None else ''
    except Exception:
        package = ''
    device['control_method'] = 'adb'
    device['screenshot_method'] = 'ADB'
    device['serial'] = 'android-shizuku'
    if package:
        device['package_name'] = package
    device['emulator_control'] = 'emulator'
    checkin = out.get('auto_checkin_big_god')
    if isinstance(checkin, dict) and isinstance(checkin.get('checkin_config'), dict):
        checkin['checkin_config']['manual_claim'] = True
    return out



def _config_manager_module():
    """Import module.server.config_manager with the Python 3.10 GenericAlias fix.

    `_is_model_type` does `isinstance(annotation, type) and issubclass(annotation,
    BaseModel)`; on Python 3.10 `isinstance(list[X], type)` is True and issubclass
    then raises TypeError for any config holding list[...] fields (e.g.
    ActivityShikigami). Wrap it so validation behaves like on newer Pythons.
    """
    from module.server import config_manager as cm
    if not getattr(cm.ConfigManager, '_oasa_safe_annotations', False):
        from pydantic import BaseModel

        def _is_model_type(annotation):
            try:
                return isinstance(annotation, type) and issubclass(annotation, BaseModel)
            except TypeError:
                return False

        cm.ConfigManager._is_model_type = staticmethod(_is_model_type)
        cm.ConfigManager._oasa_safe_annotations = True
    return cm

# --------------------------------------------------------------------- script_menu
def _script_menu() -> dict:
    from module.config.config_menu import ConfigMenu
    return ConfigMenu().gui_menu_list


# --------------------------------------------------------------------- config routes
def _config_names() -> list[str]:
    b = _bootstrap()
    reserved = set(getattr(b, '_RESERVED_PRESETS', {'template'}))
    names = [p.stem for p in (_root() / 'config').glob('*.json') if p.stem not in reserved]
    return sorted(names, key=lambda s: (0 if s == 'android' else 1, s.lower()))


def _config_list() -> list[str]:
    return _config_names()


def _config_new_name() -> str:
    cm = _config_manager_module()
    name = cm.ConfigManager.generate_script_name()
    existing = set(_config_names())
    if name in existing:
        # Never hand the UI a name that already exists.
        i = 1
        while f'oas{i}' in existing:
            i += 1
        name = f'oas{i}'
    return name


def _config_all() -> list[str]:
    b = _bootstrap()
    reserved = set(getattr(b, '_RESERVED_PRESETS', {'template'}))
    result: list[str] = []
    template = _root() / 'config' / 'template.json'
    if template.is_file():
        result.append('template')
    for path in sorted((_root() / 'config').glob('*.json'), key=lambda p: p.stem.lower()):
        if path.stem in reserved or path.stem == 'template':
            continue
        result.append(path.stem)
    return result


def _config_copy(query: Any) -> list[str]:
    b = _bootstrap()
    raw_file = _required(query, 'file')
    template = str(_q(query, 'template', 'template'))
    try:
        name = b._validate_preset_name(raw_file)
    except Exception as error:
        raise OasHttpError(400, str(error)) from error
    target = _root() / 'config' / f'{name}.json'
    if not target.exists():
        template_path = _root() / 'config' / f'{template}.json'
        if template_path.is_file():
            try:
                data = json.loads(template_path.read_text(encoding='utf-8-sig'))
            except json.JSONDecodeError as error:
                raise OasHttpError(400, f'Config JSON parse failed: {error}') from error
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(json.dumps(_androidize_config_data(data, name), ensure_ascii=False, indent=2),
                              encoding='utf-8')
        elif template == 'template':
            # Android has no template.json: creating a fresh Config fills defaults.
            b._load_config(name)
        else:
            raise OasHttpError(404, f'Template not found: {template}')
    # Desktop copy returns mm.all_script_files(); return the same list shape.
    return _config_names()


def _config_rename(query: Any) -> bool:
    b = _bootstrap()
    old_name = str(_q(query, 'old_name', '') or '')
    new_name = str(_q(query, 'new_name', '') or '')
    if old_name == new_name or new_name == '':
        return False
    try:
        clean_new = b._validate_preset_name(new_name)
    except Exception as error:
        raise OasHttpError(400, str(error)) from error
    old_path = _root() / 'config' / f'{old_name}.json'
    new_path = _root() / 'config' / f'{clean_new}.json'
    if not old_path.is_file() or new_path.exists():
        raise OasHttpError(400, 'Rename failed')
    try:
        raw = json.loads(old_path.read_text(encoding='utf-8-sig'))
        raw['config_name'] = clean_new
        new_path.write_text(json.dumps(raw, ensure_ascii=False, indent=2), encoding='utf-8')
        old_path.unlink()
    except Exception as error:
        raise OasHttpError(400, f'Rename failed: {error}') from error
    b._sanitize_device_json(new_path)
    return True


def _config_delete(query: Any) -> bool:
    b = _bootstrap()
    name = str(_q(query, 'name', '') or '')
    reserved = set(getattr(b, '_RESERVED_PRESETS', {'template'}))
    if name == '' or name in reserved:
        raise OasHttpError(400, 'Delete failed')
    path = _root() / 'config' / f'{name}.json'
    if not path.is_file():
        raise OasHttpError(400, 'Delete failed')
    remaining = [item for item in _config_names() if item != name]
    if not remaining:
        raise OasHttpError(400, '至少保留一个脚本预设')
    try:
        path.unlink()
    except Exception as error:
        raise OasHttpError(400, f'Delete failed: {error}') from error
    return True


def _config_import(query: Any, body: Any) -> dict:
    cm = _config_manager_module()
    ConfigManager = cm.ConfigManager
    if isinstance(body, dict):
        name = str(body.get('name') or _q(query, 'name') or '').strip()
        text = body.get('file_text', body.get('content'))
    else:
        name = str(_q(query, 'name') or '').strip()
        text = body if isinstance(body, str) else None
    if not name:
        raise OasHttpError(400, 'Config name is required')
    if not isinstance(text, str):
        raise OasHttpError(400, 'Config file is required')
    try:
        data = json.loads(text)
    except json.JSONDecodeError as error:
        raise OasHttpError(400, f'Config JSON parse failed: {error}') from error
    try:
        prepared = _androidize_config_data(data, name)
        config_name = ConfigManager.import_config(name, prepared)
        _bootstrap()._sanitize_device_json(_root() / 'config' / f'{config_name}.json')
        return {'name': config_name, 'file': f'{config_name}.json'}
    except cm.ConfigAlreadyExistsError as error:
        raise OasHttpError(409, str(error)) from error
    except cm.ConfigValidationError as error:
        raise OasHttpError(400, {'message': str(error), 'fields': error.fields}) from error
    except (cm.ConfigNameError, cm.ConfigJsonError, cm.ConfigNotFoundError) as error:
        raise OasHttpError(400, str(error)) from error


def _config_export(query: Any) -> str:
    cm = _config_manager_module()
    ConfigManager = cm.ConfigManager
    name = _required(query, 'name')
    try:
        config_name, data = ConfigManager.load_config_for_export(name)
        redacted = ConfigManager.redact_config(data)
        return json.dumps(redacted, indent=2, ensure_ascii=False, sort_keys=False, default=str)
    except cm.ConfigNotFoundError as error:
        raise OasHttpError(404, str(error)) from error
    except (cm.ConfigNameError, cm.ConfigJsonError) as error:
        raise OasHttpError(400, str(error)) from error


def _task_import(query: Any, body: Any) -> dict:
    cm = _config_manager_module()
    ConfigManager = cm.ConfigManager
    if isinstance(body, dict):
        config_name = str(body.get('config_name') or _q(query, 'config_name') or '').strip()
        task_name = str(body.get('task_name') or _q(query, 'task_name') or '').strip()
        json_text = body.get('json_text')
        file_text = body.get('file_text')
    else:
        config_name = str(_q(query, 'config_name') or '').strip()
        task_name = str(_q(query, 'task_name') or '').strip()
        json_text = body if isinstance(body, str) else None
        file_text = None
    if json_text is None and file_text is None:
        raise OasHttpError(400, 'Exactly one of json_text or file must be provided')
    file_content = file_text.encode('utf-8') if file_text is not None else None
    try:
        data = ConfigManager.parse_task_json_source(json_text=json_text, file_content=file_content)
        name, task_key = ConfigManager.import_task_config(config_name, task_name, data)
        _bootstrap()._sanitize_device_json(_root() / 'config' / f'{name}.json')
        return {'config_name': name, 'task_name': task_key, 'file': f'{name}.json', 'updated': True}
    except cm.ConfigValidationError as error:
        raise OasHttpError(400, {'message': str(error), 'fields': error.fields}) from error
    except cm.ConfigNotFoundError as error:
        raise OasHttpError(404, str(error)) from error
    except (cm.ConfigNameError, cm.ConfigJsonError, cm.ConfigTaskError) as error:
        raise OasHttpError(400, str(error)) from error


def _task_export(query: Any) -> str:
    cm = _config_manager_module()
    ConfigManager = cm.ConfigManager
    config_name = _required(query, 'config_name')
    task_name = _required(query, 'task_name')
    try:
        _, _, data = ConfigManager.load_task_for_export(config_name, task_name)
        return json.dumps(data, indent=2, ensure_ascii=False, sort_keys=False, default=str)
    except cm.ConfigNotFoundError as error:
        raise OasHttpError(404, str(error)) from error
    except (cm.ConfigNameError, cm.ConfigJsonError, cm.ConfigTaskError) as error:
        raise OasHttpError(400, str(error)) from error


def _task_copy_json(query: Any) -> dict:
    cm = _config_manager_module()
    ConfigManager = cm.ConfigManager
    config_name = _required(query, 'config_name')
    task_name = _required(query, 'task_name')
    try:
        _, _, data = ConfigManager.load_task_for_transfer(config_name, task_name)
        return data
    except cm.ConfigNotFoundError as error:
        raise OasHttpError(404, str(error)) from error
    except (cm.ConfigNameError, cm.ConfigJsonError, cm.ConfigTaskError) as error:
        raise OasHttpError(400, str(error)) from error


def _task_copy(query: Any, group: bool = False) -> bool:
    b = _bootstrap()
    task_name = _required(query, 'task_name')
    dest = _required(query, 'dest_config_name')
    source = _required(query, 'source_config_name')
    group_name = _required(query, 'group_name') if group else ''
    try:
        if not (_root() / 'config' / f'{source}.json').is_file():
            return False
        if not (_root() / 'config' / f'{dest}.json').is_file():
            return False
        source_task = getattr(b.config(source).model, _to_underscore(task_name), None)
        if source_task is None:
            return False
        dest_model = b.config(dest).model
        if group:
            return bool(dest_model.copy_task_group(task_name, group_name, source_task))
        return bool(dest_model.copy_script_task(task_name, source_task))
    except Exception:
        return False


def _to_underscore(name: str) -> str:
    from module.config.utils import convert_to_underscore
    return convert_to_underscore(name)


# --------------------------------------------------------------------- script routes
def _script_config(script_name: str):
    b = _bootstrap()
    try:
        return b.config(unquote(script_name))
    except ValueError as error:
        raise OasHttpError(404, str(error)) from error


def _script_args(script_name: str, task: str) -> dict:
    settings = _script_config(script_name)
    try:
        return settings.model.script_task(unquote(task))
    except Exception as error:
        raise OasHttpError(500, f'{type(error).__name__}: {error}') from error


def _script_task_list(script_name: str, task: str, body: Any) -> dict:
    """POST /{script}/{task}/list — CustomTask 条目的 add/reorder/remove（桌面 script_router）。"""
    from tasks.CustomTask.config import CustomTask

    settings = _script_config(script_name)
    model = settings.model
    group = getattr(model, _to_underscore(unquote(task)), None)
    if not isinstance(group, CustomTask):
        raise OasHttpError(404, 'Task list not found')
    change = body if isinstance(body, dict) else {}
    action = str(change.get('action') or '')
    preview = bool(change.get('preview'))
    if action == 'list':
        return group.list_payload()
    try:
        if preview:
            group = CustomTask(entries=change.get('entries') or [])
        if action == 'add':
            group.add(str(change.get('type') or ''))
        elif action == 'reorder':
            group.reorder([str(item) for item in (change.get('ids') or [])])
        elif action == 'remove':
            group.remove(str(change.get('id') or ''))
        else:
            raise ValueError('未知操作：' + action)
        if not preview:
            model.save()
    except ValueError as error:
        raise OasHttpError(400, str(error)) from error
    except Exception as error:
        raise OasHttpError(500, f'{type(error).__name__}: {error}') from error
    return group.list_payload()


def _custom_task_entry_args(script_name: str, body: Any) -> dict:
    """POST /{script}/CustomTask/entry-args — 预览未保存条目的独立参数（桌面 script_router）。"""
    from tasks.CustomTask.config import CustomTask, CustomTaskEntry, ENTRY_PREFIX

    settings = _script_config(script_name)
    entry = body if isinstance(body, dict) else {}
    try:
        candidate = CustomTaskEntry.model_validate(entry)
        group = CustomTask(entries=[candidate])
    except ValueError as error:
        raise OasHttpError(400, str(error)) from error
    model = settings.model.model_copy(update={'custom_task': group}, deep=True)
    return model.script_task(ENTRY_PREFIX + candidate.id)


def _script_set_arg(script_name: str, task: str, group: str, argument: str, query: Any) -> bool:
    types = _q(query, 'types')
    value = _q(query, 'value')
    if types is None:
        raise OasHttpError(422, [{'loc': ['query', 'types'], 'msg': 'Field required', 'type': 'missing'}])
    if value is None:
        raise OasHttpError(422, [{'loc': ['query', 'value'], 'msg': 'Field required', 'type': 'missing'}])
    types = str(types)
    value = str(value)
    try:
        match types:
            case 'task_list':
                value = json.loads(value) if isinstance(value, str) else value
            case 'multi_enum':
                from module.config.multi_select import normalize_multi_select
                value = normalize_multi_select(value)
            case 'integer':
                value = int(value)
            case 'number':
                value = float(value)
            case 'boolean':
                if isinstance(value, str):
                    if value.lower() in ['true', '1']:
                        value = True
                    elif value.lower() in ['false', '0']:
                        value = False
                value = bool(value)
            case 'string':
                pass
            case 'date_time':
                value = datetime.strptime(value, '%Y-%m-%d %H:%M:%S')
            case 'time_delta':
                # Same upstream parser: single-digit day + HH:MM:SS.
                day = int(value[1])
                date_time = datetime.strptime(value[3:], '%H:%M:%S')
                from tasks.Component.config_base import TimeDelta
                value = TimeDelta(days=day, hours=date_time.hour, minutes=date_time.minute, seconds=date_time.second)
            case 'time':
                value = datetime.strptime(value, '%H:%M:%S').time()
            case _:
                pass
    except Exception as error:
        raise OasHttpError(400, f'Argument type error: {error}') from error

    settings = _script_config(script_name)
    task_key = unquote(task)
    group_key = unquote(group)
    argument_key = unquote(argument)
    try:
        result = settings.model.script_set_arg(task_key, group_key, argument_key, value)
        if group_key == 'scheduler':
            settings.update_scheduler()
        return bool(result)
    except Exception as error:
        raise OasHttpError(500, f'{type(error).__name__}: {error}') from error


def _script_sync_next_run(script_name: str, task: str, query: Any) -> bool:
    target_dt = _q(query, 'target_dt')
    target = None
    if target_dt:
        try:
            target = datetime.strptime(str(target_dt), '%Y-%m-%d %H:%M:%S')
        except ValueError as error:
            raise OasHttpError(422, f'target_dt: {error}') from error
    settings = _script_config(script_name)
    try:
        settings.task_delay(task=unquote(task), success=True, target=target)
    except Exception as error:
        raise OasHttpError(500, f'{type(error).__name__}: {error}') from error
    return True


# --------------------------------------------------------------------- log routes
def _log_service():
    from module.server import log_service
    b = _bootstrap()
    log_root = (Path(str(b._root)) / 'log').resolve()
    log_service.LOG_ROOT = log_root
    log_service.ERROR_LOG_ROOT = (log_root / 'error').resolve()
    if not getattr(log_service, '_oasa_patched', False):
        original = log_service.normalize_script_name

        def normalize_script_name(script_name: str) -> str:
            raw = str(script_name or '').strip()
            # Android preset names may contain '_' (validate allows it). Keep the
            # exact name when a matching config exists; otherwise defer to OAS.
            if raw and (Path(str(_bootstrap()._root)) / 'config' / f'{raw}.json').is_file():
                return log_service.sanitize_path_name(raw)
            return original(script_name)

        log_service.normalize_script_name = normalize_script_name
        log_service._oasa_patched = True
    return log_service.log_browser_service, log_service


def _log_error(error) -> OasHttpError:
    return OasHttpError(int(getattr(error, 'status_code', 500)),
                        {'code': getattr(error, 'code', ''), 'message': getattr(error, 'message', str(error))})


def _logs_window(script_name: str, query: Any) -> dict:
    service, ls = _log_service()
    limit_lines = _int_query(query, 'limit_lines', ls.DEFAULT_LIMIT_LINES,
                             ge=1, le=ls.MAX_LIMIT_LINES)
    limit_bytes = _int_query(query, 'limit_bytes', ls.DEFAULT_LIMIT_BYTES,
                             ge=ls.MIN_LIMIT_BYTES, le=ls.MAX_LIMIT_BYTES)
    try:
        return service.read_window(
            unquote(script_name),
            cursor=(str(_q(query, 'cursor')) if _q(query, 'cursor') else None),
            limit_lines=limit_lines,
            limit_bytes=limit_bytes,
        )
    except ls.LogServiceError as error:
        raise _log_error(error) from error


def _logs_errors(query: Any) -> dict:
    service, ls = _log_service()
    limit = _int_query(query, 'limit', ls.DEFAULT_ERROR_LIMIT,
                       ge=1, le=ls.MAX_ERROR_LIMIT)
    try:
        return service.list_error_logs(
            date_text=(str(_q(query, 'date')) if _q(query, 'date') else None),
            script_name=(str(_q(query, 'script_name')) if _q(query, 'script_name') else None),
            limit=limit,
            cursor=(str(_q(query, 'cursor')) if _q(query, 'cursor') else None),
        )
    except ls.LogServiceError as error:
        raise _log_error(error) from error


def _logs_error_meta() -> dict:
    """GET /android/logs/errors/meta (Android extension route).

    Desktop ErrorLogItem only exposes directory/time/image_count; the failed task
    name and reason live in each error directory's meta.json (written by
    android_host._write_error_meta). OASX never reads them, so Android exposes
    them through this extension instead of altering the desktop /logs/errors shape.
    """
    _service, ls = _log_service()
    items: dict[str, dict] = {}
    root = Path(ls.ERROR_LOG_ROOT)
    if root.is_dir():
        for child in sorted(root.iterdir(), key=lambda p: p.name):
            if not child.is_dir():
                continue
            meta_path = child / 'meta.json'
            if not meta_path.is_file():
                continue
            try:
                meta = json.loads(meta_path.read_text(encoding='utf-8'))
            except Exception:
                continue
            if not isinstance(meta, dict):
                continue
            task = str(meta.get('task') or '')
            label = str(meta.get('taskLabel') or '').strip()
            # Older meta.json wrote the raw English task id as taskLabel; map it
            # through the same translation table the task list uses.
            if task and (not label or label == task):
                try:
                    label = _bootstrap().task_label(task)
                except Exception:
                    label = label or task
            try:
                image_count = int(meta.get('imageCount') or 0)
            except Exception:
                image_count = 0
            items[child.name] = {
                'id': child.name,
                'task': task,
                'taskLabel': label,
                'summary': str(meta.get('summary') or ''),
                'errorType': str(meta.get('errorType') or ''),
                'message': str(meta.get('message') or ''),
                'config': str(meta.get('config') or ''),
                'timeText': str(meta.get('timeText') or ''),
                'finishedAt': str(meta.get('finishedAt') or ''),
                'imageCount': image_count,
            }
    return {'items': items}


def _logs_error_detail(error_id: str, query: Any) -> dict:
    service, ls = _log_service()
    log_limit_bytes = _int_query(query, 'log_limit_bytes', ls.DEFAULT_ERROR_LOG_LIMIT_BYTES,
                                 ge=1, le=ls.MAX_ERROR_LOG_LIMIT_BYTES)
    try:
        return service.get_error_detail(unquote(error_id), log_limit_bytes=log_limit_bytes)
    except ls.LogServiceError as error:
        raise _log_error(error) from error


def _logs_error_image(error_id: str, image_name: str) -> str:
    service, ls = _log_service()
    try:
        path = service.get_error_image_path(unquote(error_id), unquote(image_name))
        return base64.b64encode(path.read_bytes()).decode('ascii')
    except ls.LogServiceError as error:
        raise _log_error(error) from error


def _logs_error_delete(error_id: str | None) -> dict:
    """DELETE /logs/errors/{error_id} and DELETE /logs/errors (Android extension).

    Desktop OAS only exposes list/detail/image; Android keeps its delete button and
    routes the cleanup through the same envelope so it shares id validation and error
    shapes with the other error-log routes. Returns the remaining list (ErrorLogList).
    """
    service, ls = _log_service()
    try:
        if error_id is None:
            root = Path(ls.ERROR_LOG_ROOT)
            if root.is_dir():
                for child in root.iterdir():
                    if child.is_dir():
                        shutil.rmtree(child, ignore_errors=True)
                    else:
                        child.unlink(missing_ok=True)
        else:
            info = service._get_error_info(unquote(error_id))
            shutil.rmtree(info.path, ignore_errors=True)
        return service.list_error_logs()
    except ls.LogServiceError as error:
        raise _log_error(error) from error


def _logs_stream_poll(script_name: str, query: Any) -> dict:
    """Binder form of one SSE tick of GET /logs/{script_name}/stream.

    The desktop endpoint is text/event-stream; Binder cannot stream, so Android polls
    this route with the previous `live_cursor` and receives the same ready/append/
    rotate/heartbeat/error events produced by the shared log_service live helpers.
    """
    service, ls = _log_service()
    limit_lines = _int_query(query, 'limit_lines', ls.DEFAULT_STREAM_LIMIT_LINES,
                             ge=1, le=ls.MAX_STREAM_LIMIT_LINES)
    limit_bytes = _int_query(query, 'limit_bytes', ls.DEFAULT_STREAM_LIMIT_BYTES,
                             ge=ls.MIN_LIMIT_BYTES, le=ls.MAX_STREAM_LIMIT_BYTES)
    try:
        normalized = ls.normalize_script_name(unquote(script_name))
        cursor = _q(query, 'cursor')
        service._validate_limits(limit_lines, limit_bytes,
                                 ls.MAX_STREAM_LIMIT_LINES, ls.MAX_STREAM_LIMIT_BYTES)
        state = service._build_live_state(normalized, str(cursor) if cursor else None)
    except ls.LogServiceError as error:
        return {'events': [{'event': 'error', 'data': {'code': error.code, 'message': error.message}}],
                'cursor': None}

    current = service.encode_cursor(normalized, 'live', state.file_name, state.offset, state.line_no)
    events = [{'event': 'ready', 'data': {
        'script_name': normalized, 'file_name': state.file_name,
        'exists': state.path.exists(), 'cursor': current}}]
    if not state.path.exists():
        events.append({'event': 'heartbeat', 'data': service._heartbeat_payload(state)})
        return {'events': events, 'cursor': current}

    try:
        append = service._read_live_append(state, limit_lines, limit_bytes, ls.MAX_LINE_BYTES)
    except ls.LogServiceError as error:
        return {'events': [{'event': 'error', 'data': {'code': error.code, 'message': error.message}}],
                'cursor': current}
    if append['lines']:
        state.offset = append['next_offset']
        state.line_no = append['next_line_no']
        current = service.encode_cursor(normalized, 'live', state.file_name, state.offset, state.line_no)
        events.append({'event': 'append', 'data': {
            'script_name': normalized, 'file_name': state.file_name,
            'next_cursor': current, 'lines': append['lines']}})

    today_name = service._today_file_name(normalized)
    old_complete = (not state.path.exists()) or state.offset >= service._complete_line_offset(state.path)
    if state.file_name != today_name and old_complete:
        current = service.encode_cursor(normalized, 'live', today_name, 0, 1)
        events.append({'event': 'rotate', 'data': {
            'script_name': normalized, 'from_file': append.get('file_name', state.file_name),
            'to_file': today_name, 'cursor': current}})
    return {'events': events, 'cursor': current}


# --------------------------------------------------------------------- stats routes
def _stats_dates(script_name: str) -> dict:
    b = _bootstrap()
    return b._stats_service().list_available_dates(unquote(script_name))


def _stats_day(script_name: str, query: Any) -> dict:
    b = _bootstrap()
    date_text = _q(query, 'date')
    if not date_text:
        raise OasHttpError(422, [{'type': 'missing', 'loc': ['query', 'date'],
                                  'msg': 'Field required', 'input': None}])
    try:
        target = datetime.strptime(str(date_text), '%Y-%m-%d').date()
    except ValueError as error:
        raise OasHttpError(422, 'Invalid date format, expected YYYY-MM-DD') from error
    return b._stats_service().build_stats(unquote(script_name), target)


# Per (script, day) last snapshot of the stats stream, matching the desktop
# LogStatsService.stream_events loop state (one service instance per server).
_stats_stream_state: dict[tuple[str, str], tuple[tuple[int, int], dict]] = {}


def _stats_stream_poll(script_name: str, query: Any) -> dict:
    """Binder form of one SSE tick of GET /stats/{script_name}/stream.

    First poll (or reset=1) yields `snapshot`; later polls yield `update`
    (StatsUpdateResponse) only when the today log file changed.
    """
    b = _bootstrap()
    date_text = _q(query, 'date')
    if not date_text:
        raise OasHttpError(422, [{'type': 'missing', 'loc': ['query', 'date'],
                                  'msg': 'Field required', 'input': None}])
    try:
        target = datetime.strptime(str(date_text), '%Y-%m-%d').date()
    except ValueError as error:
        raise OasHttpError(422, 'Invalid date format, expected YYYY-MM-DD') from error
    if target != datetime.now().date():
        raise OasHttpError(400, "Only today's date supports SSE stream")

    service = b._stats_service()
    normalized = service._normalize_script_name(unquote(script_name))
    key = (normalized, target.isoformat())
    signature = service._today_log_signature(normalized)
    reset = str(_q(query, 'reset') or '') in ('1', 'true', 'True')
    cached = None if reset else _stats_stream_state.get(key)
    if cached is None:
        snapshot = service.build_stats(normalized, target)
        _stats_stream_state[key] = (signature, copy.deepcopy(snapshot))
        return {'events': [{'event': 'snapshot', 'data': snapshot}]}
    last_signature, last_snapshot = cached
    if signature == last_signature:
        return {'events': []}
    current = service.build_stats(normalized, target)
    payload = service._build_update_payload(normalized, last_snapshot, current)
    _stats_stream_state[key] = (signature, copy.deepcopy(current))
    if payload is None:
        return {'events': []}
    return {'events': [{'event': 'update', 'data': payload}]}


# --------------------------------------------------------------------- income routes
# Mirrors module/server/income_router.py (prefix /income) and calls module.log_income
# directly, so shapes, validation and error details match the desktop OAS.
def _income_module():
    from module import log_income
    log_root = (_root() / 'log').resolve()
    log_income.INCOME_LOG_DIR = log_root
    log_income.INCOME_STORE_DIR = (log_root / 'income').resolve()
    return log_income


def _parse_income_date(text: str):
    try:
        return datetime.strptime(str(text), '%Y-%m-%d').date()
    except ValueError as error:
        raise OasHttpError(422, 'Invalid date format, expected YYYY-MM-DD') from error


def _income_dates_route(script_name: str) -> dict:
    mod = _income_module()
    name = unquote(script_name)
    return {'script_name': name, 'dates': [day.isoformat() for day in mod.income_dates(name)]}


def _income_day_route(script_name: str, query: Any) -> dict:
    mod = _income_module()
    name = unquote(script_name)
    date_text = _required(query, 'date')
    report = mod.build_income_report(name, _parse_income_date(date_text))
    if report is None:
        raise OasHttpError(404, f'No income snapshot on {date_text}')
    return report


def _income_history_route(script_name: str, query: Any) -> dict:
    mod = _income_module()
    name = unquote(script_name)
    days = _int_query(query, 'days', 30, ge=1, le=3650)
    end_text = _q(query, 'end')
    end_day = _parse_income_date(str(end_text)) if end_text else None
    return mod.income_history(name, days, end=end_day)


def _income_delete_day_route(script_name: str, date_text: str) -> dict:
    mod = _income_module()
    name = unquote(script_name)
    day_text = unquote(date_text)
    day = _parse_income_date(day_text)
    if day_text not in {item.isoformat() for item in mod.income_dates(name)}:
        raise OasHttpError(404, f'No income record on {day_text}')
    return {
        'script_name': name,
        'deleted': mod.delete_income_days(name, [day]),
        'remaining': len(mod.income_dates(name)),
    }


def _income_delete_records_route(script_name: str, query: Any) -> dict:
    mod = _income_module()
    name = unquote(script_name)
    dates = str(_q(query, 'dates') or '')
    wanted = [text.strip() for text in dates.split(',') if text.strip()]
    days = [_parse_income_date(text) for text in wanted] if wanted else mod.income_dates(name)
    return {
        'script_name': name,
        'deleted': mod.delete_income_days(name, days),
        'remaining': len(mod.income_dates(name)),
    }


# --------------------------------------------------------------------- dispatch
_SCRIPT_START_RE = re.compile(r'^/(?P<script>[^/]+)/(?P<action>start|stop)$')
_ARGS_RE = re.compile(r'^/(?P<script>[^/]+)/(?P<task>[^/]+)/args$')
_LIST_RE = re.compile(r'^/(?P<script>[^/]+)/(?P<task>[^/]+)/list$')
_ENTRY_ARGS_RE = re.compile(r'^/(?P<script>[^/]+)/CustomTask/entry-args$')
_VALUE_RE = re.compile(r'^/(?P<script>[^/]+)/(?P<task>[^/]+)/(?P<group>[^/]+)/(?P<argument>[^/]+)/value$')
_SYNC_RE = re.compile(r'^/(?P<script>[^/]+)/(?P<task>[^/]+)/sync_next_run$')
_LOGS_ERROR_IMAGE_RE = re.compile(r'^/logs/errors/(?P<error_id>[^/]+)/images/(?P<image>[^/]+)$')
_LOGS_ERROR_DETAIL_RE = re.compile(r'^/logs/errors/(?P<error_id>[^/]+)$')
_LOGS_STREAM_RE = re.compile(r'^/logs/(?P<script>[^/]+)/stream$')
_LOGS_WINDOW_RE = re.compile(r'^/logs/(?P<script>[^/]+)$')
_STATS_STREAM_RE = re.compile(r'^/stats/(?P<script>[^/]+)/stream$')
_STATS_DATES_RE = re.compile(r'^/stats/(?P<script>[^/]+)/dates$')
_STATS_DAY_RE = re.compile(r'^/stats/(?P<script>[^/]+)$')
_INCOME_DATES_RE = re.compile(r'^/income/(?P<script>[^/]+)/dates$')
_INCOME_HISTORY_RE = re.compile(r'^/income/(?P<script>[^/]+)/history$')
_INCOME_DAY_RE = re.compile(r'^/income/(?P<script>[^/]+)$')
_INCOME_DELETE_DAY_RE = re.compile(r'^/income/(?P<script>[^/]+)/(?P<date>[^/]+)$')


def _dispatch(method: str, path: str, query: Any, body: Any):
    if path != '/' and path.endswith('/'):
        path = path.rstrip('/')

    # ---- script/config static routes
    if method == 'GET' and path == '/test':
        return 200, 'success'
    if method == 'GET' and path == '/script_menu':
        return 200, _script_menu()
    if method == 'GET' and path == '/config_list':
        return 200, _config_list()
    if method == 'GET' and path == '/config_new_name':
        return 200, _config_new_name()
    if method == 'GET' and path == '/config_all':
        return 200, _config_all()
    if method == 'POST' and path == '/config_copy':
        return 200, _config_copy(query)
    if method == 'POST' and path == '/config/import':
        return 200, _config_import(query, body)
    if method == 'GET' and path == '/config/export':
        return 200, _config_export(query)
    if method == 'POST' and path == '/config/task/import':
        return 200, _task_import(query, body)
    if method == 'GET' and path == '/config/task/export':
        return 200, _task_export(query)
    if method == 'GET' and path == '/config/task/copy-json':
        return 200, _task_copy_json(query)
    if method == 'PUT' and path == '/config':
        return 200, _config_rename(query)
    if method == 'DELETE' and path == '/config':
        return 200, _config_delete(query)
    if method == 'PUT' and path == '/config/task/copy':
        return 200, _task_copy(query, group=False)
    if method == 'PUT' and path == '/config/task/group/copy':
        return 200, _task_copy(query, group=True)

    # ---- logs (specific before generic)
    if method == 'GET' and path == '/android/logs/errors/meta':
        return 200, _logs_error_meta()
    if method == 'GET' and path == '/logs/errors':
        return 200, _logs_errors(query)
    if method == 'DELETE' and path == '/logs/errors':
        return 200, _logs_error_delete(None)
    matched = _LOGS_ERROR_IMAGE_RE.match(path)
    if method == 'GET' and matched:
        return 200, _logs_error_image(matched.group('error_id'), matched.group('image'))
    matched = _LOGS_ERROR_DETAIL_RE.match(path)
    if method == 'GET' and matched:
        return 200, _logs_error_detail(matched.group('error_id'), query)
    if method == 'DELETE' and matched:
        return 200, _logs_error_delete(matched.group('error_id'))
    matched = _LOGS_STREAM_RE.match(path)
    if method == 'GET' and matched:
        return 200, _logs_stream_poll(matched.group('script'), query)
    matched = _LOGS_WINDOW_RE.match(path)
    if method == 'GET' and matched:
        return 200, _logs_window(matched.group('script'), query)

    # ---- stats
    matched = _STATS_STREAM_RE.match(path)
    if method == 'GET' and matched:
        return 200, _stats_stream_poll(matched.group('script'), query)
    matched = _STATS_DATES_RE.match(path)
    if method == 'GET' and matched:
        return 200, _stats_dates(matched.group('script'))
    matched = _STATS_DAY_RE.match(path)
    if method == 'GET' and matched:
        return 200, _stats_day(matched.group('script'), query)

    # ---- income (module/server/income_router.py)
    matched = _INCOME_DATES_RE.match(path)
    if method == 'GET' and matched:
        return 200, _income_dates_route(matched.group('script'))
    matched = _INCOME_HISTORY_RE.match(path)
    if method == 'GET' and matched:
        return 200, _income_history_route(matched.group('script'), query)
    matched = _INCOME_DAY_RE.match(path)
    if method == 'GET' and matched:
        return 200, _income_day_route(matched.group('script'), query)
    if method == 'DELETE' and matched:
        return 200, _income_delete_records_route(matched.group('script'), query)
    matched = _INCOME_DELETE_DAY_RE.match(path)
    if method == 'DELETE' and matched:
        return 200, _income_delete_day_route(matched.group('script'), matched.group('date'))

    # ---- dynamic script routes
    matched = _ARGS_RE.match(path)
    if method == 'GET' and matched:
        return 200, _script_args(matched.group('script'), matched.group('task'))
    matched = _LIST_RE.match(path)
    if method == 'POST' and matched:
        return 200, _script_task_list(matched.group('script'), matched.group('task'), body)
    matched = _ENTRY_ARGS_RE.match(path)
    if method == 'POST' and matched:
        return 200, _custom_task_entry_args(matched.group('script'), body)
    matched = _VALUE_RE.match(path)
    if method == 'PUT' and matched:
        return 200, _script_set_arg(matched.group('script'), matched.group('task'),
                                    matched.group('group'), matched.group('argument'), query)
    matched = _SYNC_RE.match(path)
    if method == 'PUT' and matched:
        return 200, _script_sync_next_run(matched.group('script'), matched.group('task'), query)
    matched = _SCRIPT_START_RE.match(path)
    if method == 'GET' and matched:
        # Owned by the main-process ScriptRegistry (see docs/oasx-contract.md §4.6).
        raise OasHttpError(501, 'start/stop 由主进程状态机实现')

    raise OasHttpError(404, 'Not Found')


def dispatch(request_json: str) -> str:
    try:
        request = json.loads(request_json or '{}')
        if not isinstance(request, dict):
            raise OasHttpError(400, 'Request must be a JSON object')
        method = str(request.get('method') or 'GET').upper()
        path = str(request.get('path') or '/')
        query = request.get('query') or {}
        body = request.get('body')
        status, payload = _dispatch(method, path, query, body)
        return json.dumps({'ok': True, 'status': status, 'body': payload}, ensure_ascii=False, default=str)
    except OasHttpError as error:
        return json.dumps({'ok': False, 'status': error.status, 'detail': error.detail},
                          ensure_ascii=False, default=str)
    except Exception as error:
        return json.dumps({'ok': False, 'status': 500, 'detail': f'{type(error).__name__}: {error}'},
                          ensure_ascii=False, default=str)
