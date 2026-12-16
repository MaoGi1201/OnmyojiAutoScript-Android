"""Runs original OAS tasks in-process; no Windows service, subprocess worker or OCR RPC."""
from __future__ import annotations
import ast
from collections import deque
import importlib
import json
import logging
import os
from pathlib import Path
import pickle
import re
import sys
import threading
import time
import types
import traceback
from typing import Any

_root=None
_host=None
_config_name='android'
# False in the :config process: OAS config writes there ("Set arg ...") must not
# land in a preset's script log (desktop logs them to the server process log).
# start_scheduler() flips it through set_active_config() in the :script process.
_preset_activated=False
_active=False
_schedule_active=False
_ready=False
_running_task=None
_last_outcome=None
_sleep=time.sleep
_guard=None
_config_lock=threading.RLock()
_stop_event=threading.Event()
# The live Script object, assigned by start_scheduler. Needed because the config
# writer (:config) and the queue owner (this process) are not the same process;
# see refresh_schedule().
_current_script=None
_recent_logs=deque(maxlen=200)
# Per-message last-forward time for the UI log page. Keyed by content, not by
# "the previous line": OAS interleaves page lines with clicks/counts, so a single
# last-message slot let every other [UI] page_battle through again.
_ui_last_forwarded={}
# OAS rule lines: ══════ / ──── START ────. log_stats matches these from column 0.
_RULE_LINE_RE=re.compile(r'^[═─]{5,}(?:.*[═─]{5,})?$')
_RESERVED_PRESETS={'template','android-audit','Home','home'}
# Tasks that cannot run in this shell: Chess needs the desktop minitouch/uiautomator2 stack.
_DEFERRED_TASKS={'Chess'}

class Cancelled(BaseException):
    pass


def refresh_schedule():
    """Rebuild the queue from the config on disk and push one schedule frame.

    Equivalent to what the desktop server does inside script_router.sync_next_run():
    update_scheduler() and then broadcast_state(). Desktop can do both inline because
    the writer and the frame channel live in the same process; on Android the writer is
    :config and the frame channel is here, so the main process relays this call after a
    schedule change. Without it the UI keeps rendering the previous queue and every edit
    looks like it did nothing.

    A throwaway Config is used instead of script.config on purpose: swapping the running
    scheduler's instance would drop its in-memory state (running_task, task progress).
    The scheduler itself still picks the change up through ConfigWatcher (file mtime) the
    next time it idles, which is the desktop behaviour too.
    """
    script=_current_script
    if script is None:
        return False
    with _config_lock:
        try:
            fresh=config(_config_name)
            # update_scheduler() reads running_task to keep the running entry out of
            # pending; without it the frame would claim nothing is executing.
            try:fresh.model.running_task=str(getattr(script,'_android_executing','') or '')
            except Exception:pass
            try:
                # An all-disabled config makes this raise RequestHumanTakeover, which
                # only means "nothing to run". The queue is already empty by then.
                fresh.update_scheduler()
            except Exception:
                pass
            data=fresh.get_schedule_data()
        except Exception as error:
            try:
                from module.logger import logger
                logger.warning(f'[Android] refresh_schedule failed: {error}')
            except Exception:pass
            return False
    try:
        _host.publishState(json.dumps(dict(schedule=data),
                                      ensure_ascii=False,default=str))
    except Exception:
        return False
    return True


def _notify_state():
    fn=getattr(_host,'notifyStateChanged',None)
    if callable(fn):
        try:fn()
        except Exception:pass

def check():
    if _active and (_stop_event.is_set() or not _host.isRunning()):
        raise Cancelled('任务已停止或达到运行时限')

def sleep(seconds):
    remaining=max(0.0,float(seconds))
    while remaining>0:
        check()
        duration=min(0.05,remaining)
        if _active:
            if _stop_event.wait(duration):check()
        else:
            _sleep(duration)
        remaining-=duration



def _module(name,**values):
    module=types.ModuleType(name);module.__dict__.update(values);sys.modules[name]=module;return module

