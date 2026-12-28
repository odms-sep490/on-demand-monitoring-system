"""Offline release rehearsal. Only read tracked source and a list of enabled flag names."""
import argparse
import re
from pathlib import Path

BE = Path(__file__).resolve().parents[2] / "ondemandmonitoring/src/main"
MIGRATIONS = BE / "resources/seeddata/migrations"
ROOT = "odms.order-v2."
BASE = ROOT + "enabled"
DEPENDENCIES = {
    "submit": "preflight",
    "assignment": "review",
    "field-request": "review supplement",
    "appointment": "review survey report",
    "report": "review survey appointment",
    "proposal": "review confirmation",
    "offer": "proposal",
    "offline-confirmation": "offer files",
    "rework": "offer files submit",
    "closure": "review",
    "deadline-job": "deadline notification",
    "retention": "lifecycle files",
    "auto-closure": "lifecycle deadline-job offer",
    "live-readiness": "review readiness confirmation survey appointment report",
}


def check(flags, known, schema, written):
    if flags - known:
        raise ValueError("Unknown name or value supplied. Provide enabled names only.")
    if written and not schema:
        raise ValueError("Existing Phase 5 writes require a compatible schema and reader")
    if flags and (not schema or BASE not in flags):
        raise ValueError("Phase 5 needs migrated schema and base feature")
    missing = set()
    for flag in flags:
        if flag.startswith("VITE_ORDER_V2_"):
            missing.add(ROOT + flag[14:].lower().replace("_", "-"))
        elif flag != BASE:
            name = flag[len(ROOT):].removesuffix("-enabled")
            for dep in DEPENDENCIES.get(name, "").split():
                missing.add(ROOT + dep + "-enabled")
    if missing - flags:
        raise ValueError("Missing paired flags " + ", ".join(sorted(missing - flags)))


def inventory(web):
    files = re.findall(r"^\\ir (\S+)$", (MIGRATIONS / "phase5_order_foundation.sql").read_text("utf8"), re.M)
    if len(files) != len(set(files)) or not files or any(not (MIGRATIONS / f).is_file() for f in files):
        raise ValueError("Missing or repeated SQL migration")
    chain = [files.index("add_order_" + name + ".sql") for name in
             ("scope_offers", "workflow_deadlines", "offline_confirmations", "scope_rework", "lifecycle")]
    if chain != sorted(chain):
        raise ValueError("Invalid migration order")
    names = set()
    for path in (BE / "java/com/ondemandmonitoring/order").rglob("*.java"):
        source = path.read_text("utf8")
        names.update(re.findall(r"odms\.order-v2\.(?:[a-z-]+-)?enabled", source))
        names.update(ROOT + key + "-enabled" for key in re.findall(r'flag\(env,\s*"([a-z-]+)"', source))
    ui = set()
    for path in (web / "src").rglob("*.ts*"):
        if path.suffix in (".ts", ".tsx") and ".test." not in path.name:
            ui.update(re.findall(r"VITE_ORDER_V2_[A-Z_]+_ENABLED", path.read_text("utf8")))
    if not ui:
        raise ValueError("Frontend checkout missing")
    check(names | ui, names | ui, True, False)
    return names | ui


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("web", type=Path)
    parser.add_argument("--enabled-names", type=Path)
    parser.add_argument("--schema-ready", action="store_true")
    parser.add_argument("--has-writes", action="store_true")
    args = parser.parse_args()
    known = inventory(args.web)
    flags = set(args.enabled_names.read_text("utf8").split()) if args.enabled_names else set()
    check(flags, known, args.schema_ready, args.has_writes)
    print("Static migration and flag checks passed", len(known), "names checked")
