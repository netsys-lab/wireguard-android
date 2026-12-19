#!/usr/bin/env python3
"""Rebuild the cross-layer graph: graphify-out/merged-graph.json.

Local only: no LLM calls. Run from anywhere:
  python scripts/graphify_refresh.py                  rebuild now
  python scripts/graphify_refresh.py --background     rebuild detached, log to graphify-out/refresh.log
  python scripts/graphify_refresh.py --install-hooks  rebuild after every commit, checkout, merge
                                                      and rebase, here and in wireguard-go

Needed because graphify (0.9.x):
  * does not follow a junction/symlink that leaves the repo, so a linked
    wireguard-go checkout is missing from graphify-out/graph.json;
  * does not understand JNI or cgo, so it adds no edges across the bridge.

Edges added here are matched by name, not by a parser, and are marked
confidence=INFERRED, _origin=jni_bridge:
  GoBackend.wgX (Java) -> Java_..._GoBackend_wgX (C) -> wgX (Go) -> Go core
"""
import json
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "graphify-out"
MERGED = OUT / "merged-graph.json"
BRIDGE = "tunnel/tools/libwg-go/"
CORE = BRIDGE + "wireguard-go/"
JNI_C = BRIDGE + "jni.c"
CORE_MODULE = "golang.zx2c4.com/wireguard/"
# Not built for Android; skip when a function has one definition per platform.
OTHER_OS = re.compile(r"_(windows|darwin|freebsd|openbsd|wasm|plan9|test)\.go$")


def graphify(*args):
    # GUI git clients may run hooks without ~/.local/bin on PATH.
    exe = shutil.which("graphify") or shutil.which("graphify", path=Path.home() / ".local/bin")
    if not exe:
        raise SystemExit("graphify not found; install it with: uv tool install graphifyy")
    subprocess.run([exe, *map(str, args)], cwd=ROOT, check=True)


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def src(node):
    return (node.get("source_file") or "").replace("\\", "/")


def build():
    # Own output folder: graphify's git hooks may be writing graph.json right now.
    app_out = OUT / "app"
    app_graph = app_out / "graphify-out" / "graph.json"
    graphify("extract", ".", "--code-only", "--out", app_out)
    app = load(app_graph)
    if any(src(n).startswith(CORE) for n in app["nodes"]):
        return app  # ordinary submodule checkout: the core is already in
    core_out = OUT / "wireguard-go"
    graphify("extract", (ROOT / CORE).resolve(), "--code-only", "--out", core_out)
    raw = app_out / "merged-raw.json"
    graphify("merge-graphs", app_graph,
             core_out / "graphify-out" / "graph.json", "--out", raw)
    graph = load(raw)
    # Make core paths openable from this repo's root.
    for item in graph["nodes"] + graph["links"]:
        owner = item.get("id") or item["source"]
        if owner.startswith("wireguard-go::") and src(item):
            item["source_file"] = CORE + src(item)
    return graph


def function_bodies(text, header):
    """Yield (name, first line number, body) for top-level functions."""
    for m in re.finditer(header, text, re.M):
        end = text.find("\n}", m.end())
        yield m["name"], text.count("\n", 0, m.start()) + 1, m.start(), text[m.start():end]


def link_bridge(graph):
    by_place = {}
    for n in graph["nodes"]:
        if n.get("_callable"):
            by_place.setdefault((src(n), n["label"]), n["id"])
    core = {}
    for (path, label), node_id in by_place.items():
        if path.startswith(CORE) and not OTHER_OS.search(path):
            package = path[len(CORE):].rpartition("/")[0]
            core.setdefault((package, label), []).append(node_id)

    counts = dict.fromkeys(("java->c", "c->go", "go->core"), 0)
    seen, problems = set(), []

    def add(kind, source, target, path, line):
        if (source, target) in seen:
            return
        seen.add((source, target))
        counts[kind] += 1
        graph["links"].append({
            "relation": "calls", "context": "call", "_origin": "jni_bridge",
            "confidence": "INFERRED", "confidence_score": 0.95, "weight": 1.0,
            "source_file": path, "source_location": f"L{line}",
            "source": source, "target": target})

    # Java native -> C, and C -> exported Go function
    jni = (ROOT / JNI_C).read_text(encoding="utf-8")
    go_files = [p for p in sorted((ROOT / BRIDGE).glob("*.go"))
                if not p.name.endswith("_test.go")]
    exported = {name: BRIDGE + p.name for p in go_files
                for name in re.findall(r"^//export (\w+)", p.read_text(encoding="utf-8"), re.M)}
    header = r"^JNIEXPORT\s+\w+\s+JNICALL\s+(?P<name>Java_\w+)\("
    for name, line, _, body in function_bodies(jni, header):
        c_id = by_place.get((JNI_C, name + "()"))
        *package, cls, method = name[len("Java_"):].split("_")
        java_path = f"tunnel/src/main/java/{'/'.join(package)}/{cls}.java"
        java_id = by_place.get((java_path, f".{method}()"))
        if c_id and java_id:
            add("java->c", java_id, c_id, JNI_C, line)
        else:
            problems.append(f"no Java/C pair for {name}")
        called = [c for c in re.findall(r"\b(\w+)\(", body) if c in exported]
        for callee in called:
            go_id = by_place.get((exported[callee], callee + "()"))
            if c_id and go_id:
                add("c->go", c_id, go_id, JNI_C, line)
        if not called:
            problems.append(f"{name} calls no exported Go function")

    # Go bridge -> Go core: pkg.Func(...), and methods on a *device.Device
    for p in go_files:
        path, text = BRIDGE + p.name, p.read_text(encoding="utf-8")
        imports = {alias or pkg.rpartition("/")[2]: pkg for alias, pkg in
                   re.findall(r'^\s*(\w+)?\s*"%s([\w/]+)"' % re.escape(CORE_MODULE), text, re.M)}
        header = r"^func (?:\([^)]*\) )?(?P<name>\w+)\("
        for name, _, start, body in function_bodies(text, header):
            caller = by_place.get((path, name + "()")) or by_place.get((path, f".{name}()"))
            if not caller:
                continue
            for m in re.finditer(r"\b(\w+)\.(\w+)\(", body):
                qualifier, func = m.groups()
                targets = core.get((imports.get(qualifier), func + "()"), [])
                if not targets and qualifier == "device":
                    targets = core.get(("device", f".{func}()"), [])
                line = text.count("\n", 0, start + m.start()) + 1
                if len(targets) == 1:
                    add("go->core", caller, targets[0], path, line)
                elif targets:
                    problems.append(f"{path}:{line} {qualifier}.{func} is ambiguous, not linked")
                elif qualifier == "device" or qualifier in imports:
                    problems.append(f"{path}:{line} {qualifier}.{func} not found in core")
    return counts, problems


