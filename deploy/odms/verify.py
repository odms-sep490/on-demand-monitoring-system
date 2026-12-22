"""Run BE verification against a fresh local PostgreSQL container only."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time
import uuid
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[2]
MODULE = ROOT / "ondemandmonitoring"
DATABASES = {
    "ODMS_CHECKLIST_TEST": "odms_checklist_verification",
    "ODMS_CONTRACT_TEST": "odms_contract_verification",
    "ODMS_DASHBOARD_TEST": "odms_dashboard_verification",
    "ODMS_POLICY_TEST": "odms_policy_verification",
    "ODMS_RESULT_REVIEW_TEST": "odms_result_review_verification",
    "ODMS_MISSION_TEST": "mission_accept_verification",
    "ODMS_ROLE_TEST": "role_verification",
    "ODMS_IDENTITY_TEST": "identity_verification",
    "ODMS_MEDIA_REFACTOR": "odms_media_refactor_verification",
    "PAYMENT_TX_TEST": "odms_payment_tx_verification",
    "QUALITY_TEST": "odms_quality_verification",
    # The V3 snapshot sandbox accepts only copy databases. This DB is created
    # from template1 inside the disposable CI container, never from developer data.
    "ODMS_TEST": "odms_p2_copy",
    "ODMS_TEST_VISION": "odms_vision_verification",
    "ODMS_BUSY_TEST": "odms_busy_verification",
    "ODMS_DEVICE_CRITERIA_TEST": "odms_criteria_verification",
    "ODMS_TEMPLATE_TEST": "odms_tpl_ci",
}
PASSWORD = "media_refactor_test_only"


def setup(container):
    for _ in range(60):
        if subprocess.call(["docker", "exec", container, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"]) == 0:
            break
        time.sleep(1)
    else:
        raise RuntimeError("Postgres startup timeout")
    port = int(subprocess.check_output(["docker", "port", container, "5432/tcp"]).decode().strip().split(":")[-1])
    if port == 5433:
        raise RuntimeError("Reserved development port")
    sql = """
    CREATE ROLE checklist_test LOGIN PASSWORD 'checklist_test_only';
    CREATE ROLE role_test LOGIN PASSWORD 'role_test_only';
    CREATE ROLE identity_test LOGIN PASSWORD 'isolated_test_only';
    CREATE EXTENSION postgis;
    CREATE EXTENSION vector;
    """
    owners = {"ODMS_MISSION_TEST": "checklist_test", "ODMS_ROLE_TEST": "role_test",
              "ODMS_IDENTITY_TEST": "identity_test"}
    env = os.environ.copy()
    for prefix, db in DATABASES.items():
        sql += f"CREATE DATABASE {db} OWNER {owners.get(prefix, 'postgres')};\n"
        env[prefix + "_JDBC_URL"] = f"jdbc:postgresql://127.0.0.1:{port}/{db}"
        key = prefix if prefix in ("ODMS_DASHBOARD_TEST", "ODMS_POLICY_TEST", "ODMS_MEDIA_REFACTOR") else prefix + "_DB"
        env[key + "_USER"] = "postgres"
        env[key + "_PASSWORD"] = PASSWORD
    subprocess.run(["docker", "exec", "-i", container, "psql", "-X", "-v", "ON_ERROR_STOP=1",
                    "-U", "postgres", "-d", "template1"], text=True, input=sql, check=True)
    env["ODMS_TEMPLATE_TEST_DB"] = DATABASES["ODMS_TEMPLATE_TEST"]
    for flag in ("ODMS_OBJECT_CLEANUP_PG", "ODMS_PROMPT_RUNTIME_PG",
                 "ODMS_SERVICE_DELETE_PG", "ODMS_TEST_AI_SETTINGS_POSTGRES"):
        env[flag] = "true"
    # Spring validates these placeholders before applying the per-suite JDBC overrides.
    env.update(
        ODMS_CHECKLIST_LOAD="isolated",
        SPRING_DATASOURCE_URL=env["ODMS_TEST_JDBC_URL"],
        SPRING_DATASOURCE_USERNAME="postgres", SPRING_DATASOURCE_PASSWORD=PASSWORD,
        SPRING_DATASOURCE_DRIVER_CLASS_NAME="org.postgresql.Driver",
        JPA_DDL_AUTO="validate", JPA_FORMAT_SQL="false", JPA_SHOW_SQL="false",
        JPA_OPEN_IN_VIEW="false", JPA_HIBERNATE_DIALECT="org.hibernate.dialect.PostgreSQLDialect",
        SPRING_SERVLET_MULTIPART_MAX_FILE_SIZE="10MB", SPRING_SERVLET_MULTIPART_MAX_REQUEST_SIZE="12MB",
        MYBATIS_MAPPER_LOCATIONS="classpath*:mappers/**/*.xml",
        MYBATIS_TYPE_ALIASES_PACKAGE="com.ondemandmonitoring",
        MYBATIS_MAP_UNDERSCORE_TO_CAMEL_CASE="true", SERVER_PORT="0",
        AWS_REGION="us-east-1", AWS_COGNITO_REGION="us-east-1", AWS_EC2_METADATA_DISABLED="true",
        AWS_ACCESS_KEY_ID="fixture", AWS_SECRET_ACCESS_KEY="fixture", AWS_S3_BUCKET="ci-fixture",
        AWS_S3_PREFIX="test/", CORS_ADDRESS="http://localhost:5173",
        AI_OPENROUTER_API_KEY="fixture", AI_OPENROUTER_RECOMMENDATION_BASE_URL="http://127.0.0.1:1",
    )
    return env


def check_reports():
    # Some JUnit assumptions report zero tests instead of a skip.
    reports = MODULE / "target/surefire-reports"
    required = {"MediaVideoDerivativeTest", "OperatorAcceptAutoPlanningE2ETest"}
    required.update(p.stem for p in (MODULE / "src/test/java").rglob("*PostgresTest.java"))
    required.update({"ChecklistImageVisionClientTest", "ChecklistVisionLocalizationTest",
                     "ChecklistCustomerSelectionServiceTest", "MissionResultAggregateApprovalTest",
                     "MissionResultEvidencePolicyV2Test"})
    for report in reports.glob("TEST-*.xml"):
        suite = ElementTree.parse(report).getroot()
        name = suite.get("name").split(".")[-1]
        if name in required and int(suite.get("tests")) and not int(suite.get("skipped")):
            required.remove(name)
    if required:
        raise RuntimeError("Missing or skipped integration tests: " + ", ".join(sorted(required)))


def main():
    if any((base / ".env").exists() for base in (ROOT, MODULE)):
        raise RuntimeError("Use a clean checkout without .env files for isolated CI verification")
    flags = []
    for tool in ("ffmpeg", "ffprobe"):
        path = shutil.which(tool)
        if not path:
            raise RuntimeError(f"Missing {tool}")
        flags.append(f"-Dqa.{tool}={path}")
    name = "odms-verify-" + uuid.uuid4().hex
    subprocess.run(["docker", "build", "-t", "odms-ci-pg:phase12", str(ROOT / "deploy/odms/db")], check=True)
    subprocess.run(["docker", "run", "-d", "--name", name, "-p", "127.0.0.1::5432",
                    "-e", "POSTGRES_PASSWORD=" + PASSWORD, "odms-ci-pg:phase12"], check=True)
    try:
        env = setup(name)
        wrapper = "mvnw.cmd" if os.name == "nt" else "mvnw"
        subprocess.run([str(MODULE / wrapper), "-B", "-ntp", *flags, *sys.argv[1:], "clean", "verify"],
                       cwd=MODULE, env=env, check=True)
        if len(sys.argv) == 1:
            check_reports()
    finally:
        subprocess.run(["docker", "rm", "-fv", name], check=True)


if __name__ == "__main__":
    main()
