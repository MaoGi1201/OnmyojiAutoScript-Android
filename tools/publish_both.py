"""双通道发布：先发 Gitee 备源，再发 GitHub 主源。

顺序很重要：GitHub 清单里写入了 Gitee 备源地址（fallback*），所以 Gitee Release
必须先存在；最后一步由 publish_github.py 改写 dist/update/update.json，本地留下的
也是 GitHub 主源版本。

Usage:
    python tools/publish_both.py --tag v1.0.19-jp --apk dist/OASA-1.0.19-jp.apk \
        --notes "同步 OAS" --token-file 令牌.txt --token-name oasahot-update
"""
import argparse
import subprocess
import sys
from pathlib import Path

TOOLS = Path(__file__).resolve().parent


def run(script, args):
    cmd = [sys.executable, str(TOOLS / script), *args]
    print('\n==> ' + ' '.join(cmd))
    result = subprocess.run(cmd)
    if result.returncode != 0:
        raise SystemExit(result.returncode)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--tag', required=True)
    parser.add_argument('--notes', default='')
    parser.add_argument('--apk', default='')
    parser.add_argument('--update-dir', default='dist/update')
    parser.add_argument('--gitee-repo', default='onikiri/OnmyojiAutoScript-Android')
    parser.add_argument('--github-repo', default='MaoGi1201/OnmyojiAutoScript-Android')
    parser.add_argument('--token-file', default='')
    parser.add_argument('--token-name', default='')
    parser.add_argument('--github-token-file', default='')
    parser.add_argument('--github-token-name', default='')
    parser.add_argument('--allow-dirty', action='store_true')
    parser.add_argument('--skip-gitee', action='store_true')
    parser.add_argument('--skip-github', action='store_true')
    args = parser.parse_args()

    common = ['--tag', args.tag, '--notes', args.notes, '--update-dir', args.update_dir]
    if args.apk:
        common += ['--apk', args.apk]

    if not args.skip_gitee:
        gitee_args = common + ['--repo', args.gitee_repo]
        if args.token_file:
            gitee_args += ['--token-file', args.token_file]
        if args.token_name:
            gitee_args += ['--token-name', args.token_name]
        if args.allow_dirty:
            gitee_args += ['--allow-dirty']
        run('publish_gitee.py', gitee_args)

    if not args.skip_github:
        github_args = common + [
            '--repo', args.github_repo,
            '--fallback-repo', '' if args.skip_gitee else args.gitee_repo,
            '--fallback-tag', args.tag,
        ]
        if args.github_token_file:
            github_args += ['--token-file', args.github_token_file]
        if args.github_token_name:
            github_args += ['--token-name', args.github_token_name]
        run('publish_github.py', github_args)


if __name__ == '__main__':
    main()
