"""Copy the complete OAS task engine into an isolated, hash-audited APK asset.

Only source/resources and selected installed libraries are copied. Personal config,
logs, account profiles, Git files and interpreter caches are never included.
"""
import argparse
import ast
import hashlib
import json
from pathlib import Path
import sys
import zipfile

parser=argparse.ArgumentParser()
parser.add_argument('--source',required=True,type=Path)
args=parser.parse_args()
source=args.source.resolve()
root=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(root/'tools'))
from runtime_source import collect_entries, entries_digest
destination=root/'app/src/main/assets/runtime'
destination.mkdir(parents=True,exist_ok=True)
entries=collect_entries(source)
def git_info():
    """Record which OAS commit got baked in, so the app can prove how fresh it is."""
    import subprocess

    def run(*args):
        try:
            return subprocess.run(('git','-C',str(source))+args,capture_output=True,text=True,timeout=20).stdout.strip()
        except Exception:
            return ''
    commit=run('rev-parse','--short=7','HEAD')
    if not commit:
        return {}
    return dict(sourceCommit=commit,branch=run('rev-parse','--abbrev-ref','HEAD'),
                committedAt=run('show','-s','--format=%cs','HEAD'),
                description=run('show','-s','--format=%s','HEAD'),
                dirty=bool(run('status','--porcelain')))


source_info=git_info()
if source_info.get('dirty'):
    print('WARNING: OAS 工作区有未提交改动，runtime 快照 dirty=true（发布脚本会拒绝，'
          '请先提交或清理 OAS 仓库）', file=sys.stderr)
source_info['inputDigest']=entries_digest(entries)
manifest=[]
imports=set()
with zipfile.ZipFile(destination/'oas-runtime.zip','w',compression=zipfile.ZIP_DEFLATED,compresslevel=6) as archive:
    for name,path in entries.items():
        data=path.read_bytes()
        # These two upstream imports are unused by the actual task classes and
        # otherwise initialize PC-only backends. Record each source edit below.
        removed_imports={
            'tasks/Component/SwitchAccount/switch_account.py':b'from adbutils import device',
            'tasks/Quiz/script_task.py':b'from module.device.screenshot import Screenshot',
        }
        if name in removed_imports:data=data.replace(removed_imports[name],b'# Android: unused desktop-only import removed')
        archive.writestr(name,data)
        manifest.append(dict(path=name,size=len(data),sha256=hashlib.sha256(data).hexdigest()))
        if path.suffix=='.py':
            for node in ast.walk(ast.parse(data.decode('utf-8-sig'))):
                if isinstance(node,ast.Import):imports.update(item.name.split('.')[0] for item in node.names)
                elif isinstance(node,ast.ImportFrom) and node.level==0 and node.module:imports.add(node.module.split('.')[0])
    # 小而独立的来源标记：App 读它判断「当前跑的是哪个 OAS 提交」，不必解析 500KB 的完整清单。
    archive.writestr('runtime-source.json',json.dumps(dict(source=source_info),ensure_ascii=False,indent=2)+'\n')
tasks=sorted(path.parent.name for path in (source/'tasks').glob('*/script_task.py'))
report=dict(tasks=tasks,taskCount=len(tasks),fileCount=len(manifest),unpackedBytes=sum(item['size'] for item in manifest),
            source=source_info,
            portabilityEdits={name:line.decode() for name,line in removed_imports.items()},
            archiveSha256=hashlib.sha256((destination/'oas-runtime.zip').read_bytes()).hexdigest(),
            thirdPartyImports=sorted(imports-sys.stdlib_module_names-{'module','tasks','assets','deploy','ppocronnx','oashya'}),files=manifest)
(destination/'manifest.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
(destination/'source.json').write_text(json.dumps(dict(source=source_info,archiveSha256=report['archiveSha256'],inputDigest=source_info['inputDigest']),ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
print(json.dumps({key:report[key] for key in ('taskCount','fileCount','unpackedBytes','thirdPartyImports')},ensure_ascii=False))
