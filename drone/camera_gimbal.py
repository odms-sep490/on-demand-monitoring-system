"""World-referenced, two-axis gimbal for the packaged Gazebo simulator.

Keep persistent publishers: a successful short-lived CLI publish is not an
acknowledgement that the joint reached its target. Vehicle pose updates refresh
the compensated commands while the aircraft banks, without blocking flight I/O.
"""
import math
import threading
import time


def compensated_joint_targets(world_pitch_deg, quaternion):
    """Gazebo uses Rz(yaw) Ry(pitch) Rx(roll); positive joint pitch looks down."""
    x, y, z, w = quaternion
    norm = math.sqrt(x*x + y*y + z*z + w*w)
    if not math.isfinite(norm) or norm < 1e-9:
        raise ValueError("Invalid vehicle orientation")
    x, y, z, w = x/norm, y/norm, z/norm, w/norm
    roll = math.atan2(2*(w*x+y*z), 1-2*(x*x+y*y))
    pitch = math.asin(max(-1, min(1, 2*(w*y-z*x))))
    down = math.radians(-max(-90, min(0, world_pitch_deg)))
    limit = math.pi/2
    return max(-limit, min(limit, -roll)), max(-limit, min(limit, down-pitch))


class StabilizedCameraGimbal:
    def __init__(self, world_name, model_name):
        from gz.transport13 import Node
        from gz.msgs10.double_pb2 import Double
        from gz.msgs10.pose_v_pb2 import Pose_V
        self._double = Double
        self._model = model_name
        self._lock = threading.Lock()
        self._world_pitch = 0.0
        self._orientation = None
        self._pose_at = 0.0
        self._sent_at = 0.0
        self._node = Node()
        self._roll = self._node.advertise(
            f"/model/{model_name}/joint/CameraRollJoint/0/cmd_pos", Double)
        self._pitch = self._node.advertise(
            f"/model/{model_name}/joint/CameraJoint/0/cmd_pos", Double)
        if not self._node.subscribe(Pose_V, f"/world/{world_name}/dynamic_pose/info", self._on_pose):
            raise RuntimeError("Camera gimbal vehicle pose subscription unavailable")

    def _on_pose(self, message, *_args):
        pose = next((p for p in message.pose if p.name == self._model), None)
        if pose is None:
            return
        q = pose.orientation
        orientation = (q.x, q.y, q.z, q.w)
        now = time.monotonic()
        with self._lock:
            self._orientation = orientation
            self._pose_at = now
            if now-self._sent_at < .04:
                return
            self._sent_at = now
            target = self._world_pitch
        self._publish(orientation, target)

    def _publish(self, orientation, world_pitch):
        try:
            roll, pitch = compensated_joint_targets(world_pitch, orientation)
        except ValueError:
            return False
        roll_ok = self._roll.publish(self._double(data=roll))
        pitch_ok = self._pitch.publish(self._double(data=pitch))
        return bool(roll_ok and pitch_ok)

    def set_world_pitch(self, pitch_deg):
        with self._lock:
            if self._orientation is None or time.monotonic()-self._pose_at > .5:
                return False
            self._world_pitch = max(-90, min(0, float(pitch_deg)))
            orientation, target = self._orientation, self._world_pitch
        return self._publish(orientation, target)