def initialize(root,host):
    global _root,_host,_ready
    with _config_lock:
        if not (_active or _schedule_active):_host=host
    if _ready:return
    _root=Path(str(root));os.chdir(_root);sys.path.insert(0,str(_root));sys.dont_write_bytecode=True
    _migrate_rule_line_prefixes()
    os.environ.setdefault('OPENBLAS_NUM_THREADS','2');os.environ.setdefault('OMP_NUM_THREADS','2')
    time.sleep=sleep
    # Every saved preset must agree with this device's package name before any
    # Config() is built; audits and the scheduler reload them independently.
    for preset in sorted((_root/'config').glob('*.json')):
        _sanitize_device_json(preset)
    _install_adbutils_stub()
    _install_image()
    _install_ocr()
    from android_oas.device import install
    class DynamicHost:
        def __getattr__(self,name):return getattr(_host,name)
    install(_root,DynamicHost(),check)
    # Optional Frida extraction is replaced by the original root-free UI workflow.
    _module('oas_checkin_biggod',FRIDA_SERVER_XZ=b'',ADB_PATH='android-shizuku')
    from module.logger import logger
    import re
    _rich_tag=re.compile(r'\[(?:/[a-z_0-9]+|#[0-9a-fA-F]{3,8}|(?:bold|dim|italic|underline|blink|reverse|strike|black|red|green|yellow|blue|magenta|cyan|white|bright_[a-z]+|dark_[a-z]+|orange[0-9]?|purple|grey[0-9]*|gray[0-9]*|on [a-z_0-9#]+)(?:\s+(?:bold|dim|italic|underline|black|red|green|yellow|blue|magenta|cyan|white|bright_[a-z]+|on [a-z_0-9#]+))*)\]')
    _log_file_lock=threading.Lock()
    def _append_daily_log(text):
        if not _preset_activated:return
        try:
            day_str=time.strftime('%Y-%m-%d',time.localtime())
            log_dir=_root/'log'
            log_dir.mkdir(parents=True,exist_ok=True)
            log_path=log_dir/f'{day_str}_{_config_name}.txt'
            with _log_file_lock:
                with log_path.open('a',encoding='utf-8') as f:
                    f.write(text)
        except Exception:pass
    class AndroidLog(logging.Handler):
        def emit(self,record):
            try:
                raw=record.getMessage()
                msg=_rich_tag.sub('',raw)
                now=time.time()
                lt=time.localtime(now)
                ms=int((now-int(now))*1000)
                stamp=f"{time.strftime('%H:%M:%S',lt)}.{ms:03d}"
                line=f'{stamp} | {record.levelname} | {msg}'
                _recent_logs.append(line)
                day_str=time.strftime('%Y-%m-%d',lt)
                try:logger.log_file=str(_root/'log'/f'{day_str}_{_config_name}.txt')
                except Exception:pass
                # OAS writes rule lines (the ════ / ──── separators) with no timestamp
                # prefix, and module.server.log_stats anchors on ^═{10,} / ^─{10,} to find
                # task and battle boundaries. Prefixing them here made every task invisible
                # to the 统计 page - totals and per-task rows came out short or empty.
                if _RULE_LINE_RE.match(msg):
                    _append_daily_log(msg+'\n')
                else:
                    _append_daily_log(f'{day_str} {stamp} | {record.levelname} | {msg}\n')
                # OAS re-logs the same thing every frame while a page is stable
                # (`[UI_page] battle` and friends). The desktop log pane truncates that,
                # but host.log feeds the on-device log page, where the loop buried every
                # other line. Skip repeats within 2s for the UI only; the file above keeps
                # the complete history.
                if now-_ui_last_forwarded.get(msg,0.0)<2.0:
                    return
                _ui_last_forwarded[msg]=now
                if len(_ui_last_forwarded)>512:
                    cutoff=now-60
                    for old in [k for k,v in _ui_last_forwarded.items() if v<cutoff]:
                        del _ui_last_forwarded[old]
                host.log(line)
            except Exception:pass
    # One writer only: AndroidLog below owns log/<date>_<preset>.txt. module.logger
    # attaches a RichFileHandler at import time (and Script.loop() calls
    # set_file_logger again), which would write every line a second time in the
    # desktop format and double every entry in the log window / stats.
    try:
        from module.logger import RichFileHandler
        for handler in list(logger.handlers):
            if isinstance(handler, (logging.FileHandler, RichFileHandler)):
                logger.removeHandler(handler)
                try:handler.close()
                except Exception:pass
    except Exception:pass
    logger.addHandler(AndroidLog())
    _orig_hr=getattr(logger,'hr',None)
    if callable(_orig_hr):
        def _android_hr(title,level=3):
            text=str(title or '').strip().upper()
            if level==0:
                _append_daily_log('═'*80+'\n'+f'{"─"*20} {text} {"─"*20}\n'+'═'*80+'\n')
            elif level==1:
                _append_daily_log(f'{"═"*20} {text} {"═"*20}\n')
            else:
                _append_daily_log(f'{"─"*20} {text} {"─"*20}\n')
            return _orig_hr(title,level=level)
        logger.hr=_android_hr
    # Script.loop() calls logger.set_file_logger(config_name) to rotate the desktop
    # RichFileHandler; AndroidLog already writes that file, so keep the call as a
    # no-op that only syncs logger.log_file / runs the cleanup.
    def _android_set_file_logger(name='', *, do_cleanup=False):
        for handler in list(logger.handlers):
            if isinstance(handler, logging.FileHandler):
                logger.removeHandler(handler)
                try:handler.close()
                except Exception:pass
        day_str=time.strftime('%Y-%m-%d',time.localtime())
        logger.log_file=str(_root/'log'/f'{day_str}_{_config_name}.txt')
        if do_cleanup:
            try:
                from module.logger import cleanup_logs
                cleanup_logs(str(_root/'log'))
            except Exception:pass
    try:
        import module.logger as _logger_module
        _logger_module.set_file_logger=_android_set_file_logger
        logger.set_file_logger=_android_set_file_logger
    except Exception:pass
    _ready=True

def _install_image():
    # Upstream's package __init__ imports the desktop RPC client. Install the same
    # public exports after loading the local runtime, without that bootstrap cycle.
    parent=_module('module.image');parent.__path__=[str(_root/'module/image')]
    import numpy as np
    from module.image.runtime import ImageRuntime
    from module.exception import ScriptError
    source=(_root/'module/image/rpc.py').read_text(encoding='utf-8-sig')
    node=next(node for node in ast.parse(source).body if isinstance(node,ast.ClassDef) and node.name=='ImageClient')
    namespace=dict(np=np,pickle=pickle,ScriptError=ScriptError,Any=Any,__name__='module.image.rpc')
    exec(compile(ast.Module(body=[node],type_ignores=[]),str(_root/'module/image/rpc.py'),'exec'),namespace)
    # The bundled and hot-updated desktop runtime share the registration logic.
    # Give just that method a decoder for local NumPy snapshots, without changing
    # pickle or any other desktop API globally.
    register_frame = ImageRuntime.register_frame
    frame_globals = dict(register_frame.__globals__)
    frame_globals['pickle'] = types.SimpleNamespace(
        loads=lambda payload: payload if isinstance(payload, np.ndarray) else pickle.loads(payload))
    register_local_frame = types.FunctionType(register_frame.__code__, frame_globals,
        register_frame.__name__, register_frame.__defaults__, register_frame.__closure__)
    register_local_frame.__kwdefaults__ = register_frame.__kwdefaults__
    class LocalImageClient(namespace['ImageClient']):
        def __init__(self):
            self.address='in-process'
            self.client=ImageRuntime(dict(worker_count=2,frame_cache_max_count=24,frame_cache_expire_seconds=30.0))
        def register_frame(self, image, config_name):
            if not isinstance(image, np.ndarray):
                raise TypeError('register_frame expects a NumPy array')
            # A bytes-backed raw frame is already immutable. Keep the previous
            # snapshot semantics for callers passing a mutable image.
            if image.flags.writeable or not image.flags.c_contiguous:
                image = np.array(image, copy=True, order='C')
                image.setflags(write=False)
            return register_local_frame(self.client, image, config_name)
    client=LocalImageClient()
    rpc=_module('module.image.rpc',ImageClient=LocalImageClient,get_image_client=lambda *args,**kwargs:client,
            ensure_image_server_started=lambda:True,ensure_image_server_ready=lambda:True,
            shutdown_image_server=lambda **kwargs:client.client.shutdown())
    for name in ('ImageClient','get_image_client','ensure_image_server_started','ensure_image_server_ready','shutdown_image_server'):
        setattr(parent,name,getattr(rpc,name))
    parent.rpc=rpc

