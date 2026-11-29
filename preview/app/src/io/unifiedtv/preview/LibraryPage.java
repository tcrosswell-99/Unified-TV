package io.unifiedtv.preview;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.text.InputType;
import android.widget.EditText;
import android.widget.TextView;

/**
 * Settings > Library & Media, the parts added for v3.4.7: managing the media server (SET-031) and playback preferences
 * (SET-033), drawn inside the Settings sheet. Choosing folders stays in LibrarySetupActivity (the glass sidebar too).
 * Adults only for anything that changes the source; Kids see the playback choices read-only.
 */
final class LibraryPage {
    private final SettingsActivity a;
    /** Reads for drawing the page: dropped when Settings closes. */
    private final Lanes.Lane worker=Lanes.serial("library-page");
    /**
     * Changes the household asked for (rescan, forget, refresh posters): one at a time, in the order asked, and finished
     * even when Settings closes (closeWhenDone), so Back never leaves a forget or a refresh half done.
     */
    private final Lanes.Lane changes=Lanes.serial("library-changes");
    private boolean scanning;private TextView scanLine,jobLine;
    /** The background job's progress ("Getting posters: 80 of 200…"), kept up to date while this page shows. */
    private final Runnable jobChanged=this::jobChanged;
    private void jobChanged(){if(jobLine==null)return;String l=LibraryCollector.get(a).status().line();jobLine.setText(l);jobLine.setVisibility(l.isEmpty()?android.view.View.GONE:android.view.View.VISIBLE);}
    LibraryPage(SettingsActivity a){this.a=a;}
    void close(){worker.close();changes.closeWhenDone();LibraryCollector.get(a).unlisten(jobChanged);}
    private SharedPreferences prefs(){return a.getSharedPreferences(HouseholdSettings.PREFS,0);}

    // --- What the media server's rows say, read off the main thread (2 GB TVs: the folders are an encrypted record)
    /** Remembered as plain numbers (HubBuilder.known), never a name, an address or a key: the folder count, and whether a
     *  media server account is set up too. */
    static final String FOLDERS="libraryFolders",ACCOUNT="mediaAccount";
    /** What the rows are drawn from: the server's own name (kept in memory only), how many folders, an account too. */
    static final class Summary {
        final boolean ready;final String server;final int folders;final boolean account;
        Summary(boolean ready,String server,int folders,boolean account){this.ready=ready;this.server=server==null?"":server;this.folders=folders;this.account=account;}
        @Override public boolean equals(Object o){if(!(o instanceof Summary))return false;Summary s=(Summary)o;return s.ready==ready&&s.server.equals(server)&&s.folders==folders&&s.account==account;}
        @Override public int hashCode(){return java.util.Objects.hash(ready,server,folders,account);}
    }
    /** The last summary read in this process (memory only): the next visit draws at once from it, then checks again. */
    private static volatile Summary last;
    /** Tests: the summary kept in this process forgotten, so one test's media server never draws in the next. */
    static void forgetForTests(){last=null;}
    private Summary drawn;private boolean reading;
    /** The last answer there is, for drawing at once (main thread: a preference read at most). */
    private Summary known(){
        Summary s=last;if(s!=null)return s;
        Integer f=HubBuilder.known(prefs(),FOLDERS),acc=HubBuilder.known(prefs(),ACCOUNT);
        return new Summary(f==null||f>0,"",f==null?-1:f,acc!=null&&acc>0);
    }
    /** Off the main thread: the folders and the account record read, and the plain answers remembered. */
    static Summary read(android.content.Context c){
        LibraryFolders.Library lib=MediaSources.library(c);boolean account=MediaSources.accountToo(c);
        Summary s=new Summary(lib.ready,lib.ready?lib.name():"",lib.ready?lib.folders.size():0,account);
        HubBuilder.remember(c,FOLDERS,s.folders);HubBuilder.remember(c,ACCOUNT,account?1:0);last=s;return s;
    }
    /** After a drawing: the records are read on the worker, and the page drawn again in place only if they say otherwise. */
    private void check(){
        if(reading)return;reading=true;android.content.Context app=a.getApplicationContext();
        worker.execute(()->{Summary s;try{s=read(app);}catch(RuntimeException e){s=null;}Summary got=s;
            a.runOnUiThread(()->{reading=false;if(got==null||a.isDestroyed()||got.equals(drawn))return;
                if(a.on(SettingsActivity.LIBRARY,null))keepFocus(a,a::refresh);});});
    }
    /**
     * Redraws a page in place with focus on the same control: the row whose words start the same (up to its ": "), or
     * the same place in the list when that row has gone (SettingsActivity.refresh). For a page redrawn after a check.
     */
    static void keepFocus(SettingsActivity a,Runnable redraw){
        android.view.View f=a.getCurrentFocus();String head=f instanceof android.widget.Button?head(((android.widget.Button)f).getText().toString()):null;
        redraw.run();
        if(head==null)return;android.view.View again=find(a.sheet(),head);if(again!=null&&again!=a.getCurrentFocus())again.requestFocus();
    }
    static String head(String words){String w=words.split("\n")[0];int at=w.indexOf(": ");return at>0?w.substring(0,at+2):w;}
    private static android.view.View find(android.view.View v,String head){
        if(v==null||v.getVisibility()!=android.view.View.VISIBLE)return null;
        if(v instanceof android.widget.Button&&v.isFocusable()&&head(((android.widget.Button)v).getText().toString()).equals(head))return v;
        if(v instanceof android.view.ViewGroup)for(int i=0;i<((android.view.ViewGroup)v).getChildCount();i++){android.view.View f=find(((android.view.ViewGroup)v).getChildAt(i),head);if(f!=null)return f;}
        return null;
    }

