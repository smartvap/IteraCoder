"""CRM 部署包全量逆向流水线（选择性解包 + 双引擎反编译 + 去重）。

用法:
  python tools/reverse.py --archives inif,unichannel          # 指定包
  python tools/reverse.py                                     # 全部 48 个
  python tools/reverse.py --stage status                      # 只看进度

产物:
  extract/<pkg>/<app>/classes/...          解包出的 class（临时，反编译后可删）
  src-decompiled/<unit>/**.java            反编译产物（全局去重，unit = jar 名或 <pkg>~<app>）
  tools/state.json                         逐包状态（可断点续跑）
  tools/jars.json                          sha256 -> unit 全局去重表
"""
import argparse, hashlib, io, json, os, re, shutil, subprocess, sys, tarfile, threading, time, zipfile
from concurrent.futures import ThreadPoolExecutor

ROOT = r'D:\work\CRM\reverse-crm'
SRC = r'D:\work\CRM\CRM-project'
# 【改造 2026-12-01】BIN/CFR/JADX 原代码（硬编码项目外绝对路径，问题：工具 jar 收编进
# agent-hub/vendor/reverse-pipeline 后，部署机上项目外部目录不存在，开箱即用失效）：
#   BIN = os.path.join(ROOT, 'tools', 'bin')   # ROOT 指向 D:\work\CRM\reverse-crm
#   CFR = os.path.join(BIN, 'cfr.jar')
#   JADX = os.path.join(BIN, 'lib', 'jadx-1.5.6-all.jar')
# 改为相对本脚本自身定位（bin/ 与本文件同目录，随工具集自包含，不依赖外部目录）；
# ROOT/SRC/EXTRACT/OUTSRC/STATE/JARS 仍供 reverse.py 直接 CLI（旧全量流水线入口）使用，
# run_pipeline.py 链路会覆盖 OUTSRC/TMP，不依赖这些常量，本次未改。
# @author niezhuangzhuang
BIN = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'bin')
CFR = os.path.join(BIN, 'cfr.jar')
JADX = os.path.join(BIN, 'lib', 'jadx-1.5.6-all.jar')
EXTRACT = os.path.join(ROOT, 'extract')
OUTSRC = os.path.join(ROOT, 'src-decompiled')
TMP = os.path.join(ROOT, 'extract', '_tmp')
STATE = os.path.join(ROOT, 'tools', 'state.json')
JARS = os.path.join(ROOT, 'tools', 'jars.json')

# 只取项目/框架 jar：华为交付物 + 框架 + 少量命名不规范的第一方 jar
SEL = re.compile(r'''^(com\.huawei|com\.gmcc|csp-|isap-|iCrmFramework|Bundles-0\.0\.1
                     |ApiSpec|crm-adapter|crm-rest|crm-ui|crminterface|custcare_Common
                     |pdfgenerate_interface|unify-|_unitysso)''', re.S | re.X | re.I)
CLASSES = '/WEB-INF/CLASSES/'
lock = threading.Lock()


def jload(p, d):
    if os.path.exists(p):
        try:
            return json.load(io.open(p, encoding='utf-8'))
        except Exception:
            return d
    return d


def jsave(p, obj):
    tmp = p + '.tmp'
    io.open(tmp, 'w', encoding='utf-8').write(json.dumps(obj, ensure_ascii=False, indent=1))
    os.replace(tmp, p)


def java(*args, timeout=5400, heap='-Xmx3g'):
    cmd = ['java', heap, '-jar'] + list(args) if args[0] == CFR else ['java', heap] + list(args)
    try:
        p = subprocess.run(cmd, capture_output=True, text=True, errors='replace', timeout=timeout)
        return p.returncode, (p.stdout or '')[-2000:] + (p.stderr or '')[-2000:]
    except subprocess.TimeoutExpired:
        return -9, 'timeout'


def jadx_out(src, out_dir):
    cmd = ['java', '-Xmx3g', '-cp', JADX, 'jadx.cli.JadxCLI', '-d', out_dir, '--no-res', src]
    try:
        p = subprocess.run(cmd, capture_output=True, text=True, errors='replace', timeout=5400)
        return p.returncode
    except subprocess.TimeoutExpired:
        return -9


def count_java(d):
    n = 0
    for _dp, _dn, fs in os.walk(d):
        n += sum(1 for f in fs if f.endswith('.java'))
    return n


