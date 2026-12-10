"""对 reverse-crm/src-decompiled 建索引：类 / 方法 / 包归属 / 结构依赖边。

依赖边来源（结构化、可解释）：
  1) import 到的类（编译期依赖）
  2) extends / implements
  3) 字段类型、方法参数与返回类型（同包优先解析，其次全局唯一同名）

产出 tools/index-all.json（复用 dep-graph 的 parse_file 解析器）。

build() 为可导入入口（run_pipeline.py import 复用；@author niezhuangzhuang
更新时间 2026-11-30 自 main() 原样抽取，索引/依赖边逻辑未改）；
main() 保持原 CLI 行为不变。
"""
import importlib.util, io, json, os, re, sys, time
from collections import Counter, defaultdict

ROOT = r'D:\work\CRM\reverse-crm'
SRC = os.path.join(ROOT, 'src-decompiled')
STATE = os.path.join(ROOT, 'tools', 'state.json')
OUT = os.path.join(ROOT, 'tools', 'index-all.json')
REPORT = os.path.join(ROOT, 'tools', 'index-report.json')
# 【改造 2026-12-01】解析器原代码（硬编码项目外绝对路径，问题：本文件在 import 时即被
# importlib.exec_module 立即加载下方 PARSER 指向的文件，vendor 收编后该路径不存在，
# run_pipeline.py import build_index 直接失败）：
#   PARSER = r'D:\work\CRM\dep-graph\code-explorer\build_index.py'
# 解析器为自包含纯标准库模块（parse_file 仅依赖可被覆盖的 SRC 全局变量，import 无副作用），
# 已随工具集收编为同目录 java_parser.py，改为相对本脚本自身定位。
# @author niezhuangzhuang
PARSER = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'java_parser.py')

IMPORT_RE = re.compile(r'^\s*import\s+(?:static\s+)?([\w.]+)\s*;', re.M)
SKIP_PREFIX = ('java.', 'javax.', 'sun.', 'jdk.', 'org.', 'com.fasterxml.',
               'com.google.', 'net.', 'io.', 'lombok.')

spec = importlib.util.spec_from_file_location('bi', PARSER)
bi = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bi)
bi.SRC = SRC


def units_to_packages():
    st = json.load(io.open(STATE, encoding='utf-8'))
    u2p = defaultdict(set)
    for v in st.values():
        if v.get('status') != 'done':
            continue
        for u in v.get('units', []):
            u2p[u].add(v['package'])
    return u2p, st


