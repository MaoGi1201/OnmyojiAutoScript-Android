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
import sys
import threading
import time
import types
import traceback
from typing import Any

_root=None
_host=None
_config=None
_config_name='android'
_active=False
_schedule_active=False
_ready=False
_running_task=None
_last_outcome=None
_sleep=time.sleep
_guard=None
_config_lock=threading.RLock()
_stop_event=threading.Event()
_wakeup_event=threading.Event()
_recent_logs=deque(maxlen=200)
_RESERVED_PRESETS={'template','android-audit','Home','home'}
# Tasks that cannot run in this shell: Chess needs the desktop minitouch/uiautomator2 stack.
_DEFERRED_TASKS={'Chess'}

class Cancelled(BaseException):
    pass

def request_stop():
    _stop_event.set()
    _wakeup_event.set()

def wake_schedule():
    _wakeup_event.set()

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

def _wait_schedule(seconds):
    duration=max(0.0,float(seconds))
    if duration<=0:return
    if _wakeup_event.wait(duration):
        if not _stop_event.is_set():
            _wakeup_event.clear()

def _wait_idle(host, seconds):
    duration = max(0.0, float(seconds))
    begin = getattr(host, 'beginIdleWait', None)
    if duration >= 60 and begin is not None and begin(int(duration * 1000)):
        try:
            _wait_schedule(duration)
        finally:
            host.endIdleWait()
    else:
        _wait_schedule(min(1.0, duration))

def _module(name,**values):
    module=types.ModuleType(name);module.__dict__.update(values);sys.modules[name]=module;return module

def initialize(root,host):
    global _root,_host,_ready
    with _config_lock:
        if not (_active or _schedule_active):_host=host
    if _ready:return
    _root=Path(str(root));os.chdir(_root);sys.path.insert(0,str(_root));sys.dont_write_bytecode=True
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
    _rich_tag=re.compile(r'\[(?:/|#[0-9a-fA-F]{3,8}|(?:bold|dim|italic|underline|blink|reverse|strike|black|red|green|yellow|blue|magenta|cyan|white|bright_[a-z]+|dark_[a-z]+|orange[0-9]?|purple|grey[0-9]*|gray[0-9]*|on [a-z_0-9#]+)(?:\s+(?:bold|dim|italic|underline|black|red|green|yellow|blue|magenta|cyan|white|bright_[a-z]+|on [a-z_0-9#]+))*)\]')
    _log_file_lock=threading.Lock()
    def _append_daily_log(text):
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
                host.log(line)
                day_str=time.strftime('%Y-%m-%d',lt)
                _append_daily_log(f'{day_str} {stamp} | {record.levelname} | {msg}\n')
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
    changed=create or not checkin.manual_claim
    for field,value in values.items():
        if getattr(device,field)!=value:
            setattr(device,field,value);changed=True
    # 手机端永远走 adb 这一路：桌面版模式会让 device 组按 Win32 分支初始化，安卓上必炸。
    if str(getattr(device,'emulator_control',''))!='emulator':
        try:
            device.emulator_control='emulator';changed=True
        except Exception:
            pass
    checkin.manual_claim=True
    if changed:settings.save()
    return settings

def _load_config(name):
    from module.config.config import Config
    path=_root/'config'/f'{name}.json'
    exists=path.is_file()
    # 必须在 Config() 之前：日服包名/桌面控制方式会让 ConfigModel 校验直接失败。
    _sanitize_device_json(path)
    return _normalize_android_device(Config(name),create=not exists)

def config(preset=None):
    global _config
    with _config_lock:
        if preset is not None:
            name=_validate_preset_name(preset)
            if name!=_config_name:
                if not (_root/'config'/f'{name}.json').is_file():
                    raise ValueError('预设不存在：'+name)
                return _load_config(name)
        if _config is None:_config=_load_config(_config_name)
        return _config

def active_config():
    with _config_lock:return _config_name

def set_active_config(name):
    with _config_lock:
        if _active or _schedule_active:raise RuntimeError('任务运行时请先停止再切换脚本预设')
        _activate_preset_locked(name)
        return preset_bundle()

def _activate_preset_locked(preset):
    global _config,_config_name
    settings=config(preset)
    if preset is not None:
        _config_name=_validate_preset_name(preset)
        _config=settings

def preset_bundle(preset=None):
    with _config_lock:
        name=_config_name if preset is None else _validate_preset_name(preset)
        settings=config(name)
        return json.dumps(dict(active=name,presets=json.loads(_list_presets(name,settings)),
            dashboard=_dashboard(name,settings)),ensure_ascii=False)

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

def list_presets():
    with _config_lock:return _list_presets(_config_name,config())

def _list_presets(selected,settings):
    config_dir=_root/'config'
    names=[p.stem for p in config_dir.glob('*.json') if p.stem not in _RESERVED_PRESETS]
    names=sorted(set(names),key=lambda s:(0 if s=='android' else 1,s.lower()))
    if not names:names=['android']
    translations=json.loads(labels())
    key_to_task={k:type(settings.model).type(k) for k in type(settings.model).model_fields}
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

def suggest_preset_name():
    existing={item['name'] for item in json.loads(list_presets())}
    idx=1
    while f'oas{idx}' in existing:idx+=1
    return f'oas{idx}'

def create_preset(name,source=None,import_json=None):
    global _config,_config_name
    with _config_lock:
        if _active or _schedule_active:raise RuntimeError('任务运行时请先停止再新建预设')
        clean=_validate_preset_name(name)
        config_dir=_root/'config'
        config_dir.mkdir(parents=True,exist_ok=True)
        target=config_dir/f'{clean}.json'
        if target.exists():raise ValueError('同名预设已存在：'+clean)
        try:
            if import_json is not None and str(import_json).strip():
                raw=json.loads(str(import_json))
                if not isinstance(raw,dict):raise ValueError('导入 JSON 顶层必须是对象')
                raw['config_name']=clean
                device=raw.setdefault('script',{}).setdefault('device',{})
                device['control_method']='adb'
                device['screenshot_method']='ADB'
                device['serial']='android-shizuku'
                target.write_text(json.dumps(raw,ensure_ascii=False,indent=2),encoding='utf-8')
            elif source and str(source).strip() and str(source)!='__template__':
                src_file=config_dir/f'{str(source).strip()}.json'
                if not src_file.is_file():raise ValueError('来源预设不存在')
                raw=json.loads(src_file.read_text(encoding='utf-8-sig'))
                raw['config_name']=clean
                target.write_text(json.dumps(raw,ensure_ascii=False,indent=2),encoding='utf-8')
            settings=_load_config(clean)
        except Exception:
            if target.exists():target.unlink()
            raise
        _config_name=clean;_config=settings
        return preset_bundle()

