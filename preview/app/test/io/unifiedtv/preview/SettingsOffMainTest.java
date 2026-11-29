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
    @After public void stop(){OffMain.strict=false;Vault.testKey=null;Capabilities.forTests=null;app.getSharedPreferences("vault",0).edit().clear().commit();}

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
}
