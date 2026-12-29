"""B01. Combine evidence for one candidate version, without making a release decision."""
import argparse
import html
import json
import sys
import zipfile
from collections import Counter, defaultdict
from datetime import datetime
from pathlib import Path

STATUS = {"passed": "通过", "failed": "失败", "blocked": "受阻", "skipped": "跳过", "untested": "未测"}
SEVERITY = ("failed", "blocked", "untested", "skipped", "passed")
SOURCE = {"manual", "junit", "regression"}


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def save_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def inspect_artifact(path, kind):
    if not path.is_file() or path.stat().st_size == 0:
        return False
    with path.open("rb") as stream:
        prefix = stream.read(8192)
    if kind == "html":
        return b"<html" in prefix.lower() or b"<!doctype html" in prefix.lower()
    if kind == "pdf":
        return prefix.startswith(b"%PDF-")
    if kind == "xlsx":
        if not zipfile.is_zipfile(path):
            return False
        with zipfile.ZipFile(path) as book:
            return "xl/workbook.xml" in book.namelist()
    if kind == "png":
        return prefix.startswith(b"\x89PNG\r\n\x1a\n")
    if kind == "file":
        return True
    raise ValueError(f"未知附件类型 {kind}")


def checked_plan(plan):
    specs = {s["id"]: s for s in plan["checks"]}
    if not specs or len(specs) != len(plan["checks"]):
        raise ValueError("计划中的检查编号为空或重复")
    for spec in specs.values():
        if spec["source"] not in SOURCE:
            raise ValueError(f"未知来源 {spec['source']}")
    for chain in plan["chains"]:
        if not chain["checks"] or any(key not in specs for key in chain["checks"]):
            raise ValueError(f"流程 {chain['id']} 使用了空清单或未登记编号")
    return specs


def observe(row, spec, report, path, purpose):
    status = row.get("status", "untested")
    detail = str(row.get("detail") or "")
    evidence = str(row.get("evidence") or "").strip()
    if status not in STATUS:
        return "untested", f"无法识别的状态 {status}。{detail}"
    if status != "passed":
        return status, detail or evidence or "未给出原因"
    if not evidence:
        return "blocked", "通过记录缺少证据描述"
    if spec["source"] == "manual":
        required = ("reviewer", "observed_at", "environment")
        if not all(str(row.get(k) or "").strip() for k in required):
            return "blocked", "独立复验缺少复验人、时间或环境"
        try:
            when = datetime.fromisoformat(row["observed_at"].replace("Z", "+00:00"))
            if when.tzinfo is None:
                raise ValueError()
        except (AttributeError, ValueError):
            return "blocked", "复验时间须含时区"
        if report.get("purpose") != purpose or not spec.get("artifacts"):
            return "blocked", "缺少该次人工复验声明或计划要求的附件"
    for tag, kind in spec.get("artifacts", {}).items():
        filename = row.get("artifacts", {}).get(tag)
        if not isinstance(filename, str) or not filename or not inspect_artifact(path.parent / filename, kind):
            return "blocked", f"缺少或无法识别 {tag}（{kind}）证据"
    return status, detail