def rename_preset(old_name,new_name,selected=None):
    global _config,_config_name
    with _config_lock:
        if _active or _schedule_active:raise RuntimeError('任务运行时请先停止再重命名')
        old_clean=_validate_preset_name(old_name)
        new_clean=_validate_preset_name(new_name)
        selected=_config_name if selected is None else _validate_preset_name(selected)
        config_dir=_root/'config'
        src=config_dir/f'{old_clean}.json'
        dst=config_dir/f'{new_clean}.json'
        if not src.is_file():raise ValueError('预设不存在')
        if dst.exists():raise ValueError('名称已存在：'+new_clean)
        raw=json.loads(src.read_text(encoding='utf-8-sig'))
        raw['config_name']=new_clean
        dst.write_text(json.dumps(raw,ensure_ascii=False,indent=2),encoding='utf-8')
        src.unlink()
        if _config_name==old_clean:_config_name=new_clean;_config=None
        return preset_bundle(new_clean if selected==old_clean else selected)

def delete_preset(name,selected=None):
    global _config,_config_name
    with _config_lock:
        if _active or _schedule_active:raise RuntimeError('任务运行时请先停止再删除预设')
        clean=_validate_preset_name(name)
        selected=_config_name if selected is None else _validate_preset_name(selected)
        presets=json.loads(list_presets())
        remaining=[item['name'] for item in presets if item['name']!=clean]
        if not remaining:raise ValueError('至少保留一个脚本预设')
        target=_root/'config'/f'{clean}.json'
        if target.is_file():target.unlink()
        if _config_name==clean:_config_name=remaining[0];_config=None
        return preset_bundle(remaining[0] if selected==clean else selected)

def export_preset(name=None):
    with _config_lock:
        target_name=_validate_preset_name(name or _config_name)
        if target_name==_config_name:config().save()
        path=_root/'config'/f'{target_name}.json'
        if not path.is_file():raise ValueError('预设不存在')
        return path.read_text(encoding='utf-8-sig')

def import_task_json(name,json_text,preset=None):
    with _config_lock:
        preset=_config_name if preset is None else _validate_preset_name(preset)
        if _task_is_running(preset,name):raise RuntimeError('当前任务正在运行中，请稍后再导入')
        settings=config(preset)
        entry=next(item for item in json.loads(catalog(settings)) if item['id']==name)
        key=entry['configKey']
        if key is None:raise ValueError('该任务没有独立配置')
        payload=json.loads(str(json_text))
        if not isinstance(payload,dict):raise ValueError('导入 JSON 必须是对象')
        if key in payload and isinstance(payload[key],dict):payload=payload[key]
        definition=_save_task_config(name,json.dumps(payload,ensure_ascii=False),settings)
        return json.dumps(dict(config=json.loads(definition),dashboard=_dashboard(preset,settings)),ensure_ascii=False)

def export_task_json(name,preset=None):
    data=json.loads(task_config(name,preset))['value']
    return json.dumps(data,ensure_ascii=False,indent=2)

def catalog(settings=None):
    if settings is None:settings=config()
    names=json.loads((_root/'runtime-manifest.json').read_text())['tasks']
    translations=json.loads(labels())
    result=[]
    for name in names:
        key=next((key for key in type(settings.model).model_fields if type(settings.model).type(key)==name),None)
        # Chess depends on the desktop minitouch / uiautomator2 stack that cannot load here.
        deferred=name in _DEFERRED_TASKS
        result.append(dict(id=name,label=translations.get(name,name)+('（暂缓）' if deferred else ''),configKey=key,runnable=not deferred,deferred=deferred))
    for name,key in (('GlobalGame','global_game'),('Script','script')):
        result.append(dict(id=name,label=translations.get(name,name),configKey=key,runnable=False))
    return json.dumps(result,ensure_ascii=False)

def _entry(name):
    allowed={item['id'] for item in json.loads(catalog()) if item['runnable']}
    if name not in allowed:raise ValueError('未知任务：'+name)
    if name=='Hyakkiyakou':
        # The bundled hya_device imports module.device.handle (win32 handle tree) at module
        # level, so the desktop-only import surface has to be stubbed before the task loads.
        from android_oas.hyakkiyakou import load_entry
        return load_entry()
    entry=importlib.import_module('tasks.'+name+'.script_task').ScriptTask
    if not callable(getattr(entry,'run',None)):raise TypeError('任务没有执行入口：'+name)
    if name=='DraftDuel':
        from tasks.DraftDuel.runtime import deployment
        def drag_to_field(device,p1,p2,hold_duration=.2,point_random=(-2,-2,2,2),swipe_duration=.45,name='draft_battle_field'):
            device.press_and_drag(p1,p2,hold_duration=hold_duration,swipe_duration=swipe_duration,name=name)
            return True
        deployment.drag_to_field=drag_to_field
    if name=='AutoCheckinBigGod':
        entry._check_adb_connection=lambda self:True
        entry._adb_shell=lambda self,cmd,timeout=15:self.device.adb_shell(cmd)
        from tasks.AutoCheckinBigGod.portrait_ui import PortraitUIMixin
        def begin(self):
            _host.setPortrait(True);self.device.orientation=0
            self.device._screen_size_checked=True;self.device._screen_black_checked=True
        def launch(self,package,timeout=30):
            _host.launch(str(package));return self.device.app_is_alive(package)
        def cleanup(self):
            _host.setPortrait(False);_host.launch(str(_host.gamePackage()))
        PortraitUIMixin._init_portrait=begin;PortraitUIMixin._launch_app_foreground=launch
        PortraitUIMixin._cleanup_portrait=cleanup
    return entry

def task_config(name,preset=None):
    with _config_lock:return _task_config(name,config(preset))

