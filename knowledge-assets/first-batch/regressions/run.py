"""Run R22/R25, fail closed on missing evidence, and write one versioned JSON report."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.dont_write_bytecode = True
import r22

HERE = Path(__file__).resolve().parent
IDS = ("R22", "R25")
STATES = ("passed", "failed", "blocked", "skipped")


def check(check_id, status, evidence, detail):
    return {"id": check_id, "status": status, "evidence": evidence, "detail": detail}


def execute_adapter(identifier, command, cwd, timeout):
    # Adapters are trusted local programs chosen by the caller. Shell expansion is disabled.
    proc = subprocess.run(command, cwd=cwd, capture_output=True, timeout=timeout,
                          encoding="utf-8", errors="replace")
    try:
        payload = json.loads(proc.stdout.strip().splitlines()[-1])
        state = payload["status"]
        if state not in STATES or not all(isinstance(payload[k], str) and payload[k].strip() for k in ("evidence", "detail")):
            raise ValueError("状态或证据字段无效")
    except (ValueError, KeyError, TypeError, IndexError) as err:
        return check(identifier, "blocked", "适配程序没有返回约定的结果。", str(err))
    if state == "passed" and proc.returncode:
        return check(identifier, "blocked", "退出码与成功声明冲突。", f"退出码 {proc.returncode}")
    return check(identifier, state, payload["evidence"], payload["detail"])


def run_one(identifier, args, adapter):
    try:
        if adapter is not None:
            cmd = adapter[identifier]
            if not isinstance(cmd, list) or not cmd or not all(isinstance(s, str) for s in cmd):
                raise ValueError("命令须为非空字符串数组")
            values = {"{python}": sys.executable, "{project}": str(args.project_root),
                      "{frontend}": str(args.frontend_root), "{version}": args.version,
                      "{case}": identifier, "{mode}": "negative" if args.negative_control else "normal"}
            return execute_adapter(identifier, [values.get(s, s) for s in cmd], args.adapter.parent, 750)
        if identifier == "R22":
            return check(identifier, *r22.run(args.project_root, args.negative_control))
        if not (args.frontend_root / "src/pages/EvidencePage.vue").is_file():
            return check(identifier, "blocked", "未找到业务前端源码。", "指定 --frontend-root 指向实际 Vue 项目。")
        cmd = ["node", str(HERE / "r25.cjs"), str(args.frontend_root)]
        if args.negative_control:
            cmd.append("--negative-control")
        return execute_adapter(identifier, cmd, HERE, 240)
    except (OSError, KeyError, TypeError, ValueError, subprocess.TimeoutExpired) as err:
        return check(identifier, "blocked", "依赖、路径或运行条件未就绪。", str(err)[:600])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--version", required=True)
    parser.add_argument("--project-root", type=Path, default=HERE.parents[2])
    parser.add_argument("--frontend-root", type=Path, default=None)
    parser.add_argument("--adapter", type=Path, help="替换两项检查的本地可信程序清单")
    parser.add_argument("--negative-control", action="store_true",
                        help="在隔离副本/HTTP 夹具中引入错误；正确检测时两项均应 failed")
    args = parser.parse_args()
    args.project_root = args.project_root.resolve()
    sibling = args.project_root.parent / "rwurenji" / "_rong" / "dongying-vue"
    args.frontend_root = (args.frontend_root or sibling).resolve()
    adapter = None
    purpose = "current"
    if args.adapter:
        args.adapter = args.adapter.resolve()
        try:
            adapter = json.loads(args.adapter.read_text(encoding="utf-8-sig"))
            if not isinstance(adapter, dict):
                raise ValueError("清单格式应为对象")
            purpose = adapter.get("purpose", "training")
            if purpose not in ("current", "training", "historical"):
                raise ValueError("purpose 须为 current、training 或 historical")
        except (ValueError, OSError) as error:
            parser.error(str(error))
    with ThreadPoolExecutor(max_workers=2) as pool:
        rows = list(pool.map(lambda identifier: run_one(identifier, args, adapter), IDS))
    result = {"version": args.version, "checks": rows, "purpose": purpose,
              "mode": "negative-control" if args.negative_control else "normal"}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", delete=False, dir=args.output.parent) as out:
        json.dump(result, out, ensure_ascii=False, indent=2)
        out.write("\n")
    os.replace(out.name, args.output)
    print(" / ".join(row["id"] + "=" + row["status"] for row in rows))
    if any(row["status"] == "failed" for row in rows):
        return 1
    return 0 if all(row["status"] == "passed" for row in rows) else 2


if __name__ == "__main__":
    sys.exit(main())