def build(src_dir, units, u2p, packages, project='crm-48-packages', source='src-decompiled'):
    """对 src_dir 下指定 units 建类索引与结构依赖边，返回 (index, stats)。

    @author niezhuangzhuang
    更新时间 2026-11-30：自 main() 原样抽取为可导入函数（索引/依赖边逻辑未改），
    供 run_pipeline.py import 复用；src_dir 可指向任意工作目录，
    解析前同步 bi.SRC 以保证 parse_file 的 unit/source 相对路径正确。
    """
    t0 = time.time()
    bi.SRC = src_dir
    classes = {}
    files = 0
    skipped = 0
    for u in units:
        base = os.path.join(src_dir, u)
        for dp, _dn, fs in os.walk(base):
            for f in fs:
                if not f.endswith('.java'):
                    continue
                p = os.path.join(dp, f)
                files += 1
                try:
                    c = bi.parse_file(p)
                except Exception:
                    skipped += 1
                    continue
                if not c or not c.get('fqn'):
                    skipped += 1
                    continue
                fqn = c['fqn']
                pkgs = sorted(u2p.get(u, []))
                c['unit'] = u
                c['mods'] = pkgs
                c['module'] = pkgs[0] if len(pkgs) == 1 else ('_shared' if pkgs else '_orphan')
                if fqn in classes:
                    prev = classes[fqn]
                    prev['mods'] = sorted(set(prev['mods']) | set(pkgs))
                    if prev['module'] == '_shared' or len(prev['mods']) > 1:
                        prev['module'] = '_shared'
                    continue
                classes[fqn] = c
        if files % 5000 < 60:
            print('  %-46s files=%d classes=%d %.0fs' % (u[:46], files, len(classes), time.time() - t0), flush=True)

    # ---- 解析辅助：simple name -> fqn ----
    by_pkg = defaultdict(dict)
    by_simple = defaultdict(list)
    for fqn, c in classes.items():
        by_pkg[c['pkg']][c['name']] = fqn
        by_simple[c['name']].append(fqn)

    def resolve(ref, pkg):
        if not ref:
            return None
        r = ref.split('<')[0].strip().rstrip('[]')
        if not r:
            return None
        dot = r.replace('.', '/')
        if dot in classes:
            return dot
        if pkg and (pkg + '/' + r) in classes:
            return pkg + '/' + r
        if pkg and r in by_pkg.get(pkg, {}):
            return by_pkg[pkg][r]
        hits = by_simple.get(r) or []
        return hits[0] if len(hits) == 1 else None

    # ---- 依赖边 ----
    edges = Counter()
    n_import_edges = 0
    for fqn, c in classes.items():
        pkg = c['pkg']
        refs = set()
        try:
            head = io.open(os.path.join(src_dir, c['source']), encoding='utf-8', errors='replace').read(120000)
        except Exception:
            head = ''
        for im in IMPORT_RE.findall(head):
            if im.startswith(SKIP_PREFIX):
                continue
            t = im.replace('.', '/')
            if t in classes:
                refs.add(t)
                n_import_edges += 1
        for ref in ([c.get('extends')] + list(c.get('implements') or [])):
            t = resolve(ref, pkg)
            if t:
                refs.add(t)
        for fl in c.get('fields') or []:
            t = resolve(fl.get('type'), pkg)
            if t:
                refs.add(t)
        for m in c.get('methods') or []:
            t = resolve(m.get('returnType'), pkg)
            if t:
                refs.add(t)
            for pa in m.get('params') or []:
                t = resolve(pa.get('type'), pkg)
                if t:
                    refs.add(t)
        refs.discard(fqn)
        for t in refs:
            edges[(fqn, t)] += 1

    # 瘦身：非业务类只保留方法数，不留方法明细；字段/注解细节丢弃（保留字段引用关系给业务类）
    bset = {f for f, c in classes.items()
            if c['pkg'].startswith('com.huawei.crm3ms')
            or c['pkg'].startswith('com.huawei.ngcrm.charge')
            or c['pkg'].startswith('com.huawei.ngcrm.workflowmgr')}
    business = sorted(bset)
    import re as _re
    _tok = _re.compile(r'[A-Za-z_$][\w$]*')
    for fqn, c in classes.items():
        c['mc'] = len(c.get('methods') or [])
        flds = c.get('fields') or []
        if flds and fqn in bset:
            names = {f['name'] for f in flds}
            use = {n: [] for n in names}
            try:
                lines = io.open(os.path.join(src_dir, c['source']), encoding='utf-8', errors='replace').read().splitlines()
            except Exception:
                lines = []
            for m in (c.get('methods') or []):
                sl, el = m.get('startLine'), m.get('endLine')
                if not sl or not el or el <= sl:
                    continue
                seg = '\n'.join(lines[sl - 1:el])
                for n in (set(_tok.findall(seg)) & names):
                    if m['name'] not in use[n]:
                        use[n].append(m['name'])
            c['fl'] = [[f['name'], f['type'], use.get(f['name'], [])[:80]] for f in flds][:80]
        c.pop('fields', None)
        c.pop('annotations', None)
        c.pop('implements', None)
        if fqn not in bset:
            c.pop('methods', None)
        else:
            for m in c.get('methods') or []:
                m.pop('body', None)

    index = {
        'project': project,
        'source': source,
        'packages': packages,
        'units': units,
        'classes': classes,
        'business': business,
        'edges': [{'from': a + '#~', 'to': b + '#~', 'count': w} for (a, b), w in edges.items()],
    }
    stats = {'javaFiles': files, 'skipped': skipped, 'importRefs': n_import_edges,
             'seconds': round(time.time() - t0, 1)}
    return index, stats


def main():
    t0 = time.time()
    u2p, st = units_to_packages()
    units = sorted(d for d in os.listdir(SRC) if os.path.isdir(os.path.join(SRC, d)))
    lim = [x for x in sys.argv[1:] if x.isdigit()]
    if lim:
        units = units[:int(lim[0])]
    print('units %d | packages %d' % (len(units), len(st)), flush=True)
    packages = sorted(st[k]['package'] for k in st if st[k].get('status') == 'done')
    index, stats = build(SRC, units, u2p, packages)
    io.open(OUT, 'w', encoding='utf-8').write(json.dumps(index, ensure_ascii=False, separators=(',', ':')))
    n_meth = sum(len(c.get('methods') or []) for c in index['classes'].values())
    rep = {'generatedAt': time.strftime('%Y-%m-%dT%H:%M:%S'), 'units': len(units),
           'packages': len(index['packages']), 'javaFiles': stats['javaFiles'], 'skipped': stats['skipped'],
           'classes': len(index['classes']), 'business': len(index['business']), 'methods': n_meth,
           'classEdges': len(index['edges']), 'importRefs': stats['importRefs'],
           'sharedClasses': sum(1 for c in index['classes'].values() if c['module'] == '_shared'),
           'sizeMB': round(os.path.getsize(OUT) / 1048576.0, 1),
           'seconds': round(time.time() - t0, 1)}
    io.open(REPORT, 'w', encoding='utf-8').write(json.dumps(rep, ensure_ascii=False, indent=1))
    print(json.dumps(rep, ensure_ascii=False))
    print('->', OUT)


if __name__ == '__main__':
    main()
