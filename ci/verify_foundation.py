"""FP-03 offline foundation checks; not a comprehensive security scan."""
from pathlib import Path
import hashlib
import re
import subprocess
import tomllib
import xml.etree.ElementTree as ET

root = Path(__file__).resolve().parents[1]
jar = root / "gradle/wrapper/gradle-wrapper.jar"
expected = "81a82aaea5abcc8ff68b3dfcb58b3c3c429378efd98e7433460610fecd7ae45f"
assert hashlib.sha256(jar.read_bytes()).hexdigest() == expected, "Unverified Gradle wrapper"
props = (root / "gradle/wrapper/gradle-wrapper.properties").read_text()
assert "distributionSha256Sum=20f1b1176237254a6fc204d8434196fa11a4cfb387567519c61556e8710aed78" in props
assert "gradle-8.13-bin.zip" in props
manifest = ET.parse(root / "app/src/main/AndroidManifest.xml").getroot()
ns = "{http://schemas.android.com/apk/res/android}"
assert {p.get(ns + "name") for p in manifest.findall("uses-permission")} == {"android.permission.INTERNET"}, "Only reviewed HTTPS network permission allowed"
app = manifest.find("application")
assert app is not None and app.get(ns + "allowBackup") == "false"
assert app.get(ns + "fullBackupContent") == "@xml/backup_rules"
legacy = ET.parse(root / "app/src/main/res/xml/backup_rules.xml").getroot()
assert legacy.tag == "full-backup-content"
assert app.get(ns + "dataExtractionRules") == "@xml/data_extraction_rules"
# Some Android 12+ devices allow migration even when cloud backups are off.
rules = ET.parse(root / "app/src/main/res/xml/data_extraction_rules.xml").getroot()
assert rules.tag == "data-extraction-rules"
assert sorted(section.tag for section in rules) == ["cloud-backup", "device-transfer"]
domains = {"root", "file", "database", "sharedpref", "external",
           "device_root", "device_file", "device_database", "device_sharedpref"}
for section in [legacy, *rules]:
    assert len(section) == len(domains) and {node.get("domain") for node in section} == domains
    assert all(node.tag == "exclude" and node.get("path") == "." for node in section), section.tag
assert app.get(ns + "usesCleartextTraffic") == "false"
assert len(app.findall("activity")) == 1
# Explicit, verification-only workflow inventory. New paths require deliberate review.
workflow_dir = root / ".github/workflows"
allowed = {"android-ci.yml", "fp-005-policy.yml", "fp-006-catalog.yml", "fp-004-auth.yml", "fp-015-release-audit.yml"}
workflows = sorted(p for p in workflow_dir.iterdir() if p.suffix in {".yml", ".yaml"})
assert "android-ci.yml" in {p.name for p in workflows}
assert {p.name for p in workflows} <= allowed, "Unapproved workflow"
for path in workflows:
    workflow = path.read_text(encoding="utf-8")
    assert "contents: read" in workflow
    assert not re.search(r"(?im)^\s*(?:id-token|contents|packages|deployments):\s*write", workflow)
    assert not re.search(r"(?i)\b(?:bundleRelease|publishRelease|uploadRelease|fastlane|play-publish|signingConfig)\b", workflow)
    assert not re.search(r"(?im)^\s*run:.*\b(?:firebase\s+deploy|gcloud\s+deploy|gradlew.*publish)\b", workflow)
    for action in re.findall(r"(?m)^\s*-?\s*uses:\s*([^\s]+)", workflow):
        assert re.fullmatch(r"[^@]+@[0-9a-f]{40}", action), f"Unpinned action: {action}"
