#!/usr/bin/env python3
"""Call MCPFabric on an explicit, isolated Borya lab instance."""
import argparse
import base64
import json
import os
from pathlib import Path
import queue
import subprocess
import sys
import threading
import time

ROOT = Path(__file__).resolve().parents[1]
LAB = ROOT / '.borya-lab'
PNG = b'\x89PNG\r\n\x1a\n'


def invoke(tool, arguments, instance=None, timeout=30):
    entry = os.environ.get('BORYA_MCP_ENTRY')
    if not entry:
        entry = LAB / 'mcp' / 'node_modules' / 'mcpfabric-mcp-server' / 'dist' / 'index.js'
    if not Path(entry).is_file():
        raise ValueError('Set BORYA_MCP_ENTRY to the installed MCPFabric 1.0.1 dist/index.js')
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCPFABRIC_')}
    env['MCPFABRIC_DISCOVERY'] = str(LAB / 'discovery' / '.mcpfabric' / 'bridge.json')
    env['MCPFABRIC_MULTI_CLIENT'] = '1'
    env['MCPFABRIC_DATA_DIR'] = str(LAB / 'mcp-data')
    proc = subprocess.Popen(['node', str(entry)], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                            text=True, encoding='utf-8', env=env, cwd=LAB)
    messages = queue.Queue()

    def read():
        for line in proc.stdout:
            messages.put(line)
        messages.put(None)

    threading.Thread(target=read, daemon=True).start()

    def send(method, params, ident=None):
        message = {'jsonrpc': '2.0', 'method': method, 'params': params}
        if ident is not None:
            message['id'] = ident
        proc.stdin.write(json.dumps(message, ensure_ascii=False) + '\n')
        proc.stdin.flush()
        if ident is None:
            return None
        deadline = time.monotonic() + timeout
        while True:
            line = messages.get(timeout=max(0.01, deadline - time.monotonic()))
            if line is None:
                raise ValueError('MCPFabric disconnected')
            reply = json.loads(line)
            if reply.get('id') == ident:
                if 'error' in reply:
                    raise ValueError(str(reply['error']))
                return reply['result']
            if time.monotonic() >= deadline:
                raise TimeoutError(method)

    try:
        send('initialize', {'protocolVersion': '2025-11-25', 'capabilities': {},
                           'clientInfo': {'name': 'borya-tooling', 'version': '0.1.0'}}, 1)
        send('notifications/initialized', {})
        if tool == 'tools/list':
            return send('tools/list', {}, 2)
        if tool != 'list_clients':
            if not instance:
                raise ValueError('Pass --instance explicitly')
            arguments = {**arguments, 'client': instance}
        result = send('tools/call', {'name': tool, 'arguments': arguments}, 2)
        if result.get('isError'):
            raise ValueError(json.dumps(result.get('content'), ensure_ascii=False))
        return result
    finally:
        proc.stdin.close()
        try:
            proc.wait(timeout=3)
        except subprocess.TimeoutExpired:
            proc.terminate()
            try:
                proc.wait(timeout=3)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()
        proc.stdout.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('tool')
    parser.add_argument('--instance')
    parser.add_argument('--args', default='{}')
    parser.add_argument('--png', type=Path)
    parser.add_argument('--timeout', default=30, type=int)
    opts = parser.parse_args()
    arguments = json.loads(opts.args)
    if not isinstance(arguments, dict):
        parser.error('--args expects a JSON object')
    if opts.png and opts.tool != 'screenshot':
        parser.error('--png requires screenshot')
    result = invoke(opts.tool, arguments, opts.instance, opts.timeout)
    if opts.png:
        image = next((block for block in result['content'] if block.get('type') == 'image'), None)
        if not image or image.get('mimeType') != 'image/png':
            raise ValueError('MCPFabric returned no PNG')
        data = base64.b64decode(image['data'], validate=True)
        if not data.startswith(PNG) or len(data) < 33:
            raise ValueError('Invalid PNG')
        opts.png.parent.mkdir(parents=True, exist_ok=True)
        with opts.png.open('xb') as output:
            output.write(data)
        print(opts.png)
    elif opts.tool == 'tools/list':
        for tool in result['tools']:
            print(tool['name'])
    else:
        for item in result.get('content', []):
            if item.get('type') == 'text':
                print(item['text'])


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, queue.Empty, TimeoutError) as e:
        sys.exit(f'MCPFabric: {e}')
