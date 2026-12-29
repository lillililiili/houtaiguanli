import json
import sys
import tempfile
import unittest
from pathlib import Path

from acceptance import compile_summary, save_json
from junit_step import run


class CandidateEvidenceTests(unittest.TestCase):
    def setUp(self):
        workspace = tempfile.TemporaryDirectory()
        self.addCleanup(workspace.cleanup)
        self.root = Path(workspace.name)
        self.specs = [{"id": "R22", "source": "regression", "label": "排序"},
                      {"id": "R25", "source": "regression", "label": "详情定位"},
                      {"id": "M", "source": "manual", "label": "下载", "artifacts": {"page": "html", "file": "pdf"}}]
        self.plan = {"project": "测试夹具", "checks": self.specs, "chains": [{"id": "end", "label": "全程",
                    "checks": ["R22", "R25", "M"]}]}

    def write(self, name, checks, **values):
        path = self.root / name
        save_json(path, {"version": "v1", "checks": checks, **values})
        return path

    def test_automatic_and_independent_evidence(self):
        auto = self.write("r.json", [{"id": k, "status": "passed", "evidence": "assert IDs"} for k in ("R22", "R25")])
        manual = {"id": "M", "status": "passed", "reviewer": "独立测试角色", "environment": "临时验收",
                  "observed_at": "2026-10-20T12:00:00+08:00", "evidence": "编号一致",
                  "artifacts": {"page": "result.html", "file": "download.pdf"}}
        path = self.write("m.json", [manual], purpose="current", source="manual")
        self.assertEqual(compile_summary(self.plan, "v1", [auto])["chains"][0]["status"], "untested")
        for name, body, expected in [("result.html", b"<html>readback</html>", "blocked"),
                                     ("download.pdf", b"<html>login</html>", "blocked"),
                                     ("download.pdf", b"%PDF-1.4 test fixture", "passed")]:
            (self.root / name).write_bytes(body)
            result = compile_summary(self.plan, "v1", [auto, path, path])
            self.assertEqual(result["chains"][0]["status"], expected)
            self.assertEqual(len(result["checks"][-1]["observations"]), 1)
        manual.pop("reviewer")
        path = self.write("m.json", [manual], purpose="current", source="manual")
        self.assertEqual(compile_summary(self.plan, "v1", [auto, path])["checks"][-1]["status"], "blocked")

    def test_wrong_version_training_historical_and_unreadable(self):
        passed = [{"id": "R22", "status": "passed", "evidence": "fixture"}]
        paths = [self.write("old.json", passed, version="v0"),
                 self.write("history.json", passed, purpose="historical"),
                 self.write("negative.json", passed, mode="negative-control"),
                 self.write("training.json", passed, purpose="training"), self.root / "absent.json"]
        self.assertEqual(compile_summary(self.plan, "v1", paths)["checks"][0]["status"], "blocked")
        self.assertEqual(len(compile_summary(self.plan, "v1", paths)["notes"]), 5)
        self.assertEqual(compile_summary(self.plan, "v1", paths, "training")["checks"][0]["status"], "passed")
        invalid = self.write("broken.json", [*passed, None])
        self.assertEqual(compile_summary(self.plan, "v1", [invalid])["checks"][0]["status"], "blocked")

    def test_failed_other_check_survives_unavailable_frontend(self):
        path = self.write("r.json", [{"id": "R22", "status": "failed", "evidence": "旧排序复现"},
                                     {"id": "R25", "status": "blocked", "detail": "前台不在此仓库"}])
        result = compile_summary(self.plan, "v1", [path])
        self.assertEqual([c["status"] for c in result["checks"]], ["failed", "blocked", "untested"])
        self.assertEqual(result["chains"][0]["status"], "failed")

    def test_skip_unknown_and_conflict(self):
        path = self.write("r.json", [{"id": "R22", "status": "skipped", "detail": "fixture unavailable"},
                                     {"id": "R25", "status": "maybe"}])
        result = compile_summary(self.plan, "v1", [path])
        self.assertEqual([c["status"] for c in result["checks"]][:2], ["skipped", "untested"])
        duplicate = self.write("second.json", [{"id": "R22", "status": "passed", "evidence": "later result"}])
        self.assertEqual(compile_summary(self.plan, "v1", [path, duplicate])["checks"][0]["status"], "blocked")

    def invoke(self, bits, exitcode=0):
        runner = self.root / "test_command.py"
        runner.write_text("from pathlib import Path\n" + bits + f"\nraise SystemExit({exitcode})", encoding="utf8")
        result = self.root / "junit.json"
        rc = run("J", "v1", self.root, result, [sys.executable, str(runner)])
        return rc, json.loads(result.read_text(encoding="utf8"))["checks"][0]

    def xml_command(self, content):
        return f"Path({str(self.root / 'TEST-one.xml')!r}).write_text({content!r}, encoding='utf8')"

    def test_junit_preserves_failure_error_and_skip(self):
        xml = ('<testsuite tests="4" failures="1" errors="1" skipped="1"><testcase name="ok"/>'
               '<testcase name="bad"><failure message="mismatch"/></testcase><testcase name="broken"><error/></testcase>'
               '<testcase name="external"><skipped message="hardware offline"/></testcase></testsuite>')
        rc, check = self.invoke(self.xml_command(xml), 1)
        self.assertEqual((rc, check["status"]), (1, "failed"))
        self.assertEqual(check["counts"], {"tests": 4, "passed": 1, "failures": 1, "errors": 1, "skipped": 1})
        self.assertEqual(check["exceptions"][2]["reason"], "hardware offline")

    def test_junit_partial_and_stale_xml(self):
        xml = '<testsuite tests="2" skipped="1"><testcase name="ok"/><testcase name="later"><skipped/></testcase></testsuite>'
        rc, check = self.invoke(self.xml_command(xml))
        self.assertEqual((rc, check["status"], check["counts"]["passed"]), (0, "skipped", 1))
        rc, check = self.invoke("pass")
        self.assertEqual((rc, check["status"]), (1, "blocked"))

    def test_command_failure_without_xml_and_invalid_junit(self):
        rc, check = self.invoke("pass", 4)
        self.assertEqual((rc, check["status"]), (1, "failed"))
        for xml in ("<broken/>", "<testsuite tests='2'><testcase/></testsuite>"):
            rc, check = self.invoke(self.xml_command(xml))
            self.assertEqual((rc, check["status"]), (1, "blocked"))


if __name__ == "__main__":
    unittest.main()
