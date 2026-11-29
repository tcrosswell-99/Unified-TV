package io.unifiedtv.preview;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.TextView;
import org.junit.*;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import java.util.Arrays;
import java.util.Collections;

/**
 * The owner's Sony (Android TV 10): its default input method was Google's phone-remote bridge
 * (com.google.android.tv.remote.service/.ImeBridgeService), so no on-screen keyboard appeared until a restart. Unified
 * TV reads that (read-only), says so in "What this TV can do" and before a text field, with a button to the TV's own
 * keyboard settings, and never changes the setting itself.
 */
@RunWith(RobolectricTestRunner.class) @Config(sdk=30)
public class TypingTest {
    private static final String BRIDGE="com.google.android.tv.remote.service/.ImeBridgeService",GBOARD="com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME";
    private static Context app(){return RuntimeEnvironment.getApplication();}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private static InputMethodInfo ime(String id){String[] p=id.split("/");return new InputMethodInfo(p[0],p[1].startsWith(".")?p[0]+p[1]:p[1],p[0],null);}
    /** This (Robolectric) TV's keyboards: the default and the installed list, as Android reports them. */
    private static void tv(String now,String... installed){
        Settings.Secure.putString(app().getContentResolver(),Settings.Secure.DEFAULT_INPUT_METHOD,now);
        InputMethodInfo[] list=new InputMethodInfo[installed.length];for(int i=0;i<installed.length;i++)list[i]=ime(installed[i]);
        Shadows.shadowOf((InputMethodManager)app().getSystemService(Context.INPUT_METHOD_SERVICE)).setInputMethodInfoList(Arrays.asList(list));
    }
    private static String setting(){return Settings.Secure.getString(app().getContentResolver(),Settings.Secure.DEFAULT_INPUT_METHOD);}
    @Before public void clean(){ShadowAlertDialog.reset();app().getSharedPreferences("unified-tv-preview",0).edit().clear().commit();app().getSharedPreferences(HouseholdSettings.PREFS,0).edit().clear().commit();}
    @After public void reset(){Capabilities.forTests=null;}

    // --- pure
    @Test public void theBridgeIsKnownInBothSpellingsOfItsId(){
        assertTrue(Capabilities.phoneRemote(BRIDGE));
        assertTrue(Capabilities.phoneRemote("com.google.android.tv.remote.service/com.google.android.tv.remote.service.ImeBridgeService"));
        assertFalse(Capabilities.phoneRemote(GBOARD));
        assertFalse(Capabilities.phoneRemote("com.google.android.tv.remote.service/.SomethingElse"));
        assertFalse(Capabilities.phoneRemote(null));assertFalse(Capabilities.phoneRemote(""));assertFalse(Capabilities.phoneRemote("garbage"));
        assertEquals("com.example/com.example.Ime",Capabilities.imeId("com.example/.Ime"));
    }
    @Test public void theNoticeNeedsTheBridgeAsDefaultAndAKeyboardToChoose(){
        assertTrue(Capabilities.typingWithPhone(BRIDGE,Arrays.asList(BRIDGE,GBOARD)));
        assertFalse("nothing else to choose",Capabilities.typingWithPhone(BRIDGE,Collections.singletonList(BRIDGE)));
        assertFalse("typing with the TV's own keyboard is left alone",Capabilities.typingWithPhone(GBOARD,Arrays.asList(BRIDGE,GBOARD)));
        assertFalse(Capabilities.typingWithPhone(null,Arrays.asList(BRIDGE,GBOARD)));
        assertFalse(Capabilities.typingWithPhone(BRIDGE,null));
    }

