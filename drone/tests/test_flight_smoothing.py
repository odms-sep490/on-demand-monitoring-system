import math
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from flight_smoothing import SimClockRate, approach_speed, slew_yaw, vertical_velocity_down, yaw_error_deg


class FlightSmoothingTest(unittest.TestCase):
    def test_yaw_takes_shortest_way_and_respects_rate(self):
        self.assertAlmostEqual(slew_yaw(350, 10, 30, 0.1), 353)
        self.assertAlmostEqual(slew_yaw(10, 350, 30, 0.1), 7)
        self.assertAlmostEqual(slew_yaw(9, 10, 30, 0.1), 10)
        self.assertAlmostEqual(yaw_error_deg(359, 1), 2)

    def test_altitude_correction_has_no_dead_band_or_step(self):
        previous = vertical_velocity_down(-5, 4, 1.5)
        self.assertGreater(previous, 0)  # too high: go down
        for i in range(-499, 500):
            current = vertical_velocity_down(i / 100, 4, 1.5)
            self.assertLess(abs(current - previous), 0.02)
            previous = current

    def fly_leg(self, sim_rate, length=175.0):
        """One checklist leg: 100 ms wall tick, vehicle simulated in sim time with lag."""
        x = v = cmd = wall = 0.0
        overshoot = worst = peak = 0.0
        while wall < 120:
            dt = 0.1 * sim_rate
            remaining = length - x
            want = math.copysign(approach_speed(abs(remaining), 20, 3.0, 0.8), remaining)
            cmd += max(-4.5 * dt, min(4.5 * dt, want - cmd))
            before = v
            for _ in range(20):
                v += (cmd - v) * (dt / 20) / 0.4
                x += v * dt / 20
            wall += 0.1
            worst = max(worst, abs(v - before) / dt)
            peak, overshoot = max(peak, v), max(overshoot, x - length)
            if abs(length - x) <= 1.5 and abs(v) <= 0.8:
                break
        return wall, peak, overshoot, worst

    def test_leg_is_fast_and_smooth_at_any_simulator_speed(self):
        for rate in (0.4, 0.85, 1.0):
            wall, peak, overshoot, worst = self.fly_leg(rate)
            self.assertGreater(peak, 18)
            self.assertLess(overshoot, 1.5)
            self.assertLess(worst, 4.6)
            self.assertLess(wall * rate, 21)

    def test_sim_clock_tracks_slow_simulator(self):
        clock = SimClockRate()
        for i in range(100):
            clock.update(i * 0.1, i * 0.2)
        self.assertAlmostEqual(clock.rate, 0.5, places=1)
        clock.update(0.0, 20.0)  # simulator restarted
        self.assertGreater(clock.rate, 0.2)


if __name__ == "__main__":
    unittest.main()
