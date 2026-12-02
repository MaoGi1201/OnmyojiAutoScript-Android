"""Account-free integration probes, invoked only by the debug audit activity."""
import json
from pathlib import Path
import time
import traceback
import base64
import cv2
import numpy as np

def run(fixtures):
    from android_oas import bootstrap as engine
    report=[]
    def probe(name,fn):
        try:report.append(dict(test=name,status='passed',detail=fn()))
        except BaseException as error:report.append(dict(test=name,status='failed',detail=str(error),traceback=traceback.format_exc()))
    fixtures=Path(str(fixtures))
    bridge=[]
    def rapid_bridge():
        # 与 Java 侧 RapidOcr.java 走同一条链路：同样的模型路径 + 同样的 PNG/JSON 协议。
        if not bridge:
            from android_oas import ocr_bridge
            models=Path(str(engine._root))/'rapidocr'/'models'
            ocr_bridge.init(json.dumps({
                'Global.log_level':'error','Global.use_vertical_padding':False,
                'Det.limit_side_len':960,'Det.limit_type':'max','Det.box_thresh':0.4,'Det.unclip_ratio':1.6,
                'Det.model_path':str(models/'PP-OCRv6_det_small.onnx'),
                'Rec.model_path':str(models/'PP-OCRv6_rec_small.onnx'),
                'Cls.model_path':str(models/'ch_ppocr_mobile_v2.0_cls_mobile.onnx')}))
            bridge.append(ocr_bridge)
        return bridge[0]
    def encode(image):
        ok,buffer=cv2.imencode('.png',image)
        assert ok,'PNG 编码失败'
        return base64.b64encode(buffer.tobytes()).decode()
    def synthetic(lines):
        height=36+len(lines)*54
        image=np.full((height,340,3),255,dtype=np.uint8)
        for index,line in enumerate(lines):
            cv2.putText(image,line,(8,44+index*54),cv2.FONT_HERSHEY_SIMPLEX,1.0,(0,0,0),2,cv2.LINE_AA)
        return image
    def bridge_line():
        # 覆盖「识别画面文字」/LineOcr 用的那条通道。
        result=json.loads(rapid_bridge().line(encode(synthetic(['OASA 12345']))))
        text=str(result.get('text',''))
        assert '12345' in text.replace(' ',''),result
        return [dict(text=text,score=round(float(result.get('score',0)),4))]
    probe('java-bridge-ocr-line',bridge_line)
    def bridge_boxes():
        # TextDetector 走的是 boxes()：一次返回行框 + 文本。
        items=json.loads(rapid_bridge().boxes(encode(synthetic(['FIRST LINE','SECOND']))))
        texts=[str(item.get('text','')).strip() for item in items]
        assert len(items)>=2,texts
        assert any('FIRST' in item.upper() for item in texts),texts
        assert all(len(item.get('corners') or [])>=4 for item in items),items
        return [dict(lines=len(items),texts=texts)]
    probe('java-bridge-ocr-detection',bridge_boxes)
    def engine_ocr():
        # 引擎侧（module.ocr）这条老链路仍然要能单独工作。
        from module.ocr.models import get_ocr_model
        from module.server.setting import State
        assert State.deploy_config.OcrClientAddress
        system=get_ocr_model('ch')
        text,score=system.ocr_single_line(cv2.cvtColor(synthetic(['OASA 12345']),cv2.COLOR_BGR2RGB))
        assert '12345' in str(text).replace(' ',''),(text,score)
        return [dict(text=text,score=round(float(score),4))]
    probe('engine-ocr-client',engine_ocr)
    class FakeHost:
        def __init__(self):self.running=True;self.touches=[];self.frames=0;self.page='exploration';self.expires=time.monotonic()+30
        def isRunning(self):return self.running and time.monotonic()<self.expires
        def gamePackage(self):return 'com.netease.onmyoji'
        def log(self,text):pass
        def screenshot(self):
            self.frames+=1
            from tasks.GameUi.assets import GameUiAssets
            from tasks.GlobalGame.assets import GlobalGameAssets
            image=np.zeros((720,1280,3),np.uint8)
            rules=[GameUiAssets.I_CHECK_MAIN] if self.page=='main' else [GameUiAssets.I_CHECK_EXPLORATION,GlobalGameAssets.I_UI_BACK_YELLOW]
            for rule in rules:
                x,y,w,h=map(int,rule.roi_front)
                image[y:y+h,x:x+w]=cv2.resize(rule.image,(w,h))
            return cv2.imencode('.png',cv2.cvtColor(image,cv2.COLOR_RGB2BGR))[1].tobytes()
        def tap(self,x,y):
            self.touches.append((x,y))
            from tasks.GlobalGame.assets import GlobalGameAssets
            rx,ry,rw,rh=GlobalGameAssets.I_UI_BACK_YELLOW.roi_front
            if self.page=='exploration' and rx<=x<rx+rw and ry<=y<ry+rh:self.page='main'
            else:raise AssertionError('Unexpected fake touch: '+str((x,y,self.page)))
        def isGameForeground(self):return True
        def isPortrait(self):return False
        def shell(self,args):raise AssertionError('Replay attempted shell query: '+str(args))
        def pressAndDrag(self,*args):self.touches.append(('drag',args))
        def drawPath(self,path,interval):self.touches.append(('draw',len(json.loads(path)),interval))
    original_host=engine._host
    original_config=engine._config
    # Tests use their own private config and cooperation database, never user options.
    from module.config.config import Config
    # Repair the private test config on disk before Config() validates it: a config left
    # by an earlier run may still carry a desktop package name this build rejects.
    _audit_path=engine._root/'config'/'android-audit.json'
    if _audit_path.is_file():
        try:
            _raw=json.loads(_audit_path.read_text(encoding='utf-8-sig'))
            _device=_raw.setdefault('script',{}).setdefault('device',{})
            _device['control_method']='adb';_device['screenshot_method']='ADB';_device['package_name']='auto'
            _audit_path.write_text(json.dumps(_raw,ensure_ascii=False,indent=2),encoding='utf-8')
        except Exception:
            pass
    engine._config=Config('android-audit')
    engine._config.model.script.device.control_method='adb'
    engine._config.model.script.device.screenshot_method='ADB'
    engine._config.model.script.device.package_name='auto'
    engine._config.save()
    try:
        def dashboard():
            entries=json.loads(engine.dashboard())
            # Runnables differ per OAS fork (fix-jp ships 60 tasks, upstream 61), so the
            # count is derived from the bundled catalog instead of hardcoded.
            expected_runnable=sum(1 for entry in json.loads(engine.catalog()) if entry['runnable'])
            assert sum(item['runnable'] for item in entries)==expected_runnable,(sum(item['runnable'] for item in entries),expected_runnable)
            assert next(item for item in entries if item['id']=='DailyTrifles')['label']
            old=engine._config.model.daily_trifles.scheduler.enable
            old_hya=engine._config.model.hyakkiyakou.scheduler.enable
            try:
                changed=json.loads(engine.set_task_enabled('DailyTrifles',not old))
                assert next(item for item in changed if item['id']=='DailyTrifles')['enabled']==(not old)
                engine._config.reload()
                assert engine._config.model.daily_trifles.scheduler.enable==(not old)
                changed=json.loads(engine.set_task_enabled('Hyakkiyakou',not old_hya))
                hya=next(item for item in changed if item['id']=='Hyakkiyakou')
                assert hya['runnable'] and hya['enabled']==(not old_hya)
            finally:
                engine.set_task_enabled('DailyTrifles',old)
                engine.set_task_enabled('Hyakkiyakou',old_hya)
            return dict(runnable=expected_runnable,labels='Chinese',toggle='persisted')
        probe('ui-dashboard-enable-roundtrip',dashboard)
        def original_menu():
            from module.config.config_menu import ConfigMenu
            entries=json.loads(engine.dashboard());known={entry['id'] for entry in entries}
            expected=[(group,name) for group,names in ConfigMenu().menu.items() for name in names if name in known]
            actual=[(entry['groupId'],entry['id']) for entry in entries if entry['groupId']]
            assert actual==expected,(actual,expected)
            by_id={entry['id']:entry for entry in entries}
            assert by_id['WeeklyTrifles']['groupId']=='Weekly Task'
            # DraftDuel only exists in some forks; verify it when the source has it.
            if 'DraftDuel' in by_id:
                assert by_id['DraftDuel']['groupId']=='Weekly Task'
            assert by_id['RealmRaid']['groupId']=='Guild'
            if 'Hyakkiyakou' in by_id:
                assert by_id['Hyakkiyakou']['groupId']=='Liver Emperor Exclusive' and by_id['Hyakkiyakou']['runnable']
            groups=list(dict.fromkeys(group for group,_ in actual))
            return dict(groups=groups,entryCount=len(actual),source='ConfigMenu',order='exact')
        probe('original-task-menu-groups',original_menu)
        def hyakkiyakou():
            from module.device.device import Device
            from module.exception import GameStuckError
            from oashya.labels import MODEL_CLASS_IDS, id2label, id2name, label2id
            host=FakeHost();host.page='main'
            engine._host=host
            settings=engine._config
            task=engine._entry('Hyakkiyakou')(config=settings,device=Device(settings))
            assert type(task).__name__=='AndroidHyakkiyakou',type(task).__name__
            # The Android label table must line up with the bundled 196-channel full-frame model.
            assert label2id('sr_001')==MODEL_CLASS_IDS[4] and id2name(MODEL_CLASS_IDS[4])=='桃花妖'
            assert id2label(MODEL_CLASS_IDS[178])=='buff_006' and MODEL_CLASS_IDS[187] is None
            assert task._rarity_score(MODEL_CLASS_IDS[174])==6
            assert task._rarity_score(MODEL_CLASS_IDS[3])==6>task._rarity_score(MODEL_CLASS_IDS[2])
            tracker=task.tracker
            tracker.prepare()
            assert tracker.detect(np.zeros((720,1280,3),np.uint8))==[]
            first=tracker.update([(5,.9,(500,300,80,100))],now=1.0)
            second=tracker.update([(5,.9,(470,300,80,100))],now=1.3)
            assert len(first)==len(second)==1 and second[0][0]==first[0][0] and len(second[0])==8
            frames=host.frames
            task.fast_screenshot(None)
            assert host.frames==frames+1
            task.fast_click(9999,-5)
            assert not [touch for touch in host.touches if isinstance(touch,tuple) and touch[:1]==(9999,)]
            class Expired:
                def reached(self):return True
            original_timer=task.hya_fs_check_timer
            task.hya_fs_check_timer=Expired()
            try:
                task.fast_screenshot(None)
            except GameStuckError as error:
                assert '百鬼夜行对局超时' in str(error),str(error)
            else:
                raise AssertionError('Expected the round watchdog to stop an overdue round')
            finally:
                task.hya_fs_check_timer=original_timer
            return dict(model='FP32 1280x736',trackId=second[0][0],classes=len(MODEL_CLASS_IDS))
        probe('hyakkiyakou-model-and-tracker',hyakkiyakou)
        def navigation():
            host=FakeHost();result=json.loads(engine.run('GotoMain',host))
            assert result['status']=='finished',result
            assert host.page=='main' and len(host.touches)>=1,(host.page,host.touches)
            return dict(status=result['status'],frames=host.frames,touches=host.touches)
        probe('original-goto-main-navigation',navigation)
        def raw_rgb_navigation():
            import struct
            class RawFakeHost(FakeHost):
                def screenshotRgb(self):
                    self.frames+=1
                    from tasks.GameUi.assets import GameUiAssets
                    from tasks.GlobalGame.assets import GlobalGameAssets
                    image=np.zeros((720,1280,3),np.uint8)
                    rules=[GameUiAssets.I_CHECK_MAIN] if self.page=='main' else [GameUiAssets.I_CHECK_EXPLORATION,GlobalGameAssets.I_UI_BACK_YELLOW]
                    for rule in rules:
                        x,y,w,h=map(int,rule.roi_front)
                        image[y:y+h,x:x+w]=cv2.resize(rule.image,(w,h))
                    payload=image.tobytes()
                    return struct.pack('<IIII',0x4f415352,1280,720,len(payload))+payload
                def screenshot(self):raise AssertionError('PNG fallback should not run when screenshotRgb is present')
            host=RawFakeHost();result=json.loads(engine.run('GotoMain',host))
            assert result['status']=='finished' and host.page=='main' and len(host.touches)>=1,result
            return dict(status=result['status'],frames=host.frames,touches=host.touches)
        probe('raw-rgb-frame-path',raw_rgb_navigation)
        def device_actions():
            from module.device.device import Device
            host=FakeHost();engine._host=host;device=Device(engine._config)
            device.screenshot();device.click(12,24);device.press_and_drag((30,40),(120,240),hold_duration=.2,swipe_duration=.4)
            device.draw_adb([(100,100),(400,300),(800,100)])
            assert any(action[0]=='drag' for action in host.touches if isinstance(action[0],str)),host.touches
            assert any(action[0]=='draw' for action in host.touches if isinstance(action[0],str)),host.touches
            assert device.get_orientation()==0
            return host.touches
        # Accept the first isolated tap for the low-level API probe.
        original_tap=FakeHost.tap
        FakeHost.tap=lambda self,x,y:self.touches.append((x,y))
        probe('device-draw-hold-drag',device_actions)
        FakeHost.tap=original_tap
        def cancellation():
            host=FakeHost();host.running=False
            result=json.loads(engine.run('GotoMain',host))
            assert result['status']=='cancelled' and not host.touches,result
            return result['status']
        probe('executor-cancellation',cancellation)
        def failure():
            host=FakeHost()
            host.screenshot=lambda: (_ for _ in ()).throw(RuntimeError('synthetic screenshot failure'))
            result=json.loads(engine.run('GotoMain',host))
            assert result['status']=='failed' and 'synthetic screenshot failure' in result['detail'],result
            return result['status']
        probe('executor-failure',failure)
        def empty_plan():
            for name in type(engine._config.model).model_fields:
                item=getattr(engine._config.model,name)
                if hasattr(item,'scheduler'):item.scheduler.enable=False
            engine._config.save()
            result=json.loads(engine.schedule(FakeHost()))
            assert result['status']=='finished' and not result['runs'],result
            return result['status']
        probe('scheduler-empty-plan',empty_plan)
    finally:engine._host=original_host;engine._config=original_config
    return json.dumps(report,ensure_ascii=False)