def refresh():
    graph = build()
    counts, problems = link_bridge(graph)
    tmp = MERGED.with_suffix(".tmp")
    tmp.write_text(json.dumps(graph, ensure_ascii=False), encoding="utf-8")
    tmp.replace(MERGED)
    print(f"\n{MERGED}: {len(graph['nodes'])} nodes, {len(graph['links'])} edges")
    print("bridge edges:", ", ".join(f"{k} {v}" for k, v in counts.items()))
    for problem in problems:
        print("  note:", problem)
    if not all(counts.values()):
        raise SystemExit("bridge is not fully connected")


def try_lock(handle):
    """Take an exclusive lock that the OS drops if this process dies."""
    try:
        if os.name == "nt":
            import msvcrt
            msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        return True
    except OSError:
        return False


def refresh_when_free():
    """Run one refresh at a time; requests made meanwhile cause one more run."""
    OUT.mkdir(exist_ok=True)
    pending = OUT / ".refresh.pending"
    pending.touch()
    while pending.exists():
        with open(OUT / ".refresh.lock", "a") as handle:  # closing releases the lock
            handle.seek(0)
            if not try_lock(handle):
                print("A refresh is already running; it will pick up these changes.")
                return
            pending.unlink(missing_ok=True)
            refresh()


def start_background():
    OUT.mkdir(exist_ok=True)
    # Git sets GIT_DIR etc. for hooks; they would misdirect git calls in the child.
    env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
    options = {"start_new_session": True}
    if os.name == "nt":
        options = {"creationflags": subprocess.CREATE_NO_WINDOW
                   | subprocess.CREATE_NEW_PROCESS_GROUP}
    with open(OUT / "refresh.log", "a", encoding="utf-8") as log:
        subprocess.Popen([sys.executable, "-u", __file__], cwd=ROOT, env=env,
                         stdin=subprocess.DEVNULL, stdout=log, stderr=log, **options)


START, END = "# merged-graph-hook-start", "# merged-graph-hook-end"
HOOK = """{start}
# Installed by: scripts/graphify_refresh.py --install-hooks
(
[ "${{GRAPHIFY_SKIP_HOOK:-0}}" = "1" ] && exit 0
{guard}# The script is absent on branches that predate it.
[ -f "{script}" ] || exit 0
"{python}" "{script}" --background >/dev/null 2>&1
exit 0
)
{end}
"""
MID_REBASE = """_d=$(git rev-parse --git-dir)
[ -d "$_d/rebase-merge" ] && exit 0
[ -d "$_d/rebase-apply" ] && exit 0
"""
GUARDS = {
    "post-commit": MID_REBASE,
    "post-checkout": '[ "$3" = "1" ] || exit 0  # file checkout, not a branch\n' + MID_REBASE,
    "post-merge": "",
    "post-rewrite": '[ "$1" = "rebase" ] || exit 0\n',
}


def install_hooks():
    for repo in (ROOT, (ROOT / CORE).resolve()):
        found = subprocess.run(["git", "rev-parse", "--git-path", "hooks"], cwd=repo,
                               check=True, capture_output=True, text=True).stdout.strip()
        hooks = repo / found
        hooks.mkdir(parents=True, exist_ok=True)
        for name, guard in GUARDS.items():
            path = hooks / name
            old = path.read_text(encoding="utf-8") if path.exists() else "#!/bin/sh\n"
            old = re.sub(f"{START}.*?{END}\n", "", old, flags=re.S)
            block = HOOK.format(start=START, end=END, guard=guard,
                                script=Path(__file__).resolve().as_posix(),
                                python=Path(sys.executable).as_posix())
            path.write_text(old.rstrip("\n") + "\n" + block, encoding="utf-8", newline="\n")
            path.chmod(0o755)
            print("installed", path)


if __name__ == "__main__":
    if "--install-hooks" in sys.argv:
        install_hooks()
    elif "--background" in sys.argv:
        start_background()
    else:
        refresh_when_free()
