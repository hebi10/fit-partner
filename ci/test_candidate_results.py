from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

from check_candidate_results import check, REQUIRED


class CandidateResultsTest(unittest.TestCase):
    def test_all_checks_must_run_including_export(self):
        with tempfile.TemporaryDirectory() as folder:
            base = Path(folder)
            path = base / "TEST-fixture.xml"
            suite = ET.Element("testsuite")
            for key in sorted(REQUIRED):
                ET.ElementTree(suite).write(path)
                with self.assertRaises(ValueError):
                    check(base)
                cls, name = key.split("#")
                case = ET.SubElement(suite, "testcase", classname="com.haebi.fitpartner." + cls, name=name)
                if "Export" in name:
                    export = case
            ET.ElementTree(suite).write(path)
            self.assertEqual(check(base), 5)
            ET.SubElement(export, "skipped")
            ET.ElementTree(suite).write(path)
            with self.assertRaises(ValueError):
                check(base)
