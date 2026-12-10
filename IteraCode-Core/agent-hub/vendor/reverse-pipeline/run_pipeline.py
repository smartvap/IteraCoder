# -*- coding: utf-8 -*-
"""
功能：逆向流水线统一入口，供 Java Runner 一条命令调用。
     输入 tar.gz 部署包或目录 -> 解包（WEB-INF classes/lib 筛选）-> SHA256 去重
     -> CFR 反编译（0 产出时 jadx 兜底）-> 类索引/依赖边 -> 输出结构化 agenthub-import.json。
用法：
     python run_pipeline.py --src <tar.gz或目录> --work <工作目录> --out <结果JSON路径> [--max-units N]
     --max-units N 限制反编译单元数（0=不限制），便于冒烟测试。
输出 agenthub-import.json 结构（对齐 import_to_agenthub.py 的入库消费）：
     job:     {name, sourceType, sourcePath, stats{...}}
     units:   [{name, sha256, fileCount, seconds, status, jadxFallback}]
     classes: [{fqn, name, pkg, module, methodCount, business}]
     edges:   [{from, to, weight}]  from/to 与 classes.fqn 同为斜杠 fqn，保证入库 join
复用来源（import 复用，未拷贝实现）：
     reverse.py     decompile（CFR 主/jadx 兜底/.done 缓存）、safe、zip_dir、jload、jsave、
                    SEL、CLASSES；通过覆盖其模块常量 OUTSRC/TMP 把反编译产物隔离进 --work。
                    解包筛选与去重规则与 reverse.process() 一致（WEB-INF/classes、
                    WEB-INF/lib+SEL 白名单、sha256 去重、unit 命名与 __sha8 消歧），
                    但 process() 与全局 SRC/STATE 耦合且只接受 CRM-project 下的包名，
                    故解包遍历在本文件按相同规则适配任意输入路径。
      build_index.py build()（类索引/依赖边；自其 main() 最小抽取为可导入函数，见该文件注释）。
      【新增 2026-12-01】RENDER 阶段：基于 demo/ordergate-standalone-light.html 单文件成品做
      模板替换（cytoscape.min.js 已内联、无外部引用），把内嵌 G 数据 JSON 换成本作业
      classes/edges 的视图数据（字段契约对齐 build_kg_all.py 的 index->G 映射：
      n/p/b/x/k/f/mc/mod、cc/pp 聚合规则），cytoscape 交互逻辑零改动。
      为什么模板替换而非 import 复用：build_kg_all.py 是顶层执行脚本（硬编码 ROOT/INDEX
      路径、import 即跑全量 48 包），build_view/make_demo 依赖其全量产物，改造成可导入
      函数的代价高于模板替换；节点>5000 时按模块聚合（取舍见 aggregate_payload 注释）。
      RENDER 失败不置退出码非 0（取舍见 main() 内注释），不删除已产出的 import JSON。
      【修复 2026-12-01】aggregate_payload 聚合键从 module 改为 mod|pkg（原单包大作业
      所有类 module 同值，聚合退化 1 节点 0 边空图），组合数仍超限回退模块级聚合
      （_aggregate_by_module）；新增 --render-json 只渲染模式（供 Runner 分批合并后
      对完整数据重新渲染，原分批 HTML 只反映最后一包）。
@author niezhuangzhuang
更新时间：2026-12-01
"""
import argparse, hashlib, io, json, os, re, shutil, sys, tarfile, time, traceback, zipfile
from collections import Counter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import reverse
import build_index


def log(stage, msg):
    """进度行：[stage] xxx，Java Runner 捕获 stdout 作为日志。"""
    print('[%s] %s' % (stage, msg), flush=True)


def die(stage, msg):
    """单阶段失败：打印错误与堆栈，退出码非 0。"""
    traceback.print_exc()
    log(stage, 'ERROR: %s' % msg)
    sys.exit(1)


def sha256_file(path):
    h = hashlib.sha256()
    with io.open(path, 'rb') as f:
        for chunk in iter(lambda: f.read(1 << 20), b''):
            h.update(chunk)
    return h.hexdigest()


