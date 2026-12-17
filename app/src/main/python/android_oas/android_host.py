"""Android platform wire-up for the original desktop OAS Script.

The phone has no emulator and no desktop GUI RPC server. Rather than faking
those capabilities, this module removes their entry points so the scheduler
runs the exact upstream flow that matters on a phone:

  * desktop GUI RPC server -> stripped from script.py before exec (start_scheduler).
  * idle close_emulator   -> downgraded to stay_there (no emulator to close).
  * exit(1)               -> SystemExit, the Java ScriptService kills the process.
  * state_queue           -> forwarded through the host to the main process.

Nothing here imitates a desktop feature; it only tells the scheduler "there is
no emulator on this device", which is what desktop mode already does upstream.
"""
from __future__ import annotations
import sys


def prepare_platform():
    """Make desktop/emulator-only modules importable-but-inert before script.py loads.

    script.py -> module.script.runtime_controller -> module.device.platform2 ->
    module.device.method.utils -> uiautomator2. None of that exists on a phone.
    Platform probing is only reachable through the emulator idle strategies,
    which are disabled on Android, so a "no emulator" placeholder is enough and
    keeps the desktop modules entirely unloaded.
    """
    import types
    if 'module.device.platform2' in sys.modules:
        return
    try:
        import module.device  # ensure parent package exists
    except Exception:
        pass

    platform_pkg = types.ModuleType('module.device.platform2')
    platform_pkg.__path__ = []

    class Platform:
        """No-emulator placeholder: this device has no emulator to probe."""
        def __init__(self, *args, **kwargs):
            self.config = None
            self.serial = ''

        def probe_target_instance_online(self):
            return None

        def __getattr__(self, name):
            raise RuntimeError(f'platform2.{name} is not available on Android (no emulator)')

    platform_pkg.Platform = Platform
    platform_pkg.PlatformBase = Platform
    platform_pkg.PlatformWindows = Platform

    class _EmulatorBase:
        def __init__(self, *args, **kwargs):
            pass

    platform_pkg.EmulatorInstanceBase = _EmulatorBase
    platform_pkg.EmulatorManagerBase = _EmulatorBase

    sys.modules['module.device.platform2'] = platform_pkg
    parent = sys.modules.get('module.device')
    if parent is not None:
        setattr(parent, 'platform2', platform_pkg)


