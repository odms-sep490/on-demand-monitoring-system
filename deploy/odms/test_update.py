"""Offline deployment tests. No registry, network or Docker access."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import update


class DeploymentTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.addCleanup(os.chdir, os.getcwd())
        os.chdir(tmp.name)
        Path("web/assets").mkdir(parents=True)
        Path("web/index.html").write_text("/assets/index-demo.js")
        Path("web/assets/index-demo.js").write_text("ok")
        self.deployments = []
        self.unhealthy = False
        self.arch = "arm64"
        self.revision = "a"
        self.database = True
        self.runner = patch.object(update, "run", side_effect=self.command).start()
        self.addCleanup(patch.stopall)

    def command(self, *args):
        if "--images" in args:
            return "nginx@sha256:" + "c" * 64
        if args[-1].startswith("nginx@"):
            return "ok"
        if "pull" in args:
            self.assertEqual(args[1:3], ("--config", "../ghcr"))
        elif "inspect" in args:
            repo = args[-1].split("@")[0].split(":")[0]
            service = repo.split("-")[-1]
            return json.dumps([{
                "RepoDigests": [args[-1] if "@" in args[-1] else repo + "@sha256:" + self.revision * 64],
                "Architecture": self.arch, "Os": "linux",
                "Config": {"Labels": {
                    "org.opencontainers.image.source": "https://github.com/odms-sep490/" + update.SOURCES[service],
                    "org.opencontainers.image.revision": self.revision * 40,
                }},
            }])
        elif "ps" in args:
            return "running" if self.database else ""
        elif "up" in args:
            self.assertEqual(list(args[:6]), update.COMPOSE)
            self.assertIn(args[-1], ["api", "web"])
            self.assertIn("--no-deps", args)
            self.assertIn("--no-build", args)
            self.assertIn("--wait", args)
            self.deployments.append(args[-1])
            if self.unhealthy:
                self.unhealthy = False
                raise RuntimeError("health check failed")
        elif args[0] != "curl" and "config" not in args:
            self.fail(str(args))

    def test_idempotent_and_isolated(self):
        update.update("web")
        update.update("web")
        update.update("api")
        self.assertEqual(self.deployments, ["web", "api"])
        self.assertIn("volumes: !override", update.OVERRIDE.read_text())
        self.assertIn('APP_DEVICE_BOOTSTRAP_ENABLED: "false"', update.OVERRIDE.read_text())
        self.assertIn('APP_CHECKLIST_BOOTSTRAP_ENABLED: "false"', update.OVERRIDE.read_text())
        self.assertEqual(set(update.current()), {"api", "web"})

    def test_first_failure_restores_original_and_blocks_same_digest(self):
        self.unhealthy = True
        with self.assertRaises(RuntimeError):
            update.update("web")
        self.assertFalse(update.OVERRIDE.exists())
        update.update("web")
        self.assertEqual(self.deployments, ["web", "web"])

    def test_health_failure_keeps_other_service_and_previous_image(self):
        update.update("web")
        update.update("api")
        original = update.current()
        self.revision = "b"
        self.unhealthy = True
        with self.assertRaises(RuntimeError):
            update.update("api")
        self.assertEqual(update.current(), original)
        self.assertFalse(update.PENDING.exists())

    def test_operator_rollback_pauses_polling(self):
        update.update("api")
        update.update("web")
        update.rollback("web")
        with patch.object(update.sys, "argv", ["update.py"]):
            update.main()
        self.assertEqual(self.deployments, ["api", "web", "web"])
        self.assertEqual(set(update.current()), {"api"})

    def test_missing_digest_pulled_before_rollback_and_can_switch_back(self):
        for service in ("api", "web"):
            self.revision = "a"
            update.update(service)
            previous = update.current()[service]
            self.revision = "b"
            update.update(service)
            latest = update.current()
            pulls = []

            def missing(*args):
                if not pulls and args[-1] == previous and "inspect" in args:
                    raise subprocess.CalledProcessError(1, args)
                if "pull" in args:
                    pulls.append(args[-1])
                return self.command(*args)

            self.runner.side_effect = missing
            update.rollback(service)
            self.assertEqual(pulls, [previous])
            self.assertEqual(update.current()[service], previous)
            update.rollback(service)
            self.assertEqual(update.current(), latest)
            self.runner.side_effect = self.command

    def test_rollback_failure_restores_active_and_does_not_pause_updates(self):
        update.update("web")
        update.update("api")
        self.revision = "b"
        update.update("api")
        latest = update.current()
        backup = Path(".odms-previous-api").read_text()
        self.unhealthy = True
        with self.assertRaises(RuntimeError):
            update.rollback("api")
        self.assertEqual(update.current(), latest)
        self.assertEqual(Path(".odms-previous-api").read_text(), backup)
        self.assertFalse(Path(".odms-paused").exists())
        self.assertFalse(update.PENDING.exists())

    def test_incomplete_static_backup_keeps_ghcr_web(self):
        update.update("web")
        latest = update.current()
        Path("web/assets/index-demo.js").unlink()
        with self.assertRaises(ValueError):
            update.rollback("web")
        self.assertEqual(update.current(), latest)
        self.assertFalse(update.PENDING.exists())
        self.assertFalse(Path(".odms-paused").exists())

    def test_bad_backup_refused_before_compose(self):
        update.update("web")
        before = update.current()
        Path(".odms-previous-web").write_text(json.dumps("ghcrXio/odms-sep490/odms-web@sha256:" + "a"*64))
        with self.assertRaises(ValueError):
            update.rollback("web")
        self.assertEqual(update.current(), before)
        self.assertEqual(self.deployments, ["web"])
        self.assertFalse(update.PENDING.exists())

    def test_recover_after_interrupt(self):
        update.update("api")
        update.PENDING.write_text(json.dumps(dict(service="api", previous={}, candidate=update.current()["api"])))
        update.main()
        self.assertEqual(update.current(), {})
        self.assertEqual(self.deployments, ["api", "api"])

    def test_wrong_architecture_or_stopped_database(self):
        self.arch = "amd64"
        with self.assertRaises(ValueError):
            update.update("web")
        self.arch = "arm64"
        self.database = False
        with self.assertRaises(RuntimeError):
            update.update("api")
        self.assertFalse(self.deployments)

    def test_unmanaged_override_is_preserved(self):
        update.OVERRIDE.write_text("services: {}")
        with self.assertRaises(ValueError):
            update.update("web")
        self.assertEqual(update.OVERRIDE.read_text(), "services: {}")
        self.assertFalse(self.deployments)


if __name__ == "__main__":
    unittest.main()
