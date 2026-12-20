"""Publish the hot-update bundle (and optionally the APK) to a Gitee release.

Gitee has no `releases/latest/download/<asset>` alias, so the app resolves the newest
tag through the Gitee API. The assets uploaded here must therefore carry Gitee URLs
inside update.json — this script rewrites them before uploading.

Usage:
    python tools/publish_gitee.py --tag v1.0.1-local --notes "同步上游 OAS 日服资源"
    python tools/publish_gitee.py --tag v1.0.1-local --apk dist/OASA-1.0.1-local-debug.apk

Token: --token, or env GITEE_TOKEN (needs `projects` scope on the target repo).
"""
import argparse
import hashlib
import json
import os
import re
import sys
from pathlib import Path
from urllib.parse import quote

import requests

API = 'https://gitee.com/api/v5'
# Gitee Release 单附件上限 100MB；留 10MB 余量，避免边界和表单开销导致 400。
GITEE_ASSET_LIMIT = 100 * 1024 * 1024
PART_SIZE = 90 * 1024 * 1024


def fail(message):
    print(f'error: {message}', file=sys.stderr)
    raise SystemExit(1)


def sha256_file(path):
    digest = hashlib.sha256()
    with path.open('rb') as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b''):
            digest.update(chunk)
    return digest.hexdigest()


def prepare_apk_parts(update_dir, apk_path):
    """超过 Gitee 100MB 限制时按顺序切片，返回 [{name,path,size,sha256}]。"""
    total = apk_path.stat().st_size
    if total <= GITEE_ASSET_LIMIT:
        return []
    count = (total + PART_SIZE - 1) // PART_SIZE
    part_size = (total + count - 1) // count
    out_dir = update_dir / 'apk-parts'
    out_dir.mkdir(parents=True, exist_ok=True)
    for old in out_dir.glob('*'):
        if old.is_file():
            old.unlink()
    parts = []
    with apk_path.open('rb') as source:
        for index in range(count):
            name = f'{apk_path.name}.part{index + 1:02d}'
            dst = out_dir / name
            remaining = min(part_size, total - index * part_size)
            digest = hashlib.sha256()
            written = 0
            with dst.open('wb') as output:
                while written < remaining:
                    chunk = source.read(min(1024 * 1024, remaining - written))
                    if not chunk:
                        fail(f'读取 APK 时提前结束：{apk_path}')
                    output.write(chunk)
                    digest.update(chunk)
                    written += len(chunk)
            if written != remaining:
                fail(f'APK 分片大小异常：{name}')
            parts.append({
                'name': name,
                'path': dst,
                'size': written,
                'sha256': digest.hexdigest(),
            })
    return parts


def rewrite_manifest(path, repo, tag, apk_name='', apk_path=None, parts=None):
    payload = json.loads(path.read_text(encoding='utf-8'))
    base = f'https://gitee.com/{repo}/releases/download/{tag}'
    payload['runtimeArchiveUrl'] = f'{base}/oas-runtime.zip'
    payload['runtimeManifestUrl'] = f'{base}/manifest.json'
    # Gitee 清单是备源，清掉上一次 GitHub 主源清单写入的 fallback* 字段，避免指向旧 tag。
    for key in ('fallbackRuntimeArchiveUrl', 'fallbackRuntimeManifestUrl',
                'fallbackApkUrl', 'fallbackApkParts'):
        payload.pop(key, None)
    # Gitee 的 /releases/latest 不是 release 页面，而是「最新 tag 的源码归档」下载，
    # 实测会 302 到 repository/blazearchive/<tag>.zip，用户拿到的是源码包而非 APK。
    # 因此：本次带了 APK 就直链到该资产；纯热更没有 APK 就给 release 列表页。
    if apk_name:
        apk_url = f'{base}/{quote(apk_name)}'
        # 以实际上传的文件为准，避免 pack-update 漏传 -ApkPath 或旧清单字段为空。
        if apk_path is not None:
            payload['apkSha256'] = sha256_file(apk_path)
            payload['apkSize'] = apk_path.stat().st_size
        if parts:
            payload['apkUrl'] = ''
            payload['apkParts'] = [{
                'url': f'{base}/{quote(part["name"])}',
                'size': part['size'],
                'sha256': part['sha256'],
            } for part in parts]
            # 浏览器兜底去 Release 页，而不是让用户手工拼第 1 片。
            payload['appDownloadUrl'] = f'https://gitee.com/{repo}/releases'
        else:
            payload['appDownloadUrl'] = apk_url
            payload['apkUrl'] = apk_url
            payload.pop('apkParts', None)
    else:
        payload['appDownloadUrl'] = f'https://gitee.com/{repo}/releases'
        payload['apkUrl'] = ''
        payload.pop('apkParts', None)
    path.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    return payload


