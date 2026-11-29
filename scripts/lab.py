#!/usr/bin/env python3
"""Borya lab commands. All runtime state stays under .borya-lab."""
import argparse
import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import time
import uuid
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]
LAB = ROOT / '.borya-lab'
RUNTIME = LAB / 'runtime'
INSTANCES = {'server': ('BoryaLabServer', 25601), 'client1': ('BoryaTest1', 25599), 'client2': ('BoryaTest2', 25600),
             'companion-server': ('BoryaCompanionServer', 25604), 'companion-client1': ('BoryaCompanion1', 25602),
             'companion-client2': ('BoryaCompanion2', 25603),
             'companion-offline-server': ('BoryaCompanionOffline', 25605)}
COMPANION_INSTANCES = ('companion-server', 'companion-client1', 'companion-client2', 'companion-offline-server')
SERVER_INSTANCES = ('server', 'companion-server', 'companion-offline-server')
CLIENT_INSTANCES = tuple(instance for instance in INSTANCES if instance not in SERVER_INSTANCES)
ORIGINAL_SHA256 = 'b7fbebdf49763d0272e445049c8b7d3add13c35e3fb15f7c3b860263282d7f31'
API = 'fabric-api-0.116.15+1.21.1.jar'
BRIDGE = 'mcpfabric-1.0.1+1.21.1.jar'
SELECTOR = '@e[type=mcfriend:borya,tag=borya_lab]'
SKILLS_SAVE = 'mcfriend_skills.dat'
COMBAT_SKILL = 'borya.бой'


def launch(args, **kwargs):
    return subprocess.run(args, check=True, **kwargs)


def write_new(path, text):
    if not path.exists():
        with path.open('x', encoding='utf-8') as output:
            output.write(text)


