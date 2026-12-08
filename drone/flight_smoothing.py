"""Pure helpers that keep auto-plan setpoints continuous (no steps in speed, yaw or climb)."""
import math


def approach_speed(distance_m: float, max_speed_m_s: float, decel_m_s2: float, gain: float = 0.5) -> float:
    """Fastest speed that can still brake to a stop after ``distance_m``.

    Far away this is the constant-deceleration profile sqrt(2ad); close in, the linear
    gain takes over so the speed fades to zero instead of hunting around the target.
    """
    distance_m = max(0.0, distance_m)
    return min(max_speed_m_s, math.sqrt(2.0 * decel_m_s2 * distance_m), distance_m * gain)


def vertical_velocity_down(
        altitude_error_m: float, max_speed_m_s: float, decel_m_s2: float, gain: float = 0.8,
) -> float:
    """NED down velocity that closes the altitude error without a dead band."""
    speed = approach_speed(abs(altitude_error_m), max_speed_m_s, decel_m_s2, gain)
    return -math.copysign(speed, altitude_error_m)


def waypoint_velocity(dx: float, dy: float, east_velocity: float, north_velocity: float,
                      max_speed: float, deceleration: float, gain: float,
                      response_s: float = 1.5) -> tuple[float, float]:
    """Lead the measured vehicle momentum so braking starts before the corner.

    PX4 does not instantly track a velocity setpoint. Closing only the position
    error brakes too late; projecting measured velocity also damps lateral drift.
    Returns NED north/east velocity setpoints.
    """
    ex = dx - east_velocity * response_s
    ny = dy - north_velocity * response_s
    distance = math.hypot(ex, ny)
    if distance < 0.01:
        return 0.0, 0.0
    speed = approach_speed(distance, max_speed, deceleration, gain)
    return ny / distance * speed, ex / distance * speed


def yaw_error_deg(current_deg: float, target_deg: float) -> float:
    return (target_deg - current_deg + 180.0) % 360.0 - 180.0


def slew_yaw(current_deg: float, target_deg: float, max_rate_deg_s: float, dt_s: float) -> float:
    """Turn toward the target along the shortest way, no faster than the given rate."""
    step = max_rate_deg_s * dt_s
    return (current_deg + max(-step, min(step, yaw_error_deg(current_deg, target_deg)))) % 360.0


class SimClockRate:
    """Estimates simulation seconds per wall second from camera frame stamps."""

    def __init__(self) -> None:
        self.rate = 1.0
        self._anchor = None

    def update(self, sim_s: float, wall_s: float) -> None:
        if self._anchor is None or sim_s < self._anchor[0] or wall_s - self._anchor[1] > 5.0:
            self._anchor = (sim_s, wall_s)
            return
        wall_delta = wall_s - self._anchor[1]
        if wall_delta < 1.0:
            return
        measured = (sim_s - self._anchor[0]) / wall_delta
        self._anchor = (sim_s, wall_s)
        self.rate += 0.5 * (min(1.5, max(0.2, measured)) - self.rate)
