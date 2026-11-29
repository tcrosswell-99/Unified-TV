package io.unifiedtv.preview;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;

/**
 * The shared step before Unified TV asks the household to type (the adult PIN, Smart Home's address and token, a team's
 * name): on a TV whose default input method is Google's phone-remote bridge (Capabilities.typingWithPhone; the owner's
 * Sony), the on-screen keyboard may not appear, so a plain notice comes first with a button to the TV's own keyboard
 * settings. Elsewhere typing starts at once, exactly as before.
 *
 * <p>Read-only: Unified TV never changes the TV's keyboard. The household chooses it in the TV's own settings (or
 * Android's keyboard picker where the settings page isn't offered).
 */
final class Typing {
    private Typing(){}
    static final String TYPE_ANYWAY="Type anyway",TITLE="The on-screen keyboard";

    /** Shows this typing dialog, after the notice when the TV types with the phone remote. */
    static void show(Activity a,AlertDialog.Builder typing){then(a,typing::show);}
    /** Runs {@code type} (which shows a text field), after the notice when the TV types with the phone remote. */
    static void then(Activity a,Runnable type){
        if(!Capabilities.typingWithPhone(a)){type.run();return;}
        new AlertDialog.Builder(a).setTitle(TITLE).setMessage(Capabilities.PHONE_TYPING)
            .setPositiveButton(Capabilities.CHOOSE_KEYBOARD,(d,w)->choose(a))
            .setNegativeButton(TYPE_ANYWAY,(d,w)->type.run()).show();
    }
    /**
     * The TV's own keyboard settings; where a TV doesn't offer that page, Android's keyboard picker; failing both, the
     * TV's Settings. Opening a page changes nothing: the household chooses there.
     */
    static void choose(Activity a){
        try{a.startActivity(new Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS));return;}catch(RuntimeException ignored){}
        try{android.view.inputmethod.InputMethodManager imm=(android.view.inputmethod.InputMethodManager)a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if(imm!=null){imm.showInputMethodPicker();return;}}catch(RuntimeException ignored){}
        try{a.startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));}catch(RuntimeException ignored){}
    }
}
