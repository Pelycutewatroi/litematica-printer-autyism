#!/usr/bin/env python3
"""Server-side check. For every non-air block of the castle schematic, ask the SERVER
(RCON `execute if block`) whether that exact block state is there. Exit 1 on any mismatch."""
import os, socket, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rcon

ORIGIN = (900, 64, 700)  # must match CastleGameTest.ORIGIN

def build_commands(path):
    palette, cmds = {}, []
    with open(path, encoding='utf-8') as f:
        for line in f:
            line = line.rstrip('\n')
            if line.startswith('P '):
                parts = line.split(' ', 3)
                props = '' if len(parts) < 4 or parts[3] == '-' else '[' + ','.join(parts[3].split(';')) + ']'
                palette[int(parts[1])] = parts[2] + props
            elif line.startswith('B '):
                p = line.split(' ')
                x, y, z, idx = int(p[1]), int(p[2]), int(p[3]), int(p[4])
                cmds.append(f'execute if block {ORIGIN[0] + x} {ORIGIN[1] + y} {ORIGIN[2] + z} {palette[idx]}')
    return cmds

def main():
    host, port, env_name, path = sys.argv[1], int(sys.argv[2]), sys.argv[3], sys.argv[4]
    pw = os.environ[env_name]
    cmds = build_commands(path)
    print(f'checking {len(cmds)} non-air blocks on the server')
    failed = []
    with socket.create_connection((host, port), timeout=60) as s:
        s.sendall(rcon._pkt(1, 3, pw))
        rid, _, _ = rcon._recv(s)
        if rid == -1:
            raise SystemExit('RCON auth failed')
        for i, c in enumerate(cmds):
            s.sendall(rcon._pkt(i + 2, 2, c))
            _, _, body = rcon._recv(s)
            if 'passed' not in body.lower():
                failed.append((c, body))
    print(f'passed: {len(cmds) - len(failed)}  failed: {len(failed)}')
    for c, body in failed[:30]:
        print(f'  FAIL {c} -> {body}')
    sys.exit(1 if failed or not cmds else 0)

if __name__ == '__main__':
    main()
