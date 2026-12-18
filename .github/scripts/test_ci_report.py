import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from ci_report import generate


class ReportTest(unittest.TestCase):
    def report(self, xml, outcome="success", required=()):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "suite.xml"
            path.write_text(xml, encoding="utf-8")
            return generate("CI", [path], outcome, required)

    def test_surefire_excludes_raw_output(self):
        ok, summary, data = self.report("""
          <testsuite name="com.ondemandmonitoring.mission.Example" tests="1">
            <properties><property name="secret" value="PRIVATE"/></properties>
            <testcase name="test"><system-out>PRIVATE</system-out></testcase>
          </testsuite>""")
        self.assertTrue(ok)
        self.assertIn("mission", summary)
        self.assertNotIn("PRIVATE", summary + str(data))

    def test_vitest_nonpassing_cases_and_module(self):
        for tag in ("skipped", "failure", "error"):
            ok, summary, data = self.report(f"""
              <testsuites tests="2"><testsuite name="src/features/orders/form.test.ts" tests="2">
                <testcase name="ok"/><testcase name="a|b"><{tag}>PRIVATE</{tag}></testcase>
              </testsuite></testsuites>""")
            self.assertFalse(ok)
            self.assertIn("orders", summary)
            self.assertIn("50.00%", summary)
            self.assertNotIn("PRIVATE", summary + str(data))
            self.assertEqual(1, data["counts"][tag])

    def test_incomplete_results_block_publication(self):
        good = '<testsuite name="ok" tests="1"><testcase name="a"/></testsuite>'
        self.assertFalse(generate("CI", [], "success")[0])
        self.assertFalse(self.report(good, "failure")[0])
        self.assertFalse(self.report(good, required=["missing"])[0])
        self.assertTrue(self.report(good, required=["ok"])[0])
        for xml in ("<bad", '<testsuite name="empty" tests="0"/>',
                    good.replace('tests="1"', 'tests="2"'), good.replace('tests=', 'skipped="1" tests=')):
            self.assertFalse(self.report(xml)[0])


if __name__ == "__main__":
    unittest.main()
