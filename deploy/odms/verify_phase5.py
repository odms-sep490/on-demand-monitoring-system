"""Local Docker only. The source accepts fixed, read-only queries and pg_dump only."""
import hashlib
import os
from pathlib import Path
import secrets
import subprocess as sp
import time
import tempfile
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[2]
MODULE = ROOT / "ondemandmonitoring"
MIGRATIONS = MODULE / "src/main/resources/seeddata/migrations"
TARGETS = ("odms_p501_copy", "odms_p501_clean_copy")
SOURCE = ["docker", "exec", "-i", "-e", "PGOPTIONS=-cdefault_transaction_read_only=on",
          "ondemand-postgres", "sh", "-c"]
PSQL = ["psql", "-XAtq", "-v", "ON_ERROR_STOP=1", "-U", "postgres", "-d"]
READ = 'exec psql -XAtq -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d ondemand'
DUMP = 'exec pg_dump -U "$POSTGRES_USER" --no-owner --no-acl -d ondemand'


def fingerprint_sql():
    columns = sp.check_output(SOURCE + [READ], input=b"""
        SELECT quote_ident(c.relname),string_agg(quote_ident(a.attname),',' ORDER BY a.attnum)
        FROM pg_class c JOIN pg_attribute a ON a.attrelid=c.oid
        WHERE c.relnamespace='public'::regnamespace AND c.relkind IN ('r','p')
          AND NOT c.relispartition AND c.relname<>'spatial_ref_sys' AND a.attnum>0 AND NOT a.attisdropped
        GROUP BY c.relname ORDER BY c.relname;
    """).decode().splitlines()
    if not any(row.startswith("orders|") for row in columns):
        raise RuntimeError("Missing base schema")
    sql = "BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY; SET TIME ZONE 'UTC';\n"
    for row in columns:
        table, fields = row.split("|")
        sql += (f"SELECT count(*),md5(string_agg(h,'' ORDER BY h)) FROM "
                f"(SELECT md5(to_jsonb(t)::text) h FROM (SELECT {fields} FROM public.{table}) t) x;\n")
    return (sql + "COMMIT;").encode()


def validate(cid, db, password, fixture=None):
    port = sp.check_output(["docker", "port", cid, "5432/tcp"]).decode().strip()
    if not port.startswith("127.0.0.1:") or db not in TARGETS:
        raise RuntimeError("Unexpected database binding")
    report = next((MODULE / "target/surefire-reports").glob("TEST-*.OrderDraftPostgresTest.xml"))
    cp = ElementTree.parse(report).find(".//property[@name='java.class.path']").get("value")
    with tempfile.TemporaryDirectory() as tmp:
        args = Path(tmp) / "classpath"
        args.write_text('-cp "' + cp.replace(chr(92), '/') + '"', encoding="utf8")
        java = Path(os.environ["JAVA_HOME"]) / "bin/java"
        source = "CheckOrderWorkflow.java" if fixture else "ValidateOrderSchema.java"
        sp.run([str(java), "@" + str(args), str(Path(__file__).with_name(source)),
                port.split(":")[1], db, *([str(fixture)] if fixture else [])], check=True, cwd=tmp,
               env={**{k: os.environ[k] for k in ("SystemRoot", "TEMP", "TMP") if k in os.environ},
                    "P501_PASSWORD": password})


def rollback_probe():
    """Inject an error after all transactional DDL, before the concurrent index."""
    manifest = (MIGRATIONS / "phase5_order_foundation.sql").read_text(encoding="utf8")
    if manifest.count("\nCOMMIT;") != 1 or "\\ir add_order_review_operations.sql" not in manifest:
        raise RuntimeError("Unexpected migration boundary")
    tx = manifest.split("\nCOMMIT;")[0].replace("\\ir ", "\\i /tmp/migrations/")
    return (tx + "\nCREATE TABLE odms_rollback_probe(id int);\n"
            "DO $$ BEGIN RAISE EXCEPTION 'P5 deliberate abort'; END $$;\n").encode()


