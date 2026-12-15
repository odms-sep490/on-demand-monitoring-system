import ast
import __future__
from pathlib import Path
from unittest import TestCase
from unittest.mock import Mock


class PreflightPersistenceAuthTest(TestCase):
    def bridge(self, token="token"):
        source = Path(__file__).resolve().parents[1] / "flight_controller.py"
        tree = ast.parse(source.read_text(encoding="utf-8-sig"))
        node = next(n for n in tree.body if isinstance(n, ast.ClassDef) and n.name == "PreflightPersistenceBridge")
        http = Mock()
        state = {"httpx": http}
        exec(compile(ast.Module(body=[node], type_ignores=[]), str(source), "exec",
                     flags=__future__.annotations.compiler_flag), state)
        urls = Mock()
        urls.candidates.return_value = ["http://backend", "http://alternative"]
        return state["PreflightPersistenceBridge"](urls, "mission", token), http

    def test_missing_token_never_sends_anonymous_preflight_requests(self):
        bridge, http = self.bridge(None)
        self.assertIsNone(bridge.start())
        bridge.run_id, bridge.base_url = "run", "http://backend"
        bridge.sync({"checks": [{"key": "BATTERY", "status": "PASS"}]})
        http.post.assert_not_called()
        http.patch.assert_not_called()

    def test_rejected_creation_does_not_retry_every_backend_candidate(self):
        bridge, http = self.bridge()
        http.post.return_value.status_code = 401
        self.assertIsNone(bridge.start())
        self.assertIsNone(bridge.start())
        http.post.assert_called_once()
        self.assertTrue(bridge.authorization_rejected)

    def test_sync_stops_after_auth_rejection_instead_of_retrying_every_poll(self):
        for status in (401, 403):
            with self.subTest(status=status):
                bridge, http = self.bridge()
                bridge.run_id, bridge.base_url = "run", "http://backend"
                http.patch.return_value.status_code = status
                payload = {"checks": [{"key": "BATTERY", "status": "PASS"},
                                      {"key": "CAMERA", "status": "PASS"}]}
                bridge.sync(payload)
                bridge.sync(payload)
                http.patch.assert_called_once()
                self.assertTrue(bridge.authorization_rejected)
                self.assertFalse(bridge.verify_media_upload_cycle(b"jpeg")[0])
