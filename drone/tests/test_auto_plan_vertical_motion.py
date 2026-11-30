"""Exercise the real nested controller loop without importing MAVSDK/Gazebo."""
import ast
import math
import sys
from types import SimpleNamespace
from pathlib import Path
import unittest
from unittest.mock import AsyncMock


sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from flight_smoothing import approach_speed, vertical_velocity_down, slew_yaw


class AutoPlanVerticalMotionTest(unittest.IsolatedAsyncioTestCase):
    def controller(self, target_altitude):
        source = Path(__file__).resolve().parents[1] / "flight_controller.py"
        tree = ast.parse(source.read_text(encoding="utf-8-sig"))
        loop = next(node for node in ast.walk(tree)
                    if isinstance(node, ast.AsyncFunctionDef) and node.name == "update_auto_plan")
        loop.body = [ast.Global(node.names) if isinstance(node, ast.Nonlocal) else node
                     for node in loop.body]
        module = ast.fix_missing_locations(ast.Module(body=[loop], type_ignores=[]))
        state = dict(
            math=math, time=type("Clock", (), {"monotonic": staticmethod(lambda: 1.0)}),
            camera=SimpleNamespace(sim_clock=SimpleNamespace(rate=1.0)),
            approach_speed=approach_speed, vertical_velocity_down=vertical_velocity_down, slew_yaw=slew_yaw,
            AUTO_PLAN_DECEL_M_S2=1.5, AUTO_PLAN_APPROACH_GAIN=0.5,
            AUTO_PLAN_YAW_RATE_DEG_S=30.0, current_yaw_deg=0.0,
            auto_plan_active=True, local_position_ready=True,
            auto_plan_last_update_s=None, auto_plan_index=0,
            auto_plan_desired_altitude_m=10.0, current_local_down_m=-10.0,
            current_local_north_m=0.0, current_local_east_m=0.0,
            current_north_m_s=0.0, current_east_m_s=0.0, current_down_m_s=0.0,
            current_velocity_north_m_s=0.0, current_velocity_east_m_s=0.0,
            px4_ned_to_sim_xy=lambda n, e: (e, n),
            auto_plan_points=[dict(simX=100, simY=100, altitudeM=target_altitude,
                                   reason="TRANSIT", speedMps=5.5)],
            AUTO_PLAN_REACHED_RADIUS_M=5.0, AUTO_PLAN_SLOWDOWN_RADIUS_M=35.0,
            AUTO_PLAN_ALTITUDE_RAMP_M=0.6, AUTO_PLAN_ALTITUDE_TOLERANCE_M=4.0,
            AUTO_PLAN_MIN_SPEED_M_S=1.2, AUTO_PLAN_MAX_SPEED_M_S=5.5,
            AUTO_PLAN_VERTICAL_MAX_SPEED_M_S=0.4, AUTO_PLAN_VERTICAL_GAIN=0.08,
            AUTO_PLAN_HORIZONTAL_ACCEL_M_S2=2.5, AUTO_PLAN_VERTICAL_ACCEL_M_S2=1.5,
            AUTO_PLAN_SETPOINT_SMOOTHING=0.25, control_speed_m_s=8.0,
            control_vertical_speed_m_s=2.5, connection_manager=object(), avoidance=None,
            set_motion=AsyncMock(return_value=None),
        )
        exec(compile(module, str(source), "exec"), state)
        return state

    async def test_climb_can_accumulate_smoothed_velocity_from_rest(self):
        state = self.controller(60.0)
        for _ in range(30):
            await state["update_auto_plan"]()
        self.assertLess(state["current_down_m_s"], -0.3)
        self.assertLess(state["set_motion"].call_args.args[3], -0.3)

    async def test_descent_can_accumulate_smoothed_velocity_from_rest(self):
        state = self.controller(0.0)
        for _ in range(30):
            await state["update_auto_plan"]()
        self.assertGreater(state["current_down_m_s"], 0.3)

    async def test_at_target_altitude_does_not_introduce_vertical_motion(self):
        state = self.controller(10.0)
        await state["update_auto_plan"]()
        self.assertEqual(state["current_down_m_s"], 0.0)


if __name__ == "__main__":
    unittest.main()
