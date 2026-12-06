"""Execute the real Home row/hero methods with deterministic Android focus-event stand-ins."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


def source_method(source, signature):
    start = source.index(signature)
    opening = source.index('{', start)
    depth = 1
    for end in range(opening + 1, len(source)):
        if source[end] == '{':
            depth += 1
        elif source[end] == '}':
            depth -= 1
            if depth == 0:
                return source[start:end + 1]
    raise AssertionError('Unclosed Java method: ' + signature)


class HomeHeroFocusTests(unittest.TestCase):
    def test_late_hero_metadata_repaints_same_title_after_card_refresh(self):
        source = (ROOT / 'launcher-ui/app/src/tv/noiro/launcher/KodiHomeView.java').read_text()
        methods = '\n'.join(source_method(source, signature) for signature in [
            'private void applyLoadedHero(', 'private static String heroCacheKey(',
        ])
        java_home = os.environ.get('JAVA_HOME')
        javac = str(Path(java_home) / 'bin/javac') if java_home else shutil.which('javac')
        java = str(Path(java_home) / 'bin/java') if java_home else shutil.which('java')
        with tempfile.TemporaryDirectory() as tmp:
            harness = Path(tmp) / 'ContinueHeroRefresh.java'
            harness.write_text(r'''import java.util.*;
public class ContinueHeroRefresh {
 static final class StudioHome {
  static final class Card {
   final String id,detail;
   Card(String id,String detail){this.id=id;this.detail=detail;}
   String key(){return "series:"+id;}
  }
  static final class Hero {final String fields;Hero(String details){fields=details;}}
 }
 StudioHome.Card heroCard,drawn;
 final Map<String,StudioHome.Hero> heroDetails=new HashMap<>();
 final Map<String,String> catalogArtwork=new HashMap<>();
 String drawnImage;
 void showHero(StudioHome.Card current,String image){drawn=current;drawnImage=image;}
 static void check(boolean value){if(!value)throw new AssertionError();}
''' + methods + r'''
 public static void main(String[] args){
  ContinueHeroRefresh view=new ContinueHeroRefresh();
  StudioHome.Card original=new StudioHome.Card("tt2531336","");
  StudioHome.Card updated=new StudioHome.Card(original.id,"");
  view.heroCard=updated;view.catalogArtwork.put(updated.key(),"updated-artwork");
  String title=heroCacheKey(original);
  view.applyLoadedHero(title,new StudioHome.Hero(""));
  check(view.drawn==null&&!view.heroDetails.containsKey(title));
  StudioHome.Hero rich=new StudioHome.Hero("Series synopsis");
  view.applyLoadedHero(title,rich);
  check(view.drawn==updated&&view.drawnImage.equals("updated-artwork")&&view.heroDetails.get(title)==rich);
  view.heroCard=new StudioHome.Card("tt32510363","");view.drawn=null;
  view.applyLoadedHero(title,rich);
  check(view.drawn==null);
 }
}
''')
            subprocess.run([javac, '-d', tmp, str(harness)], check=True)
            subprocess.run([java, '-cp', tmp, 'ContinueHeroRefresh'], check=True)

    def test_opening_home_waits_for_continue_without_switching_between_catalogs(self):
        source = (ROOT / 'launcher-ui/app/src/tv/noiro/launcher/KodiHomeView.java').read_text()
        methods = '\n'.join(source_method(source, signature) for signature in [
            'private void beginHomeOpening()',
            'private void endHomeOpening()',
            'private boolean openingMembershipPending()',
            'private void queueFirstCatalogFocus()',
            'private void focusFirstAvailableCatalog()',
            'private void showContinueWatching()',
            'private void put(String slot, StudioHome.Row row, Map<String, Recs.Pick> picks)',
        ])
        java_home = os.environ.get('JAVA_HOME')
        javac = str(Path(java_home) / 'bin/javac') if java_home else shutil.which('javac')
        java = str(Path(java_home) / 'bin/java') if java_home else shutil.which('java')
        self.assertTrue(javac and java, 'A JDK is required')
        with tempfile.TemporaryDirectory() as tmp:
            harness = Path(tmp) / 'OpeningFocusHarness.java'
            harness.write_text(r'''package tv.noiro.launcher;
import java.util.*;
public class OpeningFocusHarness {
 static final int GONE=8;
 static final class AccountState {boolean signed=true;boolean signedIn(){return signed;}}
 static final class AppIdentity {static boolean standalone(Object activity){return true;}}
 static final class SupporterDiscovery {enum Status {UNCHECKED,CHECKING,SUPPORTER,FREE,UNAVAILABLE}}
 static final class NoiroAccount {
  static SupporterDiscovery.Status status=SupporterDiscovery.Status.FREE;
  static SupporterDiscovery.Status supporterStatus(){return status;}
  static boolean ready(){return status==SupporterDiscovery.Status.SUPPORTER;}
 }
 static final class Ui {static String tr(String pt,String en){return en;}}
 static final class Recs {
  static final class ContinueItem {String viewer="main",group="";}
  static final class Pick {final ContinueItem continuing=new ContinueItem();}
 }
 static final class UpNext {
  boolean loaded,rosterPending;final List<Recs.Pick> picks=new ArrayList<>();
  List<Recs.Pick> items(){return picks;}boolean loading(){return !loaded||rosterPending;}
 }
 static final class StudioHome {static final class Row {final List<String> cards;Row(String... titles){cards=Arrays.asList(titles);}}}
 static final class CatalogRow {
  final String slot;boolean focused;CatalogRow(String slot){this.slot=slot;}
  boolean hasFocus(){return focused;}Object position(){return null;}void restore(Object position){}
 }
 static final class Page {boolean media;}
 static final class Status {void setVisibility(int visibility){}}
 static final class Rows extends ArrayList<CatalogRow> {
  int indexOfChild(CatalogRow row){return indexOf(row);}
  void addView(CatalogRow row,int index){add(index,row);}void removeView(CatalogRow row){remove(row);}
 }
 final AccountState owner=new AccountState();final Object activity=new Object();final Object resultOpener=null;
 final Status continueLoading=new Status();
 final UpNext upNext=new UpNext();final Page page=new Page();final Rows rows=new Rows();
 final Deque<String> history=new ArrayDeque<>();final String profile="main";
 final Map<String,Object> sections=new LinkedHashMap<>();final Map<String,String> sectionKeys=new HashMap<>();
 final Set<Runnable> nextFrame=new LinkedHashSet<>();
 final Runnable updateContinueRow=this::showContinueWatching, focusFirstCatalog=this::focusFirstAvailableCatalog;
 boolean waitingForContinue,resumed=true,menuOpen,hasNavigated;
 CatalogRow activeRow;
 final List<String> activations=new ArrayList<>();
 void removeCallbacks(Runnable callback){nextFrame.remove(callback);}
 void postOnAnimation(Runnable callback){nextFrame.add(callback);}
 void frame(){for(Runnable callback:new ArrayList<>(nextFrame)){nextFrame.remove(callback);callback.run();}}
 CatalogRow findCatalog(int i,int step){return rows.isEmpty()?null:rows.get(i);}
 void activateAfterRefresh(CatalogRow row){selectRow(row,true);}
 void selectRow(CatalogRow row,boolean updateHero){activeRow=row;row.focused=true;activations.add(row.slot);}
 CatalogRow renderRow(String slot,StudioHome.Row row,Map<String,Recs.Pick> picks,CatalogRow old){return new CatalogRow(slot);}
 void putPicks(String slot,String label,List<Recs.Pick> picks){putRow(slot,picks.isEmpty()?new String[0]:new String[]{"ongoing"});}
 void putRow(String slot,String... titles){put(slot,new StudioHome.Row(titles),Map.of());}
 void removeSection(String slot){rows.remove(sections.remove(slot));sectionKeys.remove(slot);}
 void rememberRows(){}boolean canBrowse(CatalogRow row){return true;}
 StudioHome.Row keepCardOrder(String slot,CatalogRow old,StudioHome.Row row){return row;}
 String catalogFingerprint(StudioHome.Row row,Map<String,Recs.Pick> picks){return row.cards.toString();}
 int compareSlots(String first,String second){return first.compareTo(second);}
 void progress(boolean available){upNext.loaded=true;if(available)upNext.picks.add(new Recs.Pick());showContinueWatching();}
 static void expect(OpeningFocusHarness home,String... expected){
  if(!home.activations.equals(Arrays.asList(expected)))throw new AssertionError(home.activations.toString());
 }
''' + methods + r'''
 public static void main(String[] args){
  OpeningFocusHarness home=new OpeningFocusHarness();home.beginHomeOpening();
  home.putRow("late","trending");home.frame();home.putRow("first","popular");home.frame();
  expect(home);home.progress(true);home.frame();expect(home,"continue");
  home.putRow("better","new catalog");home.frame();expect(home,"continue");

  OpeningFocusHarness slow=new OpeningFocusHarness();slow.beginHomeOpening();slow.putRow("recommendations","Recommended for You");
  for (int i=0;i<6;i++) {slow.putRow("catalog"+i,"catalog arriving during Continue loading");slow.frame();expect(slow);}
  slow.progress(true);slow.frame();expect(slow,"continue");

  OpeningFocusHarness navigated=new OpeningFocusHarness();navigated.beginHomeOpening();
  navigated.putRow("other","popular");navigated.endHomeOpening();navigated.queueFirstCatalogFocus();navigated.frame();
  navigated.progress(true);navigated.frame();expect(navigated,"other");
  navigated.beginHomeOpening();navigated.showContinueWatching();expect(navigated,"other","continue");

  OpeningFocusHarness empty=new OpeningFocusHarness();empty.beginHomeOpening();empty.putRow("available","title");
  empty.progress(false);empty.frame();expect(empty,"available");
  empty.progress(true);empty.frame();expect(empty,"available");

  OpeningFocusHarness next=new OpeningFocusHarness();next.beginHomeOpening();next.putRow("available","title");
  next.upNext.rosterPending=true;next.progress(false);next.frame();expect(next);
  next.upNext.rosterPending=false;next.progress(true);next.frame();expect(next,"continue");

  NoiroAccount.status=SupporterDiscovery.Status.UNCHECKED;
  OpeningFocusHarness cloud=new OpeningFocusHarness();cloud.beginHomeOpening();cloud.putRow("recommendations","recommended");
  cloud.progress(false);cloud.frame();expect(cloud);
  NoiroAccount.status=SupporterDiscovery.Status.CHECKING;
  cloud.progress(true);cloud.frame();expect(cloud);
  NoiroAccount.status=SupporterDiscovery.Status.SUPPORTER;
  cloud.upNext.loaded=false;cloud.upNext.picks.clear();cloud.showContinueWatching();cloud.frame();expect(cloud);
  cloud.progress(true);cloud.frame();expect(cloud,"continue");

  NoiroAccount.status=SupporterDiscovery.Status.CHECKING;
  OpeningFocusHarness offline=new OpeningFocusHarness();offline.beginHomeOpening();offline.putRow("free:popular","popular");
  offline.progress(false);offline.frame();expect(offline);
  NoiroAccount.status=SupporterDiscovery.Status.UNAVAILABLE;
  offline.showContinueWatching();offline.frame();expect(offline,"free:popular");

  OpeningFocusHarness guest=new OpeningFocusHarness();guest.owner.signed=false;guest.beginHomeOpening();
  guest.putRow("last","trending");guest.putRow("first","popular");guest.frame();expect(guest,"first");
 }
}
''')
            policy = ROOT / 'launcher-ui/app/src/tv/noiro/launcher/HomeRowOrder.java'
            subprocess.run([javac, '-d', tmp, str(policy), str(harness)], check=True)
            subprocess.run([java, '-cp', tmp, 'tv.noiro.launcher.OpeningFocusHarness'], check=True)

    def test_published_studio_order_moves_existing_rows_and_removes_only_missing_rows(self):
        source = (ROOT / 'launcher-ui/app/src/tv/noiro/launcher/KodiHomeView.java').read_text()
        methods = '\n'.join(source_method(source, signature) for signature in [
            'private void applyPublishedStudioOrder(',
            'private void removeSection(String key)',
            'private int compareSlots(String left, String right)',
            'private static int priority(String slot)',
        ])
        java_home = os.environ.get('JAVA_HOME')
        javac = str(Path(java_home) / 'bin/javac') if java_home else shutil.which('javac')
        java = str(Path(java_home) / 'bin/java') if java_home else shutil.which('java')
        self.assertTrue(javac and java, 'A JDK is required')
        with tempfile.TemporaryDirectory() as tmp:
            harness = Path(tmp) / 'StudioOrderHarness.java'
            harness.write_text(r'''package tv.noiro.launcher;
import java.util.*;
public class StudioOrderHarness {
 static final String SERIES="studio:row:series", MOVIES="studio:row:movies", COLLECTION="studio:group:collection";
 static final String CONTINUE="continue", PLEX="plex:owned", FREE="free:default", PENDING="studio:row:pending";
 static class View {
  final String slot;
  View(String slot){this.slot=slot;}
 }
 static final class CatalogRow extends View {
  final Object selected=new Object();
  CatalogRow(String slot){super(slot);}
 }
 static final class Rows {
  final List<View> children=new ArrayList<>();
  int moves,removals;
  int indexOfChild(View child){return children.indexOf(child);}
  void removeView(View child){check(children.remove(child),"missing rendered child");removals++;}
  void bringChildToFront(View child){check(children.remove(child),"missing child to move");children.add(child);moves++;}
  List<String> slots(){return children.stream().map(child->child.slot).toList();}
 }
 static final class HomeCatalogOrganizer {
  static boolean editable(String slot){return slot.startsWith("studio:");}
  int compare(String left,String right){return 0;}
 }
 final Object resultOpener=null;
 final Deque<String> history=new ArrayDeque<>();
 final HomeCatalogOrganizer catalogOrganization=new HomeCatalogOrganizer();
 final Map<String,View> sections=new LinkedHashMap<>();
 final Map<String,String> sectionKeys=new LinkedHashMap<>();
 final Map<String,Integer> studioOrder=new LinkedHashMap<>(),plexOrder=new LinkedHashMap<>();
 final Rows rows=new Rows();
 CatalogRow activeRow;
 Object heroPick=new Object(),pinnedHero;
 String heroCatalog=MOVIES;
 int activations;
 CatalogRow add(String slot){
  CatalogRow row=new CatalogRow(slot);
  sections.put(slot,row);sectionKeys.put(slot,slot);rows.children.add(row);return row;
 }
 CatalogRow findCatalog(int start,int step){
  return start>=0&&start<rows.children.size()?(CatalogRow)rows.children.get(start):null;
 }
 void activateAfterRefresh(CatalogRow row){activeRow=row;activations++;}
 void showHero(Object card,String image){heroPick=card;}
 static Set<String> published(String... slots){return Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(slots)));}
 static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
''' + methods + r'''
 public static void main(String[] args){
  StudioOrderHarness home=new StudioOrderHarness();
  home.add(CONTINUE);home.add(PLEX);CatalogRow removed=home.add(SERIES);
  CatalogRow focused=home.add(MOVIES);home.add(COLLECTION);home.add(FREE);
  home.studioOrder.put(SERIES,0);home.studioOrder.put(MOVIES,1);home.studioOrder.put(COLLECTION,2);
  home.activeRow=focused;Object selected=focused.selected,hero=home.heroPick;

  Set<String> reordered=published(COLLECTION,SERIES,MOVIES,PENDING);
  home.applyPublishedStudioOrder(reordered);
  check(home.rows.slots().equals(List.of(CONTINUE,PLEX,COLLECTION,SERIES,MOVIES,FREE)),"published row and collection order wins");
  check(new ArrayList<>(home.studioOrder.keySet()).equals(List.copyOf(reordered)),"pending rows keep their published slot without creating views");
  check(home.activeRow==focused&&home.sections.get(MOVIES)==focused&&focused.selected==selected,"active row object and selected card survive a move");
  check(home.heroPick==hero&&home.heroCatalog.equals(MOVIES)&&home.activations==0,"reorder never reactivates the row or replaces the hero");
  int moves=home.rows.moves;
  home.applyPublishedStudioOrder(published(COLLECTION,SERIES,MOVIES,PENDING));
  check(home.rows.moves==moves&&home.rows.removals==0,"equivalent published order never moves or removes views");

  Set<String> withoutSeries=published(MOVIES,COLLECTION,PENDING);
  home.applyPublishedStudioOrder(withoutSeries);
  check(home.rows.slots().equals(List.of(CONTINUE,PLEX,MOVIES,COLLECTION,FREE)),"only the absent Studio row leaves the TV");
  check(!home.rows.children.contains(removed)&&!home.sections.containsKey(SERIES)&&!home.sectionKeys.containsKey(SERIES),"missing view and its local indexes are removed");
  check(home.rows.removals==1&&home.activeRow==focused&&home.heroPick==hero&&home.activations==0,"removing another row preserves selection and hero");
  check(reordered.contains(SERIES)&&withoutSeries.equals(home.studioOrder.keySet()),"published input remains untouched while the TV reflects the received order");
 }
}
''')
            policy = ROOT / 'launcher-ui/app/src/tv/noiro/launcher/HomeRowOrder.java'
            subprocess.run([javac, '-d', tmp, str(policy), str(harness)], check=True)
            subprocess.run([java, '-cp', tmp, 'tv.noiro.launcher.StudioOrderHarness'], check=True)

    def test_first_restored_card_and_refresh_keep_hero_current(self):
        source = (ROOT / 'launcher-ui/app/src/tv/noiro/launcher/KodiHomeView.java').read_text()
        methods = '\n'.join(source_method(source, signature) for signature in [
            'private void selectRow(CatalogRow row, boolean updateHero)',
            'private void preview(CatalogRow row, StudioHome.Card card)',
            'private int beginCatalogRefresh()',
        ])
        java_home = os.environ.get('JAVA_HOME')
        javac = str(Path(java_home) / 'bin/javac') if java_home else shutil.which('javac')
        java = str(Path(java_home) / 'bin/java') if java_home else shutil.which('java')
        self.assertTrue(javac and java, 'A JDK is required')
        with tempfile.TemporaryDirectory() as tmp:
            harness = Path(tmp) / 'HomeFocusHarness.java'
            harness.write_text(r'''package tv.noiro.launcher;
import java.util.*;
public class HomeFocusHarness {
 static final int VISIBLE=0,GONE=8;
 static final class StudioHome {static final class Card {
  final String id;Card(String id){this.id=id;}String key(){return id;}
 }}
 static final class Recs {static final class Pick {Object continuing;}}
 static final class UpNext {int enrichments;void enrich(Recs.Pick pick){enrichments++;}}
 final class CatalogRow {
  final String name;final List<StudioHome.Card> titles=new ArrayList<>();
  final Map<String,Recs.Pick> picks=new HashMap<>();
  int selectedIndex,focusEvents;boolean focused,implicitFocus,focusSucceeds=true;
  CatalogRow(String name,String... ids){this.name=name;for(String id:ids)titles.add(new StudioHome.Card(id));}
  void setVisibility(int visibility){if(visibility==VISIBLE&&implicitFocus&&!focused&&!titles.isEmpty())gainFocus();if(visibility==GONE)focused=false;}
  void loadVisibleCards(){}
  boolean focusCard(){if(!focusSucceeds||titles.isEmpty())return false;if(!focused)gainFocus();return true;}
  void gainFocus(){focused=true;focusEvents++;if(!keepHero)preview(this,titles.get(selectedIndex));}
  StudioHome.Card firstCard(){return titles.isEmpty()?null:titles.get(0);}
  int focusedIndex(){return selectedIndex;}
 }
 CatalogRow activeRow;boolean keepHero;int generation,heroUpdates;
 StudioHome.Card heroCard,pinnedHero;Recs.Pick heroPick;String heroCatalog="";
 final Map<String,String> catalogArtwork=new HashMap<>();final UpNext upNext=new UpNext();
 final List<String> requestedMetadata=new ArrayList<>();
 void parkArtwork(CatalogRow old,CatalogRow next){}void showNextCatalog(){}void queueDiscoverLookup(){}
 void showHero(StudioHome.Card card,String image){heroCard=card;heroUpdates++;}
 void loadHero(StudioHome.Card card){requestedMetadata.add(card.id+"@"+generation);}
 static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
 void resetHero(){heroCard=new StudioHome.Card("old");heroUpdates=0;requestedMetadata.clear();pinnedHero=null;keepHero=false;}
''' + methods + r'''
 public static void main(String[] args){
  HomeFocusHarness home=new HomeFocusHarness();
  home.resetHero();CatalogRow restored=home.new CatalogRow("Restored","first","second");
  restored.focused=true;home.selectRow(restored,true);
  check(restored.focusEvents==0,"already-focused request emits no event");
  check(home.heroCard.id.equals("first")&&home.heroUpdates==1,"first card previews without a focus event");
  check(home.requestedMetadata.size()==1,"first card metadata requested exactly once");

  home.resetHero();CatalogRow fresh=home.new CatalogRow("Fresh","first","second");
  home.selectRow(fresh,true);
  check(fresh.focusEvents==1,"normal request emits focus event");
  check(home.heroUpdates==1&&home.requestedMetadata.size()==1,"focus event plus activation do not duplicate preview");

  home.resetHero();CatalogRow implicit=home.new CatalogRow("Implicit","first");implicit.implicitFocus=true;
  home.selectRow(implicit,false);
  check(implicit.focusEvents==1,"visibility restoration really focused first card");
  check(home.heroCard.id.equals("old")&&home.heroUpdates==0,"keep-hero path suppresses implicit visibility focus");
  check(home.requestedMetadata.isEmpty(),"keep-hero path makes no title metadata request");

  home.resetHero();CatalogRow visible=home.new CatalogRow("Visible","first");visible.implicitFocus=true;
  home.selectRow(visible,true);
  check(home.heroUpdates==1&&home.heroCard.id.equals("first"),"implicit first-card focus still updates once");

  home.resetHero();CatalogRow continued=home.new CatalogRow("Continue Watching","first","second","third");
  continued.selectedIndex=2;continued.focused=true;
  Recs.Pick progress=new Recs.Pick();progress.continuing=new Object();continued.picks.put("third",progress);
  home.selectRow(continued,true);
  check(home.heroCard.id.equals("third")&&home.heroPick==progress,"restored card keeps its Continue Watching identity");
  check(home.upNext.enrichments==1,"Continue Watching enrichment preserved");

  home.resetHero();StudioHome.Card pinned=new StudioHome.Card("pinned");home.heroCard=home.pinnedHero=pinned;
  home.selectRow(home.new CatalogRow("Episodes","episode"),true);
  check(home.heroCard==pinned&&home.heroUpdates==0,"fixed detail/player hero stays pinned");

  home.resetHero();home.keepHero=true;home.selectRow(home.new CatalogRow("Empty"),true);
  check(home.keepHero&&home.heroUpdates==0,"empty row is safe and outer suppression survives");

  home.resetHero();CatalogRow failed=home.new CatalogRow("Deferred layout","first");failed.focusSucceeds=false;
  home.selectRow(failed,true);
  check(home.heroCard.id.equals("first"),"a temporarily unfocusable first card still has hero information");

  home.resetHero();home.generation=7;home.heroCard=new StudioHome.Card("first");
  home.loadHero(home.heroCard);int current=home.beginCatalogRefresh();
  check(current==8&&home.generation==8,"catalog work receives its new generation");
  check(home.requestedMetadata.equals(Arrays.asList("first@7","first@8")),"stationary first-card metadata is retried after old generation invalidation");
  home.heroCard=null;home.requestedMetadata.clear();home.beginCatalogRefresh();
  check(home.requestedMetadata.isEmpty(),"initial blank Home does not request a nonexistent hero");
 }
}
''')
            subprocess.run([javac, '-d', tmp, str(harness)], check=True)
            subprocess.run([java, '-cp', tmp, 'tv.noiro.launcher.HomeFocusHarness'], check=True)