def _task_config(name,settings):
    entry=next(item for item in json.loads(catalog(settings)) if item['id']==name)
    if entry['configKey'] is None:return json.dumps(dict(value={},schema=dict(type='object',properties={})))
    model=getattr(settings.model,entry['configKey'])
    # Some upstream defaults are stored as old aliases (e.g. green_mark_type).
    # Normalize them with the real validator before presenting an editable form.
    value=type(model).model_validate(model.model_dump()).model_dump(mode='json')
    schema=type(model).model_json_schema()
    # Options the Android adapter overwrites anyway (window screenshot / PostMessage click,
    # model precision and engine); shown read-only would only invite a useless edit.
    desktop_fields={}
    if name=='Hyakkiyakou':
        from android_oas.hyakkiyakou import DESKTOP_FIELDS
        desktop_fields=DESKTOP_FIELDS
    # Respect OAS dynamic_hide (0xABCDEF sentinel) and ui_hidden markers, matching desktop config_model.py.
    try:
        visible=model.model_dump(context={'hide':True})
        defs=schema.get('$defs') or {}
        top_props=schema.get('properties') or {}
        for gkey in list(top_props.keys()):
            gprop=top_props.get(gkey) or {}
            if visible.get(gkey)==0xABCDEF or gprop.get('ui_hidden') is True:
                top_props.pop(gkey,None)
                continue
            gval=visible.get(gkey)
            if not isinstance(gval,dict):continue
            ref=gprop.get('$ref')
            if isinstance(ref,str) and ref.startswith('#/$defs/'):
                dname=ref[len('#/$defs/'):]
                target=defs.get(dname)
                if isinstance(target,dict) and isinstance(target.get('properties'),dict):
                    cloned=json.loads(json.dumps(target))
                    sub_props=cloned['properties']
                    hidden=desktop_fields.get(gkey,())
                    for fkey in list(sub_props.keys()):
                        fprop=sub_props.get(fkey) or {}
                        if fkey in hidden or gval.get(fkey)==0xABCDEF or fprop.get('ui_hidden') is True:
                            sub_props.pop(fkey,None)
                    new_name=f'{dname}__{gkey}'
                    defs[new_name]=cloned
                    gprop['$ref']=f'#/$defs/{new_name}'
            elif isinstance(gprop.get('properties'),dict):
                sub_props=gprop['properties']
                hidden=desktop_fields.get(gkey,())
                for fkey in list(sub_props.keys()):
                    fprop=sub_props.get(fkey) or {}
                    if fkey in hidden or gval.get(fkey)==0xABCDEF or fprop.get('ui_hidden') is True:
                        sub_props.pop(fkey,None)
    except Exception:pass
    # 手机端不提供桌面版（PC 客户端）那一组：窗口标题/绑定账号/窗口类名/PID 在安卓上没有意义，
    # 「运行方式」也固定走 adb，所以连切换项一起隐藏。对应 OAS config_model.filter_items_by_mode。
    try:
        (schema.get('properties') or {}).pop('desktop',None)
        defs=schema.get('$defs') or {}
        defs.pop('Desktop',None)
        defs.pop('DesktopAccountId',None)
        holders=[defs.get('Device')]+[prop for prop in (schema.get('properties') or {}).values() if isinstance(prop,dict)]
        for holder in holders:
            props=holder.get('properties') if isinstance(holder,dict) else None
            if isinstance(props,dict):
                props.pop('emulator_control',None)
    except Exception:pass
    if name=='CustomTask':
        from tasks.CustomTask.config import TASK_TYPES
        variants=[];definitions=schema.setdefault('$defs',{})
        def rewrite(node,prefix):
            if isinstance(node,dict):
                return {key:(value.replace('#/$defs/','#/$defs/'+prefix) if key=='$ref' else rewrite(value,prefix)) for key,value in node.items()}
            if isinstance(node,list):return [rewrite(item,prefix) for item in node]
            return node
        for task,(label,kind) in TASK_TYPES.items():
            child=kind.model_json_schema();prefix=task+'-'
            definitions.update({prefix+key:rewrite(item,prefix) for key,item in child.pop('$defs',{}).items()})
            child=rewrite(child,prefix);child['properties'].pop('scheduler',None)
            variants.append(dict(type='object',title=label,properties={
                'id':dict(type='string',**{'x-random-id':True}),
                'type':dict(type='string',const=task,default=task),
                'settings':child}))
        schema['properties']['entries']['items']={'oneOf':variants}
    return json.dumps(dict(value=value,schema=schema),ensure_ascii=False)

def form_cases():
    # tasks.CustomTask only exists in some OAS forks (the upstream custom-task
    # builder). A source tree without it simply has no custom-task form.
    try:
        from tasks.CustomTask.config import CustomTask,TASK_TYPES
    except Exception:
        return json.dumps([],ensure_ascii=False)
    model=CustomTask()
    for task in TASK_TYPES:model.add(task)
    definition=json.loads(task_config('CustomTask'));definition['value']=model.model_dump(mode='json')
    return json.dumps([dict(task='CustomTask',label='CustomTask-six-entry-types',definition=definition)],ensure_ascii=False)

def labels():
    from android_oas.task_titles import TITLES
    result=dict(TITLES)
    from android_oas.oasx_labels import TRANSLATIONS
    result.update(TRANSLATIONS)
    for filename in ('module/config/i18n/zh-CN.json','assets/i18n/zh-CN.json'):
        path=_root/filename
        if path.is_file():result.update(json.loads(path.read_text(encoding='utf-8-sig')))
    return json.dumps(result,ensure_ascii=False)

def _task_is_running(preset,name):
    return preset==_config_name and _active and _running_task==name

def dashboard(preset=None):
    with _config_lock:
        name=_config_name if preset is None else _validate_preset_name(preset)
        return json.dumps(_dashboard(name,config(name)),ensure_ascii=False)

def _dashboard(preset,settings):
    from module.config.config_menu import ConfigMenu
    result=[];translations=json.loads(labels());locations={}
    # OASX gets this exact menu from /script_menu. Preserve both levels of order.
    for group_order,(group,names) in enumerate(ConfigMenu().menu.items()):
        for task_order,name in enumerate(names):
            locations.setdefault(name,dict(groupId=group,groupLabel=translations.get(group,group),
                menuOrder=group_order*1000+task_order))
    for entry in json.loads(catalog(settings)):
        key=entry['configKey'];model=getattr(settings.model,key) if key else None
        scheduler=getattr(model,'scheduler',None)
        result.append(dict(entry,**locations.get(entry['id'],dict(groupId='',groupLabel='',menuOrder=1000000)),enabled=bool(scheduler and scheduler.enable),
            hasScheduler=scheduler is not None,nextRun=str(scheduler.next_run) if scheduler else None,
            running=_task_is_running(preset,entry['id'])))
    return sorted(result,key=lambda entry:entry['menuOrder'])

