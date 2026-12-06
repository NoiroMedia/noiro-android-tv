"""Run the player language and release matchers against mixed add-on metadata."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


class SubtitleSelectionTests(unittest.TestCase):
    def test_language_aliases_and_subtitle_release_matching(self):
        java = Path(os.environ['JAVA_HOME']) / 'bin'
        source = ROOT / 'launcher-ui/app/src/tv/noiro/launcher/SubtitleSelection.java'
        with tempfile.TemporaryDirectory() as tmp:
            harness = Path(tmp) / 'SelectionHarness.java'
            harness.write_text(r'''package tv.noiro.launcher;
import java.util.*;
public class SelectionHarness {
  static void check(boolean value) { if (!value) throw new AssertionError(); }
  public static void main(String[] args) {
    List<String> preferred = SubtitleSelection.languages("bos,hr-HR,srp,en_US,deu,fr");
    check(preferred.equals(Arrays.asList("bs","hr","sr","en","de")));
    check(SubtitleSelection.languages("und,invalid,bos,bs,eng,en").equals(Arrays.asList("bs","en")));
    check(SubtitleSelection.rank(preferred,"hrv") == 1);
    check(SubtitleSelection.rank(preferred,"ger") == 4);
    check(SubtitleSelection.rank(preferred,null) == Integer.MAX_VALUE);
    check(SubtitleSelection.languages("").isEmpty());
    SubtitleRelease video = new SubtitleRelease("Example.S02E03.BluRay-1080p-x265-25fps-njinja.mkv", "", 24);
    SubtitleRelease exact = new SubtitleRelease("Example.S02E03.BluRay-1080p-x265-25fps-njinja.hr.srt", "", 0);
    SubtitleRelease close = new SubtitleRelease("Example.S02E03.720p.BDRip.HEVC.25fps-njinja.srt", "", 0);
    SubtitleRelease other = new SubtitleRelease("Example.S02E03.BluRay.1080p.x265.25fps-other.srt", "", 0);
    SubtitleRelease wrong = new SubtitleRelease("Example.S02E03.BluRay.1080p.x265.23.976fps-njinja.srt", "", 0);
    SubtitleRelease opaque = new SubtitleRelease("1234", "English", 0);
    check(video.score(exact) > video.score(close));
    check(video.score(close) > video.score(other));
    check(video.score(other) > video.score(opaque));
    check(video.score(opaque) > video.score(wrong));
    check(video.timingConflict(wrong) && !video.timingConflict(opaque) && !video.timingConflict(exact));
    check(video.family().equals(close.family()));
    SubtitleRelease extended = new SubtitleRelease("Example.Extended.1080p.WEB-DL.x264-group", "", 23.976f);
    SubtitleRelease theatrical = new SubtitleRelease("Example.Theatrical.1080p.WEB-DL.x264-group", "", 23.976f);
    check(extended.rate.equals(wrong.rate) && extended.timingConflict(theatrical));
    check(new SubtitleRelease("", "https://example.invalid/BluRay.x265-25fps-njinja", 0).family().isEmpty());
  }
}''')
            release = source.with_name('SubtitleRelease.java')
            subprocess.run([str(java / 'javac'), '-encoding', 'UTF-8', '-d', tmp, str(source), str(release), str(harness)], check=True)
            subprocess.run([str(java / 'java'), '-cp', tmp, 'tv.noiro.launcher.SelectionHarness'], check=True)
