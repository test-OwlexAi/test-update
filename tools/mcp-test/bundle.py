#!/usr/bin/env python3
"""Builds a ready bundle of each local connector, so the phone downloads one file and runs it.

Usage: bundle.py <McpCatalog.kt> <out dir> [ids...]
Node connectors: npm install of the pinned package (as on FROZEN_AT) under node_modules.
Python connectors: the pinned package and all it needs, as wheels for CPython 3.12 on
aarch64 Linux, in a folder put on PYTHONPATH (run with the Linux's own python3, 3.12).
Writes <id>.tar.gz for each, and manifest.json: {id: {"command", "sha256", "bytes"}}.
The command runs from /opt/owly/<id> in the Linux.
"""
import hashlib, json, os, re, shlex, shutil, subprocess, sys, tarfile, glob, configparser

src = open(sys.argv[1]).read()
out = os.path.abspath(sys.argv[2]); os.makedirs(out, exist_ok=True)
only = set(sys.argv[3:])
FROZEN = re.search(r'FROZEN_AT = "([^"]+)"', src).group(1)
ARCH = os.environ.get("BUNDLE_ARCH", "aarch64")

entries = []
for m in re.finditer(r'\n\s+(node|uv)\("([^"]+)",[^\n]*\n(?:\s*//[^\n]*\n)*\s*"((?:npx|uvx) [^"]*)"', src):
    entries.append((m.group(1), m.group(2), m.group(3).replace("\\$", "$")))
if only: entries = [e for e in entries if e[1] in only]

def run(cmd, **kw):
    print("+", " ".join(cmd), flush=True)
    subprocess.run(cmd, check=True, **kw)

def node_bundle(cid, cmd, root):
    words = shlex.split(cmd)[1:]
    words = [w for w in words if w != "-y"]
    spec, args = words[0], words[1:]
    name = spec.rsplit("@", 1)[0] if spec.count("@") > (1 if spec.startswith("@") else 0) else spec
    os.makedirs(root, exist_ok=True)
    open(os.path.join(root, "package.json"), "w").write("{}")
    run(["npm", "install", "--prefix", root, "--omit=dev", "--no-audit", "--no-fund", "--before", FROZEN, spec])
    pkg = json.load(open(os.path.join(root, "node_modules", name, "package.json")))
    bins = pkg.get("bin")
    main = bins if isinstance(bins, str) else (bins.get(name.split("/")[-1]) or next(iter(bins.values())))
    return " ".join(["node", shlex.quote(f"/opt/owly/{cid}/node_modules/{name}/{main}")] + [shlex.quote(a) for a in args])

def uv_bundle(cid, cmd, root):
    words = shlex.split(cmd)[1:]
    withs, frm, pre = [], None, False
    while words and words[0].startswith("--"):
        w = words.pop(0)
        if w == "--with": withs.append(words.pop(0))
        elif w == "--from": frm = words.pop(0)
        elif w.startswith("--prerelease"): pre = True
    spec = words.pop(0)
    args = words
    pkg = frm or spec
    script = spec.split("==")[0] if frm else re.split(r"[=<>\[]", spec)[0]
    site = os.path.join(root, "site")
    reqs = [pkg] + withs
    cmd_ = ["uv", "pip", "install", "--target", site, "--python-version", "3.12", "--python-platform", f"{ARCH}-manylinux_2_28",
            "--exclude-newer", FROZEN, "--only-binary", ":all:", "--no-cache"] + (["--prerelease=allow"] if pre else []) + reqs
    try:
        run(cmd_)
    except subprocess.CalledProcessError:
        # Some packages have no wheel: then built from source (pure Python ones build anywhere).
        cmd_.remove("--only-binary"); cmd_.remove(":all:")
        run(cmd_)
    # The console script's entry point, from the installed package's own metadata.
    target = None
    for ep in glob.glob(os.path.join(site, "*.dist-info", "entry_points.txt")):
        cp = configparser.ConfigParser(); cp.optionxform = str; cp.read(ep)
        if cp.has_section("console_scripts") and cp.has_option("console_scripts", script):
            target = cp.get("console_scripts", script); break
    if not target: raise SystemExit(f"{cid}: no console script {script}")
    mod, _, fn = target.partition(":")
    fn = fn.strip() or "main"
    shutil.rmtree(os.path.join(site, "bin"), ignore_errors=True)
    code = f"import sys; sys.argv[0] = {script!r}; from {mod.strip()} import {fn.split('.')[0]} as _m; sys.exit({('_m.' + '.'.join(fn.split('.')[1:])) if '.' in fn else '_m'}())"
    return " ".join(["env", f"PYTHONPATH=/opt/owly/{cid}/site", "PYTHONNOUSERSITE=1", "python3", "-c", shlex.quote(code)] + [shlex.quote(a) for a in args])

manifest = {}
failed = []
for kind, cid, cmd in entries:
    root = os.path.join(out, "work", cid)
    shutil.rmtree(root, ignore_errors=True)
    try:
        command = node_bundle(cid, cmd, root) if kind == "node" else uv_bundle(cid, cmd, root)
    except Exception as e:
        print(f"!! {cid}: {e}", flush=True); failed.append(cid); continue
    archive = os.path.join(out, f"{cid}.tar.gz")
    with tarfile.open(archive, "w:gz") as t:
        for name in sorted(os.listdir(root)): t.add(os.path.join(root, name), arcname=name)
    data = open(archive, "rb").read()
    manifest[cid] = {"command": command, "sha256": hashlib.sha256(data).hexdigest(), "bytes": len(data), "catalog": cmd, "frozen": FROZEN}
    print(f"== {cid}: {len(data) // 1024} KB · {command[:160]}", flush=True)
json.dump(manifest, open(os.path.join(out, "manifest.json"), "w"), indent=1)
print("bundled:", len(manifest), "failed:", failed)
sys.exit(1 if failed else 0)