class UnitCollector(object):
    """按 reverse.process() 相同规则收集反编译单元并做 SHA256 全局去重。

    member(name, opener) 对 tar.gz 成员与目录文件统一处理：
    name 为 '/' 分隔相对路径，opener() 返回已打开的二进制文件对象（由本类负责关闭）。
    """

    def __init__(self, work, loose_jars=False):
        self.jars_path = os.path.join(work, 'jars.json')
        self.jars_map = reverse.jload(self.jars_path, {})
        self.tmp = os.path.join(work, 'tmp')
        self.extract = os.path.join(work, 'extract')
        self.loose_jars = loose_jars      # 目录输入时额外收顶层散落 jar
        self.units = []                   # (jar路径或None, unit名, sha256)
        self.apps = set()
        self.classes_dirs = {}            # app -> classes 提取目录
        self.n_classes = 0
        self.dup = 0

    @staticmethod
    def _copy(opener, dst):
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        f = opener()
        if f is None:
            return False
        try:
            with io.open(dst, 'wb') as o:
                shutil.copyfileobj(f, o)
        finally:
            f.close()
        return True

    def submit_jar(self, path):
        """SHA256 去重 + unit 命名，规则同 reverse.process().submit_jar；
        已完成反编译（有 .done）的重复 jar 走缓存单元，不重复反编译。"""
        sha = sha256_file(path)
        known = self.jars_map.get(sha)
        if known and os.path.exists(os.path.join(reverse.OUTSRC, known, '.done')):
            self.dup += 1
            os.remove(path)
            self.units.append((None, known, sha))
            return
        unit = reverse.safe(os.path.splitext(os.path.basename(path))[0])
        if known:            # 同 sha 上次未反编译完成：沿用原 unit 名重跑
            unit = known
        elif os.path.isdir(os.path.join(reverse.OUTSRC, unit)):
            unit = unit + '__' + sha[:8]
        self.jars_map[sha] = unit
        self.units.append((path, unit, sha))

    def member(self, name, opener):
        """处理一个成员（tar 成员或目录文件），筛选规则同 reverse.process()。"""
        low = name.lower()
        if low.endswith('/web-inf/web.xml'):
            self.apps.add(name.split('/WEB-INF/')[0].rsplit('/', 1)[-1])
            return
        if reverse.CLASSES in name.upper() and low.endswith('.class'):
            rel = name[name.upper().index(reverse.CLASSES) + len(reverse.CLASSES):]
            app = name.split('/WEB-INF/')[0].rsplit('/', 1)[-1]
            base = self.classes_dirs.setdefault(
                app, os.path.join(self.extract, reverse.safe(app), 'classes'))
            if self._copy(opener, os.path.join(base, rel.replace('/', os.sep))):
                self.n_classes += 1
            return
        jar = name.rsplit('/', 1)[-1]
        if low.endswith('.jar') and (
                ('/web-inf/lib/' in low and reverse.SEL.match(jar))
                or (self.loose_jars and '/' not in name.lstrip('/'))):
            dst = os.path.join(self.extract, 'lib', jar)
            if self._copy(opener, dst):
                self.submit_jar(dst)

    def zip_classes_units(self, pkg):
        """各 app 的 classes 目录树打成单元 jar 并去重（规则同 reverse.process()）。"""
        os.makedirs(self.tmp, exist_ok=True)
        for app, cdir in sorted(self.classes_dirs.items()):
            unit = reverse.safe(pkg + '~' + app)
            zj = os.path.join(self.tmp, unit + '.jar')
            reverse.zip_dir(cdir, zj)
            self.submit_jar(zj)
            shutil.rmtree(cdir, ignore_errors=True)


