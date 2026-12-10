"""Build a 5-level code index (project > package > class > method > variable) for the charge module.

【收编 2026-12-01】自 D:\work\CRM\dep-graph\code-explorer\build_index.py 原样拷贝
（解析逻辑未改），作为 vendor/reverse-pipeline/build_index.py 的 Java 源码解析器
（其原 PARSER 常量硬编码本项目外绝对路径，import 时即被 exec_module 加载，
收编后必须随工具集自包含）。本文件顶部常量 SRC/CALLS/OUT 仅为其独立 CLI 的遗留
默认值，run_pipeline.py -> build_index.build() 链路不使用（build() 每次覆盖 bi.SRC）。
@author niezhuangzhuang

Sources:
  - decompiled .java  -> class/method/field signatures, params, annotations, body excerpt
  - dep-graph calls.csv -> exact bytecode call edges (caller class/method -> callee class/method)

Output: index.json next to this script's target dir.
"""
import io
import json
import os
import re
import sys

SRC = r"D:\work\CRM\work\charge\src-decompiled"
BUSINESS_DIR = os.path.join(SRC, "webapp-classes")
CALLS = r"D:\work\CRM\dep-graph\calls-charge\calls.csv"
OUT = r"D:\work\CRM\dep-graph\code-explorer\index.json"

MODIFIERS = ("public", "protected", "private", "static", "final", "abstract",
             "synchronized", "native", "default", "transient", "volatile", "strictfp")
MOD_RE = r"(?:(?:%s)\s+)*" % "|".join(MODIFIERS)
TYPE_RE = r"[A-Za-z_$][\w$.<>\[\], ?]*"
CLASS_RE = re.compile(r"^\s*(?P<mod>%s)?(class|interface|enum|record)\s+(?P<name>\w+)" % MOD_RE)
METHOD_RE = re.compile(
    r"^\s+(?P<mod>%s)?(?P<ret>%s?)\s*(?P<name>[A-Za-z_$][\w$]*)\s*\((?P<params>[^)]*)\)"
    % (MOD_RE, TYPE_RE))
FIELD_RE = re.compile(r"^\s+(?P<mod>%s)?(?P<type>%s)\s+(?P<name>[A-Za-z_$][\w$]*)\s*(?:=|;)" % (MOD_RE, TYPE_RE))
CALL_RE = re.compile(r"(?:\.|^|\s)([A-Za-z_$][\w$]*)\s*\(")
ANNOT_RE = re.compile(r"^\s*@([\w.]+)")

JAVA_KEYWORDS = {"if", "for", "while", "switch", "catch", "return", "new", "throw",
                 "else", "do", "try", "synchronized", "instanceof", "assert"}


def fqn_from_path(path):
    rel = os.path.relpath(path, SRC).replace("\\", "/")
    parts = rel.split("/")
    # drop leading unit dir (lib/<jar>|libs/<jar>|webapp-classes)
    if parts[0] in ("lib", "libs"):
        parts = parts[2:]
    else:
        parts = parts[1:]
    if not parts:
        return None
    parts[-1] = parts[-1][:-5]
    return "/".join(parts)


def split_params(text):
    text = text.strip()
    if not text:
        return []
    out, depth, cur = [], 0, ""
    for ch in text:
        if ch in "<([":
            depth += 1
        elif ch in ">)]":
            depth -= 1
        if ch == "," and depth == 0:
            out.append(cur.strip())
            cur = ""
        else:
            cur += ch
    if cur.strip():
        out.append(cur.strip())
    params = []
    for p in out:
        p = re.sub(r"\bfinal\s+", "", p)
        p = p.replace("@NonNull ", "").replace("@Nullable ", "")
        bits = p.rsplit(" ", 1)
        if len(bits) == 2:
            params.append({"type": bits[0].strip(), "name": bits[1].strip()})
        else:
            params.append({"type": p, "name": ""})
    return params


