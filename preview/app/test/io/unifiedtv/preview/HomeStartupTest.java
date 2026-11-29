package io.unifiedtv.preview;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import org.junit.*;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Start-up from standby (owner-approved, AGENTS rule 5): Home's first frame never waits for the neutral scene's coast
 * picture. It is drawn at once on the calm fallback, the picture is decoded off the main thread at the screen's size
 * (16 bits a pixel on a 2 GB TV) and then fades in (at once with Reduce motion); the glass's neutral frame is made again
 * from it. Android's first resume, straight after Home is made, reads nothing a second time.
 */
@RunWith(RobolectricTestRunner.class) @Config(sdk=30)
public class HomeStartupTest {
    private ActivityController<UnifiedPreviewActivity> controller;private View home;
    private static Context app(){return RuntimeEnvironment.getApplication();}
    private static SharedPreferences prefs(){return app().getSharedPreferences("unified-tv-preview",0);}
    @Before public void clean(){prefs().edit().clear().putString("dock",RemoteJourneyTest.SEEDED).commit();MaterialScene.trim(true);}
    @After public void stop(){UnifiedPreviewActivity.coastDecodeForTests=null;if(controller!=null)controller.pause().stop().destroy();MemoryBudget.force(null);}
    private void open()throws Exception{
        controller=Robolectric.buildActivity(UnifiedPreviewActivity.class).setup();
        View content=controller.get().findViewById(android.R.id.content);
        content.measure(View.MeasureSpec.makeMeasureSpec(1920,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(1080,View.MeasureSpec.EXACTLY));content.layout(0,0,1920,1080);
        home=RemoteJourneyTest.homeIn(controller.get());
    }
    private Object field(String name)throws Exception{Field f=home.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(home);}
    private float shown(long now)throws Exception{Method m=home.getClass().getDeclaredMethod("coastShown",long.class);m.setAccessible(true);return (Float)m.invoke(home,now);}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    /** The shelf worker is a real thread: wait (briefly) for what it posts back to the UI thread. */
    private static void until(String what,java.util.function.BooleanSupplier done)throws Exception{
        for(int i=0;i<250&&!done.getAsBoolean();i++){idle();Thread.sleep(20);}idle();assertTrue(what,done.getAsBoolean());
    }
    private boolean coast(){try{return field("coast")!=null;}catch(Exception e){throw new AssertionError(e);}}
    private void draw(){Bitmap frame=Bitmap.createBitmap(1920,1080,Bitmap.Config.ARGB_8888);home.draw(new Canvas(frame));}

    @Test public void theFirstFrameIsDrawnAtOnceAndThePictureIsDecodedOffTheMainThread()throws Exception{
        CountDownLatch gate=new CountDownLatch(1);List<Thread> decodedOn=Collections.synchronizedList(new ArrayList<>());
        UnifiedPreviewActivity.coastDecodeForTests=t->{decodedOn.add(t);try{gate.await(10,TimeUnit.SECONDS);}catch(InterruptedException ignored){}};
        open();
        // Made, started and resumed while the picture is still held back: Home is on screen and draws its first frame.
        assertNull("Home doesn't wait for the coast picture",field("coast"));
        draw();   // the calm fallback: no picture yet, and nothing throws
        until("the decode has started on the worker",()->!decodedOn.isEmpty());
        Thread main=Looper.getMainLooper().getThread();
        for(Thread t:decodedOn)assertNotSame("never on the main thread",main,t);
        assertEquals("one decode for Home's start, not two",1,decodedOn.size());
        int version=MaterialScene.wallpaperVersion();boolean known=MaterialScene.hasWallpaper();
        gate.countDown();
        until("the picture appears once decoded",this::coast);
        Bitmap b=(Bitmap)field("coast");
        assertTrue("decoded no larger than the screen",b.getWidth()<=1920&&b.getHeight()<=1080);
        assertTrue("the neutral scene's picture is known to the glass",MaterialScene.hasWallpaper());
        if(!known)assertTrue("a first wallpaper moves the version on, so a frame from before isn't kept",MaterialScene.wallpaperVersion()>version);
        until("the glass's neutral frame is made from it, off the UI thread",()->MaterialScene.kept("neutral"));
        long at=(Long)field("coastAt");
        assertTrue("it fades in",at>0);
        assertEquals("from the fallback",0f,shown(at),0.001f);
        float half=shown(at+200);assertTrue("half way through the scene's crossfade ("+half+")",half>0.2f&&half<0.8f);
        assertEquals("fully shown after it",1f,shown(at+400),0.001f);
        draw();
    }
    /** Memory pass: Home hidden and trimmed while the picture decodes keeps nothing of it; shown again, it is read again. */
    @Test public void aPictureLandingAfterHomeWasHiddenIsLetGo()throws Exception{
        CountDownLatch gate=new CountDownLatch(1);List<Thread> decodes=Collections.synchronizedList(new ArrayList<>());
        UnifiedPreviewActivity.coastDecodeForTests=t->{decodes.add(t);try{gate.await(10,TimeUnit.SECONDS);}catch(InterruptedException ignored){}};
        open();
        until("the decode has started",()->!decodes.isEmpty());
        controller.get().onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);   // Home hidden: trim(true)
        gate.countDown();
        until("the decode has landed",()->{try{return !(Boolean)field("coastLoading");}catch(Exception e){throw new AssertionError(e);}});
        assertNull("hidden: the picture isn't kept",field("coast"));
        assertEquals("and it isn't decoded again while hidden",1,decodes.size());
        controller.pause().resume();   // shown again: refresh() reads it again
        until("the picture is back once Home shows again",this::coast);
        assertEquals(2,decodes.size());
        draw();
    }
    @Test public void withReduceMotionThePictureAppearsWithoutAFade()throws Exception{
        prefs().edit().putBoolean("reduceMotion",true).commit();
        open();
        until("the picture appears once decoded",this::coast);
        assertEquals("no fade with Reduce motion",0L,(long)(Long)field("coastAt"));
        assertEquals(1f,shown(SystemClock.uptimeMillis()),0.001f);
    }
    @Test public void onA2GbTvThePictureIsKeptAt16BitsAPixel()throws Exception{
        assertTrue("the bundled coast is an opaque PNG",Images.opaquePng(asset()));
        MemoryBudget.force(MemoryBudget.Tier.LOW);
        open();
        until("the picture appears once decoded",this::coast);
        assertEquals(Bitmap.Config.RGB_565,((Bitmap)field("coast")).getConfig());
    }
    @Test public void androidsFirstResumeReadsNothingTwice()throws Exception{
        GuidedSetupClarityTest.install(app(),DockPolicy.packages("netflix")[0],"Netflix");
        open();
        int first=(Integer)field("iconLoads");
        assertTrue("the dock's icons were fetched ("+first+")",first>=1);
        controller.pause().resume();   // a real return to Home reads everything again, as before
        int again=(Integer)field("iconLoads")-first;
        assertEquals("start-up fetched each dock icon once: the same as one later return",again,first);
    }
    private static byte[] asset()throws Exception{try(java.io.InputStream in=app().getAssets().open(UnifiedPreviewActivity.COAST)){return Streams.read(in);}}
}
