"""Run the project's existing MockMvc/JUnit test against a disposable H2 database."""
import os
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

TEST = "R22ScopedSortingTest"
METHOD = "latestVisibleManualReportMovesOriginalCaseBeforePaginationWithoutMovingOnChecks"


def run(repo, negative):
    server = repo / "server"
    wrapper = "mvnw.cmd" if os.name == "nt" else "mvnw"
    if not (server / wrapper).is_file() or not (server / "src/test").is_dir():
        return "blocked", "未找到 server 的 Maven wrapper 或测试源码。", str(server)

    parent = os.environ.get("REGRESSION_TMP")
    if not parent and os.name == "nt" and len(tempfile.gettempdir()) > 95:
        parent = Path(__file__).resolve().parent
    with tempfile.TemporaryDirectory(prefix="r22-", dir=parent) as folder:
        work = Path(folder)
        for name in ["pom.xml", wrapper]:
            shutil.copy2(server / name, work / name)
        for name in ["src", ".mvn"]:
            shutil.copytree(server / name, work / name)
        test_dir = work / "src/test/java/com/uav/lowaltitude/modules/directory/api"
        shutil.copy2(Path(__file__).with_name(TEST + ".java"), test_dir / (TEST + ".java"))

        if negative:
            # Isolated regression: counting the latest automatic check as a human report.
            impl = work / "src/main/java/com/uav/lowaltitude/modules/device/infrastructure/DeviceMaintenanceRepository.java"
            original = impl.read_text(encoding="utf-8")
            guard = "WHERE mr.task_id=t.task_id AND mr.actor_id IS NOT NULL AND ("
            if original.count(guard) != 1:
                return "blocked", "对照代码版本不同，未执行变异。", impl.name
            impl.write_text(original.replace(guard, "WHERE mr.task_id=t.task_id AND ("), encoding="utf-8")

        # Allow dependency resolution per normal project settings; do not inherit a business DB.
        env = {k: v for k, v in os.environ.items() if not k.startswith(("SPRING_", "APP_", "POSTGRES_"))}
        if os.name == "nt":
            # Some workstations have two drive-qualified paths pasted together as one entry.
            # Spring probes optional tools on PATH during startup; keep only real directories
            # in this disposable process, without modifying the user's environment.
            path_key = next((k for k in env if k.upper() == "PATH"), "PATH")
            entries = [p.strip('"') for p in env.get(path_key, "").split(os.pathsep) if p]
            env[path_key] = os.pathsep.join(p for p in entries if os.path.isdir(p))
        cmd = [str(work / wrapper), "-B", "-q", "-Dstyle.color=never",
               "-Dtest=" + TEST + "#" + METHOD, "test"]
        if os.environ.get("REGRESSION_MAVEN_OFFLINE") == "1":
            cmd.insert(1, "-o")
        output = subprocess.run(cmd, cwd=work, env=env, capture_output=True,
                                encoding="utf-8", errors="replace", timeout=720)
        cases = []
        for report in (work / "target/surefire-reports").glob("TEST-*.xml"):
            cases.extend(node for node in ET.parse(report).iter("testcase")
                         if node.get("classname", "").endswith("." + TEST)
                         and node.get("name", "").startswith(METHOD))
        failures = [c for c in cases if c.find("failure") is not None or c.find("error") is not None]
        if failures:
            node = next(child for child in failures[0] if child.tag in ("failure", "error"))
            causes = [line.strip() for line in (node.text or "").splitlines() if "Caused by:" in line]
            message = causes[-1] if causes else node.get("message") or node.get("type") or ""
            if node.tag == "error" and "ApplicationContext" in (node.get("message") or ""):
                return "blocked", "Spring 测试上下文未启动，排序断言尚未运行。", message[:650]
            trace = [line.strip() for line in (node.text or "").splitlines() if "DeviceMaintenanceCaseApiTest." in line][:4]
            return "failed", f"JUnit 失败 {len(failures)}/{len(cases)} 例。", (message + " " + " ".join(trace))[:650]
        if output.returncode or len(cases) != 2 or any(c.find("skipped") is not None for c in cases):
            lines = (output.stdout + "\n" + output.stderr).splitlines()
            errors = [line for line in lines if "ERROR" in line][:3] or lines[-3:]
            return "blocked", f"未取得两次成功的参数化 JUnit 结果（实际 {len(cases)}）。", " ".join(errors)[:680]
        return ("passed", "MockMvc + H2，参数化用例 2/2 通过（1000、31000 毫秒）。",
                "原单再次人工上报后排在第一页；另一单在第二页；自动核验、重复请求及不可见计划均不能错误置顶。")
