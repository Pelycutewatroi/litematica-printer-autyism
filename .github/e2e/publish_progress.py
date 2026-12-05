#!/usr/bin/env python3
"""Read text from stdin and store it as progress.txt on branch e2e-live (live status for the CI operator)."""
import base64, json, os, sys, urllib.error, urllib.request

TOKEN = os.environ['GH_TOKEN']
REPO = os.environ['GITHUB_REPOSITORY']

def api(method, path, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(f'https://api.github.com{path}', method=method, data=data,
                                 headers={'Authorization': f'Bearer {TOKEN}', 'Accept': 'application/vnd.github+json'})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read() or b'{}')
    except urllib.error.HTTPError as e:
        return {'error': e.code}

text = sys.stdin.read()[-60000:]
path = f'/repos/{REPO}/contents/progress.txt'
cur = api('GET', f'{path}?ref=e2e-live')
body = {'message': 'e2e live progress', 'branch': 'e2e-live',
        'content': base64.b64encode(text.encode()).decode()}
if 'sha' in cur:
    body['sha'] = cur['sha']
res = api('PUT', path, body)
print('published' if 'content' in res else f'publish failed: {res}')
