#!/usr/bin/env python3
"""Unpacks each bundle of <dir> into /opt/owly/<id> and asks the connector for its tools."""
import json, os, subprocess, sys, tarfile, time, threading
d = sys.argv[1]
m = json.load(open(os.path.join(d, "manifest.json")))
INIT = {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2024-11-05", "capabilities": {}, "clientInfo": {"name": "owlexai-test", "version": "1"}}}
bad = []
for cid, v in m.items():
    root = f"/opt/owly/{cid}"
    subprocess.run(["rm", "-rf", root]); os.makedirs(root)
    with tarfile.open(os.path.join(d, f"{cid}.tar.gz")) as t: t.extractall(root)
    cmd = v["command"].replace("/root/", os.path.expanduser("~") + "/")
    p = subprocess.Popen(["bash", "-c", cmd], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, cwd="/tmp")
    err = []; threading.Thread(target=lambda: [err.append(l) for l in p.stderr], daemon=True).start()
    p.stdin.write("\n".join(json.dumps(x) for x in [INIT, {"jsonrpc": "2.0", "method": "notifications/initialized"}, {"jsonrpc": "2.0", "id": 2, "method": "tools/list"}]) + "\n"); p.stdin.flush()
    t0 = time.time(); tools = None
    while time.time() - t0 < 60:
        line = p.stdout.readline()
        if not line: break
        try: msg = json.loads(line)
        except Exception: continue
        if msg.get("id") == 2: tools = msg.get("result", {}).get("tools"); break
    p.kill()
    ok = tools is not None
    if not ok: bad.append(cid)
    print(f'{"ok  " if ok else "FAIL"} {cid:22} {len(tools or []):3} tools {time.time() - t0:5.1f}s {"" if ok else "".join(err)[-300:]}', flush=True)
print("failed:", bad)
sys.exit(1 if bad else 0)
