"""Publish the hot-update bundle (and optionally the APK) to a GitHub release.

GitHub has the `releases/latest/download/<asset>` alias the app uses as its primary
update source. Unlike Gitee there is no 100MB per-asset limit, so the APK is uploaded
as a single file (no parts). The manifest written here is GitHub-primary and also
carries Gitee fallback URLs (`fallbackRuntimeArchiveUrl` / `fallbackApkParts` ...) so
the app can fall back to the Gitee mirror when GitHub assets are unreachable.

Usage:
    python tools/publish_github.py --tag v1.0.19-jp --notes "同步 OAS"
    python tools/publish_github.py --tag v1.0.19-jp --apk dist/OASA-1.0.19-jp.apk

Token: --token, env GITHUB_TOKEN / GH_TOKEN, --token-file, or the local git
credential store for https://github.com (git credential fill).
"""
import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path
from urllib.parse import quote

import requests

sys.path.insert(0, str(Path(__file__).resolve().parent))
from publish_gitee import PART_SIZE, GITEE_ASSET_LIMIT, prepare_apk_parts, sha256_file  # noqa: E402

API = 'https://api.github.com'
UPLOAD_API = 'https://uploads.github.com'
HEADERS_BASE = {
    'Accept': 'application/vnd.github+json',
    'User-Agent': 'OASA-release',
    'X-GitHub-Api-Version': '2022-11-28',
}


def fail(message):
    print(f'error: {message}', file=sys.stderr)
    raise SystemExit(1)


def git_credential_token(host='github.com'):
    """Read the stored HTTPS credential for github.com from git credential helper."""
    try:
        result = subprocess.run(
            ['git', 'credential', 'fill'],
            input=f'protocol=https\nhost={host}\n\n',
            capture_output=True,
            text=True,
            timeout=30,
            env={**os.environ, 'GIT_TERMINAL_PROMPT': '0'},
        )
    except Exception:
        return ''
    if result.returncode != 0:
        return ''
    for line in result.stdout.splitlines():
        if line.startswith('password='):
            return line.split('=', 1)[1].strip()
    return ''


def token_from_file(path, name=''):
    token_path = Path(path)
    if not token_path.is_file():
        fail(f'找不到令牌文件：{token_path}')
    lines = token_path.read_text(encoding='utf-8-sig').splitlines()
    named = {}
    bare = []
    for line in lines:
        # GitHub tokens: classic 40-hex or ghp_/gho_/ghu_/ghs_/ghr_/github_pat_ prefixed.
        match = re.search(r'\b(?:gh[pousr]_[A-Za-z0-9_]{20,}|github_pat_[A-Za-z0-9_]{20,}|[0-9a-fA-F]{40})\b', line)
        if not match:
            continue
        label = line[:match.start()].strip().rstrip(':：').strip()
        if label:
            named[label] = match.group(0)
        else:
            bare.append(match.group(0))
    if name:
        if name not in named:
            fail(f"令牌文件里没有名为 {name} 的 GitHub 条目；可用名称：{', '.join(sorted(named)) or '(无)'}")
        return named[name]
    if len(named) == 1 and not bare:
        return next(iter(named.values()))
    if not named and len(bare) == 1:
        return bare[0]
    if not named and not bare:
        fail(f'令牌文件里没有 GitHub 令牌（ghp_/github_pat_/40 位 hex）：{token_path}')
    choices = sorted(named) + ([f'<无名称 x{len(bare)}>'] if bare else [])
    fail('令牌文件含多个 GitHub 条目，请用 --token-name 指定：' + ', '.join(choices))
    return ''


def resolve_token(args):
    if args.token:
        return args.token
    env_token = (os.environ.get('GITHUB_TOKEN') or os.environ.get('GH_TOKEN') or '').strip()
    if env_token:
        return env_token
    if args.token_file:
        return token_from_file(args.token_file, args.token_name)
    stored = git_credential_token()
    if stored:
        return stored
    fail('缺少 GitHub token：用 --token / --token-file，设置 GITHUB_TOKEN，或先在本机登录 git（credential store）')


def auth_headers(token):
    return {**HEADERS_BASE, 'Authorization': f'Bearer {token}'}


def get_release(repo, tag, token):
    response = requests.get(
        f'{API}/repos/{repo}/releases/tags/{quote(tag)}',
        headers=auth_headers(token),
        timeout=30,
    )
    if response.status_code == 200:
        return response.json()
    if response.status_code == 404:
        return None
    fail(f'查询 release 失败：HTTP {response.status_code} {response.text[:200]}')
    return None