def stage_extract(src, work):
    """[EXTRACT] 解包 + 收集单元 + SHA256 去重。返回 (collector, 包名, 来源类型)。

    【2026-12-10】输入形态补全：目录 / .tar.gz / .tgz / **.zip** / **.jar**。
    作业创建时若 sourcePath 是目录，会扫描出包文件列表写入 source_packages，
    Runner 逐包执行（--src 传单个 jar/zip 绝对路径）；原实现只支持目录与 tar.gz，
    裸 jar/zip 会走到 os.walk(文件) 得到 0 个单元、EXTRACT 阶段直接失败。
    """
    lower_src = src.lower()
    is_tar = lower_src.endswith(('.tar.gz', '.tgz'))
    is_zip = lower_src.endswith('.zip')
    is_jar = lower_src.endswith('.jar')
    if is_tar:
        # 包名规则同 reverse.process()：去掉 -uat-/deploy-home.tar.gz 后缀
        pkg = re.sub(r'-(uat-|deploy-)?home\.tar\.gz$', '', os.path.basename(src), flags=re.I)
        pkg = re.sub(r'\.tar\.gz$', '', pkg, flags=re.I) or 'pkg'
    else:
        pkg = os.path.basename(os.path.normpath(src)) or 'pkg'
        pkg = re.sub(r'\.(zip|jar)$', '', pkg, flags=re.I) or 'pkg'
    pkg = reverse.safe(pkg)
    col = UnitCollector(work, loose_jars=not is_tar)
    t0 = time.time()
    if is_tar:
        with tarfile.open(src, mode='r|gz') as tf:
            for m in tf:
                if not m.isfile():
                    continue
                f = tf.extractfile(m)
                if f is None:
                    continue
                col.member(m.name, lambda f=f: f)
    elif is_jar:
        # 【2026-12-10】裸 .jar 输入：整包作为一个反编译单元（作业创建按目录扫描后
        # source_packages 存的就是单个 jar 绝对路径，Runner 逐包执行）
        dst = os.path.join(col.extract, 'lib', os.path.basename(src))
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        shutil.copyfile(src, dst)
        col.submit_jar(dst)
    elif is_zip:
        # 【2026-12-10】.zip 部署包：按归档遍历成员，规则同 tar（member 要求 '/'
        # 开头的形态，故统一补前导 '/'，否则顶层 WEB-INF/lib 匹配不到）
        with zipfile.ZipFile(src) as zf:
            for info in zf.infolist():
                if info.filename.endswith('/'):
                    continue
                col.member('/' + info.filename.lstrip('/'), lambda i=info, z=zf: z.open(i))
    else:
        for dp, _dn, fs in os.walk(src):
            for fn in sorted(fs):
                p = os.path.join(dp, fn)
                rel = os.path.relpath(p, src).replace(os.sep, '/')
                col.member(rel, lambda p=p: io.open(p, 'rb'))
        # 兜底：目录输入无 WEB-INF 结构也无散落 jar，但含 .class 文件时，
        # 把整个目录当一个 classes 树打包成单元
        if not col.units and not col.classes_dirs:
            if any(fn.endswith('.class') for _d, _n, fs2 in os.walk(src) for fn in fs2):
                os.makedirs(col.tmp, exist_ok=True)
                zj = os.path.join(col.tmp, pkg + '.jar')
                reverse.zip_dir(src, zj)
                col.submit_jar(zj)
    col.zip_classes_units(pkg)
    log('EXTRACT', 'apps=%d classesExtracted=%d units=%d jarsDuplicated=%d (%.1fs)'
        % (len(col.apps), col.n_classes, len(col.units), col.dup, time.time() - t0))
    if not col.units:
        raise RuntimeError('输入中未发现可反编译单元'
                           '（需 WEB-INF/classes、WEB-INF/lib 下白名单 jar、顶层 jar 或 .class 文件）')
    source_type = 'TAR' if is_tar else ('ZIP' if (is_zip or is_jar) else 'DIR')
    return col, pkg, source_type


def stage_decompile(col, pkg, max_units):
    """[DECOMPILE] 逐单元反编译，复用 reverse.decompile（CFR 主/jadx 兜底/.done 缓存）。"""
    # 【修复 2026-12-01】补阶段总耗时汇总行。
    # 原代码：只有逐单元进度行（无耗时），问题：Java writeReceipts 取每阶段最后一条
    #       非 start 行做 summary 并从中解析 "(N.Ns)"，DECOMPILE 恒解析不到耗时，
    #       回执 seconds=null，时间线该阶段不显示耗时（作业 31 实测反编译约 200s
    #       却无耗时显示，各阶段耗时对不上总时长）。
    # @author niezhuangzhuang
    t0 = time.time()
    selected = col.units[:max_units] if max_units > 0 else col.units
    skipped = len(col.units) - len(selected)
    if skipped:
        log('DECOMPILE', '--max-units=%d，仅处理前 %d 个单元（跳过 %d 个）' % (max_units, len(selected), skipped))
    results = []
    for i, (path, unit, sha) in enumerate(selected, 1):
        log('DECOMPILE', '(%d/%d) %s' % (i, len(selected), unit))
        r = reverse.decompile(path, unit, pkg)
        r['sha256'] = sha
        results.append(r)
        if path:
            try:
                os.remove(path)
            except OSError:
                pass
        tag = ' [cached]' if r.get('cached') else (' [jadx兜底]' if r.get('jadx') else '')
        log('DECOMPILE', '(%d/%d) %s -> %d java%s' % (i, len(selected), unit, r['java'], tag))
    if results and all(r['java'] == 0 for r in results):
        tail = next((r.get('log', '') for r in results if r.get('log')), '')
        raise RuntimeError('所有单元反编译产出 0 个 java 文件' + (': ' + tail[-300:] if tail else ''))
    # 汇总行（最后一条非 start 行，Java 侧取为 summary 并解析耗时）
    log('DECOMPILE', 'units=%d java=%d (%.1fs)'
        % (len(results), sum(r['java'] for r in results), time.time() - t0))
    return results, skipped