    // --- read on the TV (Robolectric shadows)
    @Test public void readFromAndroidsOwnSettingAndInputMethodList(){
        tv(BRIDGE,BRIDGE,GBOARD);assertTrue(Capabilities.typingWithPhone(app()));
        tv(GBOARD,BRIDGE,GBOARD);assertFalse(Capabilities.typingWithPhone(app()));
        tv(BRIDGE,BRIDGE);assertFalse(Capabilities.typingWithPhone(app()));
        Settings.Secure.putString(app().getContentResolver(),Settings.Secure.DEFAULT_INPUT_METHOD,null);assertFalse(Capabilities.typingWithPhone(app()));
    }
    @Test public void beforeTypingTheNoticeComesFirstAndOpensTheTvsKeyboardSettings(){
        tv(BRIDGE,BRIDGE,GBOARD);
        try(var c=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=c.get();boolean[] typed={false};
            Typing.then(a,()->typed[0]=true);idle();
            AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();assertNotNull("the notice first",d);
            assertEquals(Capabilities.PHONE_TYPING,String.valueOf(Shadows.shadowOf(d).getMessage()));
            assertEquals(Capabilities.CHOOSE_KEYBOARD,String.valueOf(d.getButton(AlertDialog.BUTTON_POSITIVE).getText()));
            assertFalse("no text field yet",typed[0]);
            d.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();
            Intent opened=Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull(opened);assertEquals(Settings.ACTION_INPUT_METHOD_SETTINGS,opened.getAction());
            assertEquals("the TV's setting is never changed",BRIDGE,setting());
            // Type anyway: the text field as before.
            Typing.then(a,()->typed[0]=true);idle();
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();idle();
            assertTrue(typed[0]);assertEquals(BRIDGE,setting());
        }
    }
    @Test public void withTheTvsOwnKeyboardTypingStartsAtOnce(){
        tv(GBOARD,BRIDGE,GBOARD);
        try(var c=Robolectric.buildActivity(Activity.class).setup()){
            boolean[] typed={false};Typing.then(c.get(),()->typed[0]=true);idle();
            assertTrue(typed[0]);assertNull("no notice",ShadowAlertDialog.getLatestAlertDialog());
        }
    }
    @Test public void theAdultPinAsksAfterTheNotice()throws Exception{
        tv(BRIDGE,BRIDGE,GBOARD);
        try(var c=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=c.get();EditLock.set(a);idle();
            AlertDialog notice=ShadowAlertDialog.getLatestAlertDialog();assertEquals(Capabilities.PHONE_TYPING,String.valueOf(Shadows.shadowOf(notice).getMessage()));
            notice.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();idle();
            AlertDialog pin=ShadowAlertDialog.getLatestAlertDialog();assertNotSame(notice,pin);
            assertEquals("Protect editing and Adults",String.valueOf(Shadows.shadowOf(pin).getTitle()));
        }
    }

    // --- What this TV can do
    private static View root(SettingsActivity a){return a.findViewById(android.R.id.content);}
    private static Button find(View v,String name){if(v instanceof Button&&v.isShown()&&name.contentEquals(((Button)v).getText()))return (Button)v;if(v instanceof ViewGroup)for(int i=0;i<((ViewGroup)v).getChildCount();i++){Button b=find(((ViewGroup)v).getChildAt(i),name);if(b!=null)return b;}return null;}
    private static boolean says(View v,String part){if(v instanceof TextView&&!(v instanceof Button)&&v.isShown()&&((TextView)v).getText().toString().contains(part))return true;if(v instanceof ViewGroup)for(int i=0;i<((ViewGroup)v).getChildCount();i++)if(says(((ViewGroup)v).getChildAt(i),part))return true;return false;}
    private static Button press(SettingsActivity a,String name){Button b=find(root(a),name);assertNotNull("row '"+name+"'",b);b.requestFocus();b.performClick();idle();return b;}
    private static void capabilities(SettingsActivity a){
        press(a,"Updates & About");press(a,"What this TV can do");long end=System.currentTimeMillis()+10_000;
        while(find(root(a),"Film posters")==null){if(System.currentTimeMillis()>end)fail("the features were never read");try{Thread.sleep(5);}catch(InterruptedException e){throw new AssertionError(e);}idle();}
    }
    @Test public void whatThisTvCanDoSaysSoWithTheButton(){
        tv(BRIDGE,BRIDGE,GBOARD);
        try(var c=Robolectric.buildActivity(SettingsActivity.class).setup()){
            SettingsActivity a=c.get();capabilities(a);
            assertTrue(says(root(a),Capabilities.PHONE_TYPING));
            press(a,Capabilities.CHOOSE_KEYBOARD);
            Intent opened=Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull(opened);assertEquals(Settings.ACTION_INPUT_METHOD_SETTINGS,opened.getAction());
            assertEquals("read-only",BRIDGE,setting());
        }
    }
    @Test public void aTvTypingWithItsOwnKeyboardShowsNoNotice(){
        tv(GBOARD,BRIDGE,GBOARD);
        try(var c=Robolectric.buildActivity(SettingsActivity.class).setup()){
            SettingsActivity a=c.get();capabilities(a);
            assertFalse(says(root(a),Capabilities.PHONE_TYPING));assertNull(find(root(a),Capabilities.CHOOSE_KEYBOARD));
        }
    }
}