def create_release(repo, tag, token, notes):
    response = requests.post(
        f'{API}/repos/{repo}/releases',
        headers=auth_headers(token),
        json={
            'tag_name': tag,
            'name': f'OASA {tag}',
            'body': notes or 'OASA Android 正式版',
            'target_commitish': 'main',
            'draft': False,
            'prerelease': False,
        },
        timeout=60,
    )
    if response.status_code not in (200, 201):
        fail(f'创建 release 失败：HTTP {response.status_code} {response.text[:300]}')
    return response.json()


def upload_asset(repo, release, token, path):
    existing = {asset.get('name') for asset in release.get('assets', [])}
    if path.name in existing:
        print(f'  skip {path.name}（已上传）')
        return
    last_error = None
    for attempt in range(1, 4):
        headers = {
            **auth_headers(token),
            'Content-Type': 'application/octet-stream',
            'Content-Length': str(path.stat().st_size),
        }
        try:
            with path.open('rb') as handle:
                response = requests.post(
                    f'{UPLOAD_API}/repos/{repo}/releases/{release["id"]}/assets',
                    params={'name': path.name},
                    data=handle,
                    headers=headers,
                    timeout=(30, 1800),
                )
        except requests.RequestException as error:
            last_error = error
            print(f'  重试 {path.name}（{attempt}/3）：{error}')
            continue
        if response.status_code in (200, 201):
            print(f'  uploaded {path.name} ({path.stat().st_size} bytes)')
            return
        if response.status_code == 422 and 'already_exists' in response.text:
            print(f'  skip {path.name}（已上传）')
            return
        last_error = f'HTTP {response.status_code} {response.text[:300]}'
        print(f'  重试 {path.name}（{attempt}/3）：{last_error}')
    fail(f'上传 {path.name} 失败：{last_error}')


def rewrite_manifest(path, repo, tag, apk_name='', apk_path=None,
                     fallback_repo='', fallback_tag='', fallback_parts=None):
    payload = json.loads(path.read_text(encoding='utf-8'))
    base = f'https://github.com/{repo}/releases/download/{tag}'
    payload['runtimeArchiveUrl'] = f'{base}/oas-runtime.zip'
    payload['runtimeManifestUrl'] = f'{base}/manifest.json'
    payload['runtimeSha256'] = sha256_file(path.parent / 'oas-runtime.zip')

    fallback_base = ''
    if fallback_repo:
        fallback_base = f'https://gitee.com/{fallback_repo}/releases/download/{fallback_tag or tag}'
        payload['fallbackRuntimeArchiveUrl'] = f'{fallback_base}/oas-runtime.zip'
        payload['fallbackRuntimeManifestUrl'] = f'{fallback_base}/manifest.json'
    else:
        for key in ('fallbackRuntimeArchiveUrl', 'fallbackRuntimeManifestUrl',
                    'fallbackApkUrl', 'fallbackApkParts'):
            payload.pop(key, None)

    if apk_name:
        apk_url = f'{base}/{quote(apk_name)}'
        if apk_path is not None:
            payload['apkSha256'] = sha256_file(apk_path)
            payload['apkSize'] = apk_path.stat().st_size
        payload['apkUrl'] = apk_url
        payload['appDownloadUrl'] = apk_url
        payload.pop('apkParts', None)
        if fallback_base:
            if fallback_parts:
                # Gitee 单附件 100MB 上限，备源 APK 仍是分片。
                payload['fallbackApkUrl'] = ''
                payload['fallbackApkParts'] = [{
                    'url': f'{fallback_base}/{quote(part["name"])}',
                    'size': part['size'],
                    'sha256': part['sha256'],
                } for part in fallback_parts]
            else:
                payload['fallbackApkUrl'] = f'{fallback_base}/{quote(apk_name)}'
                payload.pop('fallbackApkParts', None)
    else:
        payload['appDownloadUrl'] = f'https://github.com/{repo}/releases'
        payload['apkUrl'] = ''
        payload.pop('apkParts', None)
        payload.pop('fallbackApkUrl', None)
        payload.pop('fallbackApkParts', None)
    path.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    return payload


