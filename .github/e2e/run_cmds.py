#!/usr/bin/env python3
"""Run every line of FILE as a server command over one RCON connection. Usage: run_cmds.py HOST PORT PW_ENV FILE"""
import os, socket, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rcon

def main():
    host, port, env_name, path = sys.argv[1], int(sys.argv[2]), sys.argv[3], sys.argv[4]
    pw = os.environ[env_name]
    cmds = [l.strip() for l in open(path, encoding='utf-8') if l.strip()]
    with socket.create_connection((host, port), timeout=60) as s:
        s.sendall(rcon._pkt(1, 3, pw))
        rid, _, _ = rcon._recv(s)
        if rid == -1:
            raise SystemExit('RCON auth failed')
        for i, c in enumerate(cmds):
            s.sendall(rcon._pkt(i + 2, 2, c))
            _, _, body = rcon._recv(s)
    print(f'ran {len(cmds)} commands')

if __name__ == '__main__':
    main()
