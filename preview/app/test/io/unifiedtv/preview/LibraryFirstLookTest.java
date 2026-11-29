package io.unifiedtv.preview;
import android.content.Context;
import android.graphics.Bitmap;
import android.view.KeyEvent;
import android.view.View;
import org.json.*;
import org.junit.*;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import java.io.ByteArrayOutputStream;
import java.net.URLDecoder;
import java.util.*;
import java.util.concurrent.*;

/**
 * Owner, November 2026: Your Films &amp; TV "is counting" with no covers, and showed "zero cover art". The library shows
 * what it has at once, and covers arrive in the order the household sees them: the tile in focus first (it jumps ahead of
 * every tile drawn before it), then its row. While the list is first made, the shape of the rows and one calm line
 * ("Finding your films…") show, never a bare counting page, and the titles found so far appear with their covers as they
 * arrive. A title with no cover is its own title card; with no poster key, one plain line says where to add one. Back
 * during a scan leaves the scan running. Fake media server and fake TMDB (with a little delay, as a network has): no
 * network.
 */
@RunWith(RobolectricTestRunner.class) @Config(sdk=30)
public class LibraryFirstLookTest {
    static final String KEY="0123456789abcdef0123456789abcdef";
    static final int FILMS=60;
    LibraryJourneyTest.MapStore store;FakeServer server;Context app;byte[] jpeg;
    /** TMDB searches in the order they were made: the title asked for. */
    final List<String> searches=Collections.synchronizedList(new ArrayList<>());
    final ExecutorService helper=Executors.newCachedThreadPool();