def set_task_enabled(name,enabled,preset=None):
    with _config_lock:
        preset=_config_name if preset is None else _validate_preset_name(preset)
        if _task_is_running(preset,name):raise RuntimeError('当前任务正在运行中，暂不可修改其启用状态')
        settings=config(preset)
        entry=next(item for item in json.loads(catalog(settings)) if item['id']==name)
        if not entry['runnable']:raise ValueError('该入口不能加入任务计划')
        model=getattr(settings.model,entry['configKey']) if entry['configKey'] else None
        if model is None or not hasattr(model,'scheduler'):raise ValueError('该任务只能单独运行')
        model.scheduler.enable=bool(enabled);settings.save()
        _wakeup_event.set();_notify_state()
        return json.dumps(_dashboard(preset,settings),ensure_ascii=False)

def set_task_next_run(name,next_run,enable=None,preset=None):
    from datetime import datetime
    with _config_lock:
        preset=_config_name if preset is None else _validate_preset_name(preset)
        if _task_is_running(preset,name):raise RuntimeError('当前任务正在运行中，暂不可调整调度时间')
        settings=config(preset)
        entry=next(item for item in json.loads(catalog(settings)) if item['id']==name)
        if not entry['runnable']:raise ValueError('该入口不能加入任务计划')
        model=getattr(settings.model,entry['configKey']) if entry['configKey'] else None
        if model is None or not hasattr(model,'scheduler'):raise ValueError('该任务没有调度计划')
        model.scheduler.next_run=datetime.fromisoformat(str(next_run).strip().replace(' ','T'))
        if enable is not None:model.scheduler.enable=bool(enable)
        settings.save()
        _wakeup_event.set();_notify_state()
        return json.dumps(_dashboard(preset,settings),ensure_ascii=False)

def quick_run_task(name,preset=None):
    from datetime import datetime,timedelta
    target=(datetime.now().replace(microsecond=0)-timedelta(days=1)).strftime('%Y-%m-%d %H:%M:%S')
    return set_task_next_run(name,target,enable=True,preset=preset)

def quick_wait_task(name,preset=None):
    from datetime import datetime,timedelta
    target=(datetime.now().replace(microsecond=0)+timedelta(days=1)).strftime('%Y-%m-%d %H:%M:%S')
    return set_task_next_run(name,target,enable=True,preset=preset)

def bulk_quick_schedule(run_now,preset=None):
    from datetime import datetime,timedelta
    target=datetime.now().replace(microsecond=0)+(timedelta(days=-1) if run_now else timedelta(days=1))
    with _config_lock:
        preset=_config_name if preset is None else _validate_preset_name(preset)
        settings=config(preset);changed=False
        for entry in json.loads(catalog(settings)):
            if not entry['runnable'] or not entry['configKey']:continue
            if _task_is_running(preset,entry['id']):continue
            model=getattr(settings.model,entry['configKey'])
            scheduler=getattr(model,'scheduler',None)
            if scheduler is not None and scheduler.enable:
                scheduler.next_run=target;changed=True
        if changed:
            settings.save()
            _wakeup_event.set();_notify_state()
        return json.dumps(_dashboard(preset,settings),ensure_ascii=False)

def save_task_config(name,data,preset=None):
    with _config_lock:
        return _save_task_config(name,data,config(preset))

def _save_task_config(name,data,settings):
    entry=next(item for item in json.loads(catalog(settings)) if item['id']==name)
    if entry['configKey'] is None:
        if json.loads(str(data)):raise ValueError('该任务没有独立配置')
        return _task_config(name,settings)
    old=getattr(settings.model,entry['configKey'])
    replacement=type(old).model_validate(json.loads(str(data)))
    if name=='AutoCheckinBigGod' and not replacement.checkin_config.manual_claim:
        raise ValueError('手机版大神签到使用无需 Root 的界面领取模式，请保持“手动领取”开启')
    setattr(settings.model,entry['configKey'],replacement);settings.save()
    _wakeup_event.set();_notify_state()
    return _task_config(name,settings)

def _save_error_snapshot(task_name,error_text,tb_text,device=None,settings=None):
    try:
        err_cfg=getattr(getattr(settings,'model',None),'script',None)
        err_cfg=getattr(err_cfg,'error',None)
        if err_cfg is not None and not getattr(err_cfg,'save_error',True):
            return None
        ts_ms=int(time.time()*1000)
        err_root=_root/'log'/'error'
        folder=err_root/str(ts_ms)
        folder.mkdir(parents=True,exist_ok=True)
        frames=[]
        if device is not None:
            q=getattr(device,'screenshot_deque',None)
            if q:frames=list(q)
            elif getattr(device,'image',None) is not None:frames=[(ts_ms,device.image)]
        limit=max(1,min(20,int(getattr(err_cfg,'screenshot_length',1) or 1)))
        frames=frames[-limit:]
        saved_images=0
        if frames:
            import cv2
            for idx,(_,img) in enumerate(frames,1):
                try:
                    ok,buf=cv2.imencode('.png',cv2.cvtColor(img,cv2.COLOR_RGB2BGR))
                    if ok:
                        (folder/f'{idx:03d}.png').write_bytes(buf.tobytes())
                        saved_images+=1
                except Exception:pass
        translations=json.loads(labels())
        meta=dict(
            id=str(ts_ms),
            timestampMs=ts_ms,
            timeText=time.strftime('%Y-%m-%d %H:%M:%S',time.localtime(ts_ms/1000.0)),
            config=_config_name,
            task=str(task_name),
            taskLabel=translations.get(str(task_name),str(task_name)),
            summary=str(error_text),
            imageCount=saved_images,
        )
        (folder/'meta.json').write_text(json.dumps(meta,ensure_ascii=False,indent=2),encoding='utf-8')
        log_body='\n'.join(list(_recent_logs))
        full_log=f"{log_body}\n\n=== ERROR ({meta['timeText']} · {meta['taskLabel']}) ===\n{error_text}\n{tb_text}".strip()
        (folder/'log.txt').write_text(full_log,encoding='utf-8')
        # Keep at most 30 error folders to avoid filling phone storage.
        import shutil
        existing=sorted([p for p in err_root.iterdir() if p.is_dir()],key=lambda p:p.name,reverse=True)
        for stale in existing[30:]:
            shutil.rmtree(stale,ignore_errors=True)
        return str(ts_ms)
    except Exception:
        return None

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

def get_error_log(error_id):
    clean=str(error_id or '').strip()
    if not clean.isdigit():raise ValueError('无效的错误记录编号')
    folder=_root/'log'/'error'/clean
    if not folder.is_dir():raise ValueError('错误记录不存在')
    meta_file=folder/'meta.json'
    meta=json.loads(meta_file.read_text(encoding='utf-8')) if meta_file.is_file() else dict(
        id=clean,timeText=clean,task='',taskLabel='异常记录',summary='',imageCount=0)
    log_file=folder/'log.txt'
    log_text=log_file.read_text(encoding='utf-8') if log_file.is_file() else ''
    images=[str(p) for p in sorted(folder.glob('*.png'))]
    meta['imageCount']=len(images)
    return json.dumps(dict(meta=meta,logText=log_text,imagePaths=images),ensure_ascii=False)