# rapidocr 3.10 的模型文件名：与桌面端 module/ocr/ppocr.py 用的是同一套 PP-OCRv6（多语种）。
_RAPID_MODELS=(('Det','PP-OCRv6_det_small.onnx'),('Rec','PP-OCRv6_rec_small.onnx'),('Cls','ch_ppocr_mobile_v2.0_cls_mobile.onnx'))


def _rapid_ocr_params():
    # 模型一起打进快照的 rapidocr/models/，解压后是真实路径；不传路径 rapidocr 会去包里找，
    # 而包在 imy/zip 里 onnxruntime 打不开。
    params=dict({'Global.log_level':'error','Global.use_vertical_padding':False,
                 'Det.limit_side_len':960,'Det.limit_type':'max','Det.box_thresh':0.4,'Det.unclip_ratio':1.6})
    for section,filename in _RAPID_MODELS:
        path=_root/'rapidocr'/'models'/filename
        if path.is_file():params[f'{section}.model_path']=str(path)
    return params


def _build_ocr_client():
    """RapidOCR + PP-OCRv6：桌面端 module/ocr/ppocr.py 的原样后端，日文/繁中/英文都能识别。

    桌面走 zerorpc 子进程，这里直接在同进程构造；模型路径通过 params 注入，
    避免 rapidocr 去 imy 包里读 .onnx（Java 侧 onnxruntime 只能打开真实文件）。
    """
    import sys as _sys
    import rapidocr as _rapidocr
    base=_rapidocr.RapidOCR
    if not getattr(base,'_oasa_patched',False):
        class _AndroidRapidOCR(base):
            _oasa_patched=True
            def __init__(self,config_path=None,params=None,**kwargs):
                merged=_rapid_ocr_params()
                if params:merged.update(params)
                super().__init__(config_path=config_path,params=merged,**kwargs)
        _rapidocr.RapidOCR=_AndroidRapidOCR
        loaded=_sys.modules.get('module.ocr.ppocr')
        if loaded is not None:loaded.RapidOCR=_AndroidRapidOCR
        print('[OASA] OCR backend: rapidocr PP-OCRv6',flush=True)
    from module.ocr.ppocr import TextSystem
    return TextSystem()


def _install_ocr():
    class _AndroidDeployConfig:
        OcrClientAddress='in-process'
        ImageClientAddress='in-process'
        Language='zh-CN'
        UseUnifiedRunner=False
        def __getattr__(self,name):return None
    try:
        from module.server.setting import State
        State._deploy_config_=_AndroidDeployConfig()
    except Exception:
        pass
    instance=[]
    def get_ocr_client(*args,**kwargs):
        if not instance:
            try:
                instance.append(_build_ocr_client())
            except Exception as error:
                # ppocronnx 已从快照里移除，没有备用后端了：把根因抛出去，
                # 否则会变成一堆莫名其妙的识别失败。
                raise RuntimeError(f'OCR 后端初始化失败（rapidocr/PP-OCRv6）：{error}') from error
        return instance[0]
    _module('module.ocr.rpc',get_ocr_client=get_ocr_client,ensure_ocr_server_started=lambda:True,
            ensure_ocr_server_ready=lambda:True,shutdown_ocr_server=lambda **kwargs:False)
    _module('module.ocr.models',get_ocr_model=lambda lang='ch':get_ocr_client())

def _validate_preset_name(name):
    import re
    clean=str(name or '').strip()
    if not clean:raise ValueError('名称不能为空')
    if clean in _RESERVED_PRESETS:raise ValueError('名称不可用：'+clean)
    if len(clean)>48 or not re.fullmatch(r'[A-Za-z0-9_\-\u4e00-\u9fff ]+',clean):
        raise ValueError('名称只能包含中英文、数字、空格、下划线或连字符')
    return clean


def _install_adbutils_stub():
    """Some upstream tasks reach adbutils at module level through desktop method code.

    Only AdbError is actually used on paths that stay reachable on Android; anything
    that would really talk to adb raises so it fails loudly instead of silently.
    """
    if 'adbutils' in sys.modules:
        return
    package=types.ModuleType('adbutils')
    errors=types.ModuleType('adbutils.errors')
    class AdbError(Exception):
        pass
    AdbError.__module__='adbutils.errors'
    errors.AdbError=AdbError
    def _unavailable(*args,**kwargs):
        raise AdbError('adbutils is not available on Android; use the Shizuku bridge')
    package.errors=errors
    package.AdbError=AdbError
    package.adb=types.SimpleNamespace(device=_unavailable)
    # method/utils.py and connection.py import the whole client surface even though
    # Android never uses these classes.
    for _name in ('AdbClient','AdbDevice','ForwardItem','ReverseItem','_AdbStreamConnection'):
        setattr(package,_name,type(_name,(),{}))
    package.AdbTimeout=type('AdbTimeout',(Exception,),{})
    sys.modules['adbutils']=package
    sys.modules['adbutils.errors']=errors
    # module.device.method.minitouch also imports uiautomator2 at module level.
    if 'uiautomator2' not in sys.modules:
        u2=types.ModuleType('uiautomator2')
        u2._Service=type('_Service',(),{})
        u2.connect=_unavailable
        u2.Device=type('Device',(),{})
        sys.modules['uiautomator2']=u2


