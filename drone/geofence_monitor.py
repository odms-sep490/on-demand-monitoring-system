"""PX4 local position to simulation world coordinates."""
from __future__ import annotations

import math
import os


DEFAULT_PX4_HOME_SIM_X_M = 0.0
DEFAULT_PX4_HOME_SIM_Y_M = -280.0


def _float_env(name: str, default: float) -> float:
    raw = os.getenv(name)
    if raw is None or not raw.strip():
        return default
    try:
        value = float(raw)
    except ValueError:
        return default
    return value if math.isfinite(value) else default


PX4_HOME_SIM_X_M = _float_env("GEOFENCE_PX4_HOME_SIM_X_M", DEFAULT_PX4_HOME_SIM_X_M)
PX4_HOME_SIM_Y_M = _float_env("GEOFENCE_PX4_HOME_SIM_Y_M", DEFAULT_PX4_HOME_SIM_Y_M)


def px4_ned_to_sim_xy(north_m: float, east_m: float) -> tuple[float, float]:
    """Map PX4 local NED to LOCAL_SIMULATION_METERS_GAZEBO_XY.

    The simulation metadata declares PX4 north as simulation Y and PX4 east as
    simulation X. PX4 local NED is relative to the vehicle home/spawn point, so
    compact-world Gazebo coordinates need the spawn offset added back.
    """
    return PX4_HOME_SIM_X_M + east_m, PX4_HOME_SIM_Y_M + north_m
