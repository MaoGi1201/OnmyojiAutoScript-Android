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
import json
import os
import sys
from pathlib import Path

import requests

API = 'https://gitee.com/api/v5'


def fail(message):
    print(f'error: {message}', file=sys.stderr)
    raise SystemExit(1)


def rewrite_manifest(path, repo, tag):
    payload = json.loads(path.read_text(encoding='utf-8'))
    base = f'https://gitee.com/{repo}/releases/download/{tag}'
    payload['runtimeArchiveUrl'] = f'{base}/oas-runtime.zip'
    payload['runtimeManifestUrl'] = f'{base}/manifest.json'
    payload['appDownloadUrl'] = f'https://gitee.com/{repo}/releases/latest'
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


def upload_asset(repo, release_id, token, path):
    with path.open('rb') as handle:
        response = requests.post(
            f'{API}/repos/{repo}/releases/{release_id}/attach_files',
            data={'access_token': token},
            files={'file': (path.name, handle)},
            timeout=600,
        )
    if response.status_code not in (200, 201):
        fail(f'上传 {path.name} 失败：HTTP {response.status_code} {response.text[:300]}')
    print(f'  uploaded {path.name} ({path.stat().st_size} bytes)')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--repo', default='onikiri/OnmyojiAutoScript-Android')
    parser.add_argument('--tag', required=True)
    parser.add_argument('--token', default=os.environ.get('GITEE_TOKEN', ''))
    parser.add_argument('--token-file', default='',
                        help='从本地文件读取令牌（避免把令牌写进命令行历史或聊天记录）')
    parser.add_argument('--notes', default='')
    parser.add_argument('--update-dir', default='dist/update')
    parser.add_argument('--apk', default='')
    args = parser.parse_args()

    if args.token_file:
        token_path = Path(args.token_file)
        if not token_path.is_file():
            fail(f'找不到令牌文件：{token_path}')
        args.token = token_path.read_text(encoding='utf-8').strip()
    if not args.token:
        fail('缺少 token：用 --token / --token-file 或设置环境变量 GITEE_TOKEN')

    update_dir = Path(args.update_dir)
    manifest_path = update_dir / 'update.json'
    if not manifest_path.is_file():
        fail(f'找不到 {manifest_path}，先跑 tools/pack-update.ps1 或 CI 打包')

    payload = rewrite_manifest(manifest_path, args.repo, args.tag)
    print(f"update.json -> {payload['runtimeVersion']} ({args.tag})")

    assets = [manifest_path, update_dir / 'oas-runtime.zip', update_dir / 'manifest.json']
    if args.apk:
        apk_path = Path(args.apk)
        if not apk_path.is_file():
            fail(f'找不到 APK：{apk_path}')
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

    for asset in assets:
        upload_asset(args.repo, release['id'], args.token, asset)

    # Release 建好、附件传完不代表手机能拉到：Gitee 的匿名下载、CDN 缓存、
    # 中文文件名编码都可能让 URL 404。这里按 App 实际使用的地址逐一验证。
    base = f'https://gitee.com/{args.repo}/releases/download/{args.tag}'
    for name in ('update.json', 'manifest.json', 'oas-runtime.zip'):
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
    print(f"  更新源   https://gitee.com/{args.repo}/releases/latest/download/update.json")


if __name__ == '__main__':
    main()
