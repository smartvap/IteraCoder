#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""逆向工程 API 冒烟测试：覆盖 /api/v1/reverse 全部 20 个端点（含正常与异常路径）。

用法：
    python tools/reverse_api_smoke.py                     # 连已启动的本机服务
    python tools/reverse_api_smoke.py --jar <jar路径>      # 服务未启动时自动拉起，跑完关闭
    python tools/reverse_api_smoke.py --report out.md      # 另存 Markdown 报告

约定（与 ReverseJobController 一致）：
    - 响应体 ApiResponse{code,data,msg}，code=0 成功；
    - 业务拒绝统一 code=500 + msg；源码越界 403 / 不存在 404 / 类型不支持 415；
    - 本地 profile 默认 jwt.enabled=false（免登录），无需 token。

仅依赖标准库。测试会创建并删除一条逆向作业（源为仓库内某个模块 jar），
副作用只落在 --work-root 指定的临时目录。
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

RESULTS = []


def check(name, ok, detail=""):
    RESULTS.append({"name": name, "ok": bool(ok), "detail": str(detail)})
    print(("  [PASS] " if ok else "  [FAIL] ") + name + (("  -> " + str(detail)) if detail else ""))
    return ok


def http(method, base, path, body=None, timeout=30, raw=False):
    """返回 (status, payload, headers)；payload 默认尝试 JSON，失败返回 bytes。"""
    data = None
    headers = {"Accept": "*/*"}
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(base + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            content = r.read()
            hdrs = dict(r.headers)
            code = r.status
    except urllib.error.HTTPError as e:
        content = e.read()
        hdrs = dict(e.headers)
        code = e.code
    if raw:
        return code, content, hdrs
    try:
        return code, json.loads(content.decode("utf-8")), hdrs
    except Exception:
        return code, content, hdrs


def rev(base, method, path, body=None, timeout=30, raw=False):
    return http(method, base, "/api/v1/reverse" + path, body=body, timeout=timeout, raw=raw)


def api_ok(resp):
    status, payload, _ = resp
    return status == 200 and isinstance(payload, dict) and payload.get("code") == 0


def wait_up(base, seconds=180):
    for _ in range(seconds):
        try:
            with urllib.request.urlopen(base + "/", timeout=2) as r:
                if r.status == 200:
                    return True
        except Exception:
            time.sleep(1)
    return False


def make_demo_source(agent_hub_dir, out_dir):
    """用仓库里已构建的模块 jar 造一个“部署包目录”（目录输入，顶层 jar 即反编译单元）。"""
    for mod in ("agent-hub-dbaccess", "agent-hub-reverse", "agent-hub-server"):
        target = os.path.join(agent_hub_dir, mod, "target")
        if not os.path.isdir(target):
            continue
        jars = sorted(f for f in os.listdir(target) if f.endswith(".jar"))
        if not jars:
            continue
        os.makedirs(out_dir, exist_ok=True)
        dst = os.path.join(out_dir, "csp-demo.jar")
        shutil.copyfile(os.path.join(target, jars[0]), dst)
        return out_dir
    return None


def first_java_path(node):
    if not node:
        return None
    if not node.get("dir"):
        return node.get("path")
    for child in node.get("children") or []:
        found = first_java_path(child)
        if found:
            return found
    return None


def tail_sse(base, body, seconds=45, max_lines=40):
    """读取 SSE 若干行（到 done 事件或超时）。"""
    req = urllib.request.Request(
        base + "/api/v1/reverse/chat/stream",
        data=json.dumps(body).encode("utf-8"),
        headers={"Content-Type": "application/json", "Accept": "text/event-stream"},
        method="POST")
    events = []
    deadline = time.time() + seconds
    try:
        with urllib.request.urlopen(req, timeout=seconds) as r:
            buffer = b""
            while time.time() < deadline and len(events) < max_lines:
                chunk = r.readline()
                if not chunk:
                    break
                line = chunk.decode("utf-8", "replace").strip()
                if line.startswith("event:"):
                    events.append(line)
                    if line.endswith("done"):
                        break
    except Exception as e:  # noqa: BLE001
        events.append("EXC " + str(e))
    return events


def run(args):
    base = args.base_url.rstrip("/")
    agent_hub_dir = os.path.abspath(args.agent_hub_dir)
    work_root = args.work_root or os.path.join(agent_hub_dir, "..", "..", "..", "temp", "reverse-smoke-work")
    work_root = os.path.abspath(work_root)
    server = None

    if not wait_up(base, seconds=3):
        if not args.jar:
            print("[ERROR] 服务未启动，且未提供 --jar 自动拉起。先运行 run-reverse-local.bat 或加 --jar。")
            return 2
        print("[INFO] 启动服务: java -jar %s" % args.jar)
        os.makedirs(work_root, exist_ok=True)
        env = dict(os.environ)
        env["AGENTHUB_REVERSE_WORK_ROOT"] = work_root
        env["AGENTHUB_REVERSE_PYTHON_EXECUTABLE"] = args.python or sys.executable
        log = open(os.path.join(os.path.dirname(args.jar), "smoke-server.log"), "w", encoding="utf-8")
        server = subprocess.Popen(["java", "-jar", args.jar], cwd=agent_hub_dir, env=env,
                                  stdout=log, stderr=subprocess.STDOUT)
        if not wait_up(base, seconds=180):
            print("[ERROR] 服务启动失败，日志: %s" % log.name)
            return 2
        print("[INFO] 服务已就绪: %s" % base)

    job_id = None
    try:
        # ---------- 1. 服务与列表 ----------
        status, payload, _ = http("GET", base, "/")
        check("GET / （服务存活）", status == 200, "http=%s" % status)

        resp = rev(base, "GET", "/jobs?pageNum=1&pageSize=5")
        check("GET /jobs 分页列表", api_ok(resp) and "records" in resp[1].get("data", {}),
              "total=%s" % (resp[1].get("data", {}).get("total") if api_ok(resp) else resp[1]))

        resp = rev(base, "GET", "/jobs?name=__no_such_job__&status=FAILED")
        check("GET /jobs 筛选（name+status）", api_ok(resp) and resp[1]["data"]["total"] == 0,
              "total=%s" % resp[1].get("data", {}).get("total"))

        resp = rev(base, "GET", "/jobs/999999999")
        check("GET /jobs/{id} 不存在 → code=500", resp[0] == 200 and resp[1].get("code") == 500,
              resp[1].get("msg") if isinstance(resp[1], dict) else resp[1])

        resp = rev(base, "GET", "/models")
        models = resp[1].get("data") if api_ok(resp) else []
        avail = [m.get("name") for m in (models or []) if m.get("available")]
        check("GET /models 模型列表", api_ok(resp) and isinstance(models, list),
              "count=%s available=%s" % (len(models or []), avail[:4]))

        # ---------- 2. 来源浏览 ----------
        resp = rev(base, "GET", "/source/browse")
        roots = resp[1].get("data", {}).get("dirs") if api_ok(resp) else []
        check("GET /source/browse（空 path → 盘符根）", api_ok(resp) and len(roots or []) >= 1,
              [r.get("name") for r in (roots or [])])

        demo_dir = make_demo_source(agent_hub_dir, os.path.join(work_root, "demo-src"))
        if demo_dir is None:
            check("准备示例部署包", False, "仓库内未找到已构建 jar，请先 mvn package")
            return 2
        resp = rev(base, "GET", "/source/browse?path=" + urllib.parse.quote(demo_dir))
        entries = resp[1].get("data", {}).get("files") if api_ok(resp) else []
        check("GET /source/browse?path=（列出包文件）", api_ok(resp) and any(
            e.get("name") == "csp-demo.jar" for e in (entries or [])), demo_dir)

        bogus = os.path.join(work_root, "no_such_dir_xyz")
        resp = rev(base, "GET", "/source/browse?path=" + urllib.parse.quote(bogus))
        check("GET /source/browse 不存在路径 → code=500", resp[1].get("code") == 500,
              resp[1].get("msg"))

        # ---------- 3. 创建作业 ----------
        resp = rev(base, "POST", "/jobs", {"name": "smoke-noauth", "sourcePath": demo_dir,
                                           "authorized": False})
        check("POST /jobs 未授权 → code=500", resp[1].get("code") == 500, resp[1].get("msg"))

        name = "smoke-%s" % time.strftime("%H%M%S")
        resp = rev(base, "POST", "/jobs", {"name": name, "sourcePath": demo_dir,
                                           "sourceType": "DIR", "authorized": True, "options": {}})
        created = resp[1].get("data") if api_ok(resp) else None
        ok = bool(created) and isinstance(created, list) and created[0].get("id")
        check("POST /jobs 创建作业", ok, [(j.get("jobNo"), j.get("status")) for j in (created or [])])
        if not ok:
            return 2
        job_id = created[0]["id"]

        # ---------- 4. 等待流水线完成 ----------
        deadline = time.time() + args.job_timeout
        detail = {}
        while time.time() < deadline:
            resp = rev(base, "GET", "/jobs/%d" % job_id)
            detail = resp[1].get("data") or {}
            if detail.get("status") in ("DONE", "FAILED", "CANCELED"):
                break
            time.sleep(2)
        check("流水线执行至终态", detail.get("status") == "DONE",
              "status=%s stage=%s classes=%s edges=%s err=%s" % (
                  detail.get("status"), detail.get("stage"), detail.get("classCount"),
                  detail.get("edgeCount"), detail.get("errorMsg")))

        # ---------- 5. 回执/产物/日志/类索引 ----------
        resp = rev(base, "GET", "/jobs/%d/receipts" % job_id)
        receipts = resp[1].get("data") or []
        stages = [(r.get("stage"), r.get("status")) for r in receipts]
        check("GET /jobs/{id}/receipts 六阶段回执", api_ok(resp) and len(receipts) >= 5, stages)

        resp = rev(base, "GET", "/jobs/%d/artifacts" % job_id)
        artifacts = resp[1].get("data") or []
        kinds = [(a.get("id"), a.get("kind"), a.get("bytes")) for a in artifacts]
        html_art = next((a for a in artifacts if a.get("kind") == "HTML_STANDALONE"), None)
        json_art = next((a for a in artifacts if a.get("kind") == "JSON_INDEX"), None)
        check("GET /jobs/{id}/artifacts 产物登记", api_ok(resp) and html_art and json_art, kinds)

        resp = rev(base, "GET", "/jobs/%d/logs?tail=10" % job_id)
        logdata = resp[1].get("data") or {}
        check("GET /jobs/{id}/logs", api_ok(resp) and len(logdata.get("lines") or []) > 0,
              "lines=%s" % len(logdata.get("lines") or []))

        resp = rev(base, "GET", "/jobs/%d/classes?kw=&limit=5" % job_id)
        classes = resp[1].get("data") or []
        check("GET /jobs/{id}/classes 类索引", api_ok(resp) and len(classes) > 0,
              [(c.get("name"), c.get("filePath")) for c in classes[:2]])

        resp = rev(base, "GET", "/jobs/%d/tool-calls" % job_id)
        check("GET /jobs/{id}/tool-calls 审计", api_ok(resp) and isinstance(resp[1].get("data"), list),
              "rows=%s" % len(resp[1].get("data") or []))

        # ---------- 6. 源码查看/下载 ----------
        resp = rev(base, "GET", "/jobs/%d/source/tree" % job_id)
        tree = resp[1].get("data")
        java_path = first_java_path(tree)
        check("GET /jobs/{id}/source/tree 目录树", api_ok(resp) and java_path is not None,
              "first=%s" % java_path)

        if java_path:
            resp = rev(base, "GET", "/jobs/%d/source?path=%s&startLine=1&endLine=10"
                       % (job_id, urllib.parse.quote(java_path)))
            view = resp[1].get("data") or {}
            check("GET /jobs/{id}/source 在线看源码", api_ok(resp) and bool(view.get("lines")),
                  "lines=%s truncated=%s" % (view.get("totalLines"), view.get("truncated")))

        resp = rev(base, "GET", "/jobs/%d/source?path=%s" % (job_id, urllib.parse.quote("../../secret.txt")))
        check("GET /jobs/{id}/source 越界 → 403", resp[1].get("code") == 403, resp[1].get("msg"))

        status, content, headers = rev(base, "GET", "/jobs/%d/source/download" % job_id, raw=True)
        check("GET /jobs/{id}/source/download zip 流", status == 200 and content[:2] == b"PK",
              "bytes=%s" % len(content))

        # ---------- 7. 产物下载与预览 ----------
        if json_art:
            status, content, _ = rev(base, "GET", "/artifacts/%d/download" % json_art["id"], raw=True)
            check("GET /artifacts/{id}/download", status == 200 and len(content) == json_art.get("bytes"),
                  "bytes=%s" % len(content))

        if html_art:
            resp = rev(base, "POST", "/artifacts/%d/preview-token" % html_art["id"])
            token = (resp[1].get("data") or {}).get("token")
            check("POST /artifacts/{id}/preview-token", api_ok(resp) and bool(token), token)
            if token:
                status, content, headers = http("GET", base,
                                                "/api/v1/reverse/artifacts/preview/" + token, raw=True)
                ctype = headers.get("Content-Type", "")
                check("GET /artifacts/preview/{token} text/html", status == 200 and "text/html" in ctype,
                      "bytes=%s ctype=%s" % (len(content), ctype))
                status, _, _ = http("GET", base, "/api/v1/reverse/artifacts/preview/bad-token", raw=True)
                check("GET /artifacts/preview 非法 token → 404", status == 404, "http=%s" % status)

        # ---------- 8. 问答 ----------
        resp = rev(base, "POST", "/chat", {"jobId": job_id, "question": "这个系统有哪些模块？"},
                   timeout=args.chat_timeout)
        chat = resp[1].get("data") if isinstance(resp[1], dict) else None
        check("POST /chat 结构问答", resp[1].get("code") == 0 and chat is not None,
              "model=%s len=%s toolCalls=%s" % (
                  (chat or {}).get("model"), len((chat or {}).get("content") or ""),
                  len((chat or {}).get("toolCalls") or [])))

        events = tail_sse(base, {"jobId": job_id, "question": "这个作业反编译了多少个类？"},
                          seconds=min(args.chat_timeout, 60))
        check("POST /chat/stream SSE", any(e.startswith("event:") for e in events),
              events[:6])

        # ---------- 9. 重跑/取消/删除 ----------
        resp = rev(base, "POST", "/jobs/%d/rerun" % job_id)
        check("POST /jobs/{id}/rerun", api_ok(resp), resp[1].get("msg"))

        resp = rev(base, "POST", "/jobs/%d/cancel" % job_id)
        check("POST /jobs/{id}/cancel", api_ok(resp), resp[1].get("msg"))

        resp = rev(base, "DELETE", "/jobs/%d" % job_id)
        check("DELETE /jobs/{id}", api_ok(resp), resp[1].get("msg"))

        resp = rev(base, "GET", "/jobs/%d" % job_id)
        check("删除后 GET /jobs/{id} → code=500", resp[1].get("code") == 500, resp[1].get("msg"))
        job_id = None
    finally:
        if server is not None:
            subprocess.run(["taskkill", "/PID", str(server.pid), "/T", "/F"],
                           capture_output=True)

    passed = sum(1 for r in RESULTS if r["ok"])
    failed = len(RESULTS) - passed
    print("\n===== 逆向 API 冒烟结果: PASS=%d FAIL=%d =====" % (passed, failed))

    if args.report:
        with open(args.report, "w", encoding="utf-8") as f:
            f.write("# 逆向工程 API 冒烟报告\n\n")
            f.write("Base: `%s`  \n时间: %s  \n结果: PASS=%d FAIL=%d\n\n"
                    % (base, time.strftime("%Y-%m-%d %H:%M:%S"), passed, failed))
            f.write("| 用例 | 结果 | 详情 |\n|---|---|---|\n")
            for r in RESULTS:
                detail = r["detail"].replace("|", "\\|").replace("\n", " ")
                f.write("| %s | %s | %s |\n" % (r["name"], "PASS" if r["ok"] else "FAIL", detail))
        print("报告已写入: %s" % args.report)
    return 1 if failed else 0


def main():
    parser = argparse.ArgumentParser(description="逆向工程 API 冒烟测试")
    parser.add_argument("--base-url", default="http://127.0.0.1:8980")
    parser.add_argument("--jar", help="agent-hub-server 可执行 jar；提供时服务未启动会自动拉起")
    parser.add_argument("--agent-hub-dir", default=os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    parser.add_argument("--work-root", help="逆向副产物根目录（默认仓库 temp/reverse-smoke-work）")
    parser.add_argument("--python", help="流水线 python 解释器（默认本脚本解释器）")
    parser.add_argument("--job-timeout", type=int, default=300)
    parser.add_argument("--chat-timeout", type=int, default=180)
    parser.add_argument("--report", help="Markdown 报告输出路径")
    args = parser.parse_args()
    return run(args)


if __name__ == "__main__":
    sys.exit(main())