def _sanitize_device_json(path):
    """Rewrite desktop-only device values that this OAS build's enum rejects.

    Must run before Config() is constructed: validation happens in ConfigModel.__init__,
    so a saved desktop package name would abort before _normalize_android_device runs.
    """
    try:
        if not path.is_file():
            return
        saved=json.loads(path.read_text(encoding='utf-8-sig'))
        device=saved.get('script',{}).get('device',{})
        if not isinstance(device,dict):
            return
        changed=False
        if device.get('control_method')=='ADB':
            device['control_method']='adb';changed=True
        if device.get('screenshot_method') not in ('ADB','window_background','ldopengl','nemu_ipc'):
            device['screenshot_method']='ADB';changed=True
        host_package=str(_host.gamePackage()) if _host is not None else ''
        if host_package and device.get('package_name')!=host_package:
            device['package_name']=host_package;changed=True
        if changed:
            path.write_text(json.dumps(saved,ensure_ascii=False,indent=2),encoding='utf-8')
            # Visible in logcat: the audit and the scheduler both reload from disk.
            print(f'[OASA] sanitized {path.name} package_name={device.get("package_name")}',flush=True)
    except Exception:
        pass


def _normalize_android_device(settings,create=False):
    # Platform selectors do not describe a desktop emulator on a phone.
    device=settings.model.script.device
    checkin=settings.model.auto_checkin_big_god.checkin_config
    values=dict(control_method='adb',screenshot_method='ADB',serial='android-shizuku',
        package_name=str(_host.gamePackage()))
    # Only write when a value really differs. Every save() rewrites the file and
    # bumps its mtime; the scheduler in :script treats an mtime bump as "the user
    # edited the config", aborts wait_until() and re-runs the idle strategy.
    # The old code wrote unconditionally (checkin.manual_claim was always set),
    # so any UI poll that loaded a Config restarted the idle loop.
    reasons=[]
    if create:reasons.append('new-preset')
    for field,value in values.items():
        if getattr(device,field)!=value:
            setattr(device,field,value);reasons.append(field)
    # 手机端永远走 adb 这一路：桌面版模式会让 device 组按 Win32 分支初始化，安卓上必炸。
    # emulator_control 是 Enum：str(EmulatorControl.EMULATOR) 是 'EmulatorControl.EMULATOR'
    # 而不是 'emulator'，用 str() 比较会永远判定"不一致"，于是每次读配置都存盘——
    # 存盘顶掉 mtime，:script 的 wait_until 被打断，空闲时反复回庭院。必须比较 value。
    current_mode=getattr(device,'emulator_control','')
    if getattr(current_mode,'value',current_mode)!='emulator':
        try:
            mode_type=type(current_mode) if hasattr(current_mode,'value') else None
            device.emulator_control=mode_type('emulator') if mode_type is not None else 'emulator'
            reasons.append('emulator_control')
        except Exception:
            pass
    if not checkin.manual_claim:
        checkin.manual_claim=True;reasons.append('manual_claim')
    if reasons:
        settings.save()
        # Keep the writer visible in logcat: this is the only place a read-only
        # path can still touch config/<preset>.json.
        print(f'[OASA] normalized {settings.config_name}: {",".join(reasons)}',flush=True)
    return settings

def _load_config(name):
    from module.config.config import Config
    path=_root/'config'/f'{name}.json'
    exists=path.is_file()
    # 必须在 Config() 之前：日服包名/桌面控制方式会让 ConfigModel 校验直接失败。
    _sanitize_device_json(path)
    return _normalize_android_device(Config(name),create=not exists)

def config(preset=None):
    """Desktop MainManager.config_cache(name) == Config(name): always read from disk.

    No process-wide snapshot. The :script scheduler advances next_run on disk
    while this process is idle, so every read and every write starts from the file;
    that is the whole reason the desktop version dropped its config cache.
    """
    with _config_lock:
        name=_config_name if preset is None else _validate_preset_name(preset)
        if not (_root/'config'/f'{name}.json').is_file():
            raise ValueError('预设不存在：'+name)
        return _load_config(name)


def _save_config(settings,reason):
    settings.save()
    _notify_state()


def set_active_config(name):
    with _config_lock:
        if _active or _schedule_active:raise RuntimeError('任务运行时请先停止再切换脚本预设')
        _activate_preset_locked(name)
        return json.dumps(dict(active=_config_name),ensure_ascii=False)

def _activate_preset_locked(preset):
    global _config_name,_preset_activated
    if preset is not None:
        _config_name=_validate_preset_name(preset)
        config(preset)
        _preset_activated=True

def _preset_preview(raw,translations,key_to_task):
    from datetime import datetime
    now=datetime.now().replace(microsecond=0)
    pending=[];waiting=[]
    for key,section in raw.items():
        if not isinstance(section,dict):continue
        sched=section.get('scheduler')
        if not isinstance(sched,dict) or not sched.get('enable'):continue
        task_id=key_to_task.get(key)
        if not task_id:continue
        nr=str(sched.get('next_run') or '')
        title=translations.get(task_id,task_id)
        try:dt=datetime.fromisoformat(nr.replace(' ','T'))
        except Exception:dt=now
        (pending if dt<=now else waiting).append((dt,nr,title,task_id))
    if pending:
        pending.sort(key=lambda x:x[0])
        return dict(type='pending',id=pending[0][3],title=pending[0][2],time='')
    if waiting:
        waiting.sort(key=lambda x:x[0])
        return dict(type='waiting',id=waiting[0][3],title=waiting[0][2],time=waiting[0][1])
    return dict(type='none',id='',title='',time='')

