#!/usr/bin/env python3
"""Minimal RCON client (Source RCON protocol). Usage: rcon.py HOST PORT PASSWORD_ENV_VAR_NAME COMMAND..."""
import os, socket, struct, sys

def _pkt(req_id, ptype, body: str) -> bytes:
    data = struct.pack('<ii', req_id, ptype) + body.encode('utf-8') + b'\x00\x00'
    return struct.pack('<i', len(data)) + data

def _recv(sock):
    raw = b''
    while len(raw) < 4:
        chunk = sock.recv(4 - len(raw))
        if not chunk:
            raise RuntimeError('RCON connection closed')
        raw += chunk
    (length,) = struct.unpack('<i', raw)
    buf = b''
    while len(buf) < length:
        chunk = sock.recv(length - len(buf))
        if not chunk:
            raise RuntimeError('RCON connection closed')
        buf += chunk
    req_id, ptype = struct.unpack('<ii', buf[:8])
    return req_id, ptype, buf[8:-2].decode('utf-8', 'replace')

def command(host, port, password, cmd):
    with socket.create_connection((host, port), timeout=20) as s:
        s.sendall(_pkt(1, 3, password))
        rid, _, _ = _recv(s)
        if rid == -1:
            raise RuntimeError('RCON auth failed')
        s.sendall(_pkt(2, 2, cmd))
        _, _, body = _recv(s)
        return body

if __name__ == '__main__':
    host, port, env_name = sys.argv[1], int(sys.argv[2]), sys.argv[3]
    pw = os.environ[env_name]
    for c in sys.argv[4:]:
        print(f'> {c}')
        print(command(host, port, pw, c))
