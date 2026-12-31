"""Require actual Android candidate tests, recording only aggregate evidence."""
import json
import os
from pathlib import Path
import xml.etree.ElementTree as ET

REQUIRED = {
    "health.RoomHealthRecordsTest#reopenPreservesOptionalFieldsAndOwnerDeletion",
    "records.RoomV1CompatibilityTest#v1RowsSurviveReopenAndOwnerDeletion",
    "records.RuntimeRecordRepositoryTest#encryptedOwnerRecordsRoundTripAndReportWithRevisionAndDeletion",
    "records.RuntimeRecordRepositoryTest#deviceExportIsOwnerScopedAndContainsOnlyUserRecords",
    "records.RuntimeRecordSyncTest#localRestoreAtomicCasAndFrozenReportHistory",
}


def check(folder):
    passed = set()
    for path in folder.rglob("TEST-*.xml"):
        for case in ET.parse(path).iter("testcase"):
            key = case.get("classname", "").removeprefix("com.haebi.fitpartner.") + "#" + case.get("name", "")
            if key in REQUIRED:
                if any(case.find(tag) is not None for tag in ("skipped", "failure", "error")):
                    raise ValueError("Required record check did not pass: " + key)
                passed.add(key)
    if passed != REQUIRED:
        raise ValueError("Missing candidate checks: " + ", ".join(sorted(REQUIRED - passed)))
    return len(passed)


if __name__ == "__main__":
    count = check(Path("app/build/outputs/androidTest-results/connected"))
    target = Path("ci-results/candidate.json")
    target.parent.mkdir(exist_ok=True)
    target.write_text(json.dumps({"api": int(os.environ["TEST_API"]), "commit": os.environ["GITHUB_SHA"],
                                 "passedRequiredChecks": count, "roomBaseline": 1}) + "\n")
