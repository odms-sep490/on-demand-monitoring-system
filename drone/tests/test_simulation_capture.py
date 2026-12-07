import unittest
import ast
from io import BytesIO
from pathlib import Path
from types import SimpleNamespace
import threading
from PIL import Image
from drone.simulation_capture import prepare_simulation_capture


class SimulationCaptureTest(unittest.TestCase):
    def test_gateway_enhances_only_capture_and_keeps_preview_small(self):
        path = Path(__file__).resolve().parents[1] / 'flight_controller.py'
        tree = ast.parse(path.read_text(encoding='utf-8'))
        camera = next(node for node in tree.body if isinstance(node, ast.ClassDef) and node.name == 'CameraGateway')
        method = next(node for node in camera.body if isinstance(node, ast.FunctionDef) and node.name == '_jpeg_snapshot')
        namespace = dict(PilImage=Image, BytesIO=BytesIO, SIM_CAMERA_CAPTURE_ENHANCE=True,
                         prepare_simulation_capture=prepare_simulation_capture,
                         CAMERA_CAPTURE_JPEG_QUALITY=95, CAMERA_STREAM_JPEG_QUALITY=80,
                         CAMERA_STREAM_MAX_WIDTH=320)
        exec(compile(ast.Module(body=[method], type_ignores=[]), str(path), 'exec'), namespace)
        frame = SimpleNamespace(width=960, height=720, data=Image.new('RGB', (960, 720), (120, 120, 120)).tobytes())
        state = SimpleNamespace(lock=threading.Lock(), current_mode='FRONT', video_topic_active=False,
                                latest_frames={'FRONT': frame}, latest_frame_versions={'FRONT': 1}, latest_jpegs={})
        capture = namespace['_jpeg_snapshot'](state)
        preview = namespace['_jpeg_snapshot'](state, preview=True)
        self.assertEqual(Image.open(BytesIO(capture[2])).size, (1280, 960))
        self.assertEqual(Image.open(BytesIO(preview[2])).size, (320, 240))
        namespace['SIM_CAMERA_CAPTURE_ENHANCE'] = False
        state.latest_jpegs.clear()
        original = namespace['_jpeg_snapshot'](state)
        self.assertEqual(Image.open(BytesIO(original[2])).size, (960, 720))

    def test_legacy_sensor_keeps_its_aspect_ratio_at_panorama_minimum(self):
        result = prepare_simulation_capture(Image.new('RGB', (960, 720), (120, 120, 120)))
        self.assertEqual(result.size, (1280, 960))

    def test_native_hd_is_not_resized(self):
        self.assertEqual(prepare_simulation_capture(Image.new('RGB', (1920, 1080))).size, (1920, 1080))

    def test_blank_capture_does_not_gain_fake_texture(self):
        result = prepare_simulation_capture(Image.new('RGB', (960, 720), (120, 120, 120)))
        self.assertEqual(result.getextrema(), ((120, 120), (120, 120), (120, 120)))