def parse_file(path):
    with io.open(path, encoding="utf-8", errors="replace") as fh:
        lines = fh.read().splitlines()
    fqn = fqn_from_path(path)
    unit = os.path.relpath(path, SRC).replace("\\", "/").split("/")[0]
    if unit in ("lib", "libs"):
        unit = os.path.relpath(path, SRC).replace("\\", "/").split("/")[1]

    pkg = ""
    for line in lines[:80]:
        m = re.match(r"^\s*package\s+([\w.]+)\s*;", line)
        if m:
            pkg = m.group(1)
            break

    cls = {"fqn": fqn, "name": fqn.split("/")[-1], "pkg": pkg, "unit": unit,
           "kind": "class", "annotations": [], "extends": None, "implements": [],
           "fields": [], "methods": [], "startLine": 1, "endLine": len(lines),
           "source": os.path.relpath(path, SRC).replace("\\", "/")}

    depth = 0
    in_class = False
    pending_ann = []
    cur_method = None
    body_lines = []

    for i, line in enumerate(lines, 1):
        stripped = line.strip()

        if not in_class:
            am = ANNOT_RE.match(stripped)
            if am:
                pending_ann.append(am.group(1))
                continue
            cm = CLASS_RE.match(line)
            if cm:
                cls["kind"] = cm.group(2)
                cls["annotations"] = pending_ann
                pending_ann = []
                rest = line[cm.end():]
                # CFR puts `extends X` / `implements Y, Z` on following lines
                for extra in lines[i:i + 3]:
                    rest += " " + extra
                    if "{" in extra:
                        break
                em = re.search(r"\bextends\s+([\w$.<>]+)", rest)
                if em:
                    cls["extends"] = em.group(1)
                im = re.search(r"\bimplements\s+([^{]+)", rest)
                if im:
                    cls["implements"] = [x.strip() for x in im.group(1).split(",") if x.strip()]
                in_class = True
            continue

        # inside class body
        if cur_method is None:
            if depth == 1:
                am = ANNOT_RE.match(stripped)
                if am:
                    pending_ann.append(am.group(1))
                    continue
                mm = METHOD_RE.match(line)
                if mm and mm.group("name") not in JAVA_KEYWORDS and "=" not in line.split("(")[0]:
                    params = split_params(mm.group("params"))
                    cur_method = {
                        "name": mm.group("name"),
                        "returns": (mm.group("ret") or "").strip() or "void",
                        "params": params,
                        "annotations": pending_ann,
                        "modifiers": (mm.group("mod") or "").split(),
                        "startLine": i,
                        "body": [],
                    }
                    pending_ann = []
                    body_lines = []
                    depth += line.count("{") - line.count("}")
                    if depth == 1 and line.rstrip().endswith(";"):
                        cur_method["endLine"] = i
                        cur_method["body"] = []
                        cls["methods"].append(cur_method)
                        cur_method = None
                    continue
                fm = FIELD_RE.match(line)
                if fm and fm.group("name") not in JAVA_KEYWORDS and "(" not in line:
                    cls["fields"].append({
                        "type": fm.group("type").strip(),
                        "name": fm.group("name"),
                        "modifiers": (fm.group("mod") or "").split(),
                        "annotations": pending_ann,
                    })
                    pending_ann = []
                    continue
                if stripped and not stripped.startswith("//"):
                    pending_ann = [] if ";" in stripped or "{" in stripped else pending_ann

        if cur_method is not None:
            body_lines.append(line)
            prev = depth
            depth += line.count("{") - line.count("}")
            if depth == 1 and prev > 1:
                cur_method["endLine"] = i
                cur_method["body"] = body_lines[:80]
                cls["methods"].append(cur_method)
                cur_method = None
                body_lines = []
            continue

        depth += line.count("{") - line.count("}")

    return cls


def main():
    files = []
    for root, _dirs, names in os.walk(BUSINESS_DIR):
        for n in names:
            if n.endswith(".java"):
                files.append(os.path.join(root, n))
    business = [parse_file(f) for f in sorted(files)]
    business_by_fqn = {c["fqn"]: c for c in business}

    # path index for lazily loading external classes
    path_index = {}
    for root, _dirs, names in os.walk(SRC):
        for n in names:
            if n.endswith(".java"):
                p = os.path.join(root, n)
                path_index[fqn_from_path(p)] = p

    edges = []
    seen = set()
    with io.open(CALLS, encoding="utf-8") as fh:
        next(fh, None)
        for line in fh:
            parts = line.rstrip("\n").split(",")
            if len(parts) != 5:
                continue
            caller_cls, caller_m, owner_cls, target_m, count = parts
            if caller_cls not in business_by_fqn and owner_cls not in business_by_fqn:
                continue
            key = (caller_cls, caller_m, owner_cls, target_m)
            if key in seen:
                continue
            seen.add(key)
            edges.append({"from": caller_cls + "#" + caller_m,
                          "to": owner_cls + "#" + target_m,
                          "count": int(count)})

    external_fqns = sorted({e["to"].split("#")[0] for e in edges if e["to"].split("#")[0] not in business_by_fqn})
    externals = {}
    for fqn in external_fqns:
        p = path_index.get(fqn)
        if not p:
            continue
        try:
            externals[fqn] = parse_file(p)
            externals[fqn]["external"] = True
        except Exception as exc:  # noqa: BLE001
            print("SKIP %s: %s" % (fqn, exc))

    all_classes = dict(externals)
    all_classes.update(business_by_fqn)

    # resolve + pull in parent classes so inherited methods are indexed too
    def resolve(ref, pkg):
        if not ref:
            return None
        ref = ref.replace(".", "/")
        if ref in path_index:
            return ref
        cand = (pkg + "/" + ref) if pkg else ref
        if cand in path_index:
            return cand
        tail = "/" + ref
        hits = [k for k in path_index if k.endswith(tail)]
        return hits[0] if len(hits) == 1 else None

    for _round in range(4):
        added = 0
        for fqn, c in list(all_classes.items()):
            parent = resolve(c.get("extends"), c["pkg"])
            c["extendsResolved"] = parent
            if parent and parent not in all_classes:
                try:
                    pc = parse_file(path_index[parent])
                    is_biz = os.path.abspath(path_index[parent]).startswith(os.path.abspath(BUSINESS_DIR))
                    pc["external"] = not is_biz
                    if is_biz:
                        business_by_fqn[parent] = pc
                    all_classes[parent] = pc
                    added += 1
                except Exception:  # noqa: BLE001
                    pass
        if not added:
            break

    index = {
        "project": "charge",
        "source": "work/charge/src-decompiled",
        "classes": all_classes,
        "business": sorted(business_by_fqn),
        "edges": edges,
    }
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    io.open(OUT, "w", encoding="utf-8").write(json.dumps(index, ensure_ascii=False))
    n_methods = sum(len(c["methods"]) for c in all_classes.values())
    n_params = sum(len(m["params"]) for c in all_classes.values() for m in c["methods"])
    print("classes=%d (business=%d, external=%d) methods=%d params=%d edges=%d size=%.1fMB" % (
        len(all_classes), len(business), len(externals), n_methods, n_params, len(edges),
        os.path.getsize(OUT) / 1048576.0))


if __name__ == "__main__":
    sys.exit(main())