def compile_summary(plan, version, paths, purpose="current"):
    specs = checked_plan(plan)
    findings = defaultdict(list)
    notes = []
    for path in paths:
        try:
            report = read_json(path)
            if not isinstance(report, dict) or not isinstance(report.get("checks"), list):
                raise ValueError("报告缺少 checks 数组")
            source = report.get("source", "regression")
            if report.get("mode", "normal") != "normal":
                notes.append(f"{path.name} 未计入。模式 {report.get('mode')} 为错例对照或未知运行模式。")
                continue
            reported_purpose = report.get("purpose", "current" if source == "regression" else "")
            if report.get("version") != version or reported_purpose != purpose:
                notes.append(f"{path.name} 未计入。本次版本 {version}，报告版本 {report.get('version')}，用途 {reported_purpose or '未声明'}。")
                continue
            pending = []
            for row in report["checks"]:
                key = row["id"]
                if key not in specs or source != specs[key]["source"]:
                    notes.append(f"{path.name} 中 {key} 的编号或证据来源与计划不符。")
                    continue
                status, detail = observe(row, specs[key], report, path, purpose)
                seen = {"status": status, "detail": detail, "evidence": str(row.get("evidence") or ""),
                        "report": path.name}
                for field in ("counts", "exceptions", "artifacts", "reviewer", "observed_at", "environment"):
                    if field in row:
                        seen[field] = row[field]
                pending.append((key, seen))
            for key, seen in pending:
                if seen not in findings[key]:
                    findings[key].append(seen)
        except (OSError, KeyError, TypeError, ValueError, AttributeError, zipfile.BadZipFile) as exc:
            notes.append(f"{path.name} 读取失败。{exc}")
    checks = []
    for key, spec in specs.items():
        rows = findings[key]
        statuses = {r["status"] for r in rows}
        if not rows:
            status = "untested" if spec["source"] == "manual" else "blocked"
            reason = "未收到该版本的人工复验证据" if spec["source"] == "manual" else "缺少匹配当前版本的执行报告"
        elif len(statuses) > 1:
            status = "failed" if "failed" in statuses else "blocked"
            reason = "同一版本的证据结论有差异，须核对运行批次。"
        else:
            status = rows[0]["status"]
            reason = rows[0]["detail"] or rows[0]["evidence"]
        checks.append({"id": key, "label": spec["label"], "status": status, "reason": reason, "observations": rows})
    current = {c["id"]: c["status"] for c in checks}
    chains = []
    for chain in plan["chains"]:
        statuses = [current[key] for key in chain["checks"]]
        chains.append({**chain, "status": next(s for s in SEVERITY if s in statuses),
                       "outstanding": [key for key in chain["checks"] if current[key] != "passed"]})
    return {"project": plan["project"], "version": version, "purpose": purpose, "counts": dict(Counter(current.values())),
            "checks": checks, "chains": chains, "notes": notes}


def markdown(summary):
    def safe(value):
        return html.escape(str(value)).replace("|", "｜").replace("\r", " ").replace("\n", " ")

    title = {"current": "候选版本验收", "training": "训练样本演算", "historical": "历史记录复盘"}[summary["purpose"]]
    lines = [f"## {safe(summary['project'])} {title}", "", f"版本 {safe(summary['version'])}", "",
             "| 检查 | 状态 | 结果或待补项 | 证据来源 |", "|---|---|---|---|"]
    for check in summary["checks"]:
        sources = []
        for observed in check["observations"]:
            entry = safe(observed["report"])
            if observed["evidence"] and observed["evidence"] != check["reason"]:
                entry += " · " + safe(observed["evidence"])
            if observed.get("reviewer"):
                entry += " · " + safe(observed["reviewer"]) + " " + safe(observed.get("observed_at", ""))
            sources.append(entry)
        lines.append(f"| {safe(check['id'])} {safe(check['label'])} | {STATUS[check['status']]} | "
                     f"{safe(check['reason'])} | {' / '.join(sources) or '待补'} |")
    for chain in summary["chains"]:
        waiting = ", ".join(chain["outstanding"]) or "无"
        lines.extend(["", f"**{safe(chain['label'])}**　{STATUS[chain['status']]}。待核对项 {safe(waiting)}。"])
    if summary["notes"]:
        lines += ["", "输入说明", ""] + [f"- {safe(n)}" for n in summary["notes"]]
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--plan", type=Path, required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--purpose", choices=("current", "historical", "training"), default="current")
    parser.add_argument("--report", type=Path, action="append", default=[])
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--markdown", type=Path)
    parser.add_argument("--require-passed", action="append", default=[], help="明确要求当前环境必须通过的检查")
    parser.add_argument("--fail-on-failed", action="store_true")
    args = parser.parse_args()
    summary = compile_summary(read_json(args.plan), args.version, args.report, args.purpose)
    save_json(args.output, summary)
    if args.markdown:
        args.markdown.parent.mkdir(parents=True, exist_ok=True)
        args.markdown.write_text(markdown(summary), encoding="utf-8")
    print(json.dumps({"version": args.version, "counts": summary["counts"],
                      "chains": {c["id"]: c["status"] for c in summary["chains"]}}, ensure_ascii=False))
    states = {c["id"]: c["status"] for c in summary["checks"]}
    if any(states.get(k) != "passed" for k in args.require_passed):
        return 1
    return int(args.fail_on_failed and "failed" in states.values())


if __name__ == "__main__":
    sys.exit(main())