    /**
     * SET-031: only once a media server is set up (otherwise Library offers "Set up" and nothing else). Drawn at once from
     * the last answer (no encrypted-store read on the main thread), then checked on the worker.
     */
    void source(){
        if(Profiles.kids(a))return;
        Summary s=known();drawn=s;check();
        if(!s.ready)return;
        a.section("Media server");
        String name=MediaSources.name(prefs().getString(MediaSources.NAME,""),s.server);
        a.text(name+" · "+(s.folders<0?"checking its folders…":PrivacyData.count(s.folders,"folder","folders")+" in your library"),18).setFocusable(false);
        String problem=MediaSources.lastProblem(a);
        scanLine=a.text(scanning?"Reading the folders again…":problem!=null?"Last check: "+problem:"",15);if(!scanning&&problem==null)scanLine.setVisibility(android.view.View.GONE);
        LibraryCollector job=LibraryCollector.get(a);jobLine=a.text("",15);jobChanged.run();job.listen(jobChanged);
        a.button("Name on this TV: "+name,()->EditLock.ask(a,()->rename(s.server)));
        if(s.account){String now=prefs().getString(MediaSources.PREFERRED,MediaSources.FOLDERS);
            a.button("Films & TV come from: "+MediaSources.preferredLabel(now),()->EditLock.ask(a,()->new AlertDialog.Builder(a).setTitle("Films & TV come from").setItems(new String[]{MediaSources.preferredLabel(MediaSources.FOLDERS),MediaSources.preferredLabel(MediaSources.ACCOUNT)},
                (d,n)->{prefs().edit().putString(MediaSources.PREFERRED,n==0?MediaSources.FOLDERS:MediaSources.ACCOUNT).apply();a.refresh();}).show()));}
        a.button(scanning?"Rescanning…":"Rescan the folders now",this::rescan);
        a.button("Refresh posters and details",()->new AlertDialog.Builder(a).setTitle("Refresh posters and details?").setMessage("Posters, backgrounds and summaries kept on this TV are deleted and fetched again as you browse.")
            .setPositiveButton("Refresh",(d,w)->refreshPosters()).setNegativeButton("Cancel",null).show());
        a.button("Forget this media server",()->EditLock.ask(a,()->new AlertDialog.Builder(a).setTitle("Forget "+name+"?")
            .setMessage("Its folders (Kids folders too) and the saved list of titles leave this TV. Watch history stays. Nothing on the media server is changed or deleted, and you can choose it again at any time.")
            .setPositiveButton("Forget",(d,w)->forget(name)).setNegativeButton("Cancel",null).show()));
        a.text("The name is only for this TV; the media server keeps its own.",15);
    }
    /** The saved pictures and the match list are files: deleted on the changes lane, with the same words as before. */
    private void refreshPosters(){
        android.content.Context app=a.getApplicationContext();
        changes.execute(()->{PrivacyData.clearPosters(app);a.runOnUiThread(()->{if(!a.isDestroyed())a.note("Posters will be fetched again.");});});
    }
    /** The folders are read and forgotten on the changes lane (the encrypted store and the saved list), with the same
     *  words; after any rescan asked for before it. */
    private void forget(String name){
        android.content.Context app=a.getApplicationContext();
        changes.execute(()->{boolean done;
            try{LibraryFolders.Library lib=MediaSources.library(app);MediaSources.forget(app,lib);last=new Summary(false,"",0,MediaSources.accountToo(app));HubBuilder.remember(app,FOLDERS,0);done=true;}catch(Exception e){done=false;}
            boolean ok=done;a.runOnUiThread(()->{if(a.isDestroyed())return;a.note(ok?name+" forgotten on this TV.":"Couldn't change this on the TV. Nothing was forgotten.");a.refresh();});});
    }
    private void rename(String server){
        EditText f=new EditText(a);f.setSingleLine(true);f.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_WORDS);f.setHint(MediaSources.name("",server));f.setText(prefs().getString(MediaSources.NAME,""));f.setSaveEnabled(false);
        new AlertDialog.Builder(a).setTitle("Name on this TV").setMessage("Leave it empty to use the server's own name.").setView(f).setNegativeButton("Cancel",null)
            .setPositiveButton("Save",(d,w)->{String n=f.getText().toString().trim();
                if(!MediaSources.validName(n)){a.note("Use up to "+MediaSources.NAME_MAX+" letters, numbers and spaces. Nothing was changed.");return;}
                if(n.isEmpty())prefs().edit().remove(MediaSources.NAME).apply();else prefs().edit().putString(MediaSources.NAME,n).apply();a.refresh();}).show();
    }
    /** The folders are read on the changes lane too (the encrypted store), then walked again from the top. */
    private void rescan(){
        if(scanning)return;scanning=true;android.content.Context app=a.getApplicationContext();
        if(scanLine!=null){scanLine.setText("Reading the folders again…");scanLine.setVisibility(android.view.View.VISIBLE);}
        changes.execute(()->{String words;
            try{LibraryFolders.Library lib=MediaSources.library(app);int n=MediaSources.rescan(app,lib);words="Done: "+PrivacyData.count(n,"title","titles")+" in your library.";}
            catch(Exception e){words=MediaSources.problem(MediaSources.kind(e));}
            String w=words;a.runOnUiThread(()->{scanning=false;if(a.isDestroyed())return;a.note(w);if(a.on(SettingsActivity.LIBRARY,null))a.refresh();});});
    }

    /**
     * SET-032 Favourites: how many each profile keeps, and clearing one profile's list after a confirmation (adult PIN when
     * one is set). Titles stay on the media server; only the Favourites row forgets them.
     */
    void favourites(){
        a.section("Favourites");
        SharedPreferences p=prefs();int adults=Favourites.count(p,Profiles.ADULT),kids=Favourites.count(p,Profiles.CHILD);
        a.button(favouritesLine(adults,kids),()->{
            if(adults+kids==0){a.note("No favourites yet. Hold OK on a title in Your Films & TV to add one.");return;}
            EditLock.ask(a,this::clearFavourites);});
        a.text("Each profile keeps its own. Add or remove one by holding OK on a title in Your Films & TV.",15);
    }
    static String favouritesLine(int adults,int kids){return "Favourites: Adults "+adults+" · Kids "+kids+(adults+kids>0?" · Clear":"");}
    private void clearFavourites(){
        SharedPreferences p=prefs();String[] who={Profiles.ADULT,Profiles.CHILD};
        java.util.List<String> names=new java.util.ArrayList<>();java.util.List<String> profiles=new java.util.ArrayList<>();
        for(String w:who){int n=Favourites.count(p,w);if(n>0){names.add("Clear "+Profiles.label(w)+"' favourites ("+n+")");profiles.add(w);}}
        if(profiles.isEmpty()){a.refresh();return;}
        new AlertDialog.Builder(a).setTitle("Clear favourites").setItems(names.toArray(new String[0]),(d,n)->{String w=profiles.get(n);int count=Favourites.count(p,w);
            new AlertDialog.Builder(a).setTitle("Clear "+Profiles.label(w)+"' favourites?").setMessage(PrivacyData.count(count,"title leaves","titles leave")+" "+Profiles.label(w)+"' Favourites row. The films and programmes stay on the media server, and the other profile's favourites are kept.")
                .setPositiveButton("Clear",(d2,w2)->{Favourites.clear(p,w);a.note(Profiles.label(w)+"' favourites cleared.");a.refresh();}).setNegativeButton("Cancel",null).show();})
            .setNegativeButton("Cancel",null).show();
    }
    /**
     * SET-034 manual picture choices ("Wrong picture?"): how many titles have a picture chosen by hand, and forgetting them
     * all after a confirmation, so those titles go back to the automatic picture. Adults only.
     */
    void pictures(){
        if(Profiles.kids(a))return;
        int n=Posters.get(a).choices();
        if(n==0){a.text("Picture choices: none. Hold OK on a title in Your Films & TV and choose Wrong picture? to pick its picture.",15);return;}
        a.button("Picture choices: "+n+" · Forget",()->EditLock.ask(a,()->new AlertDialog.Builder(a).setTitle("Forget "+PrivacyData.count(n,"picture choice","picture choices")+"?")
            .setMessage("Those titles go back to the automatic picture. Nothing on the media server changes.")
            .setPositiveButton("Forget",(d,w)->{Posters.get(a).forgetChoices();a.note("Picture choices forgotten.");a.refresh();}).setNegativeButton("Cancel",null).show()));
        a.text("Pictures you chose with Wrong picture? win over the automatic ones.",15);
    }

    /** SET-033: resume, autoplay and subtitle size; only for Your Films & TV's own player. */
    void playback(){
        boolean kids=Profiles.kids(a);
        a.section("Playback");
        String resume=PlaybackPrefs.resume(prefs()),subs=Accessibility.size(prefs().getString(PlaybackPrefs.SUBTITLES,Accessibility.NORMAL));
        if(kids){a.text("When a film was left part-way: "+PlaybackPrefs.resumeLabel(resume)+" · Next episode: "+(PlaybackPrefs.autoplay(prefs())?"plays by itself":"waits for you")+" · Subtitles: "+Accessibility.label(subs),16);a.text("An adult changes these in Adults.",15);return;}
        a.button("When a film was left part-way: "+PlaybackPrefs.resumeLabel(resume),()->{String[] names=new String[PlaybackPrefs.RESUMES.length];for(int i=0;i<names.length;i++)names[i]=PlaybackPrefs.resumeLabel(PlaybackPrefs.RESUMES[i]);
            new AlertDialog.Builder(a).setTitle("When a film was left part-way").setSingleChoiceItems(names,java.util.Arrays.asList(PlaybackPrefs.RESUMES).indexOf(resume),(d,n)->{prefs().edit().putString(PlaybackPrefs.RESUME,PlaybackPrefs.RESUMES[n]).apply();d.dismiss();a.refresh();}).setNegativeButton("Cancel",null).show();});
        a.toggle("Play the next episode automatically",PlaybackPrefs.AUTOPLAY,false,on->{});
        a.text("Off by default. When it's on, the next episode starts "+PlaybackPrefs.NEXT_SECONDS+" seconds after one ends; Back stops it.",15);
        a.button("Subtitle size: "+Accessibility.label(subs),()->{String[] names=new String[Accessibility.SIZES.length];for(int i=0;i<names.length;i++)names[i]=Accessibility.label(Accessibility.SIZES[i]);
            new AlertDialog.Builder(a).setTitle("Subtitle size").setSingleChoiceItems(names,java.util.Arrays.asList(Accessibility.SIZES).indexOf(subs),(d,n)->{prefs().edit().putString(PlaybackPrefs.SUBTITLES,Accessibility.SIZES[n]).apply();d.dismiss();a.refresh();}).setNegativeButton("Cancel",null).show();});
        a.text("For films with subtitles, in Your Films & TV. Other apps keep their own settings.",15);
    }
}