def main():
    # Never boot an application with developer configuration in this harness.
    if any((base / ".env").exists() for base in (ROOT, MODULE)) or any(
            os.getenv(key) for key in ("AWS_ACCESS_KEY_ID", "AWS_PROFILE", "AWS_SECRET_ACCESS_KEY",
                                       "IMAGE_QUALITY_WORKER_URL", "ORDER_AGENT_URL", "SPRING_DATASOURCE_URL",
                                       "ODMS_TEST_JDBC_URL", "SPRING_APPLICATION_JSON")):
        raise RuntimeError("Use a clean test checkout without external service overrides")
    if os.getenv("DOCKER_HOST") or sp.check_output(["docker", "context", "inspect", "--format",
            "{{.Endpoints.docker.Host}}"]).strip().split(b":")[0] not in (b"npipe", b"unix"):
        raise RuntimeError("Local Docker socket required")
    query = fingerprint_sql()
    before = sp.check_output(SOURCE + [READ], input=query)
    print("Source tables", len(before.splitlines()), hashlib.sha256(before).hexdigest(), flush=True)
    password = secrets.token_hex(24)
    cid = sp.check_output(["docker", "run", "--pull=never", "--rm", "-d",
                           "--name", "odms-p501-" + secrets.token_hex(6),
                           "-p", "127.0.0.1::5432", "-e", "POSTGRES_PASSWORD=" + password,
                           "odms-ci-pg:phase12"]).decode().strip()
    if len(cid) != 64:
        raise RuntimeError("Missing disposable container ID")
    command = ["docker", "exec", "-i", "-e", "PGOPTIONS=-cclient_min_messages=warning", cid]

    def run(db, sql=b"", *args):
        if db not in TARGETS:
            raise ValueError("Not a disposable database")
        return sp.check_output(command + PSQL + [db, *args], input=sql)

    try:
        for _ in range(60):
            if not sp.call(command + ["pg_isready", "-h", "127.0.0.1", "-U", "postgres"], stdout=sp.DEVNULL):
                break
            time.sleep(1)
        else:
            raise RuntimeError("Postgres startup failed")
        sp.check_call(["docker", "cp", str(MIGRATIONS), cid + ":/tmp/migrations"])
        for db in TARGETS:
            clean = db == TARGETS[1]
            sp.check_call(command + ["createdb", "-U", "postgres", db])
            with sp.Popen(SOURCE + [DUMP + (" --schema-only" if clean else "")], stdout=sp.PIPE) as dump:
                sp.run(command + PSQL + [db], stdin=dump.stdout, stdout=sp.DEVNULL, check=True)
                if dump.wait():
                    raise RuntimeError("Dump failed")
            original = run(db, query)
            if not clean and before != original:
                raise RuntimeError("Source and copy differ")
            probe = sp.run(command + PSQL + [db], input=rollback_probe(), capture_output=True)
            if probe.returncode != 3 or b"P5 deliberate abort" not in probe.stderr:
                raise RuntimeError("Did not reach expected pre-commit failure")
            if run(db, b"SELECT to_regclass('odms_rollback_probe') IS NULL").strip() != b"t" or run(db, query) != original:
                raise RuntimeError("Failed migration changed original data")
            print(db, "transactional migration rollback OK", flush=True)
            for _ in range(2):
                run(db, b"", "-f", "/tmp/migrations/phase5_order_foundation.sql")
            for script in ("add_checklist_readiness.sql", "sandbox_order_object_services.sql"):
                rejected = sp.run(command + PSQL + [db, "-c", "SET odms.isolated_test='on'",
                                  "-f", "/tmp/migrations/" + script], capture_output=True)
                if rejected.returncode != 3 or b"requires" not in rejected.stderr.lower():
                    raise RuntimeError("Expected trial guard: " + script)
            if run(db, b"""SELECT to_regclass('order_checklist_trial_handoffs') IS NULL
                AND EXISTS(SELECT FROM pg_index WHERE indexrelid='checklist_sources_by_item'::regclass AND indisvalid)
                AND EXISTS(SELECT FROM pg_attribute WHERE attrelid='orders'::regclass
                           AND attname='service_id' AND NOT attnotnull)
                AND NOT EXISTS(SELECT FROM pg_constraint WHERE connamespace='public'::regnamespace
                               AND conname IN ('odms_order_service_model','checklist_scope_fk') AND NOT convalidated);
                """).strip() != b"t":
                raise RuntimeError("Unexpected model, index or trial schema")
            validate(cid, db, password)
            legacy_check = Path(__file__).with_name("check_phase5_legacy.sql").read_bytes()
            counts = run(db, legacy_check).decode().strip()
            print(db, "total|legacy|incompatible before synthetic writes", counts, flush=True)
            if run(db, query) != original:
                raise RuntimeError("Legacy data changed")
            if clean:
                run(db, b"""
                INSERT INTO roles(is_active,is_system_role,created_at,updated_at,role_id,code,name)
                VALUES(true,false,now(),now(),gen_random_uuid(),'CUSTOMER','Customer');
                INSERT INTO users(email_verified,is_active,created_at,version,role_id,full_name,email,id)
                SELECT true,true,now(),0,role_id,'Synthetic','synthetic@example.invalid','synthetic' FROM roles;
                """)
            fixture = MODULE / "src/test/resources/sql/test_checklist_snapshot.sql"
            # Reuse the same check before the fixture rolls its transaction back.
            prefix, end, _ = fixture.read_bytes().rpartition(b"ROLLBACK;")
            if not end or not legacy_check.count(b"BEGIN READ ONLY;") == 1:
                raise RuntimeError("Unexpected rollback fixture boundaries")
            negative = sp.run(command + PSQL + [db], input=b"SET odms.isolated_test='on';\n" + prefix +
                              legacy_check.split(b"BEGIN READ ONLY;")[1], capture_output=True)
            if negative.returncode != 3 or b"Legacy rollback blocked" not in negative.stderr:
                raise RuntimeError("Missing legacy protection after synthetic order")
            print(db, "single-service fallback veto OK", flush=True)
            run(db, b"SET odms.isolated_test='on';\n" + fixture.read_bytes())
            validate(cid, db, password, fixture)
            if not clean and run(db, query) != original:
                raise RuntimeError("Workflow test changed legacy rows")
            print(db, "migration x2, data and projection OK", flush=True)
    finally:
        sp.check_call(["docker", "rm", "-fv", cid], stdout=sp.DEVNULL)
        if before != sp.check_output(SOURCE + [READ], input=query):
            raise RuntimeError("Source changed during verification")
        print("Source unchanged")


if __name__ == "__main__":
    main()
