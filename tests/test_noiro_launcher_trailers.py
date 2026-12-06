"""Exercise native trailer selection and failure paths without a television or network."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


class TrailerTests(unittest.TestCase):
    def test_media_resolves_a_known_imdb_trailer_when_tmdb_is_unavailable(self):
        java = Path(os.environ['JAVA_HOME']) / 'bin'
        media = (ROOT / 'launcher-ui/app/src/tv/noiro/launcher/MediaMenu.java').read_text()
        start = media.index('        private TrailerResolver.Result nativeTrailer()')
        method = media[start:media.index('\n        }', start) + len('\n        }')]
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'MediaTrailerFixture.java'
            path.write_text(r'''import java.io.IOException;

public class MediaTrailerFixture {
    static final String ID = "tt2531336", YOUTUBE = "Abcdefghi01";
    static boolean tmdbAvailable;
    static int tmdbAttempts, publicAttempts;
    static class Title { String kind = "tv"; int id = 0; }
    static class Continue { String id = ID; }
    static class JSONObject {
        JSONObject optJSONObject(String key) { return null; }
        String optString(String key) { return ""; }
    }
    static class Tmdb {
        static boolean hasKey() { return tmdbAvailable; }
        static JSONObject get(String path) throws IOException { throw new IOException("offline"); }
    }
    static class FreeCatalog {
        static boolean imdb(String id) { return ID.equals(id); }
        static String trailerKey(String kind, String id) {
            if (!"tv".equals(kind) || !ID.equals(id)) throw new AssertionError("Wrong title identity");
            publicAttempts++;
            return YOUTUBE;
        }
    }
    static class TrailerResolver {
        static class Result { }
        static String youtubeKey(JSONObject data) { return null; }
        static Result resolve(String key, String id) {
            if (!YOUTUBE.equals(key) || !ID.equals(id)) throw new AssertionError("Missing native source");
            return new Result();
        }
    }
    final Title title = new Title();
    final Continue continuing = new Continue();
    void ensureTitle() throws IOException { tmdbAttempts++; throw new IOException("metadata unavailable"); }
''' + method + r'''

    public static void main(String[] args) throws Exception {
        var fixture = new MediaTrailerFixture();
        if (fixture.nativeTrailer() == null || tmdbAttempts != 0 || publicAttempts != 1)
            throw new AssertionError("A Media card should open with its own IMDb ID");
        tmdbAvailable = true;
        if (fixture.nativeTrailer() == null || tmdbAttempts != 1 || publicAttempts != 2)
            throw new AssertionError("A failed TMDB lookup should preserve the Media card identity");
    }
}
''')
            subprocess.run([str(java / 'javac'), '-d', tmp, str(path)], check=True)
            subprocess.run([str(java / 'java'), '-cp', tmp, 'MediaTrailerFixture'], check=True)

    def test_native_selection_identity_and_fallback(self):
        java = Path(os.environ['JAVA_HOME']) / 'bin'
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            sources = {
                'org/json/JSONObject.java': r'''package org.json;
import java.util.*;
public class JSONObject {
 final Map<String,Object> m=new HashMap<>();
 public JSONObject(){} public JSONObject(String value){throw new UnsupportedOperationException("network disabled in fixture");}
 public JSONObject put(String k,Object v){m.put(k,v);return this;}
 public boolean has(String k){return m.containsKey(k);}
 public String optString(String k){return m.get(k) instanceof String?(String)m.get(k):"";}
 public boolean optBoolean(String k){return Boolean.TRUE.equals(m.get(k));}
 public int optInt(String k){return (int)optLong(k);}
 public long optLong(String k){return m.get(k) instanceof Number?((Number)m.get(k)).longValue():0;}
 public JSONObject optJSONObject(String k){return m.get(k) instanceof JSONObject?(JSONObject)m.get(k):null;}
 public JSONObject getJSONObject(String k){JSONObject v=optJSONObject(k);if(v==null)throw new IllegalArgumentException();return v;}
 public JSONArray optJSONArray(String k){return m.get(k) instanceof JSONArray?(JSONArray)m.get(k):null;}
 public JSONArray getJSONArray(String k){JSONArray v=optJSONArray(k);if(v==null)throw new IllegalArgumentException();return v;}
}''',
                'org/json/JSONArray.java': r'''package org.json;
import java.util.*;
public class JSONArray {
 final List<Object> a=new ArrayList<>();
 public JSONArray put(Object v){a.add(v);return this;} public int length(){return a.size();}
 public JSONObject optJSONObject(int i){return i>=0&&i<a.size()&&a.get(i) instanceof JSONObject?(JSONObject)a.get(i):null;}
 public JSONObject getJSONObject(int i){JSONObject v=optJSONObject(i);if(v==null)throw new IllegalArgumentException();return v;}
}''',
                'org/json/JSONTokener.java': r'''package org.json;
public class JSONTokener {
 public static JSONObject parsed;
 private final String raw;
 public JSONTokener(String raw){this.raw=raw;}
 public Object nextValue(){if(!raw.startsWith("{fixture}"))throw new IllegalArgumentException();return parsed;}
}''',
                'tv/noiro/launcher/TrailerHarness.java': r'''package tv.noiro.launcher;
import org.json.*;
public class TrailerHarness {
 static final String VIDEO="https://r1.googlevideo.com/videoplayback?fixture=video",AUDIO="https://r1.googlevideo.com/videoplayback?fixture=audio";
 static void check(boolean ok){if(!ok)throw new AssertionError();}
 static JSONObject format(String url,String mime,int height,int itag)throws Exception{return new JSONObject().put("url",url).put("mimeType",mime).put("height",height).put("itag",itag);}
 static JSONObject stream()throws Exception{return new JSONObject().put("formats",new JSONArray().put(format(VIDEO,"video/mp4",360,18)));}
 static JSONObject response(String id,JSONObject data)throws Exception{return new JSONObject().put("videoDetails",new JSONObject().put("videoId",id)).put("playabilityStatus",new JSONObject().put("status","OK")).put("streamingData",data);}
 static JSONObject tmdbVideo(String type,String key,boolean official){return new JSONObject().put("site","YouTube").put("type",type).put("key",key).put("official",official);}
 static JSONObject mp4(String url,int height){return new JSONObject().put("format","mp4").put("height",height).put("url",url);}
 static void checkOfficialTeaser()throws Exception{
  String page="https://www.starwars.com/video/teaser-trailer-star-wars-starfighter";
  String path="/s/p/1068292/sp/106829200/serveFlavor/entryId/1_cfmzhiix/video.mp4";
  String best="https://mh-kaltura.akamaized.net"+path+"?fixture=retained";
  var flavors=new JSONArray().put(mp4(best,718)).put(mp4("https://mh-kaltura.akamaized.net"+path,1036))
      .put(mp4("https://mh-kaltura.akamaized.net.evil.test"+path,720));
  var video=new JSONObject().put("canonical_url",page).put("video_id","66181c4a78ddcdeb74851fcd").put("flavors",flavors);
  var module=new JSONObject().put("type","trailer").put("module_data",new JSONObject().put("data",new JSONArray().put(video)));
  JSONTokener.parsed=new JSONObject().put("page",new JSONObject().put("content",new JSONObject().put("home",
      new JSONObject().put("stack",new JSONArray().put(module)))));
  String fixture="<script>window['__matterhorn-fitt__']={fixture};</script>";
  check(TrailerResolver.publishedStarfighter(fixture).video.equals(best));
  video.put("video_id","unrelated");
  check(TrailerResolver.publishedStarfighter(fixture)==null);
  check(TrailerResolver.publisherImdbForPlex("648e8cf18e29651c6c01e2b7", "other").equals("tt28069611"));
  check(TrailerResolver.publisherImdbForPlex("unrelated", "other").isEmpty());
 }
 public static void main(String[] args)throws Exception{
  checkOfficialTeaser();
  var videos=new JSONArray().put(tmdbVideo("Trailer","abcdefghijk",false)).put(tmdbVideo("Teaser","zbcdefghijk",true));
  var title=new JSONObject().put("videos",new JSONObject().put("results",videos));
  check(TrailerResolver.youtubeKey(title).equals("zbcdefghijk"));
  videos.put(tmdbVideo("Trailer","ybcdefghijk",true));
  check(TrailerResolver.youtubeKey(title).equals("ybcdefghijk"));
  for(String bad:new String[]{"http://r.googlevideo.com/a","https://googlevideo.com.evil.test/a","https://notgooglevideo.com/a","https://user@r.googlevideo.com/a","https://r.googlevideo.com:8080/a","https://r.googlevideo.com/a#fragment"})check(!TrailerResolver.mediaUrl(bad,"googlevideo.com"));
  check(TrailerResolver.mediaUrl(VIDEO,"googlevideo.com"));
  check(TrailerResolver.select(stream(),"ua").audio.isEmpty());
  JSONObject data=stream().put("adaptiveFormats",new JSONArray().put(format(VIDEO,"video/mp4; codecs=avc1",1080,137)).put(format(AUDIO,"audio/mp4; codecs=mp4a",0,140)));
  TrailerResolver.Result pair=TrailerResolver.select(data,"per-client-UA");check(pair.audio.equals(AUDIO)&&pair.userAgent.equals("per-client-UA"));
  data.put("adaptiveFormats",new JSONArray().put(format(VIDEO,"video/mp4; codecs=avc1",1080,137)));check(TrailerResolver.select(data,"ua").audio.isEmpty());
  JSONObject cipher=format(VIDEO,"video/mp4",720,22).put("signatureCipher","requires decipher");check(TrailerResolver.select(new JSONObject().put("formats",new JSONArray().put(cipher)),"ua")==null);
  data.put("formats",new JSONArray());check(TrailerResolver.select(data,"ua")==null);
  JSONObject imdb=new JSONObject().put("data",new JSONObject().put("title",new JSONObject().put("primaryVideos",new JSONObject().put("edges",new JSONArray().put(new JSONObject().put("node",new JSONObject().put("name",new JSONObject().put("value","Official trailer")).put("playbackURLs",new JSONArray().put(new JSONObject().put("url","https://video.media-imdb.com/trailer.mp4").put("mimeType","video/mp4").put("videoDefinition","DEF_1080p")))))))));
  check(TrailerResolver.imdb(imdb).video.equals("https://video.media-imdb.com/trailer.mp4"));
  int[] calls={0};
  TrailerResolver.resolve("abcdefghijk","tt1234567",(url,body,ua)->{calls[0]++;check(url.equals("https://api.graphql.imdb.com/"));check(body.getJSONObject("variables").optString("id").equals("tt1234567"));return imdb;},result->true);
  check(calls[0]==1);calls[0]=0;
  TrailerResolver.resolve(null,"tt1234567",(url,body,ua)->{calls[0]++;return imdb;},result->true);
  check(calls[0]==1);calls[0]=0;
  TrailerResolver.Result resolved=TrailerResolver.resolve("abcdefghijk","",(url,body,ua)->{calls[0]++;check(url.startsWith("https://www.youtube.com/"));if(calls[0]==1)return response("wrong-video",stream());return response("abcdefghijk",stream());},result->true);
  check(calls[0]==2&&resolved.userAgent.contains("android.youtube"));
  calls[0]=0;
  TrailerResolver.resolve("abcdefghijk","",(url,body,ua)->{calls[0]++;return response("abcdefghijk",stream());},result->calls[0]>1);
  check(calls[0]==2);
  calls[0]=0;try{TrailerResolver.resolve("bad","",(url,body,ua)->{calls[0]++;return new JSONObject();},result->true);throw new AssertionError();}catch(java.io.IOException expected){}check(calls[0]==0);
  try{TrailerResolver.resolve("abcdefghijk","",(url,body,ua)->{throw new java.io.IOException("provider secret");},result->true);throw new AssertionError();}catch(java.io.IOException expected){check(expected.getMessage().equals("Trailer unavailable"));}
  System.out.println("PASS: native muxed/adaptive selection, complete A/V pairs, host validation, client UA and safe failures");
 }
}'''
            }
            paths = []
            for name, text in sources.items():
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text)
                paths.append(str(path))
            paths.append(str(ROOT / 'launcher-ui/app/src/tv/noiro/launcher/TrailerResolver.java'))
            subprocess.run([str(java / 'javac'), '-d', tmp, *paths], check=True)
            subprocess.run([str(java / 'java'), '-cp', tmp, 'tv.noiro.launcher.TrailerHarness'], check=True)
