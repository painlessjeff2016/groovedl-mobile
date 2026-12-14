#!/usr/bin/env python3
"""Prepare or publish a signed, installable GitHub build. Default: prepare locally only."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

REPOSITORY = 'painlessjeff2016/groovedl-mobile'


def metadata(badging, certificate, apk, notes, preview):
    package = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging)
    if not package or package[1] != 'org.groovedl.android':
        raise ValueError('APK must be GrooveDL Mobile')
    code, version = int(package[2]), package[3]
    if not re.fullmatch(r'[A-Za-z0-9._-]+', version) or code < 1:
        raise ValueError('Invalid APK version')
    fingerprint = re.search(r'^Signer #1 certificate SHA-256 digest: ([a-fA-F0-9]{64})$', certificate, re.M)
    if not fingerprint:
        raise ValueError('APK signature could not be verified')
    tag = f'v{version}'
    name = f'groovedl-mobile-{version}.apk'
    size = apk.stat().st_size
    if not 0 < size <= 100 * 1024 * 1024:
        raise ValueError('APK exceeds the supported update size')
    manifest = dict(schema=1, versionCode=code, versionName=version,
                    url=f'https://github.com/{REPOSITORY}/releases/download/{tag}/{name}',
                    sha256=hashlib.sha256(apk.read_bytes()).hexdigest(), size=size,
                    preview=preview, notes=notes[:5000])
    return tag, name, manifest, fingerprint[1].lower()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    parser.add_argument('--notes-file', required=True, type=Path)
    parser.add_argument('--build-tools', type=Path, default=None)
    parser.add_argument('--output', type=Path, default=Path('.local-build/publication'))
    parser.add_argument('--stable', action='store_true', help='Default channel is preview')
    parser.add_argument('--publish', action='store_true', help='Publish a new GitHub release; never replace existing assets')
    args = parser.parse_args()
    sdk = os.environ.get('ANDROID_HOME', '')
    tools = args.build_tools or (Path(sdk) / 'build-tools' / '36.0.0')
    try:
        badging = subprocess.check_output([str(tools / 'aapt2'), 'dump', 'badging', str(args.apk)], text=True)
        certificate = subprocess.check_output([str(tools / 'apksigner'), 'verify', '--print-certs', str(args.apk)], text=True)
        notes = args.notes_file.read_text(encoding='utf-8')
        tag, name, manifest, fingerprint = metadata(badging, certificate, args.apk, notes, not args.stable)
        # This public fingerprint pins the existing alpha2+ development signing identity.
        trusted = (Path(__file__).parent / 'update-signing-sha256.txt').read_text().strip()
        if fingerprint != trusted:
            raise ValueError('Signing key differs from the existing installed alpha builds')
        args.output.mkdir(parents=True, exist_ok=True)
        target = args.output / name
        if target.resolve() != args.apk.resolve():
            shutil.copy2(args.apk, target)
        checksum = args.output / f'{name}.sha256'
        checksum.write_text(f'{manifest["sha256"]}  {name}\n', encoding='utf-8')
        feed = args.output / 'update.json'
        feed.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
        print(f'Prepared {tag} ({manifest["versionCode"]}) in {args.output}')
        if args.publish:
            command = ['gh', 'release', 'create', tag, str(target), str(feed), str(checksum),
                       '--repo', REPOSITORY, '--target', 'main', '--title', f'GrooveDL Mobile {manifest["versionName"]}',
                       '--notes-file', str(args.notes_file)]
            if not args.stable:
                command.append('--prerelease')
            subprocess.run(command, check=True)
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        print(f'Build publication failed: {error}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