def verify_anonymous(url):
    """Anonymous download check (no token) following the GitHub 302 to objects.githubusercontent.com."""
    try:
        response = requests.head(url, timeout=30, allow_redirects=True)
        code = response.status_code
        if code >= 400:
            response.close()
            response = requests.get(url, timeout=60, stream=True, allow_redirects=True)
            code = response.status_code
            response.close()
        return code
    except Exception as problem:
        print(f'    校验异常：{problem}')
        return 0


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--repo', default='MaoGi1201/OnmyojiAutoScript-Android')
    parser.add_argument('--tag', required=True)
    parser.add_argument('--token', default='')
    parser.add_argument('--token-file', default='', help='从本地文件读取 GitHub 令牌')
    parser.add_argument('--token-name', default='', help='令牌文件里具名条目名称')
    parser.add_argument('--notes', default='')
    parser.add_argument('--update-dir', default='dist/update')
    parser.add_argument('--apk', default='')
    parser.add_argument('--fallback-repo', default='onikiri/OnmyojiAutoScript-Android',
                        help='备源 Gitee 仓库（写入清单 fallback* 字段）；传空字符串关闭备源')
    parser.add_argument('--fallback-tag', default='', help='备源 tag，默认与 --tag 相同')
    args = parser.parse_args()

    token = resolve_token(args)

    update_dir = Path(args.update_dir)
    manifest_path = update_dir / 'update.json'
    if not manifest_path.is_file():
        fail(f'找不到 {manifest_path}，先跑 tools/pack-update.ps1 或 CI 打包')

    apk_name = ''
    apk_path = None
    fallback_parts = []
    if args.apk:
        apk_path = Path(args.apk)
        if not apk_path.is_file():
            fail(f'找不到 APK：{apk_path}')
        apk_name = apk_path.name
        if args.fallback_repo and apk_path.stat().st_size > GITEE_ASSET_LIMIT:
            # 备源 Gitee 只能放分片，名字/切法必须与 publish_gitee.py 一致。
            fallback_parts = prepare_apk_parts(update_dir, apk_path)

    payload = rewrite_manifest(
        manifest_path, args.repo, args.tag, apk_name, apk_path,
        args.fallback_repo, args.fallback_tag, fallback_parts,
    )
    print(f"update.json -> {payload['runtimeVersion']} ({args.tag})")
    print(f"  appDownloadUrl -> {payload['appDownloadUrl']}")
    if payload.get('fallbackRuntimeArchiveUrl'):
        print(f"  fallback -> {payload['fallbackRuntimeArchiveUrl']}")
    if apk_name:
        print(f"  apkSha256 -> {payload['apkSha256']} ({payload['apkSize']} bytes)")
    if fallback_parts:
        print(f"  fallbackApkParts -> {len(fallback_parts)} 片")

    assets = [manifest_path, update_dir / 'oas-runtime.zip', update_dir / 'manifest.json']
    if apk_path is not None:
        assets.append(apk_path)
    for asset in assets:
        if not asset.is_file():
            fail(f'缺少资产：{asset}')

    release = get_release(args.repo, args.tag, token)
    if release is None:
        print(f'release {args.tag} 不存在，创建中…')
        release = create_release(args.repo, args.tag, token, args.notes)
    else:
        print(f"release {args.tag} 已存在（id={release['id']}），复用")

    for asset in assets:
        upload_asset(args.repo, release, token, asset)

    # 线上匿名校验：App 默认走 releases/latest/download，必须能匿名拉到。
    base = f'https://github.com/{args.repo}/releases/download/{args.tag}'
    names = ['update.json', 'manifest.json', 'oas-runtime.zip']
    if apk_name:
        names.append(apk_name)
    for name in names:
        url = f'{base}/{name}'
        code = verify_anonymous(url)
        ok = 200 <= code < 300
        print(f"  校验 {name}: HTTP {code} {'OK' if ok else 'FAIL'}")
        if not ok:
            fail(f'{name} 无法匿名下载（HTTP {code}），手机会拉不到：{url}')

    latest = requests.get(f'{API}/repos/{args.repo}/releases/latest',
                          headers=auth_headers(token), timeout=30)
    if latest.status_code == 200:
        latest_tag = latest.json().get('tag_name', '')
        if latest_tag != args.tag:
            print(f'警告：GitHub latest release 是 {latest_tag}，不是刚发的 {args.tag}；'
                  'App 默认走 releases/latest，会拉到那个 tag 的 update.json。')
        else:
            print(f'  latest release: {latest_tag} OK')

    print('完成：')
    print(f"  release  https://github.com/{args.repo}/releases/tag/{args.tag}")
    print(f"  更新源   https://github.com/{args.repo}/releases/latest/download/update.json")


if __name__ == '__main__':
    main()
