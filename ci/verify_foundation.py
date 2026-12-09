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
assert not manifest.findall("uses-permission"), "FP-03 requires no runtime or network permissions"
ns = "{http://schemas.android.com/apk/res/android}"
app = manifest.find("application")
assert app is not None and app.get(ns + "allowBackup") == "false"
assert app.get(ns + "usesCleartextTraffic") == "false"
assert len(app.findall("activity")) == 1
assert len(list((root / ".github/workflows").glob("*.yml"))) == 1, "Review new workflow policy before extending FP-03"
workflow = (root / ".github/workflows/android-ci.yml").read_text()
assert "contents: read" in workflow
assert not re.search(r"(?im)^\s*(?:id-token|contents|packages|deployments):\s*write", workflow)
assert not re.search(r"(?i)\b(?:bundleRelease|publishRelease|uploadRelease|fastlane|play-publish|signingConfig)\b", workflow)
for action in re.findall(r"(?m)^\s*-?\s*uses:\s*([^\s]+)", workflow):
    assert re.fullmatch(r"[^@]+@[0-9a-f]{40}", action), f"Unpinned action: {action}"
catalog = tomllib.loads((root / "gradle/libs.versions.toml").read_text())
for version in catalog["versions"].values():
    assert re.fullmatch(r"\d+(?:\.\d+)+", version), "Floating or prerelease version"
# Direct dependency provenance. Full transitive license/vulnerability review remains a release gate.
for entry in catalog["libraries"].values():
    assert entry["module"].startswith(("androidx.", "junit:junit")), "New dependency requires review"
tracked = subprocess.check_output(["git", "ls-files", "-z"], cwd=root).decode().split("\0")
for path in filter(None, tracked):
    p = Path(path)
    assert p.name not in {"local.properties", "google-services.json", ".env"}, f"Secret/config file tracked: {path}"
    assert p.suffix not in {".jks", ".keystore", ".p12", ".pem"}, f"Key file tracked: {path}"
    if p.suffix in {".kt", ".kts", ".xml", ".toml", ".properties", ".yml", ".yaml", ".json"}:
        content = (root / p).read_text(encoding="utf-8")
        assert not re.search(r"(?:sk-[A-Za-z0-9_-]{24,}|-----BEGIN (?:RSA |EC )?PRIVATE KEY-----|AIza[0-9A-Za-z_-]{35})", content), f"Potential credential in {path}"
print("FP-03 wrapper, no permissions/backup, no release workflow, pinned actions, direct dependencies and tracked-secret checks passed")