def decompile(src, unit, note=''):
    """CFR 主引擎；产出 0 个 .java 时用 jadx 兜底。返回统计。"""
    out = os.path.join(OUTSRC, unit)
    done = os.path.join(out, '.done')
    if os.path.exists(done):
        return {'unit': unit, 'java': count_java(out), 'cached': True, 'note': note}
    t0 = time.time()
    shutil.rmtree(out, ignore_errors=True)
    os.makedirs(out, exist_ok=True)
    rc, log = java(CFR, src, '--outputdir', out, '--silent', 'true', '--comments', 'false')
    n = count_java(out)
    jadx_used = 0
    if n == 0:
        jo = os.path.join(TMP, 'jadx', unit)
        shutil.rmtree(jo, ignore_errors=True)
        jadx_out(src, jo)
        if os.path.isdir(jo):
            for dp, _dn, fs in os.walk(jo):
                for f in fs:
                    if not f.endswith('.java'):
                        continue
                    rel = os.path.relpath(os.path.join(dp, f), jo)
                    dst = os.path.join(out, rel)
                    os.makedirs(os.path.dirname(dst), exist_ok=True)
                    shutil.copyfile(os.path.join(dp, f), dst)
                    jadx_used += 1
        shutil.rmtree(jo, ignore_errors=True)
        n = count_java(out)
    io.open(done, 'w', encoding='utf-8').write(
        json.dumps({'unit': unit, 'java': n, 'cfrReturn': rc, 'jadx': jadx_used,
                    'seconds': round(time.time() - t0, 1), 'note': note}, ensure_ascii=False))
    return {'unit': unit, 'java': n, 'cfrReturn': rc, 'jadx': jadx_used,
            'seconds': round(time.time() - t0, 1), 'log': log[-300:] if n == 0 else '', 'note': note}


def safe(s):
    return re.sub(r'[^0-9A-Za-z._-]+', '_', s)


def zip_dir(src_dir, dst_jar):
    with zipfile.ZipFile(dst_jar, 'w', zipfile.ZIP_DEFLATED) as z:
        for dp, _dn, fs in os.walk(src_dir):
            for f in fs:
                p = os.path.join(dp, f)
                z.write(p, os.path.relpath(p, src_dir).replace('\\', '/'))