def delete_error_log(error_id=None):
    import shutil
    err_root=_root/'log'/'error'
    if not err_root.is_dir():return '[]'
    if error_id is None or not str(error_id).strip():
        shutil.rmtree(err_root,ignore_errors=True)
    else:
        clean=str(error_id).strip()
        if clean.isdigit():
            shutil.rmtree(err_root/clean,ignore_errors=True)
    return list_error_logs()

def _stats_service():
    from module.server import log_stats
    log_stats.LOG_ROOT=(_root/'log').resolve()
    return log_stats.log_stats_service

def stats_dates(script_name=None):
    name=str(script_name or _config_name).strip() or _config_name
    payload=_stats_service().list_available_dates(name)
    return json.dumps(payload,ensure_ascii=False)

def stats_day(date_text=None,script_name=None):
    from datetime import date,datetime
    name=str(script_name or _config_name).strip() or _config_name
    raw_date=str(date_text or '').strip()
    target_day=datetime.strptime(raw_date,'%Y-%m-%d').date() if raw_date else date.today()
    payload=_stats_service().build_stats(name,target_day)
    payload['date']=target_day.isoformat()
    return json.dumps(payload,ensure_ascii=False)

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

def _push_notification(settings,task,content):
    """与桌面版 _handle_task_exception 一致：卡死/致命错误/未知异常时推送通知。"""
    try:
        from module.server.i18n import I18n
        title=I18n.trans_zh_cn(task)+task
    except Exception:
        title=task
    try:
        source=settings if settings is not None else config()
        source.notifier.push(title=title,content=f'<{_config_name}> {content}')
    except Exception as error:
        try:
            from module.logger import logger
            logger.warning(f'Push notification failed: {error}')
        except Exception:
            pass

def run(name,host=None,preset=None,stats=True,cooperation=None):
    """执行一个任务。

    stats=True 时按桌面 OAS 调度器的日志约定输出统计锚点（`[Task] Name` +
    横幅 + `Scheduler: End task`），`module/server/log_stats.py` 才会把这次
    运行算成一条任务记录；桌面版由调度器直接调用的 GotoMain 没有这些锚点，
    所以空闲前回庭院必须以 stats=False 调用，保证统计与 OAS 一致。
    """
    global _active,_running_task,_last_outcome,_host
    from module.device.device import Device
    from module.atom.image import roi_match_padding
    from module.exception import (GameNotRunningError,GameStuckError,GameTooManyClickError,
        GameBugError,GamePageUnknownError,ScriptError,RequestHumanTakeover,TaskEnd)
    with _config_lock:
        if host is not None:_host=host
        if preset is not None:_activate_preset_locked(preset)
        if _host is not None and _host.isRunning():
            _stop_event.clear()
        _active=True;_running_task=name;_last_outcome=None
    _notify_state()
    own_cooperation=False
    device=None
    settings=None
    trace_count=0
    announced=False
    def trace(frame,event,arg):
        nonlocal trace_count
        trace_count+=1
        if trace_count%32==0:check()
        return trace
    try:
        with _config_lock:
            settings=config();settings.task=types.SimpleNamespace(command=name)
            settings.model.script.device.package_name=str(_host.gamePackage())
            settings.save()
        from module.cooperation import Cooperation
        if cooperation is None:
            cooperation=Cooperation(settings.config_name);cooperation.start();own_cooperation=True
        cooperation.publish(name)
        settings.cooperation_runtime=cooperation
        device=Device(settings)
        if name!='Restart':
            # 与桌面版 loop() 一致：每个任务开始前清掉上一次的卡死/点击记录，
            # 否则上一个任务留下的记录会立刻把新任务判成 stuck。
            try:device.stuck_record_clear();device.click_record_clear()
            except Exception:pass
        if name not in ('Restart','AutoCheckinBigGod') and not device.app_is_running():
            # 与桌面版一致：任务不该因为"游戏没开"直接失败。
            # 但这里只拉起、不重启（app_stop 只属于 Restart 任务），也绝不要求用户勾选 Restart。
            _wake_game(settings,device,host,name)
        if name!='Restart':
            device.screenshot()
        task=_entry(name)(config=settings,device=device)
        # Preserve task_delay semantics but retain the actual scheduler success for the run report.
        original=settings.task_delay
        def record_delay(*args,**kwargs):
            global _last_outcome
            _last_outcome=kwargs.get('success')
            with _config_lock:
                ret=original(*args,**kwargs)
            _notify_state()
            return ret
        settings.task_delay=record_delay
        from module.logger import logger
        if stats:
            logger.info(f'[Task] {name} (android)')
            logger.hr(name,level=0)
            announced=True
        sys.settrace(trace)
        try:
            # 手机虚拟屏渲染与模板截图存在约 1px 相位差，给零搜索空间的模板匹配
            # 开启 pad=2；未下发 pad 的桌面/模拟器行为逐位不变。
            with roi_match_padding(2):
                result=task.run()
        except TaskEnd:
            result=None
        finally:
            settings.task_delay=original
            logger.info(f'{name} task ended')
        check()
        # success=False 在 OAS 里表示"主动结束、按失败间隔排下次"（例如 Exploration
        # 突破票达到阈值后主动退出），并不是任务失败。桌面版只按"是否抛 TaskEnd/异常"
        # 判定，这里保持一致：正常结束一律 finished，只有 task.run() 显式返回 False
        # 才算 failed。否则这类任务每次正常退出都会累加失败计数，三次就误停计划。
        status='failed' if result is False else 'finished'
        return json.dumps(dict(task=name,status=status,detail='任务流程已结束，真实效果请核对游戏',runtimeOutcome=getattr(settings,'task_runtime_outcome',None)),ensure_ascii=False,default=str)
    except Cancelled as error:return json.dumps(dict(task=name,status='cancelled',detail=str(error)),ensure_ascii=False)
    except GameNotRunningError as error:
        return json.dumps(dict(task=name,status='game_not_running',detail=str(error)),ensure_ascii=False)
    except (GameStuckError,GameTooManyClickError,GameBugError,GamePageUnknownError) as error:
        # 画面卡死/未知页面这类异常不会自行恢复：必须重启游戏把状态清掉，
        # 否则下一个任务会踩同一个坑、连锁失败。与桌面版 _handle_task_exception 一致。
        tb=traceback.format_exc()
        error_id=_save_error_snapshot(name,str(error),tb,device=device,settings=settings)
        _push_notification(settings,name,'GameStuckError or GameTooManyClickError')
        return json.dumps(dict(task=name,status='game_stuck',detail=str(error),traceback=tb,errorId=error_id),ensure_ascii=False)
    except (ScriptError,RequestHumanTakeover) as error:
        # 桌面版这两类直接 exit(1)。安卓 in-process 不能杀进程，改为让调度器终止整个计划。
        tb=traceback.format_exc()
        error_id=_save_error_snapshot(name,str(error),tb,device=device,settings=settings)
        _push_notification(settings,name,type(error).__name__)
        return json.dumps(dict(task=name,status='fatal',detail=str(error),traceback=tb,errorId=error_id),ensure_ascii=False)
    except Exception as error:
        tb=traceback.format_exc()
        error_id=_save_error_snapshot(name,str(error),tb,device=device,settings=settings)
        _push_notification(settings,name,'Exception occured')
        return json.dumps(dict(task=name,status='failed',detail=str(error),traceback=tb,errorId=error_id),ensure_ascii=False)
    finally:
        sys.settrace(None)
        if announced:
            # 桌面 OAS 由调度器在任务收尾时打印这一行，统计解析器靠它精确闭合任务；
            # 缺了它任务只能等下一个横幅才结束，两次任务之间的空闲等待会被整段
            # 算进上一个任务（尤其是空闲前的返回庭院）。
            try:
                from module.logger import logger as _logger
                _logger.info(f"Scheduler: End task `{name}`")
            except Exception:
                pass
        with _config_lock:_active=False;_running_task=None
        _notify_state()
        if cooperation is not None:
            # 与桌面版 run() 的 finally 一致：清掉协同的“运行中”状态并收尾，
            # 否则多开时别的实例会一直看到本实例还占着这个任务。
            try:cooperation.publish('')
            except Exception:pass
            try:cooperation.finish(name)
            except Exception:pass
        try:
            peers=getattr(settings,'_cooperation_peers',None)
            if isinstance(peers,dict):peers.pop(name,None)
        except Exception:pass
        if own_cooperation and cooperation is not None:cooperation.close()