def list_presets(selected=None):
    with _config_lock:
        name=_config_name if selected is None else _validate_preset_name(selected)
        return _list_presets(name)

def _list_presets(selected,settings=None):
    config_dir=_root/'config'
    names=[p.stem for p in config_dir.glob('*.json') if p.stem not in _RESERVED_PRESETS]
    names=sorted(set(names),key=lambda s:(0 if s=='android' else 1,s.lower()))
    if not names:names=['android']
    translations=json.loads(labels())
    # Inverted static map (configKey -> task id); no ConfigModel instance needed.
    key_to_task={key:name for name,key in _config_key_map().items()}
    running_title=translations.get(_running_task,_running_task) if (_active and _running_task) else ''
    result=[]
    for stem in names:
        path=config_dir/f'{stem}.json'
        preview=dict(type='none',id='',title='',time='')
        if stem==_config_name and _active and _running_task:
            preview=dict(type='running',id=_running_task,title=running_title,time='')
        elif path.is_file():
            try:
                raw=json.loads(path.read_text(encoding='utf-8-sig'))
                preview=_preset_preview(raw,translations,key_to_task)
            except Exception:
                pass
        result.append(dict(name=stem,active=(stem==selected),running=(stem==_config_name and (_active or _schedule_active)),preview=preview))
    return json.dumps(result,ensure_ascii=False)

_config_key_map_cache=None
def _config_key_map():
    """task id -> ConfigModel field name, built from the model CLASS only.

    Instantiating ConfigModel just to ask its field names is what made the UI's
    2s poll rewrite config/<preset>.json (see _normalize_android_device); the
    class already carries everything needed.
    """
    global _config_key_map_cache
    if _config_key_map_cache is None:
        from module.config.config import ConfigModel
        mapping={}
        for key in ConfigModel.model_fields:
            try: name=ConfigModel.type(key)
            except Exception: continue
            # Plain scalars (config_name -> 'str') are not task groups.
            if not name or name in ('str','int','float','bool','NoneType'): continue
            if name not in mapping: mapping[name]=key
        _config_key_map_cache=mapping
    return _config_key_map_cache

def _has_scheduler_field(key):
    """Whether this config group is a task group (owns a Scheduler sub-model)."""
    try:
        from module.config.config import ConfigModel
        field=ConfigModel.model_fields.get(key)
        annotation=getattr(field,'annotation',None)
        return bool(annotation is not None and 'scheduler' in getattr(annotation,'model_fields',{}))
    except Exception:
        return False

def catalog(settings=None):
    # `settings` kept for callers that still pass it; the mapping needs no instance.
    names=json.loads((_root/'runtime-manifest.json').read_text())['tasks']
    translations=json.loads(labels())
    keys=_config_key_map()
    result=[]
    for name in names:
        key=keys.get(name)
        # Chess depends on the desktop minitouch / uiautomator2 stack that cannot load here.
        deferred=name in _DEFERRED_TASKS
        result.append(dict(id=name,label=translations.get(name,name)+('（暂缓）' if deferred else ''),configKey=key,runnable=not deferred,deferred=deferred))
    for name,key in (('GlobalGame','global_game'),('Script','script')):
        result.append(dict(id=name,label=translations.get(name,name),configKey=key,runnable=False))
    return json.dumps(result,ensure_ascii=False)

def labels():
    from android_oas.task_titles import TITLES
    result=dict(TITLES)
    from android_oas.oasx_labels import TRANSLATIONS
    result.update(TRANSLATIONS)
    for filename in ('module/config/i18n/zh-CN.json','assets/i18n/zh-CN.json'):
        path=_root/filename
        if path.is_file():result.update(json.loads(path.read_text(encoding='utf-8-sig')))
    return json.dumps(result,ensure_ascii=False)

def oas_call(request_json):
    """Route-identical OAS HTTP contract adapter (see docs/oasx-contract.md)."""
    from android_oas import oas_router
    return oas_router.dispatch(request_json)


def _migrate_rule_line_prefixes():
    """Strip the timestamp older builds prepended to ══/── rule lines.

    log_stats anchors task and battle boundaries at column 0, so those days stay
    unreadable (the 统计 page shows short or empty rows) until the prefix is removed.
    Only files older than today are rewritten: :script may be writing today's log right
    now, and a read-modify-write there would drop its newest lines. The marker keeps a
    normal launch cheap and re-arms when the date rolls over.
    """
    try:
        from datetime import date as _date
        marker=_root/'state'/'log-rule-prefix-migrated'
        today=_date.today().isoformat()
        if marker.is_file() and marker.read_text(encoding='utf-8').strip()==today:
            return
        pattern=re.compile(r'^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}\s+\|\s+\w+\s+\|\s+'
                           r'(?P<rule>[═─]{5,}(?:.*[═─]{5,})?)$')
        for path in (_root/'log').glob('*.txt'):
            day=path.name[:10]
            if day>=today:
                continue
            try:
                lines=path.read_text(encoding='utf-8',errors='replace').splitlines()
                out=[];changed=False
                for line in lines:
                    matched=pattern.match(line)
                    if matched:
                        out.append(matched.group('rule'));changed=True
                    else:
                        out.append(line)
                if changed:
                    path.write_text('\n'.join(out)+'\n',encoding='utf-8')
            except Exception:
                pass
        marker.parent.mkdir(parents=True,exist_ok=True)
        marker.write_text(today,encoding='utf-8')
    except Exception:
        pass

_RUNNING_STATE_FILE='runner-state.json'

def _write_runner_state(name='',preset=''):
    """Cross-process: :script publishes the current task; the :config process reads it.

    Written atomically (tmp + replace): :config polls this file on every dashboard
    render and must never observe a half-written JSON.
    """
    try:
        path=_root/'state'/_RUNNING_STATE_FILE
        path.parent.mkdir(parents=True,exist_ok=True)
        tmp=path.with_suffix('.tmp')
        tmp.write_text(json.dumps(dict(task=name or '',preset=preset or '',
            at=time.time(),pid=os.getpid()),ensure_ascii=False),encoding='utf-8')
        tmp.replace(path)
    except Exception:
        pass

