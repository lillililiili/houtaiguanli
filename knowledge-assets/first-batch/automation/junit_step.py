"""B02. Run one test command and collect only JUnit XML created or rewritten by that run."""
import argparse
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

from acceptance import save_json


def snapshots(directory):
    stamps = {}
    for path in directory.rglob("TEST-*.xml"):
        stat = path.stat()
        stamps[path] = (stat.st_size, stat.st_mtime_ns, stat.st_ctime_ns, stat.st_ino)
    return stamps


def decode(paths):
    counts = dict(tests=0, passed=0, failures=0, errors=0, skipped=0)
    exceptions = []
    for path in paths:
        root = ET.parse(path).getroot()
        local = lambda node: node.tag.rsplit("}", 1)[-1]
        if local(root) not in {"testsuite", "testsuites"}:
            raise ValueError(f"{path.name} 缺少 JUnit 套件")
        for suite in (n for n in root.iter() if local(n) == "testsuite"):
            cases = [c for c in suite if local(c) == "testcase"]
            if not cases and any(local(c) == "testsuite" for c in suite):
                continue
            subtotal = dict(tests=0, passed=0, failures=0, errors=0, skipped=0)
            for case in cases:
                state = "passed"
                for child in case:
                    mark = {"failure": "failures", "error": "errors", "skipped": "skipped"}.get(local(child))
                    if mark:
                        state = mark
                        exceptions.append({"suite": suite.get("name"), "test": case.get("name"),
                                           "status": mark, "reason": (child.get("message") or "").partition("\n")[0][:500]})
                        break
                subtotal[state] += 1
                subtotal["tests"] += 1
            for key in ("tests", "failures", "errors", "skipped"):
                if key in suite.attrib and int(suite.get(key)) != subtotal[key]:
                    raise ValueError(f"{path.name} 的 {key} 合计与逐条用例不一致")
            for key in counts:
                counts[key] += subtotal[key]
    return counts, exceptions


def run(prefix, version, directory, output, command, purpose="current"):
    before = snapshots(directory)
    detail = ""
    try:
        rc = subprocess.run(command, check=False).returncode
    except OSError as exc:
        rc = None
        detail = str(exc)
    now = snapshots(directory)
    changed = sorted(path for path, stamp in now.items() if before.get(path) != stamp)
    counts, exceptions = {}, []
    status = "blocked"
    try:
        counts, exceptions = decode(changed)
        if rc is None:
            detail = f"测试命令未启动。{detail}"
        elif rc != 0 or counts["failures"] or counts["errors"]:
            status = "failed"
            detail = f"命令退出码 {rc}。"
        elif not counts["tests"]:
            detail = "该命令没有生成包含用例的新 JUnit XML。"
        elif counts["skipped"]:
            status = "skipped"
            detail = "套件包含跳过项。"
        else:
            status = "passed"
        if counts["tests"]:
            detail += " 共 {tests} 项，通过 {passed}，失败 {failures}，错误 {errors}，跳过 {skipped}。".format(**counts)
    except (OSError, ValueError, ET.ParseError) as exc:
        status = "failed" if rc not in (0, None) else "blocked"
        detail = f"命令退出码 {rc}，JUnit 无法核对。{exc}"
    check = {"id": prefix, "status": status, "evidence": f"本次生成或覆写 {len(changed)} 份 JUnit XML",
             "detail": detail, "counts": counts, "exceptions": exceptions}
    save_json(output, {"version": version, "source": "junit", "purpose": purpose, "checks": [check]})
    print(f"{prefix} {status}. {detail}")
    return 0 if status in ("skipped", "passed") else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--id", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--purpose", choices=("current", "training"), default="current")
    parser.add_argument("--reports", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    command = args.command[1:] if args.command[:1] == ["--"] else args.command
    if not command:
        parser.error("在 -- 后写测试命令及参数")
    return run(args.id, args.version, args.reports, args.output, command, args.purpose)


if __name__ == "__main__":
    sys.exit(main())
