import math
import threading
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch

import numpy as np
from drone.camera_gimbal import StabilizedCameraGimbal, compensated_joint_targets


def orientation(roll, pitch, yaw):
    r, p, y = [math.radians(a)/2 for a in (roll, pitch, yaw)]
    return (math.sin(r)*math.cos(p)*math.cos(y)-math.cos(r)*math.sin(p)*math.sin(y),
            math.cos(r)*math.sin(p)*math.cos(y)+math.sin(r)*math.cos(p)*math.sin(y),
            math.cos(r)*math.cos(p)*math.sin(y)-math.sin(r)*math.sin(p)*math.cos(y),
            math.cos(r)*math.cos(p)*math.cos(y)+math.sin(r)*math.sin(p)*math.sin(y))


def rotation(axis, angle):
    c, s = math.cos(angle), math.sin(angle)
    return np.array({'x': [[1,0,0],[0,c,-s],[0,s,c]],
                     'y': [[c,0,s],[0,1,0],[-s,0,c]],
                     'z': [[c,-s,0],[s,c,0],[0,0,1]]}[axis])


class CameraGimbalTest(unittest.TestCase):
    def test_world_camera_keeps_pitch_and_horizon_while_vehicle_banks(self):
        for roll in (-35, 0, 35):
            for pitch in (-35, 0, 35):
                for yaw in (-170, 0, 90):
                    for target in (-15, -35):
                        a, b = compensated_joint_targets(target, orientation(roll, pitch, yaw))
                        body = rotation('z', math.radians(yaw)) @ rotation('y', math.radians(pitch)) @ rotation('x', math.radians(roll))
                        camera = body @ rotation('x', a) @ rotation('y', b)
                        expected = rotation('z', math.radians(yaw)) @ rotation('y', math.radians(-target))
                        np.testing.assert_allclose(camera, expected, atol=1e-12)

    def test_invalid_orientations_are_rejected_and_joint_limits_are_respected(self):
        for q in ((0,0,0,0), (float('nan'),0,0,1)):
            with self.assertRaises(ValueError):
                compensated_joint_targets(-35, q)
        for value in (-200, 20):
            for joint in compensated_joint_targets(value, orientation(50, -50, 0)):
                self.assertLessEqual(abs(joint), math.pi/2)

    def gimbal(self):
        g = StabilizedCameraGimbal.__new__(StabilizedCameraGimbal)
        g._model = 'vehicle'
        g._lock = threading.Lock()
        g._world_pitch = 0
        g._orientation = None
        g._pose_at = g._sent_at = 0
        g._double = lambda **args: SimpleNamespace(**args)
        g._roll = Mock()
        g._pitch = Mock()
        g._roll.publish.return_value = g._pitch.publish.return_value = True
        return g

    def message(self, roll, pitch):
        x,y,z,w = orientation(roll, pitch, 0)
        return SimpleNamespace(pose=[SimpleNamespace(name='vehicle', orientation=SimpleNamespace(x=x,y=y,z=z,w=w))])

    def test_same_target_is_republished_with_new_body_compensation(self):
        g = self.gimbal()
        with patch('drone.camera_gimbal.time.monotonic', return_value=1):
            g._on_pose(self.message(0,0))
            self.assertTrue(g.set_world_pitch(-35))
        with patch('drone.camera_gimbal.time.monotonic', return_value=1.1):
            g._on_pose(self.message(20,10))
        self.assertAlmostEqual(g._roll.publish.call_args.args[0].data, math.radians(-20))
        self.assertAlmostEqual(g._pitch.publish.call_args.args[0].data, math.radians(25))
        self.assertEqual(g._pitch.publish.call_count, 3)

    def test_missing_or_stale_pose_does_not_accept_a_camera_command(self):
        g = self.gimbal()
        self.assertFalse(g.set_world_pitch(-35))
        with patch('drone.camera_gimbal.time.monotonic', return_value=1):
            g._on_pose(self.message(0,0))
        with patch('drone.camera_gimbal.time.monotonic', return_value=2):
            self.assertFalse(g.set_world_pitch(-35))
        self.assertEqual(g._world_pitch, 0)
        self.assertEqual(g._pitch.publish.call_count, 1)
