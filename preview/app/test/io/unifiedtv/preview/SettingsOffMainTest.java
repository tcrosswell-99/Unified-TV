package io.unifiedtv.preview;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.*;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import java.time.Duration;

/**
 * Review of 7accc69 (2 GB TVs; owner's Sony, build run 106: the encrypted store on the main thread "locked the TV"):
 * Settings and the guided setup draw from the remembered answers (HubBuilder.known, plain numbers in preferences, never a
 * key) and check them on a worker. With OffMain.strict on, any read of the encrypted store on the main thread is counted
 * (Vault.mainThreadReads), and the library's folder record throws (LibraryFolders.read). The Settings root, Library &amp;
 * Media, Privacy &amp; Data, What this TV can do and the guided setup's last two steps read none, and still show what is
 * true once the worker has looked.
 */
@RunWith(RobolectricTestRunner.class) @Config(sdk=30)
public class SettingsOffMainTest {
    private Context app;
    private SharedPreferences prefs(){return app.getSharedPreferences("unified-tv-preview",0);}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private static View root(android.app.Activity a){return a.findViewById(android.R.id.content);}
    private static Button find(View v,String start){if(v instanceof Button&&v.isShown()&&((Button)v).getText().toString().startsWith(start))return (Button)v;
        if(v instanceof ViewGroup)for(int i=0;i<((ViewGroup)v).getChildCount();i++){Button b=find(((ViewGroup)v).getChildAt(i),start);if(b!=null)return b;}return null;}
    private static boolean says(View v,String part){if(v instanceof TextView&&!(v instanceof Button)&&v.isShown()&&((TextView)v).getText().toString().contains(part))return true;
        if(v instanceof ViewGroup)for(int i=0;i<((ViewGroup)v).getChildCount();i++)if(says(((ViewGroup)v).getChildAt(i),part))return true;return false;}
    private static String described(View v,String start){if(v.getContentDescription()!=null&&v.getContentDescription().toString().startsWith(start))return v.getContentDescription().toString();
        if(v instanceof ViewGroup)for(int i=0;i<((ViewGroup)v).getChildCount();i++){String d=described(((ViewGroup)v).getChildAt(i),start);if(d!=null)return d;}return null;}
    interface Check{boolean ok();}
    /** The main looper runs while the worker answers (it is a real thread). */
    private static void until(String what,Check c)throws Exception{
        long end=System.currentTimeMillis()+10_000;
        while(!c.ok()){if(System.currentTimeMillis()>end)fail("timed out: "+what);Thread.sleep(10);Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10));}
    }
    private static void open(SettingsActivity a,String row){Button b=find(root(a),row);assertNotNull(row,b);b.requestFocus();b.performClick();idle();}

    @Before public void start()throws Exception{
        app=RuntimeEnvironment.getApplication();prefs().edit().clear().commit();app.getSharedPreferences("vault",0).edit().clear().commit();
        Vault.testKey=VaultTest.aes();
        new Vault(app).save("ha",new JSONObject().put("enabled",true).put("base","https://ha.example.invalid").put("token","t0ken"));
        new Vault(app).save(TmdbKey.VAULT,new JSONObject().put("key","0123456789abcdef0123456789abcdef"));
        new Vault(app).save("photos",new JSONObject().put("roots",new JSONArray().put("a").put("b")));
        Vault.mainThreadReads.set(0);OffMain.strict=true;
    }
    @After public void stop(){OffMain.strict=false;Vault.testKey=null;Capabilities.forTests=null;app.getSharedPreferences("vault",0).edit().clear().commit();
        LibraryFolders.testStore=null;HouseholdPage.snapshotForTests=null;LibraryCollector.reset();LibraryIndex.browser=DlnaClient::browse;LibraryPage.forgetForTests();}
    /** A read made the way the app makes it: on another thread, never the main one. */
    private <T> T off(java.util.concurrent.Callable<T> work)throws Exception{java.util.concurrent.ExecutorService e=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{return e.submit(work).get(10,java.util.concurrent.TimeUnit.SECONDS);}finally{e.shutdownNow();}}
    private static String focusedText(android.app.Activity a){View f=a.getWindow().getDecorView().findFocus();return f instanceof TextView?((TextView)f).getText().toString():String.valueOf(f);}

    @Test public void theCountSeesAReadOnTheMainThread()throws Exception{
        assertTrue(HubBuilder.homeAssistant(app));assertEquals("what Settings' root did on every drawing",1,Vault.mainThreadReads.get());
        Thread off=new Thread(()->HubBuilder.homeAssistant(app));off.start();off.join();assertEquals("a worker's read is not counted",1,Vault.mainThreadReads.get());
    }
    @Test public void theRootDrawsAtOnceAndChecksOffTheMainThread()throws Exception{
        try(ActivityController<SettingsActivity> c=Robolectric.buildActivity(SettingsActivity.class).setup()){SettingsActivity a=c.get();idle();
            assertEquals("not known yet: no state by guess","Smart Home",described(root(a),"Smart Home"));
            until("the worker's answers",()->"Library & Media, Not set up".equals(described(root(a),"Library & Media")));
            assertEquals("Home Assistant is set up: nothing to set up","Smart Home",described(root(a),"Smart Home"));
            assertEquals("remembered as a plain number",Integer.valueOf(1),HubBuilder.known(prefs(),HubBuilder.HA));
            assertNotNull("focus stays on the root",a.getCurrentFocus());
        }
        // Next time, the remembered answers are drawn at once.
        try(ActivityController<SettingsActivity> c=Robolectric.buildActivity(SettingsActivity.class).setup()){SettingsActivity a=c.get();idle();
            assertEquals("Library & Media, Not set up",described(root(a),"Library & Media"));
        }
        assertEquals("no encrypted-store read on the main thread",0,Vault.mainThreadReads.get());
    }
    @Test public void libraryAndPrivacyDrawFromTheRememberedAnswers()throws Exception{
        try(ActivityController<SettingsActivity> c=Robolectric.buildActivity(SettingsActivity.class).setup()){SettingsActivity a=c.get();idle();
            open(a,"Library & Media");
            until("the poster key, once checked",()->find(root(a),"Film posters: key saved")!=null);
            assertTrue(says(root(a),"No media library is set up yet."));
            a.back();idle();open(a,"Privacy & Data");
            until("the connected services, once checked",()->says(root(a),"Home Assistant: connected · Film posters: key saved"));
            assertTrue(says(root(a),"Media server: not set up"));
        }
        assertEquals("no encrypted-store read on the main thread",0,Vault.mainThreadReads.get());
    }
    @Test public void photoFoldersAndWhatThisTvCanDoAreReadOffTheMainThread()throws Exception{
        prefs().edit().putString("wallpaperSource",WallpaperPolicy.PHOTOS).commit();
        try(ActivityController<SettingsActivity> c=Robolectric.buildActivity(SettingsActivity.class).setup()){SettingsActivity a=c.get();idle();
            open(a,"Appearance & Home");
            until("the folder count, once checked",()->find(root(a),"Photo folders: 2 chosen")!=null);
            a.back();idle();open(a,"Updates & About");open(a,"What this TV can do");
            until("the features, once read",()->find(root(a),"Home Assistant")!=null);
            assertTrue("focus on the first feature, as before (not the header's Back): "+a.getCurrentFocus(),a.getCurrentFocus() instanceof Button);
        }
        assertEquals("no encrypted-store read on the main thread",0,Vault.mainThreadReads.get());
    }
    @Test public void theGuidedSetupsLastStepsReadNothingOnTheMainThread()throws Exception{
        FirstRun.save(prefs(),FirstRun.at(FirstRun.startOver(),FirstRun.FINISH));
        ActivityController<FirstRunActivity> c=Robolectric.buildActivity(FirstRunActivity.class).setup();
        try{FirstRunActivity f=c.get();idle();
            until("what was set up, once checked",()->says(f.body,"Smart home: Home Assistant is set up")&&says(f.body,"Photos: 2 folders chosen"));
            assertTrue(says(f.body,"Films & TV: skipped"));
        }finally{c.pause().stop().destroy();}
        FirstRun.save(prefs(),FirstRun.at(FirstRun.startOver(),FirstRun.LIBRARY));
        c=Robolectric.buildActivity(FirstRunActivity.class).setup();
        try{FirstRunActivity f=c.get();idle();
            assertTrue(says(f.body,"Have films and TV on a home media server"));
        }finally{c.pause().stop().destroy();}
        assertEquals("no encrypted-store read on the main thread",0,Vault.mainThreadReads.get());
    }

    // --- Review of 7c199be: the pages that still read the encrypted store on the main thread
    /** Settings > Library &amp; Media with a media server set up: its rows draw from the last answer and are checked on a worker. */
    @Test public void theMediaServersRowsReadNothingOnTheMainThread()throws Exception{
        OffMain.strict=false;
        LibraryFolders.testStore=new LibraryJourneyTest.MapStore();LibraryIndex.browser=new FakeServer().folder("0","v","Video");
        LibraryFolders.save(app,FakeServer.source(),java.util.Collections.singletonList(new LibraryFolders.Folder("v","Video",null,false)));
        LibraryCollector.reset();Vault.mainThreadReads.set(0);OffMain.strict=true;   // the folder record throws on the main thread now
        try(ActivityController<SettingsActivity> c=Robolectric.buildActivity(SettingsActivity.class).setup()){SettingsActivity a=c.get();idle();
            open(a,"Library & Media");
            until("the media server's rows, once checked",()->says(root(a),"Synology Media Server · 1 folder in your library")&&find(root(a),"Rescan the folders now")!=null);
            assertEquals("remembered as a plain number",Integer.valueOf(1),HubBuilder.known(prefs(),LibraryPage.FOLDERS));
            a.back();idle();open(a,"Library & Media");
            assertTrue("next time: drawn at once from the last answer",says(root(a),"Synology Media Server · 1 folder in your library"));
        }
        assertEquals("no encrypted-store read on the main thread",0,Vault.mainThreadReads.get());
    }
    /** Connections &amp; Devices: before the first check, only what the remembered answers say (Connectivity.unchecked). */
    @Test public void connectionsBeforeTheirCheckReadNothingOnTheMainThread()throws Exception{
        assertTrue("nothing known yet: nothing said",Connectivity.unchecked(app).isEmpty());
        HubBuilder.remember(app,HubBuilder.MEDIA,0);HubBuilder.remember(app,HubBuilder.HA,1);
        java.util.List<Connectivity.Row> rows=Connectivity.unchecked(app);
        assertEquals(1,rows.size());assertEquals("Media server: not set up",Connectivity.line(rows.get(0)));
        assertEquals("no encrypted-store read on the main thread",0,Vault.mainThreadReads.get());
        new Vault(app).forget("ha");   // Home Assistant no longer set up (and nothing to reach on the network)
        java.util.List<Connectivity.Row> checked=off(()->Connectivity.check(app));
        assertEquals("the check remembers what it found",Integer.valueOf(0),HubBuilder.known(prefs(),HubBuilder.HA));
        assertEquals(Integer.valueOf(0),HubBuilder.known(prefs(),HubBuilder.MEDIA));assertFalse(checked.isEmpty());
        assertEquals("the next drawing says so at once",2,Connectivity.unchecked(app).size());
        try(ActivityController<SettingsActivity> c=Robolectric.buildActivity(SettingsActivity.class).setup()){SettingsActivity a=c.get();idle();
            open(a,"Connections & Devices");
            until("the check's answers",()->says(root(a),"Internet: "));
        }
        assertEquals("no encrypted-store read on the main thread",0,Vault.mainThreadReads.get());
    }
    /**
     * "Doorbell, alarms &amp; this TV": the household record is read and saved on a worker. The page draws at once (rows
     * say "checking…" until the record is read, never "Not set up" by guess), a change is saved off the main thread with
     * the same words, and focus stays on the row that was changed.
     */
    @Test public void theDoorbellPageReadsAndSavesOffTheMainThread()throws Exception{
        new Vault(app).save("household",new JSONObject().put("alarms",false).put("reminders",true));Vault.mainThreadReads.set(0);
        HouseholdPage.snapshotForTests=new HaEntities.Snapshot(HaStatus.AUTHORISED,new java.util.ArrayList<>(),false);
        android.content.Intent i=new android.content.Intent(app,SettingsActivity.class).putExtra("category",SettingsActivity.NOTIFICATIONS).putExtra("task",SettingsActivity.HOUSEHOLD);
        try(ActivityController<SettingsActivity> c=Robolectric.buildActivity(SettingsActivity.class,i).setup()){SettingsActivity a=c.get();
            until("the record, once read",()->find(root(a),"Reminders from Home Assistant: on")!=null&&find(root(a),"Off on this TV")!=null);
            assertFalse("Home Assistant is set up: no set-up button",says(root(a),"isn't set up on this TV yet"));
            Button reminders=find(root(a),"Reminders from Home Assistant: on");reminders.requestFocus();reminders.performClick();
            until("saved on the worker and drawn again",()->find(root(a),"Reminders from Home Assistant: off")!=null);
            assertFalse(off(()->new Vault(app).read("household").optBoolean("reminders",true)));
            assertTrue("focus stays on the row: "+focusedText(a),focusedText(a).startsWith("Reminders from Home Assistant: "));
        }
        assertEquals("no encrypted-store read on the main thread",0,Vault.mainThreadReads.get());
    }
    /** Your Films &amp; TV through a media account: the account record is read on a worker before the screen goes on. */
    @Test public void theAccountLibraryReadsItsRecordOffTheMainThread()throws Exception{
        try(ActivityController<LibraryActivity> c=Robolectric.buildActivity(LibraryActivity.class).setup()){LibraryActivity a=c.get();
            until("no account: on to the folders library",()->{android.content.Intent n=Shadows.shadowOf(a).peekNextStartedActivity();return n!=null&&DlnaLibraryActivity.class.getName().equals(n.getComponent().getClassName());});
            assertTrue(a.isFinishing());
        }
        assertEquals("no encrypted-store read on the main thread",0,Vault.mainThreadReads.get());
    }
}