def digest(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def prepare(instance, eula, companion_jar=None):
    use_companion = instance in COMPANION_INSTANCES
    if use_companion != (companion_jar is not None):
        raise ValueError('A companion profile requires --companion-jar. Use the original profiles for B01.')
    addon = None
    if companion_jar is not None:
        addon = companion_jar.resolve()
        output = (ROOT / 'companion-fabric' / 'build' / 'libs').resolve()
        if (addon.parent != output or not addon.is_file() or not addon.name.startswith('boryansk-living-companions-')
                or addon.suffix != '.jar' or addon.name.endswith(('-sources.jar', '-dev.jar'))):
            raise ValueError('Select the companion-fabric remapJar from companion-fabric/build/libs')
    run = LAB / instance
    for directory in (run / 'config', run / 'mods', LAB / 'discovery'):
        directory.mkdir(parents=True, exist_ok=True)
    original = ROOT / 'original' / 'mcfriend-1.0.0.jar'
    if digest(original) != ORIGINAL_SHA256:
        raise ValueError('Wrong original Borya JAR digest')
    sources = [original, RUNTIME / 'mods' / API, RUNTIME / 'mods' / BRIDGE]
    if addon is not None:
        sources.append(addon)
    for source in sources:
        target = run / 'mods' / source.name
        if not target.exists():
            shutil.copy2(source, target)
        elif digest(source) != digest(target):
            raise ValueError(f'Stale or modified mod in {target}')
    extra = set((run / 'mods').glob('*.jar')) - {run / 'mods' / source.name for source in sources}
    if extra:
        raise ValueError(f'Unexpected JAR(s) in {run / "mods"}: {", ".join(p.name for p in sorted(extra))}')
    instance_name, port = INSTANCES[instance]
    client = instance not in SERVER_INSTANCES
    config = run / 'config' / 'mcpfabric.config.json'
    write_new(config, json.dumps({'instanceName': instance_name, 'host': '127.0.0.1', 'port': port,
        'requireAuth': True, 'writeDiscoveryFile': True, 'auditLog': True, 'enableCommands': not client,
        'enableWorldWrite': False, 'enablePlayerControl': client, 'enableVision': client,
        'enableUiControl': client, 'enableMenuUiControl': client, 'enableDevTools': True,
        'enableSupervisedControl': False}, indent=2))
    existing = json.loads(config.read_text(encoding='utf-8'))
    if any(existing.get(k) != v for k, v in {'host':'127.0.0.1','port':port,'requireAuth':True,
            'instanceName':instance_name,'writeDiscoveryFile':True}.items()):
        raise ValueError(f'Unsafe or mismatched bridge config in {config}')
    write_new(run / 'config' / 'mcfriend.json', '{"enabled":false,"panelOpen":false}\n')
    if client:
        write_new(run / 'options.txt', 'version:3955\nonboardAccessibility:false\ntutorialStep:none\n'
            'guiScale:2\npauseOnLostFocus:false\nrenderDistance:5\nsimulationDistance:5\nmaxFps:30\n'
            'key_key.mcpfabric.toggle_ai:key.keyboard.f10\n')
    else:
        server_port, level_name = {
            'server': ('25565', 'borya-lab'),
            'companion-server': ('25566', 'borya-companions-lab'),
            'companion-offline-server': ('25578', 'borya-offline-test'),
        }[instance]
        online = 'false' if instance == 'companion-offline-server' else 'true'
        props = {'server-ip':'127.0.0.1', 'server-port':server_port, 'online-mode':online,
                 'enforce-secure-profile':online, 'enable-rcon':'false', 'enable-query':'false',
                 'level-name':level_name,
                 'level-seed':'424242', 'view-distance':'5', 'simulation-distance':'5'}
        prop_file = run / 'server.properties'
        write_new(prop_file, ''.join(f'{k}={v}\n' for k, v in props.items()))
        active = dict(line.split('=', 1) for line in prop_file.read_text().splitlines()
                      if line and not line.startswith('#') and '=' in line)
        for key in ('server-ip','server-port','online-mode','enforce-secure-profile','enable-rcon','enable-query','level-name'):
            if active.get(key) != props[key]:
                raise ValueError(f'Unexpected {key} in {prop_file}')
        eula_path = run / 'eula.txt'
        if eula:
            eula_path.write_text('eula=true\n', encoding='utf-8')
    return run


def java_executable():
    home = os.environ.get('JAVA_HOME')
    name = 'java.exe' if os.name == 'nt' else 'java'
    return str(Path(home) / 'bin' / name) if home else name


def run_game(instance, eula, companion_jar=None):
    run = prepare(instance, eula, companion_jar)
    name = INSTANCES[instance][0]
    discovery = LAB / 'discovery'
    command = [java_executable(), '-Xmx1700m', f'-Duser.home={discovery}']
    if instance in SERVER_INSTANCES:
        if not (run / 'eula.txt').is_file() or 'eula=true' not in (run / 'eula.txt').read_text().splitlines():
            raise ValueError('Approve https://www.minecraft.net/eula and pass --accept-eula for this separate server')
        command += ['-jar', str(RUNTIME / 'fabric-server.jar'), 'nogui']
    else:
        meta = json.loads((RUNTIME / 'client-launch.json').read_text(encoding='utf-8'))
        classpath = os.pathsep.join(str(RUNTIME / path) for path in meta['libraries'])
        command += ['-cp', classpath, meta['mainClass'], '--username', name, '--version', meta['version'],
                    '--gameDir', str(run), '--assetsDir', str(RUNTIME / 'assets'), '--assetIndex', meta['assetIndex'],
                    '--uuid', uuid.uuid5(uuid.NAMESPACE_OID, name).hex, '--accessToken', '0', '--userType', 'legacy',
                    '--versionType', 'fabric', '--width', '1200', '--height', '760']
    state = run / 'launcher.id'
    identity = uuid.uuid4().hex
    try:
        with state.open('x', encoding='utf-8') as lock:
            lock.write(identity)
    except FileExistsError as e:
        raise ValueError(f'Launcher already active. If a crash left a stale lock, verify the game exited: {state}') from e
    stop_file = run / f'{identity}.stop'
    log = run / f'launch-{identity[:8]}.log'
    try:
        with log.open('wb') as output:
            print(f'{name}: log {log}', flush=True)
            child = subprocess.Popen(command, cwd=run, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
            try:
                while child.poll() is None and not stop_file.exists():
                    time.sleep(0.3)
            except KeyboardInterrupt:
                pass
            finally:
                if child.poll() is None:
                    if instance in SERVER_INSTANCES:
                        try:
                            child.stdin.write(b'stop\n')
                            child.stdin.flush()
                            child.wait(timeout=40)
                        except (BrokenPipeError, subprocess.TimeoutExpired):
                            pass
                    if child.poll() is None:
                        child.terminate()
                        try:
                            child.wait(timeout=12)
                        except subprocess.TimeoutExpired:
                            child.kill()
                            child.wait()
                child.stdin.close()
            if child.returncode and not stop_file.exists():
                raise ValueError(f'{name} exited with code {child.returncode}. Read {log}')
    finally:
        stop_file.unlink(missing_ok=True)
        state.unlink(missing_ok=True)


def request_stop(instance):
    run = LAB / instance
    state = run / 'launcher.id'
    if not state.is_file():
        raise ValueError(f'No managed launcher for {instance}')
    identity = state.read_text(encoding='utf-8').strip()
    if not re.fullmatch('[0-9a-f]{32}', identity):
        raise ValueError('Invalid managed launcher identity')
    (run / f'{identity}.stop').touch()
    for _ in range(200):
        if not state.exists():
            return
        time.sleep(0.3)
    raise TimeoutError('Managed launcher did not finish in 60 seconds')


def gradle(action):
    targets = {'build': [':tooling-smoke:build'], 'junit': [':tooling-smoke:test'],
               'gametest': [':tooling-smoke:runBoryaGameTest'],
               'release': [':tooling-smoke:build', ':tooling-smoke:runBoryaGameTest']}
    wrapper = ROOT / ('gradlew.bat' if os.name == 'nt' else 'gradlew')
    executable = os.environ.get('BORYA_GRADLE') or (str(wrapper) if wrapper.is_file() else 'gradle')
    launch([executable, '--no-daemon', *targets[action]], cwd=ROOT)
    if action == 'release':
        source = ROOT / 'tooling-smoke' / 'build' / 'libs' / 'tooling-smoke-0.1.0.jar'
        target = LAB / 'artifacts' / source.name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, target)
        print(f'Fixture JAR: {target} SHA-256 {digest(target)}')


def mcp(*argv, capture=False):
    return launch([sys.executable, str(ROOT / 'scripts' / 'lab-mcp.py'), *argv], cwd=ROOT,
                  stdout=subprocess.PIPE if capture else None, text=True, encoding='utf-8')


def run_e2e(instance):
    name = INSTANCES[instance][0]
    directory = LAB / 'discovery' / '.mcpfabric' / 'bridges'
    targets = []
    for path in directory.glob('*.json'):
        data = json.loads(path.read_text(encoding='utf-8'))
        if data.get('name') != name:
            continue
        target = urlsplit(data['url'])
        if target.scheme != 'http' or target.hostname != '127.0.0.1':
            raise ValueError('The selected lab bridge is not HTTP loopback')
        targets.append(path)
    if len(targets) != 1:
        raise ValueError(f'Expected one discovery record for {name}; verify with list_clients')
    default_entry = LAB / 'mcp' / 'node_modules' / 'mcpfabric-mcp-server' / 'dist' / 'index.js'
    entry = Path(os.environ.get('BORYA_MCP_ENTRY') or default_entry)
    runner = entry.parent / 'testing' / 'cli.js'
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCPFABRIC_')}
    env['MCPFABRIC_DISCOVERY'] = str(targets[0])
    launch(['node', str(runner), str(ROOT / 'test-environment/mcpfabric/original-skills.mctest.js'),
            '--world', 'sp:Borya B01 Test', '--timeout', '45000',
            '--junit', str(LAB / 'mcp-e2e.xml'), '--artifacts', str(LAB / 'mcp-e2e')], cwd=ROOT, env=env)


def server_command(value, *, require_success=True):
    output = mcp('run_command', '--instance', INSTANCES['server'][0], '--args',
                 json.dumps({'command': value}), capture=True)
    result = json.loads(output.stdout)['data']
    if require_success and not result['success']:
        raise ValueError(f'Game command failed: {value}: {result["output"]}')
    print(json.dumps(result, ensure_ascii=False))
    return result


def read_skill_save_bytes(path):
    with gzip.open(path, 'rb') as saved:
        data = saved.read(256 * 1024 + 1)
    if len(data) > 256 * 1024:
        raise ValueError(f'Unexpected size of original skill state: {path}')
    return data


def read_combat_save():
    path = LAB / 'server' / 'borya-lab' / 'data' / SKILLS_SAVE
    data = read_skill_save_bytes(path)
    values = {}
    for key in ('уровеньБоя', 'очкиБоя', 'опытБоя'):
        name = key.encode('utf-8')
        tag = bytes([3]) + struct.pack('>H', len(name)) + name
        if data.count(tag) != 1:
            raise ValueError(f'Missing or ambiguous integer NBT tag: {key}')
        values[key] = struct.unpack_from('>i', data, data.index(tag) + len(tag))[0]
    print(json.dumps(values, ensure_ascii=False))


def read_skill_purchase_state(path):
    try:
        import nbtlib
    except ModuleNotFoundError as error:
        raise ValueError('Install nbtlib==2.0.4 to read skill purchase snapshots') from error

    try:
        saved = nbtlib.File.parse(io.BytesIO(read_skill_save_bytes(path)))
    except (EOFError, KeyError, TypeError) as error:
        raise ValueError(f'Invalid skill snapshot: {path}') from error
    data = saved.get('data')
    if not isinstance(data, nbtlib.Compound):
        raise ValueError(f'Missing data compound in skill snapshot: {path}')
    spent = data.get('очкиБориВзято')
    unlocked = data.get('открытые')
    if not isinstance(spent, (nbtlib.Byte, nbtlib.Short, nbtlib.Int, nbtlib.Long)) or spent < 0:
        raise ValueError(f'Invalid очкиБориВзято in skill snapshot: {path}')
    if not isinstance(unlocked, nbtlib.List) or any(not isinstance(skill, nbtlib.String) for skill in unlocked):
        raise ValueError(f'Invalid открытые in skill snapshot: {path}')
    return {'очкиБориВзято': int(spent), 'открытые': sorted(str(skill) for skill in unlocked)}


def report_skill_purchase(mode, snapshot_paths):
    lab = LAB.resolve()
    paths = {phase: path.resolve() for phase, path in snapshot_paths.items()}
    for path in paths.values():
        if not path.is_relative_to(lab) or path.name != SKILLS_SAVE:
            raise ValueError(f'Expected a copy of {SKILLS_SAVE} under {lab}: {path}')
    if len(set(paths.values())) != len(paths):
        raise ValueError('Use a separate saved snapshot for each phase')

    states = {phase: read_skill_purchase_state(path) for phase, path in paths.items()}
    before = states['before']
    if COMBAT_SKILL in before['открытые']:
        raise ValueError('Use a baseline where the combat skill is still locked')
    expected = {'очкиБориВзято': before['очкиБориВзято'] + 1,
                'открытые': sorted([*before['открытые'], COMBAT_SKILL])}
    later_states = [states[phase] for phase in ('afterFirst', 'afterRepeat', 'afterRestart')]
    if all(state == expected for state in later_states):
        result = 'purchase_persisted'
    elif all(state == before for state in later_states):
        result = 'no_persisted_change'
    else:
        result = 'unexpected_progress'
    print(json.dumps({'mode': mode, 'skill': COMBAT_SKILL, 'result': result, 'states': states},
                     ensure_ascii=False, indent=2))


def fixtures(count):
    for index in range(count):
        tag = f'borya_fixture_{index:02}'
        server_command(f'execute positioned ~{index % 8} ~ ~{index // 8} unless entity '
                       f'@e[type=mcfriend:borya,tag={tag}] run summon mcfriend:borya ~ ~ ~ '
                       f'{{PersistenceRequired:1b,NoAI:1b,Tags:["borya_lab","{tag}"]}}', require_success=False)
        server_command(f'execute if entity @e[type=mcfriend:borya,tag={tag}]')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='action', required=True)
    for action in ('build','junit','gametest','release','world','save','verify-save'):
        sub.add_parser(action)
    for action in ('prepare','start','stop','logs'):
        p = sub.add_parser(action)
        p.add_argument('instance', choices=INSTANCES)
        if action in ('prepare','start'):
            p.add_argument('--accept-eula', action='store_true')
            p.add_argument('--companion-jar', type=Path, help='Built Fabric add-on for a companion profile')
    for action in ('fixtures','load','experience'):
        p = sub.add_parser(action)
        p.add_argument('--count', type=int, choices=range(1, 65), default=2)
    p = sub.add_parser('e2e')
    p.add_argument('instance', choices=('client1','client2'))
    p = sub.add_parser('skills')
    p.add_argument('--instance', choices=('client1','client2'), default='client1')
    p.add_argument('--png')
    p = sub.add_parser('screenshot')
    p.add_argument('instance', choices=CLIENT_INSTANCES)
    p.add_argument('path')
    p = sub.add_parser('skill-purchase-report', help='Compare four saved B01 skill snapshots')
    p.add_argument('--mode', choices=('lan', 'dedicated'), required=True)
    for phase in ('before', 'after-first', 'after-repeat', 'after-restart'):
        p.add_argument(f'--{phase}', type=Path, required=True)
    args = parser.parse_args()
    if args.action in ('build','junit','gametest','release'):
        gradle(args.action)
    elif args.action == 'prepare':
        print(prepare(args.instance, args.accept_eula, args.companion_jar))
    elif args.action == 'start':
        run_game(args.instance, args.accept_eula, args.companion_jar)
    elif args.action == 'stop':
        request_stop(args.instance)
    elif args.action == 'logs':
        run = LAB / args.instance
        print(f'Launcher logs: {run}/launch-*.log\nGame log: {run}/logs/latest.log')
        path = run / 'logs' / 'latest.log'
        if path.is_file():
            print('\n'.join(path.read_text(encoding='utf-8', errors='replace').splitlines()[-80:]))
    elif args.action == 'world':
        print(prepare('server', False) / 'borya-lab')
        print('The first authorized server launch creates this world from seed 424242.')
    elif args.action == 'fixtures':
        fixtures(args.count)
    elif args.action == 'experience':
        server_command(f'навыки уровень {args.count}')
    elif args.action == 'skills':
        instance = INSTANCES[args.instance][0]
        screen = json.loads(mcp('get_screen', '--instance', instance, capture=True).stdout)['data']
        if not screen.get('inWorld') or str(screen.get('title', '')).casefold() not in (
                "borya's skills", 'навыки бори'):
            raise ValueError(f'Open the original Borya skills screen with K: {screen}')
        print(json.dumps(screen, ensure_ascii=False))
        if args.png:
            mcp('screenshot', '--instance', instance, '--png', args.png)
    elif args.action == 'save':
        server_command('save-all flush')
    elif args.action == 'verify-save':
        server_command(f'execute if entity {SELECTOR}')
        server_command('data get entity @e[type=mcfriend:borya,tag=borya_fixture_00,limit=1] UUID')
        read_combat_save()
    elif args.action == 'skill-purchase-report':
        report_skill_purchase(args.mode, {'before': args.before, 'afterFirst': args.after_first,
                                          'afterRepeat': args.after_repeat, 'afterRestart': args.after_restart})
    elif args.action == 'load':
        fixtures(args.count)
        server_command('tick query')
        print('Repeat tick query after a fixed warm-up. Capture JFR/spark for percentile reporting.')
    elif args.action == 'e2e':
        run_e2e(args.instance)
    elif args.action == 'screenshot':
        mcp('screenshot', '--instance', INSTANCES[args.instance][0], '--png', args.path)


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, TimeoutError, subprocess.CalledProcessError) as e:
        sys.exit(f'Borya lab: {e}')
