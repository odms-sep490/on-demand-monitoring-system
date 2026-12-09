import sys
import unittest
from pathlib import Path


sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from geofence_monitor import px4_ned_to_sim_xy  # noqa: E402


class Px4ToSimulationMappingTest(unittest.TestCase):
    def test_px4_ned_to_sim_xy_mapping(self) -> None:
        self.assertEqual((20.0, -270.0), px4_ned_to_sim_xy(10.0, 20.0))

    def test_spawn_offset_is_added_to_both_axes(self) -> None:
        self.assertEqual((-190.0, -240.0), px4_ned_to_sim_xy(40.0, -190.0))


if __name__ == "__main__":
    unittest.main()