def stage_index(results, pkg):
    """[INDEX] 复用 build_index.build() 建类索引与依赖边。"""
    # 【修复 2026-12-01】汇总行补耗时（istats['seconds'] 为 build_index.build 实测耗时，
    # 原代码未输出，问题同 DECOMPILE：回执 seconds=null，时间线无耗时显示）。
    # @author niezhuangzhuang
    src_dir = reverse.OUTSRC
    present = sorted(r['unit'] for r in results if os.path.isdir(os.path.join(src_dir, r['unit'])))
    u2p = {r['unit']: {pkg} for r in results}
    index, istats = build_index.build(src_dir, present, u2p, [pkg],
                                      project=pkg, source='src-decompiled')
    log('INDEX', 'units=%d classes=%d edges=%d javaFiles=%d parseSkipped=%d (%.1fs)'
        % (len(present), len(index['classes']), len(index['edges']),
           istats['javaFiles'], istats['skipped'], istats.get('seconds') or 0))
    return index, istats


def stage_emit(out_path, src_path, pkg, source_type, col, results, index, istats, skipped_units, timings):
    """[EMIT] 组装 agenthub-import.json（对齐 import_to_agenthub.py 消费结构）。"""
    t0 = time.time()
    bset = set(index['business'])
    # 【修复 2026-12-01】classes 补源码证据三字段（filePath/startLine/endLine）。
    # 原代码：emit 时丢弃 parse_file 已解析的 source/startLine/endLine，问题：Java
    #       importResult 无从入库，tb_reverse_class 三列恒 null，详情页类检索
    #       「证据」列空白（源码信息缺失）。
    # @author niezhuangzhuang
    classes = [{'fqn': fqn, 'name': c.get('name'), 'pkg': c.get('pkg'),
                'module': c.get('module'), 'methodCount': c.get('mc', 0),
                'filePath': c.get('source'), 'startLine': c.get('startLine'),
                'endLine': c.get('endLine'), 'business': fqn in bset}
               for fqn, c in sorted(index['classes'].items())]
    # index 边端点带 dep-graph 的 '#~' 类节点后缀，剥掉以与 classes.fqn 同形，保证入库 join
    edges = [{'from': e['from'].split('#~')[0], 'to': e['to'].split('#~')[0], 'weight': e['count']}
             for e in index['edges']]
    units = [{'name': r['unit'], 'sha256': r['sha256'], 'fileCount': r['java'],
              'seconds': r.get('seconds', 0), 'status': 'DONE' if r['java'] else 'EMPTY',
              'jadxFallback': bool(r.get('jadx'))} for r in results]
    n_methods = sum(c['methodCount'] for c in classes)
    timings['emit'] = round(time.time() - t0, 1)
    doc = {
        'job': {
            'name': pkg,
            'sourceType': source_type,
            'sourcePath': src_path,
            'stats': {
                'apps': sorted(col.apps),
                'classesExtracted': col.n_classes,
                'jarsDuplicated': col.dup,
                'unitsTotal': len(results) + skipped_units,
                'unitsProcessed': len(results),
                'unitsSkippedByMaxUnits': skipped_units,
                'unitsEmpty': sum(1 for u in units if u['status'] == 'EMPTY'),
                'javaFiles': istats['javaFiles'],
                'parseSkipped': istats['skipped'],
                'classes': len(classes),
                'methods': n_methods,
                'edges': len(edges),
                'seconds': timings,
            },
        },
        'units': units,
        'classes': classes,
        'edges': edges,
    }
    d = os.path.dirname(os.path.abspath(out_path))
    if d and not os.path.isdir(d):
        os.makedirs(d, exist_ok=True)
    with io.open(out_path, 'w', encoding='utf-8') as f:
        json.dump(doc, f, ensure_ascii=False, indent=1)
    log('EMIT', 'classes=%d methods=%d edges=%d units=%d -> %s (%.1fs)'
        % (len(classes), n_methods, len(edges), len(units), out_path, time.time() - t0))
    return doc


