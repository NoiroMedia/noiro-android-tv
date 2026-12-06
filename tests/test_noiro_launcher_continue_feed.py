"""Exercise real feed loading and row reconciliation without a TV or account."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
PACKAGE = ROOT / 'launcher-ui/app/src/tv/noiro/launcher'


class ContinueFeedTests(unittest.TestCase):
    def run_harness(self, sources, fixtures, main):
        java = Path(os.environ['JAVA_HOME']) / 'bin'
        with tempfile.TemporaryDirectory() as directory:
            temp = Path(directory)
            paths = []
            for name, content in fixtures.items():
                path = temp / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(content)
                paths.append(str(path))
            subprocess.run([str(java/'javac'), '-d', directory,
                            *[str(PACKAGE/name) for name in sources], *paths], check=True)
            subprocess.run([str(java/'java'), '-cp', directory, main], check=True, timeout=15)

    def test_recent_activity_moves_to_front_and_catalogs_keep_stable_order(self):
        self.run_harness(['HomeRowOrder.java'], {'OrderHarness.java': r'''
package tv.noiro.launcher;
import java.util.*;
public class OrderHarness {
 static final class Card { final String id, label; Card(String id,String label){this.id=id;this.label=label;} }
 static void check(boolean value,String why){if(!value)throw new AssertionError(why);}
 static String ids(List<Card> cards){StringBuilder result=new StringBuilder();for(Card c:cards)result.append(c.id);return result.toString();}
 public static void main(String[] args){
  Card a=new Card("a","old a"),b=new Card("b","old b");
  List<Card> previous=Collections.unmodifiableList(Arrays.asList(a,b));
  Card recentB=new Card("b","new episode"),newA=new Card("a","updated a"),newC=new Card("c","new title");
  List<Card> fresh=Collections.unmodifiableList(Arrays.asList(recentB,newA,newC));
  List<Card> continuing=HomeRowOrder.reconcile("continue",previous,fresh,c->c.id);
  check(ids(continuing).equals("bac"),"latest watched title must move to the front");
  check(continuing.get(0)==recentB,"a new episode must replace its old title card");
  check(ids(HomeRowOrder.reconcile("plex:discover",previous,fresh,c->c.id)).equals("abc"),"Discover should retain its stable order");
  check(ids(HomeRowOrder.reconcile("continue",previous,Arrays.asList(newC,recentB),c->c.id)).equals("cb"),"completed/removed titles must disappear");
  check(ids(HomeRowOrder.reconcile("recommendations",previous,Arrays.asList(newC,recentB),c->c.id)).equals("bc"),"stable catalogs drop removed titles and append new ones");
  check(ids(HomeRowOrder.reconcile("continue",previous,Arrays.asList(recentB,recentB,newC),c->c.id)).equals("bc"),"duplicate identities must not create duplicate cards");
  check(ids(previous).equals("ab")&&ids(fresh).equals("bac"),"reconciliation must not mutate either input");
  check(HomeRowOrder.reconcile("continue",previous,Collections.<Card>emptyList(),c->c.id).isEmpty(),"an empty fresh feed must remove old entries");
 }
}
'''}, 'tv.noiro.launcher.OrderHarness')

    def test_real_feed_retains_late_next_episodes_and_refreshes_their_pointers(self):
        fixtures = {
            'android/content/SharedPreferences.java': r'''
package android.content;
import java.util.*;
public class SharedPreferences {
 private final Map<String,Set<String>> data=new HashMap<>();
 public Set<String> getStringSet(String key,Set<String> fallback){return data.getOrDefault(key,fallback);}
 public Editor edit(){return new Editor();}
 public final class Editor {
  public Editor putStringSet(String key,Set<String> values){data.put(key,new HashSet<>(values));return this;}
  public boolean commit(){return true;} public void apply(){}
 }
}
''',
            'android/content/Context.java': r'''
package android.content;
public class Context {
 public static final int MODE_PRIVATE=0;
 private final SharedPreferences preferences=new SharedPreferences();
 public Context getApplicationContext(){return this;}
 public SharedPreferences getSharedPreferences(String name,int mode){return preferences;}
}
''',
            'android/os/Looper.java': r'''
package android.os;
public class Looper { public static Looper getMainLooper(){return new Looper();} }
''',
            'android/os/Handler.java': r'''
package android.os;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
public class Handler {
 private static final BlockingQueue<Runnable> queue=new LinkedBlockingQueue<>();
 public Handler(Looper ignored){}
 public boolean post(Runnable task){return queue.offer(task);}
 public boolean postDelayed(Runnable task,long delay){return true;}
 public void removeCallbacks(Runnable task){queue.remove(task);}
 public static void until(BooleanSupplier ready)throws Exception {
  long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
  while(!ready.getAsBoolean()){
   if(System.nanoTime()>deadline)throw new AssertionError("feed refresh timed out");
   Runnable task=queue.poll(100,TimeUnit.MILLISECONDS);if(task!=null)task.run();
  }
 }
}
''',
            'org/json/JSONObject.java': r'''
package org.json;
import java.util.*;
public class JSONObject {
 private final Map<String,Object> values=new HashMap<>();
 public JSONObject put(String key,Object value){values.put(key,value);return this;}
 public String optString(String key){return optString(key,"");}
 public String optString(String key,String fallback){Object v=values.get(key);return v instanceof String?(String)v:fallback;}
 public Object opt(String k){return values.get(k);}
 public int length(){return values.size();}
 public JSONObject getJSONObject(String k){return (JSONObject)values.get(k);}
 public JSONArray getJSONArray(String k){return (JSONArray)values.get(k);}
 public int optInt(String key){return (int)optLong(key);}
 public long optLong(String key){Object v=values.get(key);return v instanceof Number?((Number)v).longValue():0;}
 public double optDouble(String key,double fallback){Object v=values.get(key);return v instanceof Number?((Number)v).doubleValue():fallback;}
 public boolean optBoolean(String key){return Boolean.TRUE.equals(values.get(key));}
 public JSONArray optJSONArray(String key){Object v=values.get(key);return v instanceof JSONArray?(JSONArray)v:null;}
}
''',
            'org/json/JSONArray.java': r'''
package org.json;
import java.util.*;
public class JSONArray {
 private final List<Object> values=new ArrayList<>();
 public JSONArray put(Object value){values.add(value);return this;}
 public String optString(int i){return String.valueOf(values.get(i));}
 public int length(){return values.size();}
 public JSONObject optJSONObject(int index){Object value=values.get(index);return value instanceof JSONObject?(JSONObject)value:null;}
 public JSONObject getJSONObject(int index){return (JSONObject)values.get(index);}
}
''',
            'tv/noiro/launcher/FeedDependencies.java': r'''
package tv.noiro.launcher;
import android.content.Context;
import org.json.*;
final class NoiroAccount {
 static final AccountState owner=new AccountState("fixture","test-owner","Test","metadata",1);
 static volatile JSONObject response;
 static AccountState current(){return owner;}
 static boolean ready(){return true;}
 static JSONObject progress(JSONObject change,AccountState expected){return response;}
}
final class StudioHome {
 static String selection(android.content.Context c, AccountState owner){return viewer;}
 static String viewer="main";
 static String art(org.json.JSONObject data,String key){return data.optString(key);}
 static JSONObject heroMetadata(JSONObject... sources) {
  JSONObject hero=new JSONObject();
  for(String key:new String[]{"description","released","releaseInfo","year","genres","runtime","background","logo","imdbRating"}){
   for(JSONObject source:sources){
    if(source==null)continue;
    Object value=source.opt(key);
    if(value==null||"".equals(value)||"null".equals(value)){
     if("description".equals(key))value=source.opt("overview");
     if("released".equals(key)){
      value=source.opt("release_date");
      if(value==null||"".equals(value))value=source.opt("first_air_date");
     }
    }
    if(value!=null&&!"".equals(value)&&!"null".equals(value)){hero.put(key,value);break;}
   }
  }
  return hero;
 }
 static final java.util.Map<String,org.json.JSONObject> pages=new java.util.HashMap<>();
 static final java.util.List<String> calls=new java.util.ArrayList<>();
 static org.json.JSONObject continuePage(AccountState owner,String profile,String source){
  calls.add(profile+":"+source);return pages.getOrDefault(source,new org.json.JSONObject().put("active",false));
 }
}
final class WatchProgress {
 static boolean failFlush;
 static void init(Context ignored){}
 static void flush(AccountState ignored)throws Exception {if(failFlush)throw new Exception("pending upload unavailable");}
 static JSONArray local(AccountState ignored){throw new AssertionError("cloud Main used local history");}
 static JSONArray local(AccountState ignored,String viewer){
  if ("main".equals(viewer)) throw new AssertionError("cloud Main used local history");
  return new JSONArray();
 }
}
final class ViewingSync {
 static boolean sourceUnavailable(JSONObject item){return item==null||"unavailable".equals(item.optString("status"));}
}
final class AppIdentity {static boolean standalone(Context ignored){return false;}}
final class FreeCatalog {
 static final java.util.Map<String,JSONObject> metadata=new java.util.HashMap<>();
 static final java.util.Map<String,Integer> requests=new java.util.concurrent.ConcurrentHashMap<>();
 static JSONObject metadata(String type,String id)throws Exception {
  requests.merge(id,1,Integer::sum);
  JSONObject result=metadata.get(id);
  if(result==null||!"series".equals(type))throw new java.io.IOException("no matching public metadata");
  return result;
 }
}
final class PlayerEpisodes {static java.util.List<PlayerSessionPolicy.Episode> fromMetadata(String id,JSONObject data){throw new AssertionError("cloud feed used local episodes");}}
final class LocalContinue {
 static JSONArray project(JSONArray saved,java.util.Map<String,java.util.List<PlayerSessionPolicy.Episode>> rosters,long now){return new JSONArray();}
 static java.util.List<String> completedSeries(JSONArray saved){return java.util.Collections.emptyList();}
 static java.util.Set<String> mediaKeys(JSONArray saved){throw new AssertionError("cloud feed used local projection");}
}
final class Tmdb {
 static final java.util.Map<String,JSONObject> results=new java.util.HashMap<>();
 static boolean isSeen(Context context,String kind,int id){return false;}
 static JSONObject get(String path){return results.getOrDefault(path,new JSONObject());}
}
final class Recs {
 static final class Pick {
  int id,ratingCount;double rating;String kind,title,meta,poster,backdrop,imdb,logo;UpNext.Item continuing;JSONObject hero;
 }
}
''',
            'tv/noiro/launcher/FeedHarness.java': r'''
package tv.noiro.launcher;
import android.content.Context;
import android.os.Handler;
import org.json.*;
import java.util.*;
public class FeedHarness {
 static void check(boolean pass,String why){if(!pass)throw new AssertionError(why);}
 static String id(int index){return String.format(Locale.US,"tt%07d",1000000+index);}
 static JSONObject response(int count,boolean newestFirst,int episode){
  JSONArray rows=new JSONArray();
  for(int n=0;n<count;n++){
   int index=newestFirst?count-n-1:n;
   rows.put(new JSONObject().put("type","series").put("id",id(index))
    .put("videoId",id(index)+":2:"+episode).put("name","Series "+index)
    .put("upNext",true).put("progress",0).put("positionMs",0).put("durationMs",0));
  }
  return new JSONObject().put("items",rows).put("sources",new JSONArray());
 }
 public static void main(String[] args)throws Exception {
  NoiroAccount.response=response(143,false,3);
  UpNext feed=new UpNext(new Context(),()->{});
  try{
   feed.resume();Handler.until(()->feed.loaded);
   List<Recs.Pick> initial=feed.items();
   check(initial.size()==143,"the old 24-card limit must not hide eligible episodes");
   check(initial.get(142).continuing.videoId.equals(id(142)+":2:3"),"an episode beyond card 24 must remain playable");
   check(initial.get(142).continuing.next,"late entries must retain their Up Next action");
   NoiroAccount.response=response(143,true,4);feed.pause();feed.resume();
   Handler.until(()->!feed.items().isEmpty()&&feed.items().get(0).continuing.videoId.equals(id(142)+":2:4"));
   List<Recs.Pick> refreshed=feed.items();
   check(refreshed.size()==143&&refreshed.get(142).continuing.id.equals(id(0)),"fresh server recency order must be preserved");
   check(refreshed.get(0).continuing.action().equals("Play S02 E04"),"finished episodes must expose the updated next pointer");
   NoiroAccount.response=response(510,false,5);feed.pause();feed.resume();
   Handler.until(()->!feed.items().isEmpty()&&feed.items().get(0).continuing.videoId.equals(id(0)+":2:5"));
   check(feed.items().size()==500,"the expanded feed must retain its defensive 500-item bound");
   WatchProgress.failFlush=true;
   NoiroAccount.response=response(2,false,6);feed.pause();feed.resume();
   Handler.until(()->!feed.items().isEmpty()&&feed.items().get(0).continuing.videoId.equals(id(0)+":2:6"));
   check(feed.items().size()==2,"an unavailable queued upload must not block reading fresh progress");
   JSONObject policy=new JSONObject().put("enabled",true).put("accountHistory",true)
       .put("sources",new JSONArray().put("wetrakr")).put("mode","merged");
   StudioHome.pages.put("",new JSONObject().put("active",true).put("continueWatching",policy));
   JSONArray series=new JSONArray()
       .put(new JSONObject().put("id",id(20)).put("type","series").put("name","Into the Dark").put("videoId",id(20)+":1:6").put("upNext",true).put("lastWatched","1700000000"))
       .put(new JSONObject().put("id",id(19)).put("type","series").put("name","YAGA").put("description","Provider synopsis").put("videoId",id(19)+":1:4").put("upNext",true).put("lastWatched","2026-11-22T19:00:00Z"))
       .put(new JSONObject().put("id",id(21)).put("type","series").put("name","Unsolved Mysteries").put("videoId",id(21)+":1:2").put("resumePercent",33))
       .put(new JSONObject().put("id",id(19)).put("type","series").put("name","YAGA older").put("videoId",id(19)+":1:3"))
       .put(new JSONObject().put("id",id(22)).put("type","series").put("name","Details only"));
   StudioHome.pages.put("wetrakr",new JSONObject().put("source","wetrakr").put("items",series));
   StudioHome.viewer="another-viewer";StudioHome.calls.clear();
   feed.selectionChanged();check(feed.items().isEmpty(),"profile switch clears Main immediately");
   Handler.until(()->feed.items().size()==4);
   check(StudioHome.calls.equals(Arrays.asList("another-viewer:","another-viewer:wetrakr")),"use only the selected viewer and source");
   check(feed.items().get(0).title.equals("YAGA")&&feed.items().get(0).continuing.videoId.endsWith(":1:4"),"newest episode wins");
   check(feed.items().get(2).continuing.progress==33&&!feed.items().get(3).continuing.playable(),"resume percent and details-only titles");
   check("Provider synopsis".equals(feed.items().get(0).hero.optString("description")),
       "provider synopsis is available before a separate metadata lookup");
   Recs.Pick tmdbPick=feed.items().stream().filter(p->id(20).equals(p.imdb)).findFirst().orElseThrow();
   Tmdb.results.put("/find/"+id(20)+"?external_source=imdb_id",new JSONObject().put("tv_results",
       new JSONArray().put(new JSONObject().put("id",2000).put("overview","TMDB synopsis")
           .put("first_air_date","2026-05-02").put("poster_path","/poster.jpg").put("backdrop_path","/backdrop.jpg"))));
   feed.enrich(tmdbPick);
   Handler.until(()->tmdbPick.hero!=null&&"TMDB synopsis".equals(tmdbPick.hero.optString("description")));
   check(!FreeCatalog.requests.containsKey(id(20)),"complete TMDB metadata needs no Cinemeta fallback");
   Recs.Pick fallbackPick=feed.items().stream().filter(p->id(21).equals(p.imdb)).findFirst().orElseThrow();
   FreeCatalog.metadata.put(id(21),new JSONObject().put("id",id(21)).put("description","Cinemeta synopsis"));
   feed.enrich(fallbackPick);
   Handler.until(()->fallbackPick.hero!=null&&"Cinemeta synopsis".equals(fallbackPick.hero.optString("description")));
   check(FreeCatalog.requests.getOrDefault(id(21),0)==1,"a TMDB miss uses a single public metadata fallback");
   policy.put("sources",new JSONArray().put("trakt").put("wetrakr")).put("mode","separate");
   StudioHome.pages.put("trakt",new JSONObject().put("source","trakt").put("failed",true));
   StudioContinue.Result partial=StudioContinue.read(NoiroAccount.owner,StudioHome.viewer);
   check(partial.unavailable&&partial.items.get(0).continuing.group.equals("WeTrakr"),"other selected sources survive an outage");
   check(partial.items.get(0).title.equals("Into the Dark"),"separate rows preserve provider order");
   policy.put("accountHistory",false);
   check(StudioContinue.read(NoiroAccount.owner,StudioHome.viewer).items.isEmpty(),"external history requires consent");
   policy.put("accountHistory",true);
   policy.put("enabled",false);feed.resume();Handler.until(()->feed.items().isEmpty());
   check(StudioHome.calls.get(StudioHome.calls.size()-1).endsWith(":"),"disabled feed does not fetch history");
   StudioHome.pages.clear();
   check(StudioContinue.read(NoiroAccount.owner,StudioHome.viewer).items.isEmpty(),"unpublished secondary profile cannot use Main history");
  } finally {feed.destroy();}
 }
}
''',
        }
        self.run_harness(['UpNext.java', 'StudioContinue.java', 'UpNextPolicy.java', 'UpNextLocalPolicy.java',
                          'AccountState.java', 'PlayerSessionPolicy.java'],
                         fixtures, 'tv.noiro.launcher.FeedHarness')
