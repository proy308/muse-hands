#!/usr/bin/env python3
"""Fetch the Firebase Messaging SDK dependency set (AARs/JARs) from
Google Maven / Maven Central and extract AAR contents for the
hand-rolled aapt2/javac/d8 build (no Gradle in this project).

Usage: python3 tools/fetch_firebase.py
Output: tools/firebase-sdk/dist/<files>, tools/firebase-sdk/libs/
(classes.jar per AAR plus plain JARs), tools/firebase-sdk/res/
(compiled-res inputs are produced by build.sh from AAR res dirs
copied to tools/firebase-sdk/aar-res/<artifact>/), and
tools/firebase-sdk/manifests/<artifact>.xml for manual manifest
merge reference. Idempotent: existing files are kept.
"""
import pathlib, re, sys, urllib.request, zipfile
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[1]
OUT = ROOT / "tools" / "firebase-sdk"
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
REPOS = ["https://dl.google.com/dl/android/maven2",
         "https://repo1.maven.org/maven2"]

def url_for(g, a, v, fname):
    return [f"{r}/{g.replace('.', '/')}/{a}/{v}/{fname}" for r in REPOS]

def fetch_first(urls, dest):
    if dest.exists() and dest.stat().st_size > 0:
        return True
    last = None
    for u in urls:
        try:
            req = urllib.request.Request(u, headers={"User-Agent": "fetch-firebase/1"})
            with urllib.request.urlopen(req, timeout=60) as resp:
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(resp.read())
            return True
        except Exception as e:  # noqa: BLE001
            last = e
    print(f"FAIL {dest.name}: {last}")
    return False

_pom_cache = {}
def load_pom(g, a, v):
    key = (g, a, v)
    if key in _pom_cache:
        return _pom_cache[key]
    dest = OUT / "poms" / f"{g}-{a}-{v}.pom"
    if not fetch_first(url_for(g, a, v, f"{a}-{v}.pom"), dest):
        _pom_cache[key] = None
        return None
    tree = ET.parse(dest)
    _pom_cache[key] = tree.getroot()
    return _pom_cache[key]

def text(el, tag):
    c = el.find(f"m:{tag}", NS)
    return c.text.strip() if c is not None and c.text else None

def parent_gav(root):
    p = root.find("m:parent", NS)
    if p is None:
        return None
    return (text(p, "groupId"), text(p, "artifactId"), text(p, "version"))

def collect_props(root, props=None, depth=0):
    props = dict(props or {})
    if depth > 6:
        return props
    pg = parent_gav(root)
    if pg and all(pg):
        proot = load_pom(*pg)
        if proot is not None:
            props = collect_props(proot, props, depth + 1)
    pr = root.find("m:properties", NS)
    if pr is not None:
        for child in pr:
            tag = child.tag.split("}")[-1]
            props.setdefault(tag, (child.text or "").strip())
    props.setdefault("project.version", text(root, "version") or (parent_gav(root) or ("", "", ""))[2])
    props.setdefault("project.groupId", text(root, "groupId") or (parent_gav(root) or ("", "", ""))[0])
    return props

def subst(value, props):
    if value is None:
        return None
    def rep(m):
        return props.get(m.group(1), m.group(0))
    prev = None
    while prev != value:
        prev = value
        value = re.sub(r"\$\{([^}]+)\}", rep, value)
    return value

def dep_mgmt(root, props, depth=0):
    out = {}
    if depth > 6:
        return out
    pg = parent_gav(root)
    if pg and all(pg):
        proot = load_pom(*pg)
        if proot is not None:
            out.update(dep_mgmt(proot, props, depth + 1))
    dm = root.find("m:dependencyManagement/m:dependencies", NS)
    if dm is not None:
        for d in dm.findall("m:dependency", NS):
            g, a = subst(text(d, "groupId"), props), subst(text(d, "artifactId"), props)
            v = subst(text(d, "version"), props)
            if g and a and v:
                out[(g, a)] = v
    return out

def clean_version(v):
    if v is None:
        return None
    v = v.strip()
    if v.startswith("[") or v.startswith("("):
        parts = [p.strip() for p in v.strip("[]()").split(",") if p.strip()]
        return parts[-1] if parts else None
    return v

def resolve(roots):
    seen = {}
    queue = list(roots)
    while queue:
        g, a, v = queue.pop(0)
        v = clean_version(v)
        if not v or (g, a) in seen:
            continue
        root = load_pom(g, a, v)
        if root is None:
            print(f"WARN no POM for {g}:{a}:{v}")
            continue
        seen[(g, a)] = v
        props = collect_props(root)
        mgmt = dep_mgmt(root, props)
        deps = root.find("m:dependencies", NS)
        if deps is None:
            continue
        for d in deps.findall("m:dependency", NS):
            scope = text(d, "scope") or "compile"
            if scope in ("test", "provided", "system", "import"):
                continue
            if text(d, "optional") == "true":
                continue
            dg, da = subst(text(d, "groupId"), props), subst(text(d, "artifactId"), props)
            dv = subst(text(d, "version"), props) or mgmt.get((dg, da))
            if dg and da and dv:
                queue.append((dg, da, dv))
    return seen

def main():
    roots = [("com.google.firebase", "firebase-messaging", "24.1.0")]
    resolved = resolve(roots)
    print(f"resolved {len(resolved)} artifacts")
    dist = OUT / "dist"
    libs = OUT / "libs"
    aar_res = OUT / "aar-res"
    manifests = OUT / "manifests"
    for d in (dist, libs, aar_res, manifests):
        d.mkdir(parents=True, exist_ok=True)
    failures = []
    for (g, a), v in sorted(resolved.items()):
        # Prefer AAR when published; fall back to JAR.
        got = None
        for ext in ("aar", "jar"):
            dest = dist / f"{a}-{v}.{ext}"
            if fetch_first(url_for(g, a, v, f"{a}-{v}.{ext}"), dest):
                got = dest
                break
        if got is None:
            failures.append(f"{g}:{a}:{v}")
            continue
        if got.suffix == ".jar":
            target = libs / got.name
            if not target.exists():
                target.write_bytes(got.read_bytes())
        else:
            with zipfile.ZipFile(got) as z:
                names = z.namelist()
                if "classes.jar" in names:
                    target = libs / f"{a}-{v}-classes.jar"
                    if not target.exists():
                        target.write_bytes(z.read("classes.jar"))
                if "AndroidManifest.xml" in names:
                    (manifests / f"{a}-{v}.xml").write_bytes(z.read("AndroidManifest.xml"))
                res_files = [n for n in names if n.startswith("res/") and not n.endswith("/")]
                if res_files:
                    rdir = aar_res / f"{a}-{v}"
                    for n in res_files:
                        p = rdir / n[len("res/"):]
                        if not p.exists():
                            p.parent.mkdir(parents=True, exist_ok=True)
                            p.write_bytes(z.read(n))
        print(f"ok {g}:{a}:{v} ({got.suffix})")
    if failures:
        print("FAILURES:", failures)
        sys.exit(1)
    print("done")

if __name__ == "__main__":
    main()
