#!/usr/bin/env python3
"""Resolve the compile-scope dependency tree of an Android artifact from
Google Maven (dl.google.com) + Maven Central, downloading AARs/JARs.
Prints the resolved set; writes a manifest JSON for the build."""
import sys, os, re, json, urllib.request
import xml.etree.ElementTree as ET

GM = "https://dl.google.com/dl/android/maven2"
MC = "https://repo1.maven.org/maven2"
OUT = "/tmp/fcm-libs"
NS = {"m": "http://maven.apache.org/POM/4.0.0"}

def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": "missions-build/1.0"})
    with urllib.request.urlopen(req, timeout=60) as r:
        return r.read()

def gav_path(g, a, v, ext):
    return f"{g.replace('.', '/')}/{a}/{v}/{a}-{v}.{ext}"

def try_fetch(g, a, v, ext):
    for base in (GM, MC):
        try:
            return fetch(f"{base}/{gav_path(g, a, v, ext)}")
        except Exception:
            continue
    raise IOError(f"cannot fetch {g}:{a}:{v}.{ext}")

def parse_pom(data):
    root = ET.fromstring(data)
    def txt(path):
        el = root.find(path, NS)
        return el.text.strip() if el is not None and el.text else None
    parent = None
    pel = root.find("m:parent", NS)
    if pel is not None:
        def ptxt(p):
            e = pel.find(p, NS)
            return e.text.strip() if e is not None and e.text else None
        parent = (ptxt("m:groupId"), ptxt("m:artifactId"), ptxt("m:version"))
    props = {}
    pel = root.find("m:properties", NS)
    if pel is not None:
        for ch in pel:
            tag = ch.tag.split("}")[-1]
            props[tag] = (ch.text or "").strip()
    deps = []
    for d in root.findall("m:dependencies/m:dependency", NS):
        def dt(p):
            e = d.find(p, NS)
            return e.text.strip() if e is not None and e.text else None
        deps.append({
            "group": dt("m:groupId"), "artifact": dt("m:artifactId"),
            "version": dt("m:version"), "scope": dt("m:scope") or "compile",
            "type": dt("m:type") or "jar", "optional": dt("m:optional") == "true",
        })
    return {"parent": parent, "props": props, "deps": deps,
            "group": txt("m:groupId"), "artifact": txt("m:artifactId"),
            "version": txt("m:version")}

def resolve_props(s, props):
    if s is None:
        return None
    def sub(m):
        return props.get(m.group(1), m.group(0))
    prev = None
    while prev != s:
        prev = s
        s = re.sub(r"\$\{([^}]+)\}", sub, s)
    return s

resolved = {}   # (g,a) -> version
queue = []
seen_pom = set()

def add_dep(g, a, v, scope, optional, depth):
    if optional or scope in ("test", "provided"):
        return
    key = (g, a)
    if key in resolved:
        return
    resolved[key] = v
    queue.append((g, a, v, depth))

def walk_pom(g, a, v, depth):
    key = (g, a, v)
    if key in seen_pom:
        return
    seen_pom.add(key)
    data = try_fetch(g, a, v, "pom")
    pom = parse_pom(data)
    props = dict(pom["props"])
    # parent chain for properties + dependencyManagement
    chain = []
    p = pom["parent"]
    while p:
        pkey = (p[0], p[1], p[2])
        if pkey in seen_pom:
            break
        seen_pom.add(pkey)
        pdata = try_fetch(p[0], p[1], p[2], "pom")
        ppom = parse_pom(pdata)
        chain.append(ppom)
        for k, val in ppom["props"].items():
            props.setdefault(k, val)
        p = ppom["parent"]
    # dependencyManagement versions
    managed = {}
    for src in [pom] + chain:
        dm = None
        # find dependencyManagement in raw xml
        root = ET.fromstring(data if src is pom else try_fetch(
            src["group"], src["artifact"], src["version"], "pom"))
        for d in root.findall("m:dependencyManagement/m:dependencies/m:dependency", NS):
            def dt(pp):
                e = d.find(pp, NS)
                return e.text.strip() if e is not None and e.text else None
            managed[(dt("m:groupId"), dt("m:artifactId"))] = dt("m:version")
    for d in pom["deps"]:
        ver = d["version"] or managed.get((d["group"], d["artifact"]))
        ver = resolve_props(ver, props)
        if ver is None:
            print(f"WARN no version for {d['group']}:{d['artifact']} (from {g}:{a})", file=sys.stderr)
            continue
        add_dep(d["group"], d["artifact"], ver, d["scope"], d["optional"], depth + 1)

def main():
    g, a, v = sys.argv[1], sys.argv[2], sys.argv[3]
    resolved[(g, a)] = v
    queue.append((g, a, v, 0))
    i = 0
    while i < len(queue):
        gg, aa, vv, depth = queue[i]
        i += 1
        if depth > 6:
            continue
        try:
            walk_pom(gg, aa, vv, depth)
        except Exception as e:
            print(f"WARN pom {gg}:{aa}:{vv}: {e}", file=sys.stderr)
    os.makedirs(OUT, exist_ok=True)
    manifest = []
    for (gg, aa), vv in sorted(resolved.items()):
        # prefer AAR, fall back to JAR
        ext, data = None, None
        for cand in ("aar", "jar"):
            try:
                data = try_fetch(gg, aa, vv, cand)
                ext = cand
                break
            except Exception:
                continue
        if data is None:
            print(f"WARN no artifact for {gg}:{aa}:{vv}", file=sys.stderr)
            continue
        path = os.path.join(OUT, f"{aa}-{vv}.{ext}")
        with open(path, "wb") as f:
            f.write(data)
        manifest.append({"group": gg, "artifact": aa, "version": vv,
                         "ext": ext, "path": path, "bytes": len(data)})
        print(f"{gg}:{aa}:{vv} ({ext}, {len(data)} bytes)")
    with open(os.path.join(OUT, "manifest.json"), "w") as f:
        json.dump(manifest, f, indent=1)
    print(f"TOTAL {len(manifest)} artifacts")

if __name__ == "__main__":
    main()