def _record_executing(name):
    """Called by android_host around Script.run(): task start publishes the task
    name, task end clears it. Without this the state file only saw the empty
    `_android_executing` at get_next_task() time and the write guard never fired."""
    _write_runner_state(str(name or ''),_config_name if name else '')

def _read_runner_state():
    try:
        path=_root/'state'/_RUNNING_STATE_FILE
        return json.loads(path.read_text(encoding='utf-8'))
    except Exception:
        return {}

def _pid_alive(pid):
    """True when `pid` is a live process. Uses /proc or os.kill on POSIX (Android)
    and OpenProcess on Windows so tests never terminate anything with signal 0."""
    try:
        pid=int(pid)
    except Exception:
        return False
    if pid<=0:
        return False
    if os.name=='nt':
        try:
            import ctypes
            handle=ctypes.windll.kernel32.OpenProcess(0x1000,False,pid)
            if not handle:
                return False
            try:
                code=ctypes.c_ulong()
                if not ctypes.windll.kernel32.GetExitCodeProcess(handle,ctypes.byref(code)):
                    return False
                return code.value==259  # STILL_ACTIVE
            finally:
                ctypes.windll.kernel32.CloseHandle(handle)
        except Exception:
            return False
    try:
        os.kill(pid,0)
        return True
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    except Exception:
        try:
            return Path(f'/proc/{pid}').exists()
        except Exception:
            return False

def _task_is_running(preset,name):
    """Cross-process running-task guard.

    :config never calls set_active_config(), so its own _config_name is always
    'android'; the state file written by :script is the only authority. It is
    updated by android_host._mark_executing() when Script.run() starts/ends a
    task, so the task name is present for the whole task (not just at scheduler
    frame boundaries). Liveness uses the publisher pid: a long task stays valid
    no matter how long it runs, and a killed :script stops blocking edits
    immediately instead of waiting for a timestamp TTL.
    """
    state=_read_runner_state()
    if not isinstance(state,dict) or not state:
        return False
    pid=state.get('pid')
    if pid:
        if not _pid_alive(pid):
            return False
    else:
        # Old state files written before pid was recorded: fall back to the
        # original 30-minute timestamp window.
        try:
            if time.time()-float(state.get('at') or 0)>1800:
                return False
        except Exception:
            return False
    return str(state.get('preset',''))==preset and str(state.get('task',''))==name


def _config_raw(preset):
    """Read config/<preset>.json as plain JSON.

    Must never construct ConfigModel here: its __setattr__ calls save() on every
    assignment, so building a model rewrites the config file, bumps its mtime and
    makes the scheduler's wait_until() abort with "config changed" on every poll
    (which re-ran GotoMain in a loop while idle).
    """
    try:
        path=_root/'config'/f'{preset}.json'
        return json.loads(path.read_text(encoding='utf-8-sig'))
    except Exception:
        return {}

def _raw_scheduler(raw,key):
    section=raw.get(key) if isinstance(raw,dict) else None
    if not isinstance(section,dict):return None
    scheduler=section.get('scheduler')
    return scheduler if isinstance(scheduler,dict) else None

def task_catalog():
    """Static task metadata for the catalog + scheduler merge (Android-local).

    OASX builds its task catalog from GET /script_menu and learns enabled/next_run
    from the WS schedule frame. Android needs the runtime flags the menu does not
    carry (runnable / deferred / hasScheduler) and the menu placement, so this
    route returns the same rows the old preset_bundle dashboard had minus every
    per-preset field. Per-preset state comes only from the scheduler frame
    (`schedule_view` while idle, the live `{schedule}` frame while running).
    """
    from module.config.config_menu import ConfigMenu
    translations=json.loads(labels());locations={}
    # OASX gets this exact menu from /script_menu. Preserve both levels of order.
    for group_order,(group,names) in enumerate(ConfigMenu().menu.items()):
        for task_order,name in enumerate(names):
            locations.setdefault(name,dict(groupId=group,groupLabel=translations.get(group,group),
                menuOrder=group_order*1000+task_order))
    result=[]
    for entry in json.loads(catalog()):
        key=entry.get('configKey')
        row=dict(entry)
        row.setdefault('deferred',False)
        row['hasScheduler']=bool(_has_scheduler_field(key)) if key else False
        row.update(locations.get(entry['id'],dict(groupId='',groupLabel='',menuOrder=1000000)))
        result.append(row)
    return json.dumps(sorted(result,key=lambda entry:entry['menuOrder']),ensure_ascii=False)

def schedule_view(preset=None):
    """The same queue the scheduler would build, without running the script.

    Used only while no run is active: Android kills :script when it stops, so there
    is no process left to broadcast a queue. Same rule as Config.update_scheduler:
    due tasks by SCHEDULER_PRIORITY, waiting tasks by time. No extra fields.
    """
    with _config_lock:
        preset=_config_name if preset is None else _validate_preset_name(preset)
        settings=config(preset)
        # :config never runs the script, but the cached Config may still hold the task
        # of an earlier run. get_schedule_data would then report a running slot with
        # an old time. Clear it: with no run there is no running task.
        settings.task=None
        settings.update_scheduler()
        return json.dumps(settings.get_schedule_data(),ensure_ascii=False,default=str)

def list_error_logs(limit=30):
    err_root=_root/'log'/'error'
    if not err_root.is_dir():return '[]'
    items=[]
    for folder in sorted([p for p in err_root.iterdir() if p.is_dir()],key=lambda p:p.name,reverse=True)[:int(limit)]:
        meta_file=folder/'meta.json'
        if meta_file.is_file():
            try:
                items.append(json.loads(meta_file.read_text(encoding='utf-8')))
                continue
            except Exception:pass
        pngs=sorted(folder.glob('*.png'))
        items.append(dict(id=folder.name,timestampMs=int(folder.name) if folder.name.isdigit() else 0,
            timeText=folder.name,config=_config_name,task='',taskLabel='异常记录',summary='查看详情',imageCount=len(pngs)))
    return json.dumps(items,ensure_ascii=False)

