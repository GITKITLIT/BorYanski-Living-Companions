#!/usr/bin/env python3
"""Prepare the pinned Minecraft/Fabric runtime using official metadata and verified artifacts."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import urllib.request

MC = '1.21.1'
LOADER = '0.20.1'
INSTALLER = '1.1.2'
FABRIC_API = '0.116.15+1.21.1'
BRIDGE_URL = 'https://cdn.modrinth.com/data/eA63YgUh/versions/To57LBgN/mcpfabric-1.0.1%2B1.21.1.jar'
BRIDGE_SHA512 = '7a96990686707589cbeb7d5f2aa6173b12971c60c1d040dd9a7726a33745876d134961f7660af791b0941445033b85258cf1e000998bdff95adac02ea617993e'
FABRIC_MAVEN = 'https://maven.fabricmc.net/'
FABRIC_META = 'https://meta.fabricmc.net/v2/versions/loader/'
MOJANG = 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
ROOT = Path(__file__).resolve().parents[1] / '.borya-lab' / 'runtime'
OS = {'Windows': 'windows', 'Linux': 'linux', 'Darwin': 'osx'}[platform.system()]


def download(url, dest, digest=None, algorithm='sha1'):
    dest.parent.mkdir(parents=True, exist_ok=True)
    def matches(path):
        if not path.is_file():
            return False
        if digest is None:
            return path.stat().st_size > 0
        with path.open('rb') as stream:
            return hashlib.file_digest(stream, algorithm).hexdigest() == digest
    if matches(dest):
        return dest
    temp = dest.with_name(dest.name + '.part')
    try:
        with urllib.request.urlopen(url, timeout=60) as incoming, temp.open('wb') as output:
            while chunk := incoming.read(1024 * 1024):
                output.write(chunk)
        if not matches(temp):
            raise ValueError(f'Wrong digest for {dest.name}')
        temp.replace(dest)
    finally:
        temp.unlink(missing_ok=True)
    return dest


def json_from(url, filename, digest=None):
    return json.loads(download(url, ROOT / filename, digest).read_text(encoding='utf-8'))


def applicable(rules):
    if rules is None:
        return True
    allowed = False
    for rule in rules:
        system = rule.get('os', {})
        if system.get('name', OS) != OS or rule.get('features'):
            continue
        if 'arch' in system and not re.search(system['arch'], platform.machine()):
            continue
        if 'version' in system and not re.search(system['version'], platform.release()):
            continue
        allowed = rule['action'] == 'allow'
    return allowed


def maven_library(library):
    group, name, version = library['name'].split(':')
    return f'{group.replace(".", "/")}/{name}/{version}/{name}-{version}.jar'


def run_parallel(jobs):
    with ThreadPoolExecutor(max_workers=12) as pool:
        for _ in pool.map(lambda job: download(*job), jobs):
            pass


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--assets', action='store_true', help='Fetch sounds and other managed game assets')
    args = parser.parse_args()
    if platform.machine().lower() not in {'x86_64', 'amd64'}:
        raise SystemExit('This runtime bootstrap targets x86-64. Use Loom or your official launcher on ARM.')
    index = json_from(MOJANG, 'version-manifest.json')
    entry = next(item for item in index['versions'] if item['id'] == MC)
    vanilla = json_from(entry['url'], f'minecraft-{MC}.json', entry['sha1'])
    fabric = json_from(f'{FABRIC_META}{MC}/{LOADER}/profile/json', f'fabric-{LOADER}.json')
    client = vanilla['downloads']['client']
    paths = ['fabric-client.jar']
    jobs = [(client['url'], ROOT / paths[0], client['sha1'])]
    for lib in vanilla['libraries']:
        if not applicable(lib.get('rules')):
            continue
        artifact = lib.get('downloads', {}).get('artifact')
        if artifact:
            path = f"libraries/{artifact['path']}"
            paths.append(path)
            jobs.append((artifact['url'], ROOT / path, artifact['sha1']))
    for lib in fabric['libraries']:
        path = maven_library(lib)
        relative = f'libraries/{path}'
        paths.append(relative)
        jobs.append((lib['url'] + path, ROOT / relative, lib.get('sha1')))
    mods = 'net/fabricmc/fabric-api/fabric-api'
    jar = f'fabric-api-{FABRIC_API}.jar'
    jobs.extend([
        (f'{FABRIC_MAVEN}{mods}/{FABRIC_API}/{jar}', ROOT / 'mods' / jar, 'd25c793833a90cc028c9a61bc4546cd578a70ce1'),
        (BRIDGE_URL, ROOT / 'mods' / f'mcpfabric-1.0.1+{MC}.jar', BRIDGE_SHA512, 'sha512'),
        (f'{FABRIC_META}{MC}/{LOADER}/{INSTALLER}/server/jar', ROOT / 'fabric-server.jar'),
    ])
    run_parallel(jobs)
    asset = vanilla['assetIndex']
    objects = json_from(asset['url'], f"assets/indexes/{asset['id']}.json", asset['sha1'])
    if args.assets:
        print(f"Fetching assets for Minecraft {MC}", flush=True)
        hashes = sorted({info['hash'] for info in objects['objects'].values()})
        run_parallel([(f'https://resources.download.minecraft.net/{sha[:2]}/{sha}',
                       ROOT / 'assets' / 'objects' / sha[:2] / sha, sha) for sha in hashes])
    (ROOT / 'client-launch.json').write_text(json.dumps({'mainClass': fabric['mainClass'],
        'version': MC, 'assetIndex': asset['id'], 'libraries': paths}, indent=2), encoding='utf-8')
    print(f'Minecraft {MC}, Fabric Loader {LOADER}, Fabric API {FABRIC_API}, MCPFabric bridge 1.0.1')


if __name__ == '__main__':
    main()
