from pathlib import Path
import re
import unittest
from xml.etree import ElementTree

APP = Path(__file__).resolve().parents[1] / "launcher-ui/app"
SOURCE = APP / "src/tv/noiro/launcher"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class KidsEntryPointTests(unittest.TestCase):
    def test_adult_activities_check_kids_before_initializing(self):
        manifest = ElementTree.parse(APP / "AndroidManifest.xml")
        for activity in manifest.findall(".//activity"):
            name = activity.attrib[ANDROID + "name"].split(".")[-1]
            with self.subTest(activity=name):
                if name != "HomeActivity":
                    self.assertEqual(activity.attrib[ANDROID + "exported"], "false")
                if name in {"KidsActivity", "KidsPlaybackActivity"}:
                    continue
                guard = "redirectHome" if name == "HomeActivity" else "blockAdultScreen"
                source = (SOURCE / (name + ".java")).read_text()
                self.assertRegex(source, re.compile(
                    r"super\.onCreate\([^)]*\);\s*" +
                    r"if \(KidsMode\." + guard + r"\(this\)\) return;"
                ))