# ==================== [RENDER] 结构图单文件 HTML ====================

# 模板：单文件成品（cytoscape.min.js 已内联、无外部引用），随工具集放 templates/ 子目录。
# 【改造 2026-12-01】原代码（相对脚本 ..\demo 定位到项目外部目录，问题：vendor 收编后
# 工具目录下没有 ..\demo\，模板缺失导致 RENDER 阶段必失败）：
#   RENDER_TEMPLATE = os.path.join(os.path.dirname(os.path.abspath(__file__)), os.pardir, 'demo',
#                                  'ordergate-standalone-light.html')
# 改为相对脚本自身定位（templates/ 与本文件同目录，自包含不依赖外部目录）。
# @author niezhuangzhuang
RENDER_TEMPLATE = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'templates',
                               'ordergate-standalone-light.html')
# 节点数上限：超过则按模块聚合（取舍见 aggregate_payload）
AGGREGATE_NODES = 5000


def _mod_of(module):
    """模块显示名：多包共享 jar 归「共享平台/框架」（同 build_kg_all.mod_of），空归属归 _orphan。"""
    mod = module or '_orphan'
    return '共享平台/框架' if mod == '_shared' else mod


def build_graph_payload(pkg, doc):
    """import JSON 的 classes/edges -> 模板 G 数据（字段契约对齐 build_kg_all.py 的映射）。

    复用来源：build_kg_all.py 的 index->G 字段映射（n/p/b/x/k/f/mc/mod、cc/pp 聚合规则）；
    该脚本是顶层执行脚本（硬编码 ROOT/INDEX 路径，import 即跑全量 48 包）无法 import 复用，
    故按其映射规则在本文件最小实现（改造说明，见文件头注释）。
    import JSON 无方法明细/字段/源码行号，methods 置空、ev 不带（模板对缺失字段均容忍）。
    """
    classes = {}
    for c in doc['classes']:
        mod = _mod_of(c.get('module'))
        classes[c['fqn']] = {
            'n': c.get('name'), 'p': mod + '|' + (c.get('pkg') or ''),
            'b': 1 if c.get('business') else 0, 'x': None, 'k': 'class',
            'f': c['fqn'], 'mc': c.get('methodCount', 0), 'mod': mod,
        }
    # cc：端点必须已注册为节点（模板按 G.classes 注册，悬空端点无父节点挂不上图）；
    # import JSON 边端点与 fqn 同形（stage_emit 已剥 '#~' 后缀），孤儿边实测 0，此处过滤兜底
    cc = Counter()
    for e in doc['edges']:
        a, b = e['from'], e['to']
        if a != b and a in classes and b in classes:
            cc[(a, b)] += e.get('weight', 1)
    pp = Counter()
    for (a, b), w in cc.items():
        if classes[a]['p'] != classes[b]['p']:
            pp[(classes[a]['p'], classes[b]['p'])] += w
    pkgs = sorted({c['p'] for c in classes.values()})
    return {
        'project': pkg,
        'counts': {
            'classes': len(classes),
            'business': sum(1 for c in classes.values() if c['b']),
            'packages': len(pkgs), 'classEdges': len(cc), 'methodEdges': 0,
            'pkgEdges': len(pp), 'evidenceClasses': 0, 'evidenceMethods': 0,
            'truncated': {'methods': False, 'callEdges': True},
        },
        'evidenceRoot': '',
        'groups': sorted({c['mod'] for c in classes.values()}),
        'pkgGroup': {k: k.split('|')[0] for k in pkgs},
        'packages': pkgs,
        'classes': classes,
        'methods': {},
        'pp': [[a, b, w] for (a, b), w in pp.items()],
        'cc': [[a, b, w] for (a, b), w in cc.items()],
        'mm': [],
    }