def scheduled_plan():
    with _config_lock:
        settings=config()
        # reload() re-validates from disk, so the file must be corrected first.
        _sanitize_device_json(_root/'config'/f'{settings.config_name}.json')
        settings.reload();settings.update_scheduler()
        allowed={entry['id'] for entry in json.loads(catalog()) if entry['runnable']}
        pending=[task for task in settings.pending_task if task.command in allowed]
        # 排序完全交给 settings.update_scheduler()：它按 schedule_rule（FILTER/FIFO/PRIORITY）
        # 排好序，这里再 sort 会把用户配置的优先级压回 next_run 顺序。
        waiting=[task for task in settings.waiting_task if task.command in allowed]
        return pending,waiting

def schedule(host,preset=None):
    global _host,_schedule_active
    with _config_lock:
        _host=host
        _activate_preset_locked(preset)
        _schedule_active=True
    try:
        return _schedule(host)
    finally:
        with _config_lock:_schedule_active=False

def _schedule(host):
    global _guard
    from datetime import datetime,timedelta,date
    import copy
    from module.logger import logger
    from module.config.anti_ban import AntiBanGuard
    from tasks.Restart.server_update import is_server_update_window,delay_pending_tasks_for_server_update
    if _guard is None:_guard=AntiBanGuard()
    history=[];failures={}
    start_day=date.today()
    first_task=True
    def restart_enabled():
        """只控制"自动拉起失败后是否允许完整重启游戏"，不影响任务唤醒游戏。

        唤醒走 `_wake_game()`（只拉起、不杀进程），不需要用户勾选 Restart；
        这里读的是 Restart 任务本身的启用状态，决定能否在唤醒失败后 app_stop+app_start。
        """
        try:return bool(config().model.restart.scheduler.enable)
        except Exception:return True
    def handle_error_enabled():
        """桌面版 script.error.handle_error：任务失败后是否继续调度。"""
        try:return bool(config().script.error.handle_error)
        except Exception:return True
    def stop_game_on_repeated(host):
        """桌面版 script.error.error_repeated：连续失败后关闭游戏（手机用 stopPackage）。"""
        try:
            if not config().script.error.error_repeated:return
        except Exception:
            return
        try:
            logger.warning('连续失败且已开启 error_repeated，关闭游戏')
            host.stopPackage(str(host.gamePackage()))
        except Exception as error:
            logger.warning(f'Stop game failed: {error}')
    if host.isRunning():
        _stop_event.clear();_wakeup_event.clear()
        # 桌面 OAS 启动调度时日志以 START 横幅开场，统计靠它切分"本次运行时段的
        # 累计时长"。缺了它，两次调度之间停跑/关 App 的空白会被算进总运行时长，
        # 有效运行占比被稀释。
        logger.hr('Start',level=0)
    source=ast.parse((_root/'script.py').read_text(encoding='utf-8-sig'))
    script=next(node for node in source.body if isinstance(node,ast.ClassDef) and node.name=='Script')
    method=next(node for node in script.body if isinstance(node,ast.FunctionDef) and node.name=='_hoard_next_task')
    namespace=dict(datetime=datetime,timedelta=timedelta,copy=copy,logger=logger)
    exec(compile(ast.Module(body=[method],type_ignores=[]),'oas-task-hoarding','exec'),namespace)
    hoarding=types.SimpleNamespace(config=config(),task_hoarding_until=None,task_hoarding_released=False,is_first_task=True)
    from module.cooperation import Cooperation
    cooperation=Cooperation(_config_name);cooperation.start()
    idle_since=None;idle_prepared=False;game_closed=False;display_released=False;wait_message=None
    try:
        while host.isRunning() and not _stop_event.is_set():
            if date.today()>start_day:
                try:
                    with _config_lock:logger.set_file_logger(_config_name,do_cleanup=True)
                except Exception as error:
                    logger.warning(f'Switch daily log failed: {error}')
                start_day=date.today()
            try:cooperation.wake_next(config())
            except Exception as error:logger.warning(f'Cooperation wake failed: {error}')
            if is_server_update_window():
                # 与桌面版 runtime_controller 的停服窗口一致：7:00-9:00 不派任务，
                # 统一推迟到 9:15 再继续，避免在停服弹窗上反复失败。
                target=delay_pending_tasks_for_server_update(config(),reason='scheduler observed server update window')
                _notify_state()
                message='服务器更新窗口，等待至 '+str(target)
                if message!=wait_message:host.log(message);wait_message=message
                _wait_idle(host,max(0.0,(target-datetime.now()).total_seconds()))
                continue
            pending,waiting=scheduled_plan()
            if not pending and not waiting:return json.dumps(dict(status='finished',detail='没有启用的待运行任务',runs=history),ensure_ascii=False)
            wake=_guard.wake_time(datetime.now(),config().script.anti_ban)
            if wake is not None:
                message='按作息配置休息至 '+str(wake)
                if message!=wait_message:host.log(message);wait_message=message
                _wait_idle(host,(wake-datetime.now()).total_seconds());continue
            if not pending:
                hoarding.task_hoarding_until=None;hoarding.task_hoarding_released=False
                from datetime import datetime
                delay=max(0.0,(waiting[0].next_run-datetime.now()).total_seconds())
                if idle_since is None:idle_since=time.monotonic()
                optimization=config().script.optimization
                mode=str(getattr(optimization.when_task_queue_empty,'value',optimization.when_task_queue_empty))
                limit=optimization.close_game_limit_time
                threshold=limit.hour*3600+limit.minute*60+limit.second
                # 与桌面版 handle_wait_during_idle 的 5 种策略对齐：
                # close_game / goto_main / close_emulator_or_goto_main /
                # close_emulator_or_close_game / stay_there。手机没有模拟器可关，
                # close_emulator_* 用释放后台虚拟屏（releaseDisplay）等价替代。
                def idle_goto_main():
                    if not host.isGameForeground():return True
                    # 空闲前回庭院只是待机准备，桌面 OAS 用 stats=False，统计里不出现。
                    result=json.loads(run('GotoMain',host,stats=False,cooperation=cooperation));history.append(result)
                    return result['status'] in ('finished','game_not_running')
                if mode=='goto_main':
                    if not idle_prepared and not idle_goto_main():
                        return json.dumps(dict(status='failed',detail='空闲前返回庭院失败',runs=history),ensure_ascii=False)
                    idle_prepared=True
                elif mode=='stay_there':
                    # 保持现状：不动游戏、不动虚拟屏，直接等下一个任务。
                    idle_prepared=True
                elif mode in ('close_game','close_emulator_or_close_game'):
                    should_close=threshold<=0 or delay>threshold
                    if should_close and not game_closed:
                        host.log('下一任务间隔超过阈值，自动关闭游戏省电')
                        host.stopPackage(str(host.gamePackage()));game_closed=True;idle_prepared=True
                        if mode=='close_emulator_or_close_game' and not display_released and hasattr(host,'releaseDisplay'):
                            host.log('释放后台虚拟屏以进一步省电')
                            host.releaseDisplay();display_released=True
                    elif not idle_prepared:
                        if not idle_goto_main():
                            return json.dumps(dict(status='failed',detail='空闲前返回庭院失败',runs=history),ensure_ascii=False)
                        idle_prepared=True
                elif mode=='close_emulator_or_goto_main':
                    if not display_released and hasattr(host,'releaseDisplay'):
                        host.log('释放后台虚拟屏以省电')
                        host.releaseDisplay();display_released=True
                    if not idle_prepared and not idle_goto_main():
                        return json.dumps(dict(status='failed',detail='空闲前返回庭院失败',runs=history),ensure_ascii=False)
                    idle_prepared=True
                else:
                    # 配置值无效时按桌面版回退到 stay_there。
                    idle_prepared=True
                message='等待计划任务：'+waiting[0].command
                if message!=wait_message:host.log(message);wait_message=message
                _wait_idle(host,delay);continue
            candidate=namespace['_hoard_next_task'](hoarding,pending[0],datetime.now())
            if first_task and candidate.command=='Restart':
                # 与桌面版 loop() 一致：首次调度不跑 Restart，直接推迟。
                logger.info('Skip task `Restart` at scheduler start')
                with _config_lock:config().task_delay(task='Restart',success=True,server=True)
                _notify_state()
                continue
            if candidate.next_run>datetime.now():_wait_idle(host,(candidate.next_run-datetime.now()).total_seconds());continue
            if display_released and hasattr(host,'ensureDisplay'):
                host.log('计划任务到点，自动重建后台虚拟屏')
                host.ensureDisplay();display_released=False;_wait_schedule(0.8)
            if game_closed:game_closed=False
            if not host.isRunning() or _stop_event.is_set():break
            idle_since=None;idle_prepared=False;wait_message=None;started=time.monotonic()
            from module.device import account_lock
            acquired,holder=account_lock.acquire(config(),f'脚本 {_config_name}')
            if not acquired:
                logger.warning(f'{account_lock.device_label(config())} 正在运行中（占用者：{holder}），本次 {candidate.command} 结束，10 分钟后重试')
                with _config_lock:config().task_delay(task=candidate.command,success=True,target=datetime.now()+timedelta(minutes=10))
                _notify_state()
                continue
            # 与桌面版 loop() 一致：运行期间标记 model.running_task，
            # update_scheduler 靠它保证“正在运行的任务”不会被新到期的任务顶替。
            with _config_lock:config().model.running_task=candidate.command
            try:
                result=json.loads(run(candidate.command,host,cooperation=cooperation))
            finally:
                account_lock.release(config())
                with _config_lock:config().model.running_task=''
            history.append(result)
            hoarding.is_first_task=False;first_task=False
            _guard.record_active(time.monotonic()-started)
            if len(history)>100:history=history[-100:]
            if result['status']=='cancelled':return json.dumps(dict(status='cancelled',detail='计划运行已停止',runs=history),ensure_ascii=False)
            if result['status']=='fatal':
                return json.dumps(dict(status='failed',detail=candidate.command+' 触发不可恢复错误，计划已停止：'+str(result.get('detail','')),runs=history),ensure_ascii=False)
            if result['status']=='game_not_running':
                # run() 里已经尝试过"只拉起不重启"，能走到这里说明拉起或登录失败了。
                # 此时才退回完整的 Restart（会 app_stop + app_start），并尊重用户的开关：
                # 关掉就说明用户不希望脚本擅自重启游戏，直接停计划并说明原因。
                if not restart_enabled():
                    return json.dumps(dict(status='failed',detail='游戏未运行，自动拉起失败，且 Restart 已被用户关闭，计划已停止',runs=history),ensure_ascii=False)
                logger.warning('自动拉起失败，改用 Restart 完整重启游戏并登录')
                with _config_lock:config().task_call('Restart',force_call=False)
                _notify_state()
                if not host.isRunning() or _stop_event.is_set():break
                restart_res=json.loads(run('Restart',host,cooperation=cooperation));history.append(restart_res)
                if restart_res['status']=='cancelled':
                    return json.dumps(dict(status='cancelled',detail='计划运行已停止',runs=history),ensure_ascii=False)
                if restart_res['status']=='failed':
                    failures['Restart']=failures.get('Restart',0)+1
                    if failures['Restart']>=3:
                        stop_game_on_repeated(host)
                        return json.dumps(dict(status='failed',detail='Restart 启动游戏连续失败三次，计划已停止',runs=history),ensure_ascii=False)
                else:
                    failures['Restart']=0
                _notify_state()
                _wait_schedule(0.2);continue
            if result['status']=='game_stuck':
                # 与桌面版 _handle_task_exception 一致：run() 已保存错误快照，
                # task_call('Restart') 只写 next_run；Restart 未启用时会被调度过滤，不会重启。
                # 桌面版失败后不更新 next_run，所以下一轮重试同一个任务，3 次后整体退出。
                failures[candidate.command]=failures.get(candidate.command,0)+1
                if failures[candidate.command]>=3:
                    stop_game_on_repeated(host)
                    return json.dumps(dict(status='failed',detail=candidate.command+' 连续失败三次，计划已停止',runs=history),ensure_ascii=False)
                if not handle_error_enabled():
                    return json.dumps(dict(status='failed',detail=candidate.command+' 卡死且 handle_error 已关闭，计划已停止',runs=history),ensure_ascii=False)
                logger.warning(f'任务 {candidate.command} 卡死，与桌面版一致：不推迟该任务，约 10 秒后重试')
                with _config_lock:config().task_call('Restart')
                _notify_state()
                _wait_schedule(10);continue
            if result['status']=='failed':
                # 与桌面版一致：失败后不推迟任务，下一轮重试同一个，避免一路切换跑完队列。
                failures[candidate.command]=failures.get(candidate.command,0)+1
                if failures[candidate.command]>=3:
                    stop_game_on_repeated(host)
                    return json.dumps(dict(status='failed',detail=candidate.command+' 连续失败三次，计划已停止',runs=history),ensure_ascii=False)
                if not handle_error_enabled():
                    return json.dumps(dict(status='failed',detail=candidate.command+' 运行失败且 handle_error 已关闭，计划已停止',runs=history),ensure_ascii=False)
                logger.warning(f'任务 {candidate.command} 运行失败，与桌面版一致：不推迟，下一轮重试')
                _notify_state()
                _wait_schedule(0.1);continue
            failures[candidate.command]=0
            # Some immediate tools intentionally have no next-run update. Do not hot-loop them.
            pending_after,_=scheduled_plan()
            if any(task.command==candidate.command and task.next_run<=candidate.next_run for task in pending_after):
                from datetime import datetime,timedelta
                with _config_lock:config().task_delay(candidate.command,target=datetime.now()+timedelta(minutes=1),server=False)
                _notify_state()
            _wait_schedule(0.1)
        return json.dumps(dict(status='cancelled',detail='计划运行已停止或达到时限',runs=history),ensure_ascii=False)
    except Exception as error:return json.dumps(dict(status='failed',detail=str(error),traceback=traceback.format_exc(),runs=history),ensure_ascii=False)
    finally:
        try:cooperation.close()
        except Exception:pass

