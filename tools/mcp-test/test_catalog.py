#!/usr/bin/env python3
"""Starts each local connector of the catalog and asks it for its tools (initialize + tools/list).

Usage: test_catalog.py <McpCatalog.kt> [ids...]   Prints one line per connector and writes results.json.
Keys are given as dummy values, so a connector that needs one is only checked to start.
"""
import json, os, re, subprocess, sys, threading, time, concurrent.futures as cf

src = open(sys.argv[1]).read()
FROZEN = re.search(r'FROZEN_AT = "([^"]+)"', src).group(1)
only = set(sys.argv[2:])
entries = []
for m in re.finditer(r'\n\s+(node|uv)\("([^"]+)",[^\n]*\n(?:\s*//[^\n]*\n)*\s*"((?:npx|uvx|sh) [^"]*(?:"\s*\+\s*"[^"]*)*)"', src):
    kind, cid, cmd = m.group(1), m.group(2), m.group(3)
    cmd = re.sub(r'"\s*\+\s*"', '', cmd).replace("\\$", "$")
    block = src[m.start():src.find('\n        ', m.end() + 1) if False else m.end() + 800]
    nxt = re.search(r'\n\s+(?:node|uv|remote)\("', src[m.end():])
    body = src[m.start(): m.end() + (nxt.start() if nxt else 0)]
    envs = re.findall(r'key\("([A-Z0-9_]+)"', body)
    required = [e for e in envs if not re.search(r'key\("%s"[^)]*required = false' % e, body)]
    entries.append(dict(id=cid, kind=kind, cmd=cmd, keys=envs, needs_key=bool(required)))
# Remote connectors that need no key: their address answers initialize and tools/list.
for chunk in re.split(r'\n(?=        (?:remote|node|uv)\(")', src):
    m = re.match(r'\s*remote\("([^"]+)",.*?"(https://[^"]+)"', chunk, re.S)
    if not m: continue
    needs = "fields" in chunk and "required = false" not in chunk
    entries.append(dict(id=m.group(1), kind="remote", cmd=m.group(2), keys=[], needs_key=needs))
if only: entries = [e for e in entries if e["id"] in only]

import urllib.request
def post(url, body, session=None):
    req = urllib.request.Request(url, data=json.dumps(body).encode(), method="POST", headers={
        "Content-Type": "application/json", "Accept": "application/json, text/event-stream", "User-Agent": "owlexai-test",
        **({"Mcp-Session-Id": session} if session else {})})
    with urllib.request.urlopen(req, timeout=30) as r:
        sid = r.headers.get("Mcp-Session-Id") or session
        text = r.read().decode(errors="replace")
    if not text.strip(): return None, sid
    if text.lstrip().startswith("{"): return json.loads(text), sid
    for line in text.splitlines():
        if line.startswith("data:"):
            try:
                msg = json.loads(line[5:].strip())
                if "id" in msg: return msg, sid
            except Exception: pass
    return None, sid

def test_remote(e):
    t0 = time.time()
    try:
        init, sid = post(e["cmd"], INIT)
        if not init or "result" not in init: raise RuntimeError("no initialize result: %s" % (init,))
        try: post(e["cmd"], {"jsonrpc": "2.0", "method": "notifications/initialized"}, sid)
        except Exception: pass
        tl, _ = post(e["cmd"], {"jsonrpc": "2.0", "id": 2, "method": "tools/list"}, sid)
        tools = (tl or {}).get("result", {}).get("tools")
        return dict(e, status="ok" if tools is not None else "init-only", tools=len(tools or []), seconds=round(time.time() - t0, 1), reason="")
    except Exception as ex:
        return dict(e, status="fail", tools=0, seconds=round(time.time() - t0, 1), reason=str(ex)[:200])

INIT = {"jsonrpc": "2.0", "id": 1, "method": "initialize",
        "params": {"protocolVersion": "2024-11-05", "capabilities": {}, "clientInfo": {"name": "owlexai-test", "version": "1"}}}

def test(e, timeout=240):
    if e["kind"] == "remote": return test_remote(e)
    env = dict(os.environ, UV_PYTHON="3.12", UV_LINK_MODE="copy", npm_config_yes="true", UV_EXCLUDE_NEWER=FROZEN, npm_config_before=FROZEN, npm_config_cache="/tmp/owly-npm-test")
    for k in e["keys"]: env[k] = "test-key-0000"
    t0 = time.time()
    # The phone runs them as root; here /root may not be writable.
    p = subprocess.Popen(["bash", "-lc", e["cmd"].replace("/root/", os.path.expanduser("~") + "/")], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=env, cwd="/tmp", text=True)
    err = []
    threading.Thread(target=lambda: [err.append(l) for l in p.stderr], daemon=True).start()
    out = {}
    def reader():
        for line in p.stdout:
            try: msg = json.loads(line)
            except Exception: continue
            if "id" in msg: out[msg["id"]] = msg
    threading.Thread(target=reader, daemon=True).start()
    try:
        p.stdin.write(json.dumps(INIT) + "\n"); p.stdin.flush()
        while 1 not in out and time.time() - t0 < timeout and p.poll() is None: time.sleep(0.2)
        if 1 in out:
            p.stdin.write(json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}) + "\n")
            p.stdin.write(json.dumps({"jsonrpc": "2.0", "id": 2, "method": "tools/list"}) + "\n"); p.stdin.flush()
            t1 = time.time()
            while 2 not in out and time.time() - t1 < 60 and p.poll() is None: time.sleep(0.2)
    except Exception as ex:
        err.append(str(ex))
    finally:
        p.kill()
    secs = round(time.time() - t0, 1)
    tools = out.get(2, {}).get("result", {}).get("tools")
    if tools is not None: status = "ok"
    elif 1 in out: status = "init-only"
    else: status = "fail"
    reason = next((l.strip() for l in reversed(err) if re.search(r"error|Error|not found|ERR", l)), (err[-1].strip() if err else ""))[:200]
    return dict(e, status=status, tools=len(tools or []), seconds=secs, reason="" if status == "ok" else reason)

results = []
with cf.ThreadPoolExecutor(int(os.environ.get("JOBS", "6"))) as pool:
    for r in pool.map(test, entries):
        results.append(r)
        print(f'{r["status"]:9} {r["id"]:22} {r["tools"]:3} tools {r["seconds"]:6}s {"key" if r["needs_key"] else "   "} {r["reason"]}', flush=True)
json.dump(results, open("results.json", "w"), indent=1)
bad = [r["id"] for r in results if r["status"] != "ok" and not r["needs_key"]]
print("\nok:", sum(r["status"] == "ok" for r in results), "of", len(results), "· free ones failing:", bad)