def get_release(repo, tag, token):
    response = requests.get(f'{API}/repos/{repo}/releases/tags/{tag}', params={'access_token': token}, timeout=30)
    if response.status_code == 200:
        return response.json()
    if response.status_code == 404:
        return None
    fail(f'查询 release 失败：HTTP {response.status_code} {response.text[:200]}')
    return None


def create_release(repo, tag, token, notes):
    response = requests.post(
        f'{API}/repos/{repo}/releases',
        data={
            'access_token': token,
            'tag_name': tag,
            'name': f'OASA {tag}',
            'body': notes or 'OASA Android 正式版',
            'target_commitish': 'main',
            'prerelease': 'false',
        },
        timeout=30,
    )
    if response.status_code not in (200, 201):
        fail(f'创建 release 失败：HTTP {response.status_code} {response.text[:300]}')
    return response.json()


def upload_asset(repo, release_id, token, path, existing=()):
    if path.name in existing:
        print(f'  skip {path.name}（已上传）')
        return
    last_error = None
    for attempt in range(1, 4):
        try:
            with path.open('rb') as handle:
                response = requests.post(
                    f'{API}/repos/{repo}/releases/{release_id}/attach_files',
                    data={'access_token': token},
                    files={'file': (path.name, handle)},
                    timeout=900,
                )
        except requests.RequestException as error:
            last_error = error
            print(f'  重试 {path.name}（{attempt}/3）：{error}')
            continue
        if response.status_code in (200, 201):
            print(f'  uploaded {path.name} ({path.stat().st_size} bytes)')
            return
        last_error = f'HTTP {response.status_code} {response.text[:300]}'
        print(f'  重试 {path.name}（{attempt}/3）：{last_error}')
    fail(f'上传 {path.name} 失败：{last_error}')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--repo', default='onikiri/OnmyojiAutoScript-Android')
    parser.add_argument('--tag', required=True)
    parser.add_argument('--token', default=os.environ.get('GITEE_TOKEN', ''))
    parser.add_argument('--token-file', default='',
                        help='从本地文件读取令牌（避免把令牌写进命令行历史或聊天记录）')
    parser.add_argument('--token-name', default='',
                        help='令牌文件里若有多个具名条目（每行「名称 令牌」），按名称挑选')
    parser.add_argument('--notes', default='')
    parser.add_argument('--update-dir', default='dist/update')
    parser.add_argument('--apk', default='')
    parser.add_argument('--allow-dirty', action='store_true',
                        help='允许发布含 OAS 未提交改动的 runtime 快照')
    args = parser.parse_args()

    # A published runtime must be traceable to a commit. `source.json` records
    # whether the OAS working tree had uncommitted edits at export time.
    source_path = Path(__file__).resolve().parents[1] / 'app/src/main/assets/runtime/source.json'
    if source_path.is_file():
        source = json.loads(source_path.read_text(encoding='utf-8')).get('source', {})
        if source.get('dirty') and not args.allow_dirty:
            fail('runtime 快照包含 OAS 未提交改动（source.json dirty=true，commit '
                 f"{source.get('sourceCommit', '?')}）；请先提交/清理 OAS 仓库并重新运行 "
                 'tools/export-runtime.py，确有必要时加 --allow-dirty')

    if args.token_file:
        token_path = Path(args.token_file)
        if not token_path.is_file():
            fail(f'找不到令牌文件：{token_path}')
        lines = token_path.read_text(encoding='utf-8-sig').splitlines()
        named = {}
        bare = []
        for line in lines:
            match = re.search(r'\b[0-9a-fA-F]{32}\b', line)
            if not match:
                continue
            label = line[:match.start()].strip().rstrip(':：').strip()
            if label:
                named[label] = match.group(0)
            else:
                bare.append(match.group(0))
        if args.token_name:
            if args.token_name not in named:
                fail(f"令牌文件里没有名为 {args.token_name} 的条目；可用名称：{', '.join(sorted(named)) or '(无)'}")
            args.token = named[args.token_name]
        elif len(named) == 1 and not bare:
            args.token = next(iter(named.values()))
        elif not named and len(bare) == 1:
            args.token = bare[0]
        else:
            # 多条时不猜测，避免用错账号的令牌发布
            choices = sorted(named) + ([f'<无名称 x{len(bare)}>'] if bare else [])
            fail('令牌文件含多个条目，请用 --token-name 指定：' + ', '.join(choices))
    if not args.token:
        fail('缺少 token：用 --token / --token-file 或设置环境变量 GITEE_TOKEN')

    update_dir = Path(args.update_dir)
    manifest_path = update_dir / 'update.json'
    if not manifest_path.is_file():
        fail(f'找不到 {manifest_path}，先跑 tools/pack-update.ps1 或 CI 打包')

    apk_name = ''
    apk_path = None
    parts = []
    if args.apk:
        apk_path = Path(args.apk)
        if not apk_path.is_file():
            fail(f'找不到 APK：{apk_path}')
        apk_name = apk_path.name
        parts = prepare_apk_parts(update_dir, apk_path)
        if parts:
            print(f"APK {apk_path.stat().st_size} bytes 超过 Gitee 100MB 限制，拆成 {len(parts)} 片")

    payload = rewrite_manifest(
        manifest_path, args.repo, args.tag, apk_name,
        apk_path, parts,
    )
    print(f"update.json -> {payload['runtimeVersion']} ({args.tag})")
    print(f"  appDownloadUrl -> {payload['appDownloadUrl']}")
    if apk_name:
        print(f"  apkSha256 -> {payload['apkSha256']} ({payload['apkSize']} bytes)")
    if parts:
        print(f"  apkParts -> {len(parts)} 片，单片最大 {max(p['size'] for p in parts)} bytes")

    assets = [manifest_path, update_dir / 'oas-runtime.zip', update_dir / 'manifest.json']
    if parts:
        assets.extend(part['path'] for part in parts)
    elif apk_path is not None:
        assets.append(apk_path)
    for asset in assets:
        if not asset.is_file():
            fail(f'缺少资产：{asset}')

    release = get_release(args.repo, args.tag, args.token)
    if release is None:
        print(f'release {args.tag} 不存在，创建中…')
        release = create_release(args.repo, args.tag, args.token, args.notes)
    else:
        print(f"release {args.tag} 已存在（id={release['id']}），复用")

    uploaded = {asset.get('name') for asset in release.get('assets', [])}
    for asset in assets:
        upload_asset(args.repo, release['id'], args.token, asset, uploaded)

    # Release 建好、附件传完不代表手机能拉到：Gitee 的匿名下载、CDN 缓存、
    # 中文文件名编码都可能让 URL 404。这里按 App 实际使用的地址逐一验证。
    base = f'https://gitee.com/{args.repo}/releases/download/{args.tag}'
    assets_to_check = ('update.json', 'manifest.json', 'oas-runtime.zip')
    if parts:
        assets_to_check += tuple(part['name'] for part in parts)
    elif apk_name:
        assets_to_check += (apk_name,)
    for name in assets_to_check:
        url = f'{base}/{name}'
        try:
            response = requests.head(url, timeout=30, allow_redirects=True)
            code = response.status_code
            if code >= 400:
                response = requests.get(url, timeout=60, stream=True, allow_redirects=True)
                code = response.status_code
            ok = 200 <= code < 300
            print(f"  校验 {name}: HTTP {code} {'OK' if ok else 'FAIL'}")
            if not ok:
                fail(f'{name} 无法匿名下载（HTTP {code}），手机会拉不到：{url}')
            response.close()
        except Exception as problem:
            fail(f'{name} 下载校验失败：{problem}')

    print('完成：')
    print(f"  release  https://gitee.com/{args.repo}/releases/tag/{args.tag}")
    print(f"  更新源   {base}/update.json")
    print("           (App 先经 Gitee latest-release API 解析 tag，再取此地址；/releases/latest/download 别名不可用)")


if __name__ == '__main__':
    main()