def install(script_module, host):
    """Patch the freshly loaded script module for the Android runtime."""
    logger = None
    try:
        from module.logger import logger as _logger
        logger = _logger
    except Exception:
        pass

    # 1. Desktop "close emulator" idle strategies need an emulator. Downgrade
    #    them to stay_there so the scheduler waits in place instead of calling
    #    emulator_stop/start, which do not exist on a phone.
    try:
        from module.script.runtime_controller import ScriptRuntimeController
        if not getattr(ScriptRuntimeController, '_android_idle_patch', False):
            original = ScriptRuntimeController.handle_wait_during_idle

            def handle_wait_during_idle(self, next_run):
                method = self.config.script.optimization.when_task_queue_empty
                if method in ('close_emulator_or_goto_main', 'close_emulator_or_close_game'):
                    if logger is not None:
                        logger.warning(
                            f'Optimization_WhenTaskQueueEmpty={method} needs an emulator, '
                            f'which this device does not have; fallback to stay_there'
                        )
                    return self._wait_stay_there(next_run)
                return original(self, next_run)

            ScriptRuntimeController.handle_wait_during_idle = handle_wait_during_idle
            ScriptRuntimeController._android_idle_patch = True
    except Exception as error:
        if logger is not None:
            logger.warning(f'android idle patch failed: {error}')

    # 2. Script.loop() calls device.emulator_stop() when a task fails 3 times and
    #    error_repeated is on. There is no emulator on a phone, so this is a
    #    no-op; the following exit(1) already ends the process.
    try:
        from module.device.device import Device as AndroidDevice
        if not getattr(AndroidDevice, '_android_no_emulator', False):
            def emulator_stop(self):
                if logger is not None:
                    logger.warning('emulator_stop ignored: this device has no emulator')
            AndroidDevice.emulator_stop = emulator_stop
            AndroidDevice._android_no_emulator = True
    except Exception as error:
        if logger is not None:
            logger.warning(f'android emulator_stop no-op failed: {error}')

    # 3. Desktop exit(1) would only stop the scheduler thread here. Raise
    #    SystemExit so ScriptService's finally block kills the whole process.
    def android_exit(code=0, *args, **kwargs):
        message = ' '.join(str(a) for a in args) if args else 'OAS requested exit'
        if logger is not None:
            logger.critical(f'{message} (exit={code})')
        raise SystemExit(int(code) if code else 0)
    if hasattr(script_module, 'exit'):
        script_module.exit = android_exit

    # 4. module/server/log_stats.py keys each stats row off the `[Task] Name` anchor
    #    and matches the label table by that camel-case name. The desktop loop only
    #    writes the upper-cased logger.hr() banner, so stats rows came out as
    #    "REALMRAID" and lost their translation. 1.0.9's run() emitted this anchor
    #    explicitly; restore it around the original Script.run().
    try:
        script_class = getattr(script_module, 'Script', None)
        if script_class is not None and not getattr(script_class, '_android_task_anchor', False):
            original_run = script_class.run

            def _mark_executing(script, name):
                """Name the task that runs right now for :config's write guard.

                The schedule frame stays untouched: desktop sends running/pending/
                waiting only, and the UI must not receive a second source of truth.
                """
                try:
                    script._android_executing = str(name or '')
                except Exception:
                    pass
                # Keep the cross-process runner-state file in sync with the task that
                # actually runs (not the empty value at get_next_task() time).
                try:
                    from android_oas import bootstrap as _bootstrap
                    _bootstrap._record_executing(name)
                except Exception:
                    pass

            def run(self, command, *args, **kwargs):
                try:
                    from module.logger import logger as _lg
                    _lg.info(f'[Task] {command} (android)')
                except Exception:
                    pass
                _mark_executing(self, command)
                try:
                    return original_run(self, command, *args, **kwargs)
                finally:
                    _mark_executing(self, '')

            script_class.run = run
            script_class._android_task_anchor = True
    except Exception as error:
        if logger is not None:
            logger.warning(f'android task anchor patch failed: {error}')

    # 5. save_error_log() is called from exception branches with no try/except.
    #    On Android it touches screenshot_deque / logger.log_file, and any failure
    #    there would take down the whole scheduler instead of just losing a dump.
    try:
        script_class = getattr(script_module, 'Script', None)
        if script_class is not None and not getattr(script_class, '_android_safe_error_log', False):
            original_save = script_class.save_error_log

            def save_error_log(self, *args, **kwargs):
                try:
                    result = original_save(self, *args, **kwargs)
                except Exception as error:
                    try:
                        from module.logger import logger as _lg
                        _lg.warning(f'save_error_log failed on Android (ignored): {error}')
                    except Exception:
                        pass
                    return None
                # Upstream only writes screenshots + log.txt, so the error list had no
                # task name / time / reason and showed "异常记录 + 文件夹编号". The meta
                # used to be written by the in-process scheduler (run()); the :script
                # process has to write it here instead.
                try:
                    _write_error_meta(self, result, getattr(self, '_oas_command', ''))
                except Exception:
                    pass
                return result

            script_class.save_error_log = save_error_log
            script_class._android_safe_error_log = True
    except Exception as error:
        if logger is not None:
            logger.warning(f'android save_error_log guard failed: {error}')


    # 6. Error snapshots + result frames.
    #    Results travel on the same state channel as scheduler snapshots (desktop
    #    ScriptProcess.state_queue), never as a log line.
    def _task_label(command):
        """Chinese task name for notifications/error meta (same table as the UI)."""
        name = str(command or '').strip()
        if not name:
            return ''
        try:
            from android_oas import bootstrap as _bootstrap
            return _bootstrap.task_label(name)
        except Exception:
            try:
                from android_oas.task_titles import TITLES
                return TITLES.get(name, name)
            except Exception:
                return name

    def _emit_result(host, payload):
        try:
            import json as _json
            data = dict(payload)
            task = data.get('task') or ''
            if task and not data.get('taskLabel'):
                data['taskLabel'] = _task_label(task)
            host.publishState(_json.dumps(dict(result=data), ensure_ascii=False, default=str))
        except Exception:
            pass

    def _error_root():
        from module.logger import logger as _lg
        try:
            # logger.log_file is <root>/log/<date>_<preset>.txt; error dirs live in
            # the same log/ folder (log/error/<script>_<ts>).
            from pathlib import Path as _Path
            return _Path(str(_lg.log_file)).parent / 'error'
        except Exception:
            from pathlib import Path as _Path
            return _Path('./log/error')

    _ERROR_LABELS = {
        'TaskEnd': '任务结束',
        'GameStuckError': '画面卡死',
        'GameTooManyClickError': '画面卡死',
        'GameNotRunningError': '游戏未运行',
        'GameBugError': '游戏异常',
        'GamePageUnknownError': '页面无法识别',
        'ScriptError': '脚本错误',
        'RequestHumanTakeover': '需要人工处理',
    }

    def _error_summary(error):
        """Failure summary for error meta.json; empty exceptions get a Chinese label."""
        if error is None:
            return '任务异常'
        text = str(error).strip()
        if text:
            return text[:200]
        name = type(error).__name__
        return _ERROR_LABELS.get(name, name or '任务异常')

    def _write_error_meta(script, folder, command):
        """Record which task failed and why, next to the screenshots upstream saved."""
        import json as _json
        from pathlib import Path as _Path
        if folder is None:
            root = _error_root()
            candidates = sorted([p for p in root.glob('*') if p.is_dir()], key=lambda p: p.name)[-1:]
            folder = candidates[0] if candidates else None
        if folder is None:
            return
        folder = _Path(folder)
        if not folder.is_dir():
            return
        error = getattr(script, '_oas_last_error', None)
        import time as _time
        ts = int(_time.time() * 1000)
        summary = _error_summary(error)
        meta = dict(
            id=folder.name,
            timestampMs=ts,
            timeText=_time.strftime('%m-%d %H:%M:%S', _time.localtime(ts / 1000)),
            config=getattr(script, 'config_name', '') or '',
            task=command or '',
            taskLabel=_task_label(command),
            summary=summary,
            # Fields the list does not show but the detail page uses.
            errorType=type(error).__name__ if error is not None else '',
            message=str(error)[:500] if error is not None else '',
            traceback=getattr(script, '_oas_last_traceback', '')[:4000],
            finishedAt=_time.strftime('%Y-%m-%dT%H:%M:%S', _time.localtime()),
            imageCount=len(list(folder.glob('*.png'))),
        )
        (folder / 'meta.json').write_text(_json.dumps(meta, ensure_ascii=False, indent=2), encoding='utf-8')
        script._oas_error_id = folder.name

    def install_result_channel(script, host):
        """Wrap the exception funnel so every ending is reported exactly once."""
        import traceback as _traceback
        script_class = script.__class__
        if getattr(script_class, '_android_result_channel', False):
            return
        original_handler = script_class._handle_task_exception

        def _handle_task_exception(self, e, command):
            self._oas_command = command
            self._oas_last_error = e
            try:
                self._oas_last_traceback = ''.join(_traceback.format_exception(type(e), e, e.__traceback__))
            except Exception:
                self._oas_last_traceback = ''
            name = type(e).__name__
            status = {
                'TaskEnd': 'finished',
                'GameStuckError': 'game_stuck',
                'GameTooManyClickError': 'game_stuck',
                'GameNotRunningError': 'restarting',
                'GameBugError': 'game_bug',
                'GamePageUnknownError': 'page_unknown',
                'ScriptError': 'fatal',
                'RequestHumanTakeover': 'takeover',
            }.get(name, 'failed')
            # GotoMain is the scheduler's idle housekeeping ("返回庭院"). A successful
            # run is not a user task; publishing it would overwrite the real task's
            # completion notice right after it finishes. Failures still report.
            if name == 'TaskEnd' and command == 'GotoMain':
                return original_handler(self, e, command)
            # TaskEnd's argument is only the task id (e.g. TaskEnd('TalismanPass'));
            # forwarding it as `message` made the Chinese completion notice read
            # "花合战：TalismanPass". Leave it empty so the UI uses its Chinese label.
            message = '' if name == 'TaskEnd' else str(e)[:300]
            _emit_result(host, dict(status=status, task=command, error=name, message=message))
            return original_handler(self, e, command)

        script_class._handle_task_exception = _handle_task_exception
        script_class._android_result_channel = True

    # 7. Push scheduler state to the main process instead of a GUI queue.
    def install_state_channel(script):
        original = getattr(script, 'get_next_task', None)
        if original is None:
            return
        def get_next_task():
            result = original()
            try:
                host.notifyStateChanged()
            except Exception:
                pass
            return result
        script.get_next_task = get_next_task
        try:
            install_result_channel(script, host)
        except Exception as error:
            if logger is not None:
                logger.warning(f'android result channel failed: {error}')
    return install_state_channel
