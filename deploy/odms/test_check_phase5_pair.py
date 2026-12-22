import unittest
from deploy.odms.check_phase5_pair import BASE, ROOT, check


class PairTest(unittest.TestCase):
    ui = "VITE_ORDER_V2_REWORK_ENABLED"
    needed = {BASE, ui} | {ROOT + name + "-enabled" for name in
        "rework offer proposal files submit preflight confirmation review".split()}

    def test_disabled_before_migration(self):
        check(set(), self.needed, False, False)

    def test_partial_pair(self):
        check(self.needed, self.needed, True, True)
        for flag in self.needed - {self.ui}:
            with self.subTest(flag=flag), self.assertRaises(ValueError):
                check(self.needed - {flag}, self.needed, True, True)

    def test_block_schema_downgrade(self):
        with self.assertRaises(ValueError):
            check(set(), self.needed, False, True)

    def test_no_values_echoed(self):
        with self.assertRaises(ValueError) as error:
            check({BASE + "=private"}, self.needed, True, False)
        self.assertNotIn("private", str(error.exception))