def aggregate_payload(pkg, doc):
    """节点>AGGREGATE_NODES 时聚合：优先按 模块|包 聚合（保留包间依赖结构），
    组合数仍超 AGGREGATE_NODES 再回退按模块聚合（_aggregate_by_module）。

    【修复 2026-12-01】原代码（一律按模块聚合，问题：单包大作业所有类 module 同值
    ——stage_index 的 u2p 把全部单元映射到同一 pkg，build_index 据此给所有类同一 module，
    聚合后退化为 1 节点 0 边空图。实测 artaskfour 5494 类 modules=1 pkgs=1036，
    聚合后 classes=1 classEdges=0，页面结构图为空白，用户感知"结构图没有生成"）：
        mod = _mod_of(c.get('module'))
        f2m[c['fqn']] = mod
        ... classes[mod] = {...}   # 每模块一个伪节点
        cc[(a, b)] += ...          # a/b 为模块，模块内边被 a!=b 过滤
    改为聚合键 mod|pkg（类级 pkg 字段保留包间结构，单包 1036 包 < 5000 全保留），
    组合数仍超限（如几十包全量场景 mod|pkg 组合过万）再回退原模块级聚合。
    @author niezhuangzhuang
    更新时间 2026-12-01
    """
    f2k, nodes = {}, {}
    for c in doc['classes']:
        mod = _mod_of(c.get('module'))
        key = mod + '|' + (c.get('pkg') or '_orphan')
        f2k[c['fqn']] = key
        m = nodes.setdefault(key, {'mc': 0, 'biz': 0, 'mod': mod})
        m['mc'] += c.get('methodCount', 0)
        m['biz'] += 1 if c.get('business') else 0
    if len(nodes) > AGGREGATE_NODES:
        return _aggregate_by_module(pkg, doc)
    classes = {}
    for key, m in nodes.items():
        # n 显示包名（| 后段），p 与 full 模式同形（mod|pkg，模板按 | 建包含树）
        classes[key] = {'n': key.split('|', 1)[1], 'p': key, 'b': 1, 'x': None,
                        'k': 'class', 'f': key, 'mc': m['mc'], 'mod': m['mod']}
    cc = Counter()
    for e in doc['edges']:
        a, b = f2k.get(e['from']), f2k.get(e['to'])
        if a and b and a != b:
            cc[(a, b)] += e.get('weight', 1)
    return {
        'project': pkg + '（包聚合视图）',
        'counts': {
            'classes': len(classes), 'business': len(classes),
            'packages': len(classes), 'classEdges': len(cc), 'methodEdges': 0,
            'pkgEdges': 0, 'evidenceClasses': 0, 'evidenceMethods': 0,
            'truncated': {'methods': False, 'callEdges': True},
        },
        'evidenceRoot': '',
        'groups': sorted({m['mod'] for m in nodes.values()}),
        'pkgGroup': {key: key.split('|', 1)[0] for key in nodes},
        'packages': sorted(nodes.keys()),
        'classes': classes,
        'methods': {},
        'pp': [],
        'cc': [[a, b, w] for (a, b), w in cc.items()],
        'mm': [],
    }


def _aggregate_by_module(pkg, doc):
    """按模块聚合（原 aggregate_payload 逻辑，作为 mod|pkg 组合超限时的回退）：
    每模块一个伪类节点，类边按模块对累加。取舍：全量类节点几千个浏览器尚可、
    上万会卡死（build_view.py 同结论）；聚合后图退化为模块依赖图，牺牲类级明细
    换可用性，包/类明细仍可查 import JSON 与前端类索引。pp 置空：聚合模式下
    包与模块一一对应，pp 会与 cc 完全平行产生双重边。"""
    f2m, mods = {}, {}
    for c in doc['classes']:
        mod = _mod_of(c.get('module'))
        f2m[c['fqn']] = mod
        m = mods.setdefault(mod, {'mc': 0, 'biz': 0})
        m['mc'] += c.get('methodCount', 0)
        m['biz'] += 1 if c.get('business') else 0
    classes = {}
    for mod, m in mods.items():
        classes[mod] = {'n': mod, 'p': mod + '|' + mod, 'b': 1, 'x': None,
                        'k': 'class', 'f': mod, 'mc': m['mc'], 'mod': mod}
    cc = Counter()
    for e in doc['edges']:
        a, b = f2m.get(e['from']), f2m.get(e['to'])
        if a and b and a != b:
            cc[(a, b)] += e.get('weight', 1)
    return {
        'project': pkg + '（模块聚合视图）',
        'counts': {
            'classes': len(classes), 'business': len(classes),
            'packages': len(classes), 'classEdges': len(cc), 'methodEdges': 0,
            'pkgEdges': 0, 'evidenceClasses': 0, 'evidenceMethods': 0,
            'truncated': {'methods': False, 'callEdges': True},
        },
        'evidenceRoot': '',
        'groups': sorted(mods),
        'pkgGroup': {mod + '|' + mod: mod for mod in mods},
        'packages': [mod + '|' + mod for mod in sorted(mods)],
        'classes': classes,
        'methods': {},
        'pp': [],
        'cc': [[a, b, w] for (a, b), w in cc.items()],
        'mm': [],
    }