def _error_log_dir(error_id):
    """Resolve an error-log folder id.

    save_error_log() names folders `<preset>_<epochMs>` on Android (e.g.
    oas2_1796993643943) and the desktop names them bare milliseconds, so both
    shapes have to be accepted. The old isdigit() gate rejected every Android
    id, which is why tapping an error record answered "无效的错误记录编号".
    """
    import re
    clean=str(error_id or '').strip()
    if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,63}',clean) or '..' in clean:
        raise ValueError('无效的错误记录编号')
    folder=_root/'log'/'error'/clean
    if not folder.is_dir():raise ValueError('错误记录不存在')
    return clean,folder

def delete_error_log(error_id=None):
    import shutil
    err_root=_root/'log'/'error'
    if not err_root.is_dir():return '[]'
    if error_id is None or not str(error_id).strip():
        shutil.rmtree(err_root,ignore_errors=True)
    else:
        # Same id rule as _error_log_dir: <preset>_<epochMs> or bare milliseconds.
        clean,folder=_error_log_dir(error_id)
        shutil.rmtree(folder,ignore_errors=True)
    return list_error_logs()

def _stats_service():
    from module.server import log_stats
    log_stats.LOG_ROOT=(_root/'log').resolve()
    return log_stats.log_stats_service

def _income_mod():
    from module import log_income
    log_income.INCOME_LOG_DIR=(_root/'log').resolve()
    log_income.INCOME_STORE_DIR=(_root/'log'/'income').resolve()
    return log_income

def income_dates(script_name=None):
    name=str(script_name or _config_name).strip() or _config_name
    dates=[d.isoformat() for d in _income_mod().income_dates(name)]
    return json.dumps(dict(script_name=name,dates=dates),ensure_ascii=False)

def income_day(date_text=None,script_name=None):
    from datetime import date,datetime
    mod=_income_mod()
    name=str(script_name or _config_name).strip() or _config_name
    raw_date=str(date_text or '').strip()
    target_day=datetime.strptime(raw_date,'%Y-%m-%d').date() if raw_date else date.today()
    report=mod.build_income_report(name,target_day)
    if report is None:
        report=dict(script_name=name,date=target_day.isoformat(),collected_at='',baseline_date='',items=[])
    return json.dumps(report,ensure_ascii=False)

def income_history(days=30,script_name=None):
    name=str(script_name or _config_name).strip() or _config_name
    payload=_income_mod().income_history(name,max(1,min(3650,int(days or 30))))
    return json.dumps(payload,ensure_ascii=False)

def income_delete(date_text=None,script_name=None):
    from datetime import datetime
    mod=_income_mod()
    name=str(script_name or _config_name).strip() or _config_name
    raw_date=str(date_text or '').strip()
    if raw_date:
        days=[datetime.strptime(part.strip(),'%Y-%m-%d').date() for part in raw_date.split(',') if part.strip()]
    else:
        days=mod.income_dates(name)
    deleted=mod.delete_income_days(name,days)
    remaining=[d.isoformat() for d in mod.income_dates(name)]
    return json.dumps(dict(script_name=name,deleted=deleted,dates=remaining),ensure_ascii=False)

def _wake_game(settings,device,host,name=''):
    """游戏未运行时的最小唤醒：只拉起，不重启进程。

    与 `Restart` 任务的区别：这里绝不调用 `app_stop()`。
    - 游戏进程还活着：`host.launch()` 走 DeviceBridge 的 moveExisting 分支，
      把现有会话接管到虚拟屏并切到前台，登录状态不丢；
    - 进程已退出：才是真正的冷启动。

    唤醒后复用 `LoginService` 把登录页/公告处理到可操作的主界面，
    因为除 `Restart` 外的任务都没有登录流程。失败时抛 `GameNotRunningError`，
    由调用方（调度器）决定是退回完整 Restart 还是停计划——这里不擅自重启游戏。
    """
    from module.logger import logger
    from module.exception import GameNotRunningError
    logger.warning(f'游戏未运行，自动拉起（不重启进程）: {name or "-"}')
    try:
        if hasattr(host,'ensureDisplay'):host.ensureDisplay()
    except Exception:
        pass
    try:
        device.app_start()
        device.wait_app_start_ready(timeout=30)
    except Exception as error:
        raise GameNotRunningError(f'游戏未运行，自动拉起失败：{error}') from error
    if not device.app_is_running():
        raise GameNotRunningError('游戏未运行，自动拉起后仍未在前台')
    try:
        # 必须在当前 config 上下文里构造：LoginService 要读 restart.login_character_config。
        from tasks.Component.Login.service import LoginService
        LoginService(config=settings,device=device).app_handle_login()
    except GameNotRunningError:
        raise
    except Exception as error:
        raise GameNotRunningError(f'游戏已拉起，但登录未完成：{error}') from error
    logger.info('游戏已自动拉起并完成登录，继续执行当前任务')










"""
Desktop-only modules that the phone must never load:
  zerorpc / zmq      -> desktop GUI RPC image+OCR servers, in-process on Android.
  ...and the three methods that use them (init_server / run_server / gui_mirror_image).
"""
_DESKTOP_RPC_IMPORTS={'zerorpc','zmq'}
# module/image/rpc.py and module/ocr/rpc.py spawn zerorpc servers and import
# zerorpc themselves. Android installs in-process clients in _install_image /
# _install_ocr, so their `ensure_*_server_ready` entry points must not be loaded.
_DESKTOP_RPC_SERVER_MODULES={'module.image.rpc','module.ocr.rpc'}
_DESKTOP_RPC_METHODS={'init_server','run_server','gui_mirror_image'}


