import os
from pathlib import Path
import subprocess
import tempfile
import unittest


class AuthPreflightTest(unittest.TestCase):
    def run_failure(self, message, expected_attempts):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "gradle").mkdir()
            (root / "gradle/libs.versions.toml").touch()
            for name, script in {
                "gradlew": 'echo attempt >> count; echo "$MESSAGE"; exit 17',
                "sleep": 'echo "$1" >> delays',
            }.items():
                tool = root / name
                tool.write_text("#!/bin/sh\n" + script + "\n")
                tool.chmod(0o700)
            env = dict(os.environ, FP_AUTH_PREFLIGHT="true", PATH=folder + ":" + os.environ["PATH"],
                       MESSAGE=message, GITHUB_STEP_SUMMARY=str(root / "summary"))
            result = subprocess.run(["bash", Path(__file__).resolve().with_name("run_gradle_with_backoff.sh")],
                                    cwd=folder, env=env, capture_output=True)
            self.assertEqual(result.returncode, 17)
            self.assertEqual(len((root / "count").read_text().splitlines()), expected_attempts)
            if expected_attempts == 3:
                self.assertEqual((root / "delays").read_text().splitlines(), ["60", "120"])
                summary = (root / "summary").read_text()
                self.assertIn("repo.maven.apache.org", summary)
                self.assertNotIn("private-path", summary)

    def test_throttle_is_bounded(self):
        self.run_failure("Could not GET https://repo.maven.apache.org/private-path Received status code 429", 3)

    def test_assertion_compile_and_non_throttle_stop_immediately(self):
        for message in ("AssertionError: HTTP 429", "Compilation failed", "Could not resolve plugin"):
            with self.subTest(message=message):
                self.run_failure(message, 1)
        runner = Path(__file__).with_name("run_runtime_e2e.sh").read_text()
        self.assertIn("./gradlew --no-daemon :app:connectedDebugAndroidTest", runner)
        self.assertNotIn("run_gradle_with_backoff", runner)


if __name__ == "__main__":
    unittest.main()
