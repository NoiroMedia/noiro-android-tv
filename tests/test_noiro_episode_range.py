import os
from pathlib import Path
import subprocess
import tempfile
import unittest


class EpisodeRangeTest(unittest.TestCase):
    def test_up_to_selected_episode(self):
        package = Path(__file__).resolve().parents[1] / 'launcher-ui/app/src/tv/noiro/launcher'
        java = Path(os.environ['JAVA_HOME']) / 'bin'
        with tempfile.TemporaryDirectory() as root:
            harness = Path(root) / 'RangeHarness.java'
            harness.write_text("""package tv.noiro.launcher;
import java.util.*;
class RangeHarness {
 public static void main(String[] args) {
    List<Integer> roster = Arrays.asList(10004, 1, 20003, 10001, 20005, 10004, 30001, 20001);
    if (!EpisodeRange.through(roster, EpisodeRange.key(2,3)).equals(Arrays.asList(10001,10004,20001,20003)))
        throw new AssertionError("range must cross seasons, include its endpoint and skip gaps and specials");
    if (!EpisodeRange.through(roster,1).equals(Collections.singletonList(1)))
        throw new AssertionError("specials are separate");
    try { EpisodeRange.through(roster,20002); throw new AssertionError("missing target"); }
    catch (IllegalArgumentException expected) {}
 }
}
""")
            subprocess.run([java / 'javac', '-d', root, package / 'EpisodeRange.java', harness], check=True)
            subprocess.run([java / 'java', '-cp', root, 'tv.noiro.launcher.RangeHarness'], check=True)