def validate_task_config(name,data):
    entry=next(item for item in json.loads(catalog()) if item['id']==name)
    if entry['configKey'] is None:return '{}'
    model=getattr(config().model,entry['configKey'])
    return type(model).model_validate(json.loads(str(data))).model_dump_json()

def _subset_equal(original,normalized):
    """Every key of the original must survive unchanged; extra defaults are allowed.

    OAS fills newly added pydantic fields (preset_enable, continuous_battle…) on
    validation, so a strict equality would flag an untouched config as edited.
    """
    if isinstance(original,dict) and isinstance(normalized,dict):
        return all(key in normalized and _subset_equal(value,normalized[key]) for key,value in original.items())
    if isinstance(original,list) and isinstance(normalized,list):
        return len(original)==len(normalized) and all(_subset_equal(a,b) for a,b in zip(original,normalized))
    return original==normalized


def _first_diff(original,normalized,path=''):
    if isinstance(original,dict) and isinstance(normalized,dict):
        for key,value in original.items():
            if key not in normalized:return f'{path}.{key} (missing)'
            found=_first_diff(value,normalized[key],f'{path}.{key}')
            if found:return found
        return ''
    if isinstance(original,list) and isinstance(normalized,list):
        if len(original)!=len(normalized):return f'{path} (len {len(original)}!={len(normalized)})'
        for index,(a,b) in enumerate(zip(original,normalized)):
            found=_first_diff(a,b,f'{path}[{index}]')
            if found:return found
        return ''
    return '' if original==normalized else f'{path} ({original!r}!={normalized!r})'