def process(archive, pool, jars_map, force=False):
    pkg = re.sub(r'-(uat-|deploy-)?home\.tar\.gz$', '', archive)
    st = jload(STATE, {})
    if not force and st.get(archive, {}).get('status') == 'done':
        print('[skip] %s (done)' % pkg)
        return
    pdir = os.path.join(EXTRACT, pkg)
    shutil.rmtree(pdir, ignore_errors=True)
    os.makedirs(pdir, exist_ok=True)
    t0 = time.time()
    apps, jobs, classes_dirs = [], [], {}
    jar_new = jar_dup = nclasses = 0
    jobs_lock = threading.Lock()

    def submit_jar(path, name, size):
        nonlocal jar_new, jar_dup
        h = hashlib.sha256()
        with io.open(path, 'rb') as f:
            for chunk in iter(lambda: f.read(1 << 20), b''):
                h.update(chunk)
        sha = h.hexdigest()
        with lock:
            known = jars_map.get(sha)
        if known:
            jar_dup += 1
            os.remove(path)
            return
        unit = safe(os.path.splitext(name)[0])
        with lock:
            if os.path.isdir(os.path.join(OUTSRC, unit)):
                unit = unit + '__' + sha[:8]
            jars_map[sha] = unit
        jar_new += 1
        with jobs_lock:
            jobs.append((path, unit))

    with tarfile.open(os.path.join(SRC, archive), mode='r|gz') as tf:
        for m in tf:
            if not m.isfile():
                continue
            n = m.name
            low = n.lower()
            if low.endswith('/web-inf/web.xml'):
                apps.append(n.split('/WEB-INF/')[0].rsplit('/', 1)[-1])
                continue
            if CLASSES in n.upper() and low.endswith('.class'):
                rel = n[n.upper().index(CLASSES) + len(CLASSES):]
                app = n.split('/WEB-INF/')[0].rsplit('/', 1)[-1]
                base = classes_dirs.setdefault(app, os.path.join(pdir, safe(app), 'classes'))
                dst = os.path.join(base, rel.replace('/', os.sep))
                os.makedirs(os.path.dirname(dst), exist_ok=True)
                f = tf.extractfile(m)
                if f is None:
                    continue
                with io.open(dst, 'wb') as o:
                    shutil.copyfileobj(f, o)
                nclasses += 1
                continue
            if '/web-inf/lib/' in low and low.endswith('.jar'):
                name = n.rsplit('/', 1)[-1]
                if not SEL.match(name):
                    continue
                dst = os.path.join(pdir, 'lib', name)
                os.makedirs(os.path.dirname(dst), exist_ok=True)
                f = tf.extractfile(m)
                if f is None:
                    continue
                with io.open(dst, 'wb') as o:
                    shutil.copyfileobj(f, o)
                submit_jar(dst, name, m.size)

    units = [u for _p, u in jobs]
    # 先跑 jar（重活），再跑各 app 的 classes；jar 必须等反编译完再删
    futs = [pool.submit(decompile, p, u, pkg) for p, u in jobs]
    results = []
    for fu in futs:
        r = fu.result()
        results.append(r)
        print('    jar  %-46s %5d java %s' % (r['unit'][:46], r['java'], '' if r['java'] else 'EMPTY'), flush=True)
    for p, _u in jobs:
        try:
            os.remove(p)
        except OSError:
            pass

    for app, cdir in classes_dirs.items():
        unit = safe(pkg + '~' + app)
        zj = os.path.join(TMP, unit + '.jar')
        os.makedirs(TMP, exist_ok=True)
        zip_dir(cdir, zj)
        r = decompile(zj, unit, pkg)
        os.remove(zj)
        shutil.rmtree(cdir, ignore_errors=True)
        results.append(r)
        print('    cls  %-46s %5d java %s' % (unit[:46], r['java'], '' if r['java'] else 'EMPTY'), flush=True)

    shutil.rmtree(pdir, ignore_errors=True)
    st = jload(STATE, {})
    st[archive] = {'status': 'done', 'package': pkg, 'apps': sorted(set(apps)), 'classes': nclasses,
                   'jarsSelected': jar_new + jar_dup, 'jarsNew': jar_new, 'jarsDup': jar_dup,
                   'units': [r['unit'] for r in results if r['java']], 'unitsEmpty': [r['unit'] for r in results if not r['java']],
                   'javaFiles': sum(r['java'] for r in results),
                   'seconds': round(time.time() - t0, 1)}
    with lock:
        jsave(STATE, st)
        jsave(JARS, jars_map)
    print('[done] %-24s apps=%-2d classes=%-6d jars(new/dup)=%d/%d java=%-6d %5.1fs' % (
        pkg, len(set(apps)), nclasses, jar_new, jar_dup, sum(r['java'] for r in results), time.time() - t0), flush=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--archives', default='', help='逗号分隔的包名关键字')
    ap.add_argument('--workers', type=int, default=5)
    ap.add_argument('--stage', default='all', choices=['all', 'status'])
    ap.add_argument('--force', action='store_true')
    a = ap.parse_args()

    st = jload(STATE, {})
    if a.stage == 'status':
        for k, v in sorted(st.items()):
            print('%-40s %-6s java=%-7d units=%-4d jars=%d/%d %.0fs' % (
                v.get('package', k), v.get('status'), v.get('javaFiles', 0), len(v.get('units', [])),
                v.get('jarsNew', 0), v.get('jarsSelected', 0), v.get('seconds', 0)))
        print('packages done:', len([v for v in st.values() if v.get('status') == 'done']))
        return

    for d in (EXTRACT, OUTSRC, TMP):
        os.makedirs(d, exist_ok=True)
    jars_map = jload(JARS, {})
    allarch = [f for f in sorted(os.listdir(SRC)) if f.endswith('.tar.gz')]
    if a.archives:
        keys = [x.strip() for x in a.archives.split(',') if x.strip()]
        allarch = [f for f in allarch if any(k in f for k in keys)]
    print('archives:', len(allarch), '| workers:', a.workers, '| jars known:', len(jars_map), flush=True)
    pool = ThreadPoolExecutor(max_workers=a.workers)
    for i, ar in enumerate(allarch, 1):
        print('=== [%d/%d] %s' % (i, len(allarch), ar), flush=True)
        try:
            process(ar, pool, jars_map, force=a.force)
        except Exception as e:
            st = jload(STATE, {})
            st[ar] = {'status': 'error', 'package': ar, 'error': '%s: %s' % (type(e).__name__, e)}
            jsave(STATE, st)
            print('!! %s -> %s' % (ar, e), flush=True)
    pool.shutdown(wait=True)
    jsave(STATE, {k: v for k, v in jload(STATE, {}).items()})


if __name__ == '__main__':
    main()
