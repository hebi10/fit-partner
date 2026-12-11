"""Compare compiler-generated Room schemas against reviewed, committed baselines.
Run only after Android build. Do not update the baseline automatically in CI.
"""
import json
from pathlib import Path

root = Path(__file__).resolve().parents[1]
baseline = root / "app/schemas"
generated = root / "app/build/room-schemas"
required = {
    Path("com.haebi.fitpartner.records.RuntimeRecordDb/1.json"),
    Path("com.haebi.fitpartner.storage.DemoRecordDb/1.json"),
}
expected = {p.relative_to(baseline) for p in baseline.glob("*/[0-9]*.json")}
actual = {p.relative_to(generated) for p in generated.glob("*/[0-9]*.json")}
if not required <= expected or not actual or not actual <= expected:
    raise SystemExit("Missing or unreviewed Room schema baseline")
# Historical baselines may be retained when a new schema version is introduced.
for db in {p.parent for p in expected}:
    latest = max((p for p in expected if p.parent == db), key=lambda p: int(p.stem))
    if latest not in actual:
        raise SystemExit(f"Missing generated current schema: {latest}")
for path in sorted(actual):
    if json.loads((generated / path).read_text(encoding="utf-8")) != json.loads(
        (baseline / path).read_text(encoding="utf-8")
    ):
        raise SystemExit(f"Room schema drift: {path}")
print("Reviewed Room schemas match generated schemas")
