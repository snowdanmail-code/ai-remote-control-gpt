"""Exercise the actual retry wrapper with mock Gradle, no network or keys."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]

class GradleDependencyRetryTest(unittest.TestCase):
    def run_case(self, messages):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            (p / "sleep").write_text("#!/bin/sh\nexit 0\n")
            (p / "sleep").chmod(0o755)
            (p / "fake").write_text(
                "#!/bin/bash\n"
                "n=$(cat count 2>/dev/null || echo 0)\n"
                "n=$((n+1)); echo \"$n\" > count\n"
                "line=$(sed -n \"${n}p\" messages)\n"
                "echo \"$line\"\n"
                "[ \"$line\" = OK ] || exit 17\n"
            )
            (p / "fake").chmod(0o755)
            (p / "messages").write_text("\n".join(messages)+"\n")
            result = subprocess.run(
                ["bash", str(ROOT/"tools/gradle_dependency_retry.sh"), str(p/"fake")],
                cwd=p, env={**os.environ,"PATH":str(p)+os.pathsep+os.environ["PATH"]},
                capture_output=True,text=True,timeout=10)
            return result.returncode, int((p/"count").read_text())
    def test_dependency_failure_can_recover(self):
        self.assertEqual((0,2),self.run_case(["Could not find a:b:1","OK"]))
    def test_non_dependency_failure_is_terminal(self):
        self.assertEqual((17,1),self.run_case(["Compilation error","OK"]))
    def test_android_unit_dependency_rate_limit_can_recover(self):
        self.assertEqual((0, 2), self.run_case([
            "Execution failed for task ':app:testDebugUnitTest'. "
            "Could not resolve all files. Received status code 429: Too Many Requests",
            "OK",
        ]))
    def test_retries_are_bounded(self):
        self.assertEqual((17,3),self.run_case(["Could not resolve a:b:1"]*3))
    def test_repository_access_denied_is_terminal(self):
        self.assertEqual((17, 1), self.run_case([
            "Could not resolve a:b:1. Received status code 403 from server: Forbidden",
            "OK",
        ]))
    def test_success_has_no_retry(self):
        self.assertEqual((0,1),self.run_case(["OK"]))