def _strip_desktop_rpc(tree):
    """Remove desktop RPC imports and methods from a parsed script.py AST.

    Android runs image/OCR in-process, so script.py's zerorpc server is dead
    weight that would otherwise fail to import (no zerorpc wheel) and abort the
    whole scheduler. We delete those nodes instead of faking the modules.
    """
    kept=[]
    for node in tree.body:
        if isinstance(node,ast.Import):
            node.names=[n for n in node.names if n.name.split('.')[0] not in _DESKTOP_RPC_IMPORTS]
            if node.names:kept.append(node)
            continue
        if isinstance(node,ast.ImportFrom):
            module=node.module or ''
            if module.split('.')[0] in _DESKTOP_RPC_IMPORTS:continue
            if module in _DESKTOP_RPC_SERVER_MODULES:continue
            kept.append(node);continue
        if isinstance(node,ast.ClassDef) and node.name=='Script':
            node.body=[item for item in node.body
                       if not (isinstance(item,(ast.FunctionDef,ast.AsyncFunctionDef))
                               and item.name in _DESKTOP_RPC_METHODS)]
        kept.append(node)
    tree.body=kept
    return tree

def start_scheduler(root,host,preset='android'):
    """Run the ORIGINAL desktop OAS Script.loop() in this (script) process.

    This is the counterpart of desktop `script_process.func()`. Everything
    scheduler-related lives in upstream script.py / runtime_controller.py; this
    function only wires the Android platform into them and blocks until the
    scheduler exits. The Java ScriptService kills the process on return.
    """
    global _host,_config_name,_current_script
    initialize(str(root),host)
    if preset:
        with _config_lock:set_active_config(preset)
    # The original Script.loop() builds Device(self.config) directly from the
    # saved JSON, so the phone's real package name must be on disk BEFORE any
    # Config is constructed. 1.0.9's run() did exactly this per task; the desktop
    # loop has no equivalent because desktop already reads a correct package.
    with _config_lock:
        boot=config()
        boot.model.script.device.package_name=str(host.gamePackage())
        boot.model.script.device.screenshot_method='ADB'
        boot.model.script.device.control_method='adb'
        boot.model.script.device.serial='android-shizuku'
        boot.save()
        _sanitize_device_json(_root/'config'/f'{boot.config_name}.json')
    from module.logger import logger as _boot_logger
    _boot_logger.info(f'[Android] package for scheduler: {host.gamePackage()}')
    from android_oas import android_host
    # Desktop/emulator modules (platform2 -> uiautomator2) do not exist on a
    # phone. Install the no-emulator placeholder before script.py imports its
    # runtime controller, otherwise the import aborts the scheduler.
    android_host.prepare_platform()
    # Load script.py from the runtime pack, minus its desktop-only RPC layer.
    # We strip (not stub) zerorpc/zmq and their three methods so the phone never
    # touches the desktop GUI RPC server at all.
    script_path=Path(_root)/'script.py'
    tree=ast.parse(script_path.read_text(encoding='utf-8-sig'))
    tree=_strip_desktop_rpc(tree)
    script_module=types.ModuleType('oas_script')
    script_module.__file__=str(script_path)
    sys.modules['oas_script']=script_module
    exec(compile(tree,str(script_path),'exec'),script_module.__dict__)

    install_state_channel=android_host.install(script_module,host)
    script=script_module.Script(config_name=_config_name)
    # Published for refresh_schedule(): the main process relays a call here after
    # :config writes a schedule change, and that path needs the live Script object.
    _current_script=script

    # Desktop sends scheduler state to the GUI over a multiprocessing Queue.
    # Forward it to the main process instead; Script.loop() itself is untouched.
    class _StateQueue:
        def put(self,value):
            # Desktop ScriptProcess: script.loop() puts {"schedule": ...} onto the
            # state_queue once per loop and the main process broadcasts that single
            # snapshot over the websocket. Do the same here - one channel, one frame.
            try:
                if not isinstance(value,dict) or 'schedule' not in value:return
                schedule=value['schedule']
                if not isinstance(schedule,dict):return
                # Desktop contract, unchanged: the frame is running/pending/waiting and
                # nothing else. The UI renders it verbatim; it never guesses.
                try:
                    _write_runner_state(str(getattr(script,'_android_executing','') or ''),
                                        _config_name)
                except Exception:
                    pass
                host.publishState(json.dumps(dict(schedule=schedule),
                                            ensure_ascii=False,default=str))
            except Exception:pass
    script.state_queue=_StateQueue()
    if callable(install_state_channel):install_state_channel(script)
    from module.logger import logger
    # Desktop assumes the game is already running when the scheduler starts
    # (the GUI opens it first). On a phone the virtual display is brand new and
    # the game may be closed, so Script.run()'s first screenshot would fail with
    # "虚拟屏没有有效新画面". Wake the game once before entering the loop.
    try:
        settings=script.config
        device=script.device
        logger.warning(f'[Android] device.package={device.package!r} host.gamePackage={host.gamePackage()!r} '
                       f'screenshot_method={getattr(device,"screenshot_method",None)!r}')
        if str(device.package)!=str(host.gamePackage()):
            logger.warning('[Android] package mismatch, overriding device.package to host package')
            device.package=str(host.gamePackage())
            settings.model.script.device.package_name=str(host.gamePackage())
            settings.save()
        if not device.app_is_running():
            _wake_game(settings,device,host,'scheduler-start')
    except Exception as error:
        logger.warning(f'[Android] pre-loop game wake failed: {error}')
    logger.info(f'[Android] Script.loop() started in script process, preset={_config_name}')
    try:
        script.loop()
    except SystemExit as error:
        logger.info(f'[Android] OAS requested exit: {error.code}')
    finally:
        _write_runner_state('','')
        try:script._cooperation.close()
        except Exception:pass
    return json.dumps(dict(status='finished',detail='Script.loop() returned'),ensure_ascii=False)