    @Before public void start()throws Exception{
        app=RuntimeEnvironment.getApplication();app.getSharedPreferences("unified-tv-preview",0).edit().clear().putString(MediaSources.PREFERRED,MediaSources.FOLDERS).commit();
        store=new LibraryJourneyTest.MapStore();LibraryFolders.testStore=store;
        server=new FakeServer().folder("0","v","Video").folder("v","m","Movie");
        for(int i=0;i<FILMS;i++)server.video("m","f"+i,"Film "+i+" ("+(1950+i)+").mkv");
        LibraryIndex.browser=server;
        Bitmap b=Bitmap.createBitmap(30,45,Bitmap.Config.ARGB_8888);ByteArrayOutputStream out=new ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.JPEG,80,out);jpeg=out.toByteArray();
        Posters.reset();Posters.testKey=KEY;
        Posters.transport=(url,headers,limit)->{assertTrue(url,Tmdb.allowed(url));
            try{Thread.sleep(url.contains("image.tmdb.org")?5:15);}catch(InterruptedException e){throw new java.io.InterruptedIOException();}
            if(url.contains("image.tmdb.org"))return new Tmdb.Response(200,jpeg,0);
            String title=URLDecoder.decode(url.replaceAll(".*[?&]query=([^&]*).*","$1"),"UTF-8"),year=url.contains("year=")?url.replaceAll(".*[?&]year=(\\d{4}).*","$1"):"";
            searches.add(title);
            try{JSONArray r=new JSONArray().put(new JSONObject().put("id",title.hashCode()&0xffff).put("title",title).put("release_date",year+"-01-01")
                    .put("poster_path","/p"+title.replaceAll("[^0-9]","")+".jpg").put("backdrop_path",JSONObject.NULL).put("vote_count",100).put("overview","A film."));
                return new Tmdb.Response(200,new JSONObject().put("results",r).toString().getBytes("UTF-8"),0);}catch(JSONException e){throw new java.io.IOException(e);}};
        LibraryIndex.clear(app);LibraryCollector.reset();
        LibraryFolders.save(app,FakeServer.source(),Collections.singletonList(new LibraryFolders.Folder("v","Video",null,false)));
    }
    @After public void stop(){
        CountDownLatch g=server.gate;if(g!=null)g.countDown();helper.shutdownNow();
        LibraryCollector.reset();LibraryFolders.testStore=null;LibraryIndex.browser=DlnaClient::browse;
        Posters.testKey=null;Posters.transport=null;Posters.reset();LibraryIndex.clear(app);
    }
    interface Work<T>{T run()throws Exception;}
    <T> T off(Work<T> w)throws Exception{return helper.submit(w::run).get(10,TimeUnit.SECONDS);}
    static List<PosterView> tiles(android.app.Activity a){List<PosterView> out=new ArrayList<>();for(PosterView p:LibraryJourneyTest.all(a.getWindow().getDecorView(),PosterView.class))if(p.card!=null)out.add(p);return out;}
    static PosterView focused(android.app.Activity a){View f=a.getWindow().getDecorView().findFocus();return f instanceof PosterView?(PosterView)f:null;}

    /**
     * Owner's TCL: moving along a big library, the tile in focus waited behind every tile drawn before it. Down to the
     * second row and along it: the focused title's cover is looked up next, not after the rows above it.
     */
    @Test public void theTileInFocusGetsItsCoverFirst()throws Exception{
        off(()->LibraryIndex.refresh(app,LibraryFolders.library(app),true,null));   // a saved list of 60 films
        try(var c=Robolectric.buildActivity(DlnaLibraryActivity.class).setup()){DlnaLibraryActivity a=c.get();
            LibraryJourneyTest.until("the saved rows at once",()->a.catalogue()!=null&&focused(a)!=null);
            for(int i=0;i<25;i++)LibraryResponsiveTest.press(a,KeyEvent.KEYCODE_DPAD_RIGHT);
            PosterView there=focused(a);assertNotNull(there);String name=there.card.name();
            long pressed=System.nanoTime();int before=searches.size();int[] by={-1};
            LibraryJourneyTest.until("the focused tile's cover",()->{if(there.hasArt()&&by[0]<0)by[0]=searches.size();return there.hasArt();});
            long ms=(System.nanoTime()-pressed)/1_000_000;int waited=by[0]-before;
            System.out.println("[first look] focused tile "+name+" (26th of "+FILMS+"): cover "+ms+" ms after the last press, "+waited+" lookups meanwhile");
            assertTrue("the focused tile's cover waited for "+waited+" lookups: "+searches,waited<=3);
        }
    }
    /**
     * The first list, made while the household watches: nothing found yet shows the rows' shape and one calm line with
     * Back in focus (no counting page); the first titles found replace it with their own title cards, the line says how
     * many so far, and covers arrive while the scan goes on. Back leaves the scan running to the end.
     */
    @Test public void whileTheFirstListIsMadeTheTitlesFoundAndTheirCoversShow()throws Exception{
        server.gate=new CountDownLatch(1);server.holdAfter=0;   // the media server hasn't answered yet
        var c=Robolectric.buildActivity(DlnaLibraryActivity.class).setup();DlnaLibraryActivity a=c.get();long opened=System.nanoTime();
        LibraryJourneyTest.until("the rows' shape and one calm line",()->a.finding()&&LibraryJourneyTest.says(a,"Finding your films…"));
        View f=a.getWindow().getDecorView().findFocus();
        assertTrue("Back in focus: "+f,f instanceof android.widget.Button&&"Back".contentEquals(((android.widget.Button)f).getText()));
        assertNull("no full-page counter",a.getWindow().getDecorView().findViewWithTag("count"));
        assertTrue(LibraryJourneyTest.says(a,"Your titles appear here as they are found. "+LibraryCollector.BACKGROUND));
        // The first page of titles arrives (24 of 60), then the media server is slow again.
        CountDownLatch first=server.gate;server.holdAfter=2;server.gate=new CountDownLatch(1);first.countDown();
        LibraryJourneyTest.until("the titles found so far, with the count",()->!a.finding()&&a.catalogue()!=null&&a.catalogue().titles.size()==24&&LibraryJourneyTest.says(a,"Finding your films… 24 so far"));
        assertEquals(LibraryCollector.Phase.SCANNING,LibraryCollector.get(app).status().phase);
        for(PosterView p:tiles(a))assertEquals("each tile is its own title",p.card.name(),p.getContentDescription().toString().split(",")[0]);
        PosterView focus=focused(a);assertNotNull("a title in focus",focus);
        LibraryJourneyTest.until("the focused title's cover, while the scan goes on",focus::hasArt);
        long ms=(System.nanoTime()-opened)/1_000_000;int covered=0;for(PosterView p:tiles(a))if(p.hasArt())covered++;
        System.out.println("[first look] while scanning: first cover "+ms+" ms after opening, "+covered+" of 24 covers so far");
        assertEquals("still scanning",LibraryCollector.Phase.SCANNING,LibraryCollector.get(app).status().phase);
        // Back: the screen goes, the scan doesn't.
        a.onBackPressed();c.pause().stop().destroy();
        assertEquals("still scanning after Back",LibraryCollector.Phase.SCANNING,LibraryCollector.get(app).status().phase);
        server.gate.countDown();
        LibraryJourneyTest.until("the scan finished in the background",()->!LibraryCollector.get(app).status().scanning());
        assertEquals(FILMS,off(()->LibraryIndex.cached(app,LibraryFolders.library(app)).size()).intValue());
    }
    /** No poster key: plain title cards (the title itself, never another picture) and one line saying where to add one. */
    @Test public void withNoKeyTitleCardsAndOnePlainLine()throws Exception{
        Posters.testKey="";off(()->LibraryIndex.refresh(app,LibraryFolders.library(app),true,null));
        try(var c=Robolectric.buildActivity(DlnaLibraryActivity.class).setup()){DlnaLibraryActivity a=c.get();
            LibraryJourneyTest.until("the hint, once the key is read off the main thread",()->a.catalogue()!=null&&a.keyHintShown());
            assertTrue(LibraryJourneyTest.says(a,DlnaLibraryActivity.COVERS_HINT));
            assertTrue("it points to Settings > Library",DlnaLibraryActivity.COVERS_HINT.startsWith("Add a poster key to show covers")&&DlnaLibraryActivity.COVERS_HINT.contains("Settings > Library & Media"));
            LibraryJourneyTest.idle();
            for(PosterView p:tiles(a)){assertFalse("no picture: "+p.card.name(),p.hasArt());assertEquals("FILM",PosterView.kind(p.card));}
            assertTrue("TMDB is never asked without a key",searches.isEmpty());
        }
    }
    /** The order covers are asked for: the row in focus from the tile in focus, then back along it, then below, then above. */
    @Test public void coversAreAskedForInTheOrderTheyAreSeen(){
        List<List<String>> rows=Arrays.asList(Arrays.asList("a0","a1","a2"),Arrays.asList("b0","b1","b2","b3"),Arrays.asList("c0","c1"));
        assertEquals(Arrays.asList("b2","b3","b1","b0","c0","c1","a0","a1","a2"),DlnaLibraryActivity.seeingOrder(rows,"b2"));
        assertEquals("nothing in focus: as drawn",Arrays.asList("a0","a1","a2","b0","b1","b2","b3","c0","c1"),DlnaLibraryActivity.seeingOrder(rows,null));
    }
}
