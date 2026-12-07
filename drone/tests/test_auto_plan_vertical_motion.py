"""Exercise the real nested controller loop without importing MAVSDK/Gazebo."""
import ast
import asyncio
import math
import sys
from types import SimpleNamespace
from pathlib import Path
import unittest
from unittest.mock import AsyncMock, Mock


sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from flight_smoothing import approach_speed, vertical_velocity_down, slew_yaw, yaw_error_deg, waypoint_velocity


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
            yaw_error_deg=yaw_error_deg, AUTO_PLAN_MEDIA_STOP_SPEED_M_S=0.8,
            waypoint_velocity=waypoint_velocity,
            AUTO_PLAN_MEDIA_SETTLE_S=1.4, auto_plan_media_hold_index=None,
            auto_plan_media_hold_started_s=None, run_auto_plan_media_actions=AsyncMock(),
            auto_plan_camera_task=None, asyncio=asyncio, track_background_task=Mock(),
            CAMERA_VIDEO_TOPIC="", video_recorder=Mock(),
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

    async def test_near_corner_still_corrects_position_while_turning(self):
        state = self.controller(10.0)
        state['auto_plan_points'][0].update(simX=1, simY=0, yawDeg=90,
                                           sequence=1, mediaActions=['photo'])
        await state['update_auto_plan']()
        self.assertGreater(state['current_east_m_s'], 0)
        self.assertGreater(state['current_yaw_deg'], 0)
        state['run_auto_plan_media_actions'].assert_not_awaited()

    async def test_photo_waits_for_final_altitude_not_the_climb_ramp(self):
        state = self.controller(60.0)
        state['auto_plan_points'][0].update(simX=0, simY=0, yawDeg=0,
                                           sequence=1, mediaActions=['photo'])
        await state['update_auto_plan']()
        self.assertIsNone(state['auto_plan_media_hold_started_s'])
        state['run_auto_plan_media_actions'].assert_not_awaited()

    async def test_camera_command_runs_without_blocking_motion_updates(self):
        state = self.controller(60.0)
        state['camera_orientation'] = SimpleNamespace(current_pitch_deg=-90, set_pitch=Mock())
        state['auto_plan_points'] = [
            dict(simX=x, simY=y, altitudeM=60, reason='CHECKLIST_PHOTO_CORNER',
                 speedMps=8, yawDeg=45, sequence=i, mediaActions=['photo'])
            for i, (x, y) in enumerate(((100, 100), (100, 200), (200, 200), (200, 100)))
        ]
        await state['update_auto_plan']()
        state['set_motion'].assert_awaited_once()
        self.assertIsInstance(state['auto_plan_camera_task'], asyncio.Task)
        await state['auto_plan_camera_task']
        state['camera_orientation'].set_pitch.assert_called_once()

    async def test_media_waits_for_in_flight_camera_command(self):
        state = self.controller(10.0)
        state['auto_plan_points'][0].update(simX=0, simY=0, yawDeg=0,
                                           sequence=1, mediaActions=['photo'])
        pending = asyncio.get_running_loop().create_future()
        state['auto_plan_camera_task'] = pending
        await state['update_auto_plan']()
        self.assertIsNone(state['auto_plan_media_hold_started_s'])
        state['run_auto_plan_media_actions'].assert_not_awaited()
        pending.cancel()

    async def test_corner_converges_and_captures_once_with_vehicle_lag(self):
        for rate, lag, speed in ((0.4, 0.4, 8), (1.0, 0.4, 8), (0.7, 1.5, 22)):
            state = self.controller(10.0)
            state['camera'].sim_clock.rate = rate
            state['auto_plan_points'][0].update(simX=100, simY=0, yawDeg=90,
                                               sequence=1, mediaActions=['photo'], reachedRadiusM=1.5)
            state['AUTO_PLAN_MAX_SPEED_M_S'] = speed
            state['control_speed_m_s'] = speed
            state['auto_plan_points'][0]['speedMps'] = speed
            state['AUTO_PLAN_HORIZONTAL_ACCEL_M_S2'] = 5
            clock = [0.0]
            state['time'] = SimpleNamespace(monotonic=lambda: clock[0])
            x = velocity = 0.0
            overshoot = 0.0
            for _ in range(2000):
                clock[0] += 0.1
                await state['update_auto_plan']()
                if state['auto_plan_index'] == 1:
                    break
                for _ in range(20):
                    dt = 0.1 * rate / 20
                    velocity += (state['current_east_m_s'] - velocity) * dt / lag
                    x += velocity * dt
                state['current_local_east_m'] = x
                state['current_velocity_east_m_s'] = velocity
                overshoot = max(overshoot, x - 100)
            self.assertEqual(state['auto_plan_index'], 1)
            self.assertLess(overshoot, 1.5)
            state['run_auto_plan_media_actions'].assert_awaited_once()

    async def test_turning_corner_converges_with_momentum_on_both_axes(self):
        state = self.controller(10.0)
        state['auto_plan_points'][0].update(simX=30, simY=0, yawDeg=270,
                                           sequence=1, mediaActions=['photo'], reachedRadiusM=1.5)
        state['current_north_m_s'] = 5.0
        state['current_velocity_north_m_s'] = 5.0
        clock = [0.0]
        state['time'] = SimpleNamespace(monotonic=lambda: clock[0])
        north = east = east_velocity = 0.0
        north_velocity = 5.0
        for _ in range(1200):
            clock[0] += 0.1
            previous_yaw = state['current_yaw_deg']
            await state['update_auto_plan']()
            self.assertLessEqual(abs(yaw_error_deg(previous_yaw, state['current_yaw_deg'])), 3.01)
            if state['auto_plan_index'] == 1:
                break
            for _ in range(20):
                north_velocity += (state['current_north_m_s'] - north_velocity) * 0.005 / 0.4
                east_velocity += (state['current_east_m_s'] - east_velocity) * 0.005 / 0.4
                north += north_velocity * 0.005
                east += east_velocity * 0.005
            state.update(current_local_north_m=north, current_local_east_m=east,
                         current_velocity_north_m_s=north_velocity,
                         current_velocity_east_m_s=east_velocity)
        self.assertEqual(state['auto_plan_index'], 1)
        self.assertLess(math.hypot(north, east - 30), 1.5)
        state['run_auto_plan_media_actions'].assert_awaited_once()


if __name__ == "__main__":
    unittest.main()