def render_html(tpl_path, out_path, payload, title):
    """读单文件成品模板，替换内嵌 G 数据与标题为本作业内容（cytoscape 交互逻辑不动）。

    数据边界用括号深度扫描定位（JSON 字符串里可能含 ';'，不能找分号）；
    标题替换仅动 <title>/<h1> 文案与 root 节点 label（2 处），均为数据/文案级。
    """
    s = io.open(tpl_path, encoding='utf-8').read()
    i = s.index('var G = ')
    j = i + len('var G = ')
    depth, in_str, esc = 0, False, False
    while j < len(s):
        ch = s[j]
        if in_str:
            if esc:
                esc = False
            elif ch == '\\':
                esc = True
            elif ch == '"':
                in_str = False
        elif ch == '"':
            in_str = True
        elif ch == '{':
            depth += 1
        elif ch == '}':
            depth -= 1
            if depth == 0:
                break
        j += 1
    data = json.dumps(payload, ensure_ascii=False, separators=(',', ':'))
    s = s[:i] + 'var G = ' + data + ';' + s[j + 1:]
    title = title.replace('"', '')  # 防御：title 进 JS 字符串字面量
    s = s.replace('ordergate 业务模块 结构图', title + ' 结构图')      # <title> + <h1>
    s = s.replace('"ordergate 业务模块"', '"%s"' % title)              # root 节点 label（nodeMeta + cy style 共 2 处）
    io.open(out_path, 'w', encoding='utf-8').write(s)


def stage_render(work, pkg, doc):
    """[RENDER] 生成本作业可交互结构图单文件 HTML 到 <work>/reverse-graph.html。

    单包类数几百到几千全量入图；节点>AGGREGATE_NODES 按模块聚合（aggregate_payload）。
    """
    t0 = time.time()
    tpl = os.path.abspath(RENDER_TEMPLATE)
    if not os.path.exists(tpl):
        raise RuntimeError('结构图模板缺失: %s' % tpl)
    if len(doc['classes']) > AGGREGATE_NODES:
        payload = aggregate_payload(pkg, doc)
        # 【更新 2026-12-01】区分包聚合/模块聚合（原固定 module-aggregated，
        # 问题：包聚合修复后日志仍误标模块聚合，排查时误导）
        mode = ('pkg-aggregated' if payload['project'].endswith('（包聚合视图）')
                else 'module-aggregated') + '(nodes>%d)' % AGGREGATE_NODES
    else:
        payload, mode = build_graph_payload(pkg, doc), 'full'
    out = os.path.join(work, 'reverse-graph.html')
    render_html(tpl, out, payload, pkg)
    log('RENDER', 'classes=%d classEdges=%d pkgEdges=%d %s -> %s (%.1fs)'
        % (payload['counts']['classes'], payload['counts']['classEdges'],
           payload['counts']['pkgEdges'], mode, out, time.time() - t0))


