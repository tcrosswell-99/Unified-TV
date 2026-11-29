package io.unifiedtv.preview;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.os.Looper;
import android.view.*;
import org.junit.*;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * AGENTS rule 5 (focus latency first) on a 2 GB TV, with nothing the household sees changed: every return to Home fetches
 * icons only for the dock's tiles and finds AirPin in the same scan; the minute's casting check never rescans; the dock's
 * frosted frames (and Lightweight's still scenes) are made off the UI thread and all fit in the cache; a frame drawn twice
 * makes no new gradients; and a focus move writes no preference (the scene is written once, when Home pauses).
 */
@RunWith(RobolectricTestRunner.class) @Config(sdk=30)
public class HomeEfficiencyTest {
    private ActivityController<UnifiedPreviewActivity> controller;private UnifiedPreviewActivity activity;private View home;private Method key;
    private static Context app(){return RuntimeEnvironment.getApplication();}
    private static SharedPreferences prefs(){return app().getSharedPreferences("unified-tv-preview",0);}
    @Before public void clean(){prefs().edit().clear().putString("dock",RemoteJourneyTest.SEEDED).commit();MaterialScene.trim(true);}
    @After public void stop(){if(controller!=null)controller.pause().stop().destroy();MemoryBudget.force(null);AirPlayReceiver.ready=false;AirPlayReceiver.packageSeen=null;}
    private void open()throws Exception{
        controller=Robolectric.buildActivity(UnifiedPreviewActivity.class).setup();activity=controller.get();
        View content=activity.findViewById(android.R.id.content);
        content.measure(View.MeasureSpec.makeMeasureSpec(1920,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(1080,View.MeasureSpec.EXACTLY));content.layout(0,0,1920,1080);
        home=RemoteJourneyTest.homeIn(activity);key=home.getClass().getDeclaredMethod("key",KeyEvent.class);key.setAccessible(true);
    }
    private void press(int code)throws Exception{key.invoke(home,new KeyEvent(KeyEvent.ACTION_DOWN,code));key.invoke(home,new KeyEvent(KeyEvent.ACTION_UP,code));}
    private Object field(String name)throws Exception{Field f=home.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(home);}
    private static Object of(Object o,String name)throws Exception{Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(o);}
    private Object call(String name)throws Exception{Method m=home.getClass().getDeclaredMethod(name);m.setAccessible(true);return m.invoke(home);}
    private String lightKey(String id)throws Exception{Method m=home.getClass().getDeclaredMethod("lightKey",String.class);m.setAccessible(true);return (String)m.invoke(home,id);}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    /** The shelf worker is a real thread: wait (briefly) for what it posts back to the UI thread. */
    private static void until(String what,java.util.function.BooleanSupplier done)throws Exception{
        for(int i=0;i<250&&!done.getAsBoolean();i++){idle();Thread.sleep(20);}idle();assertTrue(what,done.getAsBoolean());
    }

    // --- A1: icons only for the dock; AirPin from the same scan
    @Test public void iconsAreFetchedOnlyForTheDocksTiles()throws Exception{
        // Every app has an icon to give, so one fetched for an app off the dock would show here.
        org.robolectric.shadows.ShadowPackageManager spm=Shadows.shadowOf(app().getPackageManager());
        List<String> pkgs=new ArrayList<>();for(int i=0;i<24;i++)pkgs.add("com.example.app"+i);pkgs.add(DockPolicy.packages("netflix")[0]);
        for(String pkg:pkgs){GuidedSetupClarityTest.install(app(),pkg,pkg.startsWith("com.example")?"App "+pkg.substring(15):"Netflix");spm.setApplicationIcon(pkg,new android.graphics.drawable.ColorDrawable(0xff336699));}
        open();
        List<?> installed=(List<?>)field("installed"),dock=(List<?>)field("dock");
        assertTrue("the scan still lists every launchable app",installed.size()>24);
        int withIcon=0;for(Object x:installed)if(of(x,"icon")!=null&&!dock.contains(x))withIcon++;
        assertEquals("no icon is fetched for an app that isn't on the dock",0,withIcon);
        int loads=(Integer)field("iconLoads");assertTrue("at most one per dock tile ("+loads+")",loads>=1&&loads<=dock.size());
        Object netflix=null;for(Object x:dock)if("netflix".equals(of(x,"id")))netflix=x;
        assertNotNull(netflix);assertNotNull("a dock tile still has its app's icon",of(netflix,"icon"));
        controller.pause().resume();   // every return to Home scans again
        int again=(Integer)field("iconLoads")-loads;assertTrue("a return fetches at most the dock's ("+again+")",again<=((List<?>)field("dock")).size());
    }
    @Test public void airPinIsFoundInTheSameScanAndTheMinutesCastingCheckNeverRescans()throws Exception{
        open();
        assertNull("no AirPin yet",field("airPin"));
        for(int i=0;i<250&&AirPlayReceiver.checking();i++)Thread.sleep(20);   // the start-up check has finished
        GuidedSetupClarityTest.install(app(),"com.example.airpin","AirPin(LITE)");
        AirPlayReceiver.packageSeen=null;AirPlayReceiver.ready=true;
        Method casting=home.getClass().getDeclaredMethod("casting");casting.setAccessible(true);casting.invoke(home);
        Thread.sleep(300);
        assertNull("the casting check read the last scan, not every launchable app again",AirPlayReceiver.packageSeen);
        AirPlayReceiver.ready=false;
        controller.pause().resume();
        assertEquals("the next return to Home finds AirPin by its own name","com.example.airpin",field("airPin"));
        assertEquals("and Launch can recognise a visit to it","com.example.airpin",AirPlayReceiver.packageSeen);
        assertTrue("its icon is on the pill",((List<?>)field("pill")).contains(HomeUtilities.AIRPLAY));
    }

    // --- A2: the dock's frames fit, and are made before focus reaches them
    @Test public void aLowTvKeepsAFrostedFrameForEveryDockPlaceAndTheNeutralScene(){
        MemoryBudget low=MemoryBudget.of(MemoryBudget.Tier.LOW);
        assertTrue("eight places and the neutral scene",low.frostKept()>=DockCapacity.EIGHT+1);
        assertTrue("still less than a TV with room to spare",low.frostKept()<MemoryBudget.of(MemoryBudget.Tier.STANDARD).frostKept());
        assertTrue("about 57 KB each: well under a megabyte in all",low.frostKept()*160*90*4<1<<20);
    }
    @Test public void theDocksFramesAreWarmedOffTheUiThread()throws Exception{
        MemoryBudget.force(MemoryBudget.Tier.LOW);
        prefs().edit().putBoolean("lightweight",true).commit();
        open();
        List<String> lights=new ArrayList<>();for(Object x:(List<?>)field("dock"))lights.add(lightKey((String)of(x,"id")));
        until("every tile's frosted glass, and the neutral scene's",()->{for(String k:lights)if(!MaterialScene.kept(k))return false;return MaterialScene.kept("neutral");});
        Backdrops b=(Backdrops)field("backdrops");
        until("Lightweight: every tile's still scene",()->{for(String k:lights)if(!b.hasApp(k))return false;return true;});
        assertTrue("all kept at once on a 2 GB TV",MaterialScene.frostSize()<=MemoryBudget.current().frostKept());
        // Moving along the whole dock makes nothing new on the UI thread.
        int before=MaterialScene.frostSize();
        for(int i=0;i<lights.size();i++){press(KeyEvent.KEYCODE_DPAD_RIGHT);idle();draw();}
        assertEquals(before,MaterialScene.frostSize());for(String k:lights)assertTrue(k,MaterialScene.kept(k)&&b.hasApp(k));
    }
    @Test public void stillScenesAreKeptForEveryDockPlace(){
        MemoryBudget.force(MemoryBudget.Tier.LOW);
        Backdrops b=new Backdrops();b.places(DockCapacity.EIGHT);
        String[] ids={"smartutube","netflix","disney","bbc","live","music","xbox","tvplus"};
        for(String id:ids)b.app(id);
        for(int i=0;i<6;i++)b.put("poster:"+i,Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888));
        for(String id:ids)assertTrue("browsing films never pushes out "+id,b.hasApp(id));
        assertEquals("the films keep their own three",ids.length+3,b.size());
        b.trim("netflix");assertEquals(1,b.size());assertTrue(b.hasApp("netflix"));
    }

    // --- A3: nothing made again for a frame drawn twice
    private Bitmap frame;
    private void draw(){if(frame==null)frame=Bitmap.createBitmap(1920,1080,Bitmap.Config.ARGB_8888);home.draw(new Canvas(frame));}
    private int gradients()throws Exception{HomePaint hp=(HomePaint)field("hp");return hp.cards.made+hp.halos.made+MaterialScene.glassShaders.made;}
    @Test public void aFrameDrawnAgainMakesNoNewGradients()throws Exception{
        open();draw();int first=gradients();
        draw();draw();assertEquals("the same dock, pill and halo: the same shaders",first,gradients());
        press(KeyEvent.KEYCODE_DPAD_UP);idle();draw();int pill=gradients();draw();assertEquals(pill,gradients());
    }
    @Test public void theShaderCacheReusesAGradientForTheSamePlaceAndColours(){
        HomePaint hp=new HomePaint();Canvas c=new Canvas(Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888));
        hp.card(c,1,2,30,40,6,0x40FFFFFF,0x1FFFFFFF);hp.card(c,1,2,30,40,6,0x40FFFFFF,0x1FFFFFFF);
        assertEquals("one gradient for one place",1,hp.cards.made);
        hp.card(c,31,2,60,40,6,0x40FFFFFF,0x1FFFFFFF);assertEquals("another place: another",2,hp.cards.made);
        HomePaint.ShaderCache cache=new HomePaint.ShaderCache(2);
        android.graphics.Shader a=cache.keep(1,2,3,4,5,6,7,8,new android.graphics.LinearGradient(0,0,1,1,0,1,android.graphics.Shader.TileMode.CLAMP));
        assertSame(a,cache.find(1,2,3,4,5,6,7,8));assertNull(cache.find(1,2,3,4,5,6,7,9));
        cache.keep(9,0,0,0,0,0,0,0,a);cache.keep(8,0,0,0,0,0,0,0,a);assertNull("bounded: the oldest place goes",cache.find(1,2,3,4,5,6,7,8));
        int made=MaterialScene.glassShaders.made;RectF r=new RectF(3,4,50,60);
        MaterialScene.glass(c,r,8,"neutral",false);MaterialScene.glass(c,r,8,"neutral",false);
        assertEquals("glass: its body and its edge, once",made+2,MaterialScene.glassShaders.made);
    }
    @Test public void settingsHomeDrawsFromAreReadOnceAndFollowAChangeAtOnce()throws Exception{
        open();assertFalse((Boolean)field("highContrast"));
        prefs().edit().putBoolean("highContrast",true).apply();
        assertTrue("a change while Home can be seen is read at once",(Boolean)field("highContrast"));
        controller.pause().stop();prefs().edit().putBoolean("lightweight",true).commit();
        assertFalse("stopped: not listening",(Boolean)field("lightweight"));
        controller.restart().start().resume();assertTrue("and read on the return",(Boolean)field("lightweight"));
    }

    // --- A4: the scene follows focus in memory; written once on pause
    @Test public void aFocusMoveWritesNoPreferenceAndPauseWritesTheScene()throws Exception{
        open();
        int[] writes={0};SharedPreferences.OnSharedPreferenceChangeListener count=(p,k)->writes[0]++;
        prefs().registerOnSharedPreferenceChangeListener(count);
        try{
            for(int i=0;i<3;i++){press(KeyEvent.KEYCODE_DPAD_RIGHT);idle();}
            assertEquals("three focus moves, no preference written",0,writes[0]);
            assertEquals("the glass screens' scene follows focus in memory",lightKey("bbc"),MaterialScene.scene());
            assertNotEquals("not yet written",lightKey("bbc"),prefs().getString("scene",""));
            controller.pause();
            assertEquals("written with the focus when Home pauses",lightKey("bbc"),prefs().getString("scene",""));
            assertEquals(3,prefs().getInt("focus",-1));
        }finally{prefs().unregisterOnSharedPreferenceChangeListener(count);controller.resume();}
        controller.pause().stop().destroy();controller=null;
        assertNull("no Home: the glass reads the saved scene",MaterialScene.scene());
    }
}
