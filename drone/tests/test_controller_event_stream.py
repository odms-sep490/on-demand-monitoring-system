"""Exercise the actual HTTP handler without importing the PX4/Gazebo runtime."""
import ast
import contextlib
import http.client
import io
import json
from pathlib import Path
import queue
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs


def api_class():
    path = Path(__file__).resolve().parents[1] / 'flight_controller.py'
    tree = ast.parse(path.read_text(encoding='utf-8'))
    cls = next(node for node in tree.body if isinstance(node, ast.ClassDef) and node.name == 'FlightControlApi')
    future = ast.ImportFrom(module='__future__', names=[ast.alias(name='annotations')], level=0)
    module = ast.fix_missing_locations(ast.Module(body=[future, cls], type_ignores=[]))
    scope = dict(globals(), FLIGHT_CONTROL_API_BIND='127.0.0.1', FLIGHT_CONTROL_API_PORT=0)
    exec(compile(module, str(path), 'exec'), scope)
    return scope['FlightControlApi']


class ControllerEventStreamTest(unittest.TestCase):
    def setUp(self):
        self.calls = 0
        self.preflight_calls = 0
        self.offline = False
        def status():
            self.calls += 1
            if self.offline:
                raise RuntimeError('disconnected')
            return {'missionId': 'mission', 'deviceId': 'drone', 'altitudeM': self.calls}
        def preflight(check_id, started_at):
            self.preflight_calls += 1
            return {'checkId': check_id, 'status': 'READY', 'progress': 100, 'checks': []}
        self.api = api_class()(None, queue.Queue(), status_provider=status, preflight_provider=preflight)
        self.api.preflight_check_id = 'check-1'
        with contextlib.redirect_stdout(io.StringIO()):
            self.api.start()
        self.connection = http.client.HTTPConnection(*self.api.server.server_address, timeout=3)
        self.connection.request('GET', '/api/events')
        self.response = self.connection.getresponse()

    def tearDown(self):
        self.response.close()
        self.connection.close()
        self.api.stop()

    def frame(self):
        line = self.response.readline().decode()
        self.assertTrue(line.startswith('data: '))
        self.assertEqual(b'\n', self.response.readline())
        return json.loads(line[6:])

    def test_one_request_streams_live_identity_and_preflight_without_repeated_http_gets(self):
        self.assertEqual(200, self.response.status)
        self.assertEqual('text/event-stream', self.response.getheader('Content-Type'))
        first, second, third = self.frame(), self.frame(), self.frame()
        self.assertEqual('mission', first['status']['missionId'])
        self.assertEqual('drone', first['status']['deviceId'])
        self.assertGreater(third['status']['altitudeM'], first['status']['altitudeM'])
        self.assertEqual('check-1', second['preflight']['checkId'])
        self.assertEqual(1, self.preflight_calls)

    def test_failed_preflight_provider_does_not_interrupt_live_telemetry(self):
        self.frame()
        def unavailable(*args):
            raise RuntimeError('preflight unavailable')
        self.api.preflight_provider = unavailable
        self.api.preflight_check_id = 'new-check'
        deadline = time.monotonic() + 2
        while time.monotonic() < deadline:
            frame = self.frame()
            if frame['preflight'] is None:
                self.assertTrue(frame['status']['online'])
                return
        self.fail('No preflight unavailable event received')

    def test_failed_status_provider_publishes_offline_instead_of_stale_online_telemetry(self):
        self.assertTrue(self.frame()['status']['online'])
        self.offline = True
        deadline = time.monotonic() + 2
        while time.monotonic() < deadline:
            frame = self.frame()
            if not frame['status']['online']:
                self.assertNotIn('altitudeM', frame['status'])
                return
        self.fail('No offline status event received')


if __name__ == '__main__':
    unittest.main()
