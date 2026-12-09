import ast
import __future__
import math
import re
from pathlib import Path
from types import SimpleNamespace
import threading
import time
import unittest
from unittest.mock import Mock
import xml.etree.ElementTree as ET

from drone.fresh_frame_capture import FreshFrameCapture
from drone.flight_smoothing import SimClockRate


SOURCE = Path(__file__).resolve().parents[1] / 'flight_controller.py'


def load_symbol(name, state):
    tree = ast.parse(SOURCE.read_text(encoding='utf-8-sig'))
    node = next(n for n in ast.walk(tree) if isinstance(n, (ast.FunctionDef, ast.ClassDef)) and n.name == name)
    if isinstance(node, ast.FunctionDef):
        node.body = [ast.Global(n.names) if isinstance(n, ast.Nonlocal) else n for n in node.body]
    module = ast.fix_missing_locations(ast.Module(body=[node], type_ignores=[]))
    exec(compile(module, str(SOURCE), 'exec', flags=__future__.annotations.compiler_flag), state)
    return state[name]


class VideoFramingAndLandingTest(unittest.TestCase):
    def test_compact_camera_commands_follow_the_physical_joint_limits(self):
        model = ET.parse(SOURCE.parents[1]/'drone/Forest3D/models/x500_mono_cam_down/model.sdf').getroot()
        limits = model.find('.//joint[@name="CameraJoint"]/axis/limit')
        profile = (SOURCE.parents[1]/'scripts/wsl-compact-demo-profile.sh').read_text(encoding='utf-8')
        front = float(re.search(r'CAMERA_FRONT_JOINT_POSITION_RAD=([\d.\-]+)', profile).group(1))
        down = float(re.search(r'CAMERA_DOWN_JOINT_POSITION_RAD=([\d.\-]+)', profile).group(1))
        self.assertGreater(down, front)
        for fraction in (0, .25, .5, .75, 1):
            position = front + (down-front)*fraction
            self.assertGreaterEqual(position, float(limits.findtext('lower')))
            self.assertLessEqual(position, float(limits.findtext('upper')) + 1e-9)

    def test_only_confirmed_touchdown_completes_the_landing_status(self):
        state = dict(current_in_air=True, current_armed=True, auto_plan_status='LANDING',
                     motion_owner='MANUAL', MotionOwner=SimpleNamespace(RETURNING='RETURNING', MANUAL='MANUAL'),
                     set_motion_owner=Mock())
        update = load_symbol('update_in_air', state)
        update(True)
        self.assertEqual(state['auto_plan_status'], 'LANDING')
        update(False)
        self.assertEqual(state['auto_plan_status'], 'COMPLETE')
        self.assertFalse(state['current_armed'])
        state.update(current_in_air=True, auto_plan_status='RUNNING')
        update(False)
        self.assertEqual(state['auto_plan_status'], 'RUNNING')

    def gateway(self, topic):
        state = dict(FreshFrameCapture=FreshFrameCapture, SimClockRate=SimClockRate,
                     CAMERA_DEFAULT_VIEW='FRONT', CAMERA_VIDEO_TOPIC=topic,
                     threading=threading, time=time, GzImage=object)
        cls = load_symbol('CameraGateway', state)
        recorder = Mock()
        recorder.start_recording.return_value = Path('video.mp4')
        gateway = cls(video_recorder=recorder)
        gateway.node = Mock()
        gateway.node.subscribe.return_value = True
        return gateway, recorder

    def test_wide_video_does_not_mix_in_photo_frames(self):
        gateway, recorder = self.gateway('/wide/video')
        gateway.start_video_recording('mission')
        wide = SimpleNamespace(header=SimpleNamespace(stamp=SimpleNamespace(sec=1,nsec=0)))
        gateway._make_frame_handler('FRONT')(SimpleNamespace(header=SimpleNamespace(stamp=SimpleNamespace(sec=1,nsec=0))))
        recorder.submit_frame.assert_not_called()
        gateway._on_video_frame(wide)
        recorder.submit_frame.assert_called_once_with(wide)
        gateway.stop_video_stream()
        gateway.node.unsubscribe.assert_called_once_with('/wide/video')
        self.assertFalse(gateway.video_topic_active)

    def test_normal_camera_recording_keeps_its_original_source(self):
        gateway, recorder = self.gateway('')
        gateway.start_video_recording('mission')
        frame = SimpleNamespace(header=SimpleNamespace(stamp=SimpleNamespace(sec=1,nsec=0)))
        gateway._make_frame_handler('FRONT')(frame)
        recorder.submit_frame.assert_called_once_with(frame)
        gateway.node.subscribe.assert_not_called()

    def test_transit_pauses_photo_rendering_and_restores_it_before_capture(self):
        gateway, _ = self.gateway('/wide/video')
        gateway.active_topic = '/front/photo'
        gateway.start_video_recording('mission')
        gateway.set_video_transit(True)
        gateway.node.unsubscribe.assert_called_with('/front/photo')
        self.assertIsNone(gateway.active_topic)
        gateway.set_view_mode('FRONT')
        self.assertIsNone(gateway.active_topic)
        gateway._subscribe_mode = Mock()
        gateway.set_video_transit(False)
        gateway._subscribe_mode.assert_called_once_with('FRONT')

    def test_transit_preview_uses_live_video_instead_of_a_frozen_photo_frame(self):
        gateway, _ = self.gateway('/wide/video')
        gateway.video_topic_active = True
        gateway.video_transit = True
        gateway.latest_frames['VIDEO'] = object()
        gateway.latest_frame_versions['VIDEO'] = 2
        gateway.latest_jpegs[('VIDEO', 'preview')] = (2, b'live video')
        self.assertEqual(gateway._latest_jpeg(preview=True), b'live video')

    def test_waypoint_preview_never_replays_the_previous_photo_frame(self):
        gateway, _ = self.gateway('/wide/video')
        gateway.video_topic_active = True
        for mode, jpeg in [('VIDEO', b'live video'), ('FRONT', b'previous waypoint')]:
            gateway.latest_frames[mode] = object()
            gateway.latest_frame_versions[mode] = 2
            gateway.latest_jpegs[(mode, 'preview')] = (2, jpeg)
        gateway.latest_jpegs[('FRONT', 'capture')] = (2, b'photo capture')
        gateway._subscribe_mode = Mock()
        for in_transit in (True, False, True, False):
            gateway.set_video_transit(in_transit)
            self.assertEqual(gateway._latest_jpeg(preview=True), b'live video')
            self.assertEqual(gateway._latest_jpeg(), b'photo capture')
        gateway.stop_video_stream()
        self.assertEqual(gateway._latest_jpeg(preview=True), b'previous waypoint')

    def test_video_preview_preserves_an_explicit_downward_view(self):
        gateway, _ = self.gateway('/wide/video')
        gateway.video_topic_active = True
        gateway.current_mode = 'DOWN'
        for mode in ('DOWN', 'VIDEO'):
            gateway.latest_frames[mode] = object()
            gateway.latest_frame_versions[mode] = 1
            gateway.latest_jpegs[(mode, 'preview')] = (1, mode.encode())
        self.assertEqual(gateway._latest_jpeg(preview=True), b'DOWN')

    def test_recording_lens_keeps_all_building_corners_inside_the_frame(self):
        root = ET.parse(SOURCE.parents[1]/'drone/Forest3D/models/x500_mono_cam_down/model.sdf').getroot()
        sensor = next(s for s in root.findall('.//sensor') if s.get('name') == 'camera_video')
        self.assertEqual(sensor.get('type'), 'camera')
        self.assertGreaterEqual(float(sensor.findtext('camera/clip/near')), 2)
        hfov = float(sensor.findtext('camera/horizontal_fov'))
        aspect = int(sensor.findtext('camera/image/width')) / int(sensor.findtext('camera/image/height'))
        import numpy as np
        asset = SOURCE.parents[1] / 'drone/Forest3D/models/compact_highrise'
        model = ET.parse(asset/'model.sdf').getroot()
        link = model.find('.//link')
        pose = np.array(list(map(float, link.findtext('pose').split()[:3])))
        scale = np.array(list(map(float, link.findtext('visual/geometry/mesh/scale').split())))
        mesh = asset/'meshes/student_culture_house.obj'
        vertices = np.array([list(map(float, line.split()[1:4]))
                             for line in mesh.open() if line.startswith('v ')]) * scale + pose
        # Project the real mesh: an eight-corner box includes empty space around
        # the rounded roof and incorrectly demands an almost 180-degree lens.
        corners = [(144.38, -113.89), (144.38, 61.11), (311.37, 61.11),
                   (311.37, -113.89), (144.38, -113.89)]
        for index, (a, b) in enumerate(zip(corners, corners[1:])):
            for step in range(0, 101, 10):
                x = a[0] + (b[0] - a[0]) * step / 100
                y = a[1] + (b[1] - a[1]) * step / 100
                dx, dy = 227.875 - x, -26.39 - y
                distance = math.hypot(dx, dy)
                pitch = (math.atan2(32.35, distance) if math.hypot(b[0]-x, b[1]-y) <= 20
                         else math.radians(35))
                forward = ((vertices[:, 0]-x)*dx + (vertices[:, 1]-y)*dy) / distance
                side = ((vertices[:, 0]-x)*dy - (vertices[:, 1]-y)*dx) / distance
                down = 60 - vertices[:, 2]
                depth = forward*math.cos(pitch) + down*math.sin(pitch)
                vertical = forward*math.sin(pitch) - down*math.cos(pitch)
                self.assertTrue(np.all(depth > 0))
                for roll in (-35, 0, 35):
                    roll = math.radians(roll)
                    horizontal = side*math.cos(roll) + vertical*math.sin(roll)
                    up = vertical*math.cos(roll) - side*math.sin(roll)
                    self.assertLess(float(np.max(abs(horizontal/depth))), math.tan(hfov/2)*.95)
                    self.assertLess(float(np.max(abs(up/depth)))*aspect, math.tan(hfov/2)*.95)


if __name__ == '__main__':
    unittest.main()