debug_manifest = root / "app/src/debug/AndroidManifest.xml"
if debug_manifest.exists():
    debug_root = ET.parse(debug_manifest).getroot()
    assert {p.get(ns + "name") for p in debug_root.findall("uses-permission")} == {"android.permission.INTERNET"}
    assert debug_root.find("application").get(ns + "networkSecurityConfig") == "@xml/debug_auth_network"
    network = ET.parse(root / "app/src/debug/res/xml/debug_auth_network.xml").getroot()
    assert network.find("base-config").get("cleartextTrafficPermitted") == "false"
    configs = network.findall("domain-config")
    assert len(configs) == 1 and configs[0].get("cleartextTrafficPermitted") == "true"
    domains = configs[0].findall("domain")
    assert len(domains) == 1 and domains[0].text == "10.0.2.2" and domains[0].get("includeSubdomains") == "false"
    gradle_app = (root / "app/build.gradle.kts").read_text()
    assert "debugImplementation(libs.firebase.auth.debug)" in gradle_app
    assert "releaseImplementation(libs.firebase.auth.debug)" in gradle_app
    assert "releaseImplementation(libs.firebase.appcheck.playintegrity)" in gradle_app
    assert 'providers.gradleProperty("fpRuntimeEnabled").orElse("false")' in gradle_app
    assert not re.search(r"(?im)^\s*implementation\s*\(.*firebase", gradle_app)
    release_auth = (root / "app/src/release/java/com/haebi/fitpartner/onboarding/PlatformAuth.kt").read_text()
    assert "useEmulator" not in release_auth and "demo-emulator" not in release_auth
    assert "PlayIntegrityAppCheckProviderFactory" in release_auth
    assert "FP_RUNTIME_ENABLED" in release_auth
    release_transport = (root / "app/src/main/java/com/haebi/fitpartner/runtime/RuntimeHttpsClient.kt").read_text()
    assert "HttpsURLConnection" in release_transport and "instanceFollowRedirects = false" in release_transport
# FP-12E: release candidate compiles the pinned SDK, but ordinary builds cannot buy.
# One reviewed entry point only; client acknowledgement/consumption remain forbidden.
billing_gradle = (root / "app/build.gradle.kts").read_text()
if "libs.play.billing" in billing_gradle:
    assert "debugImplementation(libs.play.billing)" in billing_gradle
    assert "releaseImplementation(libs.play.billing)" in billing_gradle
    assert not re.search(r"(?im)^\s*implementation\s*\(.*libs\.play\.billing", billing_gradle)
    assert 'providers.gradleProperty("fpPlayBillingEnabled").orElse("false")' in billing_gradle
    assert 'require(fpRuntimeEnabled == "true" && fpBillingProductId.isNotBlank() && fpBillingBasePlanId.isNotBlank())' in billing_gradle
    candidate = root / "app/src/release/java/com/haebi/fitpartner/billing/PlayRuntimeBilling.kt"
    for source in (root / "app/src").rglob("*.kt"):
        if "/androidTest/" not in source.as_posix() and "/test/" not in source.as_posix():
            content = source.read_text(encoding="utf-8")
            assert not re.search(r"\b(?:acknowledgePurchase|consumeAsync)\s*\(", content), "Client acknowledgement/consume forbidden"
            launches = re.findall(r"\blaunchBillingFlow\s*\(", content)
            if launches:
                assert source == candidate and len(launches) == 1, "Unreviewed purchase entry point"
                assert "BuildConfig.FP_PLAY_BILLING_ENABLED" in content and "config.purchaseAllowed" in content
                assert "setObfuscatedAccountId(config.accountDigest)" in content
    assert candidate.is_file()
catalog = tomllib.loads((root / "gradle/libs.versions.toml").read_text())
for version in catalog["versions"].values():
    assert re.fullmatch(r"\d+(?:\.\d+)+", version), "Floating or prerelease version"
# Direct dependency provenance. Full transitive license/vulnerability review remains a release gate.
for entry in catalog["libraries"].values():
    assert entry["module"].startswith(("androidx.", "junit:junit")) or entry["module"] in {"com.google.firebase:firebase-auth", "com.google.firebase:firebase-appcheck-playintegrity", "com.android.billingclient:billing"}, "New dependency requires review"
tracked = subprocess.check_output(["git", "ls-files", "-z"], cwd=root).decode().split("\0")
for path in filter(None, tracked):
    p = Path(path)
    assert p.name not in {"local.properties", "google-services.json", ".env"}, f"Secret/config file tracked: {path}"
    assert p.suffix not in {".jks", ".keystore", ".p12", ".pem"}, f"Key file tracked: {path}"
    if p.suffix in {".kt", ".kts", ".xml", ".toml", ".properties", ".yml", ".yaml", ".json", ".mjs", ".js", ".ts", ".rules"}:
        content = (root / p).read_text(encoding="utf-8")
        assert not re.search(r"(?:sk-[A-Za-z0-9_-]{24,}|-----BEGIN (?:RSA |EC )?PRIVATE KEY-----|AIza[0-9A-Za-z_-]{35})", content), f"Potential credential in {path}"
print("FP-03 wrapper, reviewed HTTPS permission/no backup, no release workflow, pinned actions, direct dependencies and tracked-secret checks passed")
