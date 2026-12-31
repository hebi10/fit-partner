"""Read-only release blocker inventory; never signs, deploys or certifies production."""
import argparse
import json
import re
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

MANUAL = {
    "FP02": "Approved 44 screen groups and critical states; visual comparison with actual captures, dark, large font, foldables.",
    "FP04": "Production Firebase login and App Check on a real device; consent, reauthentication, settings and deletion/export.",
    "FP05": "Actual isolated server credentials, provider model/price/FX benchmark, quotas and reconciliation, data retention, security tests.",
    "FP06": "Qualified review of at least 50 exercises, individual sources, restrictions and alternatives.",
    "FP07": "Real reviewed plan generation, durable first-plan activation, exact 3/4-day schedule and failure/retry.",
    "FP08": "Real-device audio, Bluetooth, screen lock, process recovery, offline timers and safety stop.",
    "FP09": "Actual owner-scoped encrypted workout history, edit/delete, restore and sync conflict behavior.",
    "FP10": "Actual condition/meal records, graph, nutrition estimation and consent, missing values versus zero.",
    "FP11": "Actual saved record reports, period/revision accuracy, real AI explanation and safety.",
    "FP12": "Approved package/products, test purchases, restore, RTDN/acknowledgement/refund/expiry and no automatic trial charge.",
    "FP13": "Actual Photo Picker, private cloud access/deletion, publication revocation, image estimation and separate consent.",
    "FP14": "Actual authorized UGC moderation, report/block/withdraw/account removal, separate administrator access and audit.",
    "FP15": "Dependency/security/license review, Android API29/35/36 and foldable/tablet/TalkBack QA, actual release candidate exact-main CI.",
    "POLICY": "Reviewed privacy policy, health declaration, Data safety, external account deletion, UGC and AI reporting; no legal compliance inferred.",
    "FP16": "User approves exact release SHA and each signing/internal/closed/production step separately."
}


def inventory(root):
    root = Path(root)
    blockers = []

    def add(code, path, detail):
        blockers.append({"code": code, "path": path, "detail": detail})

    auth_path = "app/src/release/java/com/haebi/fitpartner/onboarding/PlatformAuth.kt"
    auth = root / auth_path
    if not auth.is_file() or re.search(r"available\s*=\s*false|Authentication not configured", auth.read_text(encoding="utf-8")):
        add("RELEASE_AUTH_DISABLED", auth_path, "Release authentication is absent or explicitly disabled.")
    elif "FP_RUNTIME_ENABLED" in auth.read_text(encoding="utf-8"):
        add("RELEASE_AUTH_CONFIG_EVIDENCE_REQUIRED", auth_path, "Conditional real Firebase/App Check adapter exists; actual project, reviewed policy links, configured build and real-device verification are not established by source.")
    release_dir = root / "app/src/release"
    stubs = []
    for p in release_dir.rglob("*.kt"):
        content = p.read_text(encoding="utf-8")
        if re.search(r"fun\s+\w+Entry\s*\([^)]*\)[^=\n]*=\s*Unit\b", content):
            stubs.append(p.relative_to(root).as_posix())
    if stubs:
        add("RELEASE_FEATURE_STUBS", "app/src/release", sorted(stubs))

    manifest_path = "app/src/main/AndroidManifest.xml"
    manifest = root / manifest_path
    try:
        xml = ET.parse(manifest).getroot()
        permissions = {p.get(ANDROID_NS + "name") for p in xml.findall("uses-permission")}
        if "android.permission.INTERNET" not in permissions:
            add("RELEASE_NETWORK_UNCONFIGURED", manifest_path, "Main manifest has no INTERNET permission; inspect merged release manifest before activation.")
    except (OSError, ET.ParseError):
        add("RELEASE_MANIFEST_UNVERIFIED", manifest_path, "Manifest missing or unreadable.")

    catalog_path = "catalog/assets/exercises.v1.json"
    try:
        catalog = json.loads((root / catalog_path).read_text(encoding="utf-8"))
        rows = catalog["exercises"]
        reviewed = sum(1 for row in rows if row.get("reviewStatus") == "approved" and row.get("reviewer") and row.get("reviewedAt"))
        if catalog.get("releaseReady") is not True or len(rows) < 50 or reviewed != len(rows):
            add("EXERCISE_REVIEW_PENDING", catalog_path, {"count": len(rows), "reviewed": reviewed, "releaseReady": catalog.get("releaseReady") is True})
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        add("EXERCISE_CATALOG_UNVERIFIED", catalog_path, "Catalog missing or invalid.")

    for path, code, detail in [
        ("server/package-lock.json", "SERVER_LOCK_MISSING", "Commit and review an exact dependency lock before reproducible runtime installation."),
        ("gradle/verification-metadata.xml", "GRADLE_VERIFICATION_MISSING", "Review dependency verification checksums or an approved equivalent supply-chain control."),
    ]:
        if not (root / path).is_file():
            add(code, path, detail)
    if not any((root / "app/schemas").rglob("*.json")):
        add("ROOM_SCHEMA_BASELINE_MISSING", "app/schemas", "Review and commit schema/migration evidence before real user data is stored.")
    if not (root / "server/runtime/create-runtime.mjs").is_file():
        add("RUNTIME_COMPOSITION_MISSING", "server/runtime", "Production runtime adapter not present on this revision.")

    return {
        "schema": 1,
        "releaseApproved": False,
        "status": "blocked" if blockers else "manual_evidence_required",
        "staticBlockers": blockers,
        "manualEvidenceRequired": [{"id": k, "required": v} for k, v in MANUAL.items()],
        "note": "This inventory does not attest to passed tests, legal compliance or permission to release."
    }


def summary(result):
    blockers = result["staticBlockers"]
    manual = result["manualEvidenceRequired"]
    lines = ["## 출시 준비 점검", "", "**서명 및 출시 미승인**", "",
             f"검사 커밋 `{result.get('commit') or '미확인'}`", "",
             f"정적 차단 {len(blockers)}건"]
    lines.extend(f"- `{b['code']}`" for b in blockers)
    lines.extend(["", f"수동 증빙 필요 {len(manual)}건", ""])
    lines.extend(f"- **{m['id']}** {m['required']}" for m in manual)
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--report-only", action="store_true", help="Produce evidence only, never approve a release.")
    parser.add_argument("--summary", type=Path, help="Append a human-readable CI inventory.")
    args = parser.parse_args()
    result = inventory(args.root)
    try:
        result["commit"] = subprocess.check_output(["git", "-C", str(args.root), "rev-parse", "HEAD"], text=True, stderr=subprocess.DEVNULL).strip()
    except (OSError, subprocess.CalledProcessError):
        result["commit"] = None
    if args.summary:
        with args.summary.open("a", encoding="utf-8") as stream:
            stream.write(summary(result))
    print(json.dumps(result, indent=2, ensure_ascii=False))
    # No automated release approval. The strict command fails closed even if static gaps are absent.
    return 0 if args.report_only else 2


if __name__ == "__main__":
    raise SystemExit(main())
