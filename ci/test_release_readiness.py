import json
import tempfile
import unittest
from pathlib import Path

from release_readiness import inventory


class ReleaseReadinessTests(unittest.TestCase):
    def test_missing_configuration_cannot_be_approved(self):
        with tempfile.TemporaryDirectory() as d:
            result = inventory(d)
            codes = {r["code"] for r in result["staticBlockers"]}
            self.assertFalse(result["releaseApproved"])
            self.assertEqual(result["status"], "blocked")
            self.assertIn("RELEASE_AUTH_DISABLED", codes)
            self.assertIn("EXERCISE_CATALOG_UNVERIFIED", codes)
            self.assertIn("SERVER_LOCK_MISSING", codes)
            self.assertIn("FP16", {r["id"] for r in result["manualEvidenceRequired"]})

    def test_detects_disabled_auth_unreviewed_catalog_and_release_stub(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            paths = {
                "app/src/release/java/com/haebi/fitpartner/onboarding/PlatformAuth.kt": "override val available = false",
                "app/src/release/java/com/haebi/fitpartner/report/ReportPreviewEntry.kt": "fun ReportPreviewEntry() = Unit",
                "app/src/main/AndroidManifest.xml": '<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application/></manifest>',
                "catalog/assets/exercises.v1.json": json.dumps({"releaseReady": False, "exercises": [{"reviewStatus": "pending"} for _ in range(66)]}),
            }
            for path, content in paths.items():
                p = root / path
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(content, encoding="utf-8")
            result = inventory(root)
            issues = {r["code"]: r for r in result["staticBlockers"]}
            self.assertEqual(issues["EXERCISE_REVIEW_PENDING"]["detail"]["reviewed"], 0)
            self.assertEqual(issues["EXERCISE_REVIEW_PENDING"]["detail"]["count"], 66)
            self.assertIn("RELEASE_FEATURE_STUBS", issues)
            self.assertIn("RELEASE_NETWORK_UNCONFIGURED", issues)

    def test_even_no_static_gaps_requires_manual_evidence(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            paths = {
                "app/src/release/java/com/haebi/fitpartner/onboarding/PlatformAuth.kt": "override val available = true",
                "app/src/main/AndroidManifest.xml": '<manifest xmlns:android="http://schemas.android.com/apk/res/android"><uses-permission android:name="android.permission.INTERNET"/></manifest>',
                "catalog/assets/exercises.v1.json": json.dumps({"releaseReady": True, "exercises": [{"reviewStatus": "approved", "reviewer": "SYNTHETIC TEST ONLY", "reviewedAt": "2026-12-10"} for _ in range(50)]}),
                "server/package-lock.json": "{}",
                "gradle/verification-metadata.xml": "<verification-metadata/>",
                "app/schemas/fixture/1.json": "{}",
                "server/runtime/create-runtime.mjs": "",
            }
            for path, content in paths.items():
                p = root / path
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(content, encoding="utf-8")
            result = inventory(root)
            self.assertEqual(result["staticBlockers"], [])
            self.assertEqual(result["status"], "manual_evidence_required")
            self.assertFalse(result["releaseApproved"])


if __name__ == "__main__":
    unittest.main()