def equal_config(left,right):
    try:
        original=json.loads(str(left));normalized=json.loads(str(right))
    except Exception:
        try:
            import ast as _ast
            original=_ast.literal_eval(str(left));normalized=_ast.literal_eval(str(right))
        except Exception:
            return False
    if _subset_equal(original,normalized):
        return True
    try:
        from module.logger import logger
        logger.warning('[OASA] config form diff at '+_first_diff(original,normalized))
    except Exception:
        pass
    return False

def audit():
    import socket
    saved_connect=socket.socket.connect;saved_connect_ex=socket.socket.connect_ex;saved_create=socket.create_connection
    def offline(*args,**kwargs):raise OSError('Offline task audit does not open network connections')
    socket.socket.connect=offline;socket.socket.connect_ex=offline;socket.create_connection=offline
    try:return _audit_entries()
    finally:
        socket.socket.connect=saved_connect;socket.socket.connect_ex=saved_connect_ex;socket.create_connection=saved_create

def _audit_entries():
    report=[]
    for entry in json.loads(catalog()):
        if not entry['runnable']:continue
        try:
            factory=_entry(entry['id'])
            description=json.loads(task_config(entry['id']))
            # Validate all default nested options using the actual Pydantic 2 model, not a substitute.
            key=entry['configKey']
            if key is not None:
                model=getattr(config().model,key);type(model).model_validate(description['value'])
            from module.device.device import Device
            task=factory(config=config(),device=Device(config()))
            report.append(dict(task=entry['id'],status='ready',runMethod=task.run.__qualname__,constructed=True))
        except Exception as error:report.append(dict(task=entry['id'],status='failed',detail=str(error),traceback=traceback.format_exc()))
    return json.dumps(report,ensure_ascii=False)
