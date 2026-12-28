"""Guard regressions. No live Docker, DB or AWS operations."""
import os
from unittest import TestCase
from unittest.mock import patch

from deploy.odms import verify_phase5 as verify


class Phase5GuardTest(TestCase):
    def test_abort_before_commit_and_concurrent_ddl(self):
        probe = verify.rollback_probe()
        self.assertIn(b"\\i /tmp/migrations/add_order_review_operations.sql", probe)
        self.assertNotIn(b"\nCOMMIT;", probe)
        self.assertNotIn(b"index_checklist_sources.sql", probe)
        self.assertIn(b"P5 deliberate abort", probe)

    def test_external_overrides_are_rejected_before_docker(self):
        for key in ("AWS_ACCESS_KEY_ID", "AWS_PROFILE", "AWS_SECRET_ACCESS_KEY",
                    "IMAGE_QUALITY_WORKER_URL", "ORDER_AGENT_URL", "SPRING_DATASOURCE_URL",
                    "ODMS_TEST_JDBC_URL", "SPRING_APPLICATION_JSON", "DOCKER_HOST"):
            with self.subTest(key=key), patch.dict(os.environ, {key: "external"}, clear=True), \
                    patch.object(verify.Path, "exists", return_value=False), \
                    patch.object(verify.sp, "check_output") as docker:
                with self.assertRaises(RuntimeError):
                    verify.main()
                docker.assert_not_called()

    def test_remote_context_is_rejected(self):
        with patch.dict(os.environ, {}, clear=True), patch.object(verify.Path, "exists", return_value=False), \
                patch.object(verify.sp, "check_output", return_value=b"ssh://external") as docker:
            with self.assertRaisesRegex(RuntimeError, "Local Docker"):
                verify.main()
            docker.assert_called_once()

    def test_never_validate_source_or_external_port(self):
        for db, binding in (("ondemand", b"127.0.0.1:5432"), (verify.TARGETS[0], b"0.0.0.0:5432")):
            with self.subTest(db=db), patch.object(verify.sp, "check_output", return_value=binding), \
                    patch.object(verify.sp, "run") as java:
                with self.assertRaisesRegex(RuntimeError, "Unexpected database binding"):
                    verify.validate("test", db, "unused")
                java.assert_not_called()