def main():
    ap = argparse.ArgumentParser(
        description='逆向流水线统一入口：解包 -> CFR/jadx 反编译 -> 索引/依赖边 -> agenthub-import.json')
    ap.add_argument('--src', required=False, help='输入：tar.gz 部署包或目录（--render-json 模式下可省）')
    ap.add_argument('--work', required=True, help='工作目录（存放中间产物）')
    ap.add_argument('--out', required=False, help='结果 JSON 输出路径（--render-json 模式下可省）')
    ap.add_argument('--max-units', type=int, default=0, help='限制反编译单元数（0=不限制，便于测试）')
    # 【新增 2026-12-01】--render-json：跳过解包/反编译/索引/EMIT，直接读已有 import JSON
    # 渲染结构图。供 Java Runner 分批作业合并 part JSON 后调用（原代码：分批时每包各自
    # RENDER 一次并覆盖同一 reverse-graph.html，合并后的完整数据从未渲染，最终 HTML 只
    # 反映最后一包）。失败不置退出码非 0（与主流程 RENDER 容错一致）。
    # @author niezhuangzhuang
    ap.add_argument('--render-json', dest='render_json', required=False,
                    help='只渲染该 import JSON 的结构图到 <work>/reverse-graph.html，跳过其余阶段')
    a = ap.parse_args()
    if a.max_units < 0:
        die('EXTRACT', '--max-units 不能为负数')

    work = os.path.abspath(a.work)
    reverse.OUTSRC = os.path.join(work, 'src-decompiled')
    reverse.TMP = os.path.join(work, 'tmp')
    os.makedirs(reverse.OUTSRC, exist_ok=True)
    os.makedirs(reverse.TMP, exist_ok=True)

    if a.render_json:
        # 只渲染模式：不依赖反编译工具与 --src/--out
        if not os.path.exists(a.render_json):
            die('RENDER', '待渲染 JSON 不存在: %s' % a.render_json)
        try:
            doc = json.load(io.open(a.render_json, encoding='utf-8'))
            stage_render(work, doc['job']['name'], doc)
        except SystemExit:
            raise
        except Exception as e:
            log('RENDER', 'ERROR: %s: %s' % (type(e).__name__, e))
        return

    if not a.src:
        die('EXTRACT', '缺少 --src（输入：tar.gz 部署包或目录）')
    if not a.out:
        die('EXTRACT', '缺少 --out（结果 JSON 输出路径）')
    t0 = time.time()
    if not os.path.exists(a.src):
        die('EXTRACT', '输入不存在: %s' % a.src)
    for tool in (reverse.CFR, reverse.JADX):
        if not os.path.exists(tool):
            die('EXTRACT', '反编译工具缺失: %s' % tool)

    # 覆盖 reverse 模块常量：反编译产物/临时目录隔离进 --work（复用其函数的前提）
    timings = {}
    stage = 'EXTRACT'
    try:
        log(stage, 'start: %s' % a.src)
        t = time.time()
        col, pkg, source_type = stage_extract(a.src, work)
        timings['extract'] = round(time.time() - t, 1)

        stage = 'DECOMPILE'
        log(stage, 'start: %d 个单元' % len(col.units))
        t = time.time()
        results, skipped_units = stage_decompile(col, pkg, a.max_units)
        timings['decompile'] = round(time.time() - t, 1)

        stage = 'INDEX'
        log(stage, 'start')
        t = time.time()
        index, istats = stage_index(results, pkg)
        timings['index'] = round(time.time() - t, 1)

        stage = 'EMIT'
        doc = stage_emit(a.out, a.src, pkg, source_type, col, results, index, istats, skipped_units, timings)
    except Exception as e:
        die(stage, '%s: %s' % (type(e).__name__, e))

    # [RENDER] 结构图生成。取舍：失败不置退出码非 0（与既有阶段 die 惯例不同）——
    # import JSON 已产出，若因附加产物失败让作业 FAILED，Java 侧会放弃入库已完成的
    # 反编译/索引数据；此处只打印 [RENDER] ERROR 便于排查，Runner 检测不到
    # reverse-graph.html 时自动跳过挂载（向后兼容），import JSON 始终保留。
    try:
        stage_render(work, pkg, doc)
    except Exception as e:
        log('RENDER', 'ERROR: %s: %s' % (type(e).__name__, e))

    reverse.jsave(col.jars_path, col.jars_map)
    s = doc['job']['stats']
    log('DONE', '%s | units=%d classes=%d methods=%d edges=%d | total %.1fs'
        % (pkg, s['unitsProcessed'], s['classes'], s['methods'], s['edges'], time.time() - t0))


if __name__ == '__main__':
    main()
