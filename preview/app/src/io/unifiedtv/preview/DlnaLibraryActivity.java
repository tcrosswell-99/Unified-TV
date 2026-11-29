package io.unifiedtv.preview;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;

/**
 * Your Films & TV: poster rows over the highlighted title's own background (AGENTS rule 4), built from the saved list of
 * the chosen folders (LibraryIndex) so it opens at once and works while the NAS sleeps.
 *
 * <pre>Search · Your folders
 * [title, year, summary of the highlighted tile]
 * Continue Watching · Recently added · Films · TV · Kids (Adults only)   each row ends with "All"
 * OK: a film or episode plays; a programme opens its seasons; "All" opens the whole row as a grid.
 * Hold OK on a tile: Add to (or Remove from) Favourites; for Adults also "Wrong picture?" (SET-034, PictureFixActivity).</pre>
 *
 * Loading always says so. The list is made by the app's background job (LibraryCollector), never by this screen, so Back
 * never stops it (owner's TCL, build run 99): while it runs, the titles found so far are shown with one progress line
 * ("Finding your films… 120 so far. This carries on in the background — you can press Back."). While nothing at all has
 * been found, the shape of the rows shows as quiet glass tiles under one calm line, never a bare counting page (owner,
 * November 2026). Focus never waits for the network: covers arrive when ready (Posters), in the order the household sees
 * them (the tile in focus first, then its row, then the rows below), and a tile without one is a designed title card
 * with its own name (PosterView). With no TMDB key, Adults see one line saying so ({@link #COVERS_HINT}); OK on it opens
 * Settings' Film posters step. A key added meanwhile (phone setup) is picked up when this screen comes back, and the
 * background job then looks the posters up.
 *
 * Profiles (owner, 25 October 2026): Kids see only titles in folders marked for Kids, within the Kids ratings; with no
 * Kids folders they see "Ask an adult". Adults see everything, with a Kids row. The player checks Kids again at play time.
 * Setup (choosing folders) is the glass sheet LibrarySetupActivity; old "setup" requests are passed to it.
 */
public final class DlnaLibraryActivity extends Screen {
    /** Longest a folder may load before Retry is offered (also used by the Wallpaper's folder chooser). */
    static final long LOAD_LIMIT_MS=25_000;
    static final int GRID_CHUNK=84;
    /** SPEC 7.4: a title's backdrop that isn't in memory yet may wait this long, so fast presses don't decode one per tile. */
    static final long BACKDROP_SETTLE_MS=135;
    /** While the list is being made, the rows take in new titles at most this often (the tile in focus stays in focus). */
    static final long REBUILD_MS=4000;
    /** Found some, but the list handed over doesn't hold them yet: asked for again this soon. */
    static final long RETRY_MS=400;
    /** With no poster key (Adults only): the one plain line on why there are no covers; OK on it opens that setting. */
    static final String COVERS_HINT="Add a poster key to show covers · Settings > Library & Media > Film posters";
    enum Kind{ROWS,GRID,SHOW,SEARCH}
    private static final class Place{final Kind kind;final String title,rowId,showKey;String query="",focus="";int shown=GRID_CHUNK;
        Place(Kind kind,String title,String rowId,String showKey){this.kind=kind;this.title=title;this.rowId=rowId;this.showKey=showKey;}}

    private final Lanes.Lane quick=Lanes.serial("films-tv");
    private final Handler handler=new Handler(Looper.getMainLooper());
    private LibraryFolders.Library lib;private LibraryCatalogue.Catalogue cat;private Posters posters;private String udn="";
    private float unit;private boolean light,calm,postersOn,postersKnown;private int generation;
    private ImageView[] backs=new ImageView[2];private int front=0;private String shownBack="",focusKey="",wantedBack="";
    private TextView heroTitle,heroMeta,heroText,status;private Button keyHint;private ProgressBar statusSpin;
    private FrameLayout area;private LinearLayout bar;
    private final ArrayDeque<Place> stack=new ArrayDeque<>();
    private boolean firstLoad;
    /** The app's background job that makes the list and finds the posters; this screen only listens to it. */
    private LibraryCollector collector;private final Runnable collectorChanged=this::collectorChanged;
    /** The job's last run whose end this screen has taken in (a run already over when it opened counts as taken in). */
    private int finishedPass;private int shownFound=-1;private long rebuiltAt;
    private final Runnable backdropLater=()->{LibraryCatalogue.Card c=cat==null?null:findCard(wantedBack);if(c!=null)backdrop(c);};

    @Override public void onCreate(Bundle state){
        super.onCreate(state);autoFocusButtons=false;DlnaClient.lan=LocalDiscovery.lan(this);
        boolean kids=Profiles.kids(this);Intent in=getIntent();
        // Choosing folders is the glass sheet now; Kids never reach it.
        if(!kids&&(in.getBooleanExtra("setup",false)||in.getBooleanExtra("kidsSetup",false))){setup();finish();overridePendingTransition(0,0);return;}
        android.util.DisplayMetrics m=getResources().getDisplayMetrics();unit=Math.max(.5f,Math.min(m.widthPixels/1920f,m.heightPixels/1080f));
        android.content.SharedPreferences prefs=getSharedPreferences(HouseholdSettings.PREFS,0);
        calm=prefs.getBoolean("reduceMotion",false)||!android.animation.ValueAnimator.areAnimatorsEnabled();
        light=prefs.getBoolean("lightweight",false)||((android.app.ActivityManager)getSystemService(ACTIVITY_SERVICE)).isLowRamDevice();
        posters=Posters.get(this);   // whether there is a key is read off the main thread (onResume), never per focus move
        collector=LibraryCollector.get(this);
        LibraryCollector.Status was=collector.status();finishedPass=was.scanning()?was.pass-1:was.pass;
        frame();keyHint();opening();
        // Owner's Sony, build run 106: the screen "locked the TV" while the library was being checked. The folders (an
        // encrypted record) and the saved list are read on the worker; until then a skeleton row and Back are on screen,
        // so the remote always has somewhere to go.
        android.content.Context app=getApplicationContext();
        quick.execute(()->{LibraryFolders.Library l=LibraryFolders.library(app);handler.post(()->opened(l,kids,in));});
    }
    /** The folders have been read (on the worker): the not-set-up page, or the rows from the saved list. */
    private void opened(LibraryFolders.Library l,boolean kids,Intent in){
        if(isFinishing()||isDestroyed())return;
        lib=l;udn=lib.udn();keyHint();
        if(kids&&!lib.ready){message(KidsPolicy.ASK_ADULT,"An adult chooses the folders for Kids in the Adults profile.",null,null);return;}
        if(!lib.ready){message("Your Films & TV isn't set up yet.","Unified TV finds the media server on your home network. Choose the folders that hold your films and programmes.","Set up Your Films & TV",this::setup);return;}
        String search=in.getStringExtra("search");
        stack.push(new Place(Kind.ROWS,"",null,null));collector.listen(collectorChanged);
        // Home's row opens a programme straight at its seasons; Back then shows the rows.
        String showKey=in.getStringExtra("show");if(showKey!=null&&!showKey.isEmpty())stack.push(new Place(Kind.SHOW,"",null,showKey));
        if(search!=null&&!search.trim().isEmpty()){Place p=new Place(Kind.SEARCH,"Search",null,null);p.query=search.trim();stack.push(p);}
        load();readKey();
    }
    /** A brief skeleton while the saved list is read: a row of empty glass tiles and Back (focus is never lost). */
    private void opening(){
        area.removeAllViews();
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);row.setTag("skeleton");row.setPadding(px(8),px(14),0,px(20));
        for(int i=0;i<6;i++){View tile=new View(this);GradientDrawable g=new GradientDrawable();g.setColor(0x1FFFFFFF);g.setCornerRadius(px(16));tile.setBackground(g);
            tile.setFocusable(false);tile.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(tile,tileParams());}
        box.addView(row);
        Button back=pill("Back",this::finish);box.addView(back,new LinearLayout.LayoutParams(-2,-2));
        area.addView(box);back.requestFocus();
    }
    /** For tests: whether the skeleton is showing. */
    boolean skeleton(){return area!=null&&area.findViewWithTag("skeleton")!=null;}
    @Override protected void onRestart(){super.onRestart();if(cat!=null&&lib!=null&&lib.ready)again();}   // Continue Watching may have changed
    /** Back from "Wrong picture?" (a sidebar: this screen was only paused): the tiles and background ask for the chosen picture. */
    @Override protected void onResume(){super.onResume();
        if(fixing!=null&&cat!=null){fixing=null;handler.removeCallbacks(backdropLater);toBack(null,"");refreshPage();return;}
        // A key added (or changed) while this screen was away, perhaps by phone setup: every tile asks again. The key is in
        // the Keystore-backed Vault, so it is read on the worker, never on the main thread.
        if(posters==null||lib==null)return;
        readKey();
        // The job may have finished (or stopped) while this screen was away: its line is read again, never left as it was.
        collectorChanged();
    }
    private void readKey(){
        Posters p=posters;if(p==null)return;
        quick.execute(()->{boolean changed=p.refreshKey(),on=p.usable();handler.post(()->keyRead(changed,on));});
    }
    private void keyRead(boolean changed,boolean on){
        if(isFinishing()||isDestroyed())return;boolean first=!postersKnown;postersKnown=true;
        if(!changed&&!first&&on==postersOn)return;
        postersOn=on;keyHint();if(changed&&on)collector.start();   // a key added: the background job looks the posters up
        if(cat!=null&&(changed||!first)){handler.removeCallbacks(backdropLater);toBack(null,"");refreshPage();}
    }
    /** The one-line "add your TMDB key" hint: Adults only (Kids can't add one), and only while there is no key. */
    private void keyHint(){if(keyHint!=null)keyHint.setVisibility(postersKnown&&!postersOn&&lib!=null&&lib.ready&&!lib.kids?View.VISIBLE:View.GONE);}
    /** Settings > Library & Media > Film posters: the step that adds the key from a phone (Settings asks for the adult PIN). */
    private void addKey(){
        try{startActivity(new Intent(this,SettingsActivity.class).putExtra("category",SettingsActivity.LIBRARY).putExtra("task",SettingsActivity.PHONE_TMDB));overridePendingTransition(0,0);}
        catch(RuntimeException e){note("Unable to open Settings");}
    }
    /** For tests: whether the no-key hint is showing. */
    boolean keyHintShown(){return keyHint!=null&&keyHint.getVisibility()==View.VISIBLE;}
    /** The tile whose picture is being corrected, while "Wrong picture?" is open. */
    private String fixing;
    /** The focused view straight from the window's views (as SettingsActivity reads it), so a refresh keeps the same tile. */
    @Override public View getCurrentFocus(){View decor=getWindow().peekDecorView();return decor==null?null:decor.findFocus();}
    /** Back (or Home) leaves this screen only: the list and posters go on being made by the background job. */
    @Override protected void onDestroy(){generation++;if(collector!=null)collector.unlisten(collectorChanged);handler.removeCallbacksAndMessages(null);quick.close();super.onDestroy();}
    private void setup(){try{startActivity(new Intent(this,LibrarySetupActivity.class));overridePendingTransition(0,0);}catch(RuntimeException e){note("Unable to open Films & TV setup");}}
    private int px(float at1080){return Math.round(at1080*unit);}
    private TextView words(String s,float size,int colour,boolean bold,int lines){
        TextView t=new TextView(this);t.setText(s);t.setTextColor(colour);t.setTextSize(TypedValue.COMPLEX_UNIT_PX,size*unit);t.setMaxLines(lines);t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if(bold)t.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD));t.setFocusable(false);return t;
    }

    // --- the frame: background, hero text, top bar, page area
    private void frame(){
        FrameLayout root=new FrameLayout(this);root.setBackground(MaterialScene.backdrop(this));
        for(int i=0;i<2;i++){ImageView v=new ImageView(this);v.setScaleType(ImageView.ScaleType.CENTER_CROP);v.setAlpha(0f);v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);backs[i]=v;root.addView(v,new FrameLayout.LayoutParams(-1,-1));}
        // A scrim so the words stay readable over any picture: darker on the left and along the bottom.
        View scrim=new View(this);GradientDrawable left=new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,new int[]{0xE6060A12,0x99060A12,0x33060A12});
        scrim.setBackground(left);root.addView(scrim,new FrameLayout.LayoutParams(-1,-1));
        View foot=new View(this);foot.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x00060A12,0xCC060A12,0xF2060A12}));
        root.addView(foot,new FrameLayout.LayoutParams(-1,px(640),Gravity.BOTTOM));
        LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(px(96),px(48),px(64),0);
        LinearLayout top=new LinearLayout(this);top.setOrientation(LinearLayout.HORIZONTAL);top.setGravity(Gravity.CENTER_VERTICAL);
        bar=new LinearLayout(this);bar.setOrientation(LinearLayout.HORIZONTAL);top.addView(bar,new LinearLayout.LayoutParams(0,-2,1));
        statusSpin=new ProgressBar(this,null,android.R.attr.progressBarStyleSmall);statusSpin.setIndeterminate(true);statusSpin.setVisibility(View.GONE);statusSpin.setContentDescription("Loading");
        top.addView(statusSpin,new LinearLayout.LayoutParams(px(30),px(30)));
        status=words("",22,0xFFC3CEDD,false,2);status.setPadding(px(12),0,0,0);top.addView(status,new LinearLayout.LayoutParams(px(900),-2));
        content.addView(top,new LinearLayout.LayoutParams(-1,px(64)));
        LinearLayout hero=new LinearLayout(this);hero.setOrientation(LinearLayout.VERTICAL);hero.setPadding(0,px(18),0,px(12));
        heroTitle=words("Your Films & TV",48,0xFFF4F7FB,true,1);heroMeta=words("",24,0xFFC3CEDD,false,1);heroText=words("",22,0xFFDCE4EE,false,3);
        heroMeta.setPadding(0,px(6),0,px(8));hero.addView(heroTitle);hero.addView(heroMeta);hero.addView(heroText,new LinearLayout.LayoutParams(px(1000),-2));
        content.addView(hero,new LinearLayout.LayoutParams(-1,px(250)));
        // No key: one line that says why the tiles have no posters; OK on it opens Settings' Film posters step (phone setup).
        keyHint=pill(COVERS_HINT,this::addKey);keyHint.setTextSize(TypedValue.COMPLEX_UNIT_PX,22*unit);keyHint.setVisibility(View.GONE);
        LinearLayout.LayoutParams hl=new LinearLayout.LayoutParams(-2,-2);hl.bottomMargin=px(6);content.addView(keyHint,hl);
        area=new FrameLayout(this);content.addView(area,new LinearLayout.LayoutParams(-1,0,1));
        root.addView(content,new FrameLayout.LayoutParams(-1,-1));
        setContentView(root);column=null;
    }
    private Button pill(String label,Runnable action){
        Button b=new Button(this);b.setText(label);b.setAllCaps(false);b.setTextSize(TypedValue.COMPLEX_UNIT_PX,24*unit);b.setTextColor(SettingsGlass.textColours());
        b.setBackground(SettingsGlass.row(px(28),Math.max(2,px(3)),false,calm?0:120));b.setStateListAnimator(null);b.setPadding(px(28),px(8),px(28),px(8));b.setMinHeight(px(52));b.setMinimumHeight(px(52));
        b.setFocusableInTouchMode(true);b.setOnClickListener(v->action.run());b.setOnFocusChangeListener((v,f)->{if(f)hero(null);});return b;
    }
    private void topBar(){
        bar.removeAllViews();if(lib==null||!lib.ready)return;
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);lp.setMarginEnd(px(16));
        bar.addView(pill("Search",()->{Place p=new Place(Kind.SEARCH,"Search",null,null);rememberFocus();stack.push(p);show();}),lp);
        if(!lib.kids)bar.addView(pill("Your folders",()->EditLock.ask(this,this::setup)),new LinearLayout.LayoutParams(lp));
    }
    /** A page with a message and at most one action (not set up, Ask an adult, nothing found). */
    private void message(String title,String detail,String action,Runnable run){
        area.removeAllViews();heroTitle.setText("Your Films & TV");heroMeta.setText("");heroText.setText("");
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.addView(words(title,34,0xFFF4F7FB,true,3));TextView d=words(detail,24,0xFFC3CEDD,false,4);d.setPadding(0,px(10),0,px(24));box.addView(d,new LinearLayout.LayoutParams(px(1100),-2));
        Button first=null;
        if(action!=null){first=pill(action,run);box.addView(first,new LinearLayout.LayoutParams(-2,-2));}
        Button back=pill("Back",this::finish);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);lp.topMargin=px(12);box.addView(back,lp);
        area.addView(box);(first!=null?first:back).requestFocus();
    }
    private void setStatus(boolean spinning,String text){statusSpin.setVisibility(spinning?View.VISIBLE:View.GONE);status.setText(text==null?"":text);}

    // --- loading
    private void load(){
        int mine=++generation;
        // The newest list first (no network): the saved one, or what the background job has found so far.
        quick.execute(()->{
            android.content.Context app=getApplicationContext();
            LibraryIndex.Index index=LibraryIndex.latest(app,lib);
            LibraryCatalogue.Catalogue built=index.size()>0?build(index):null;
            boolean due=built==null||LibraryIndex.due(LibraryIndex.cached(app,lib),lib,System.currentTimeMillis());
            handler.post(()->{if(mine!=generation||isFinishing())return;
                if(built!=null){cat=built;topBar();show();}
                else{firstLoad=true;loading(collector.status().found);}
                if(due)collector.start();
                collectorChanged();
            });
        });
    }
    private LibraryCatalogue.Catalogue build(LibraryIndex.Index index){
        return LibraryCatalogue.build(index,lib,HouseholdSettings.scheme(getApplicationContext()),ResumeStore.load(getApplicationContext()),
            Favourites.load(getSharedPreferences(HouseholdSettings.PREFS,0)),System.currentTimeMillis());
    }
    /**
     * Only while nothing at all has been found yet (owner, November 2026: "it's counting", with nothing to look at): the
     * shape of the rows to come, as quiet glass tiles, with one calm line at the top ("Finding your films…") and Back in
     * focus. No full-page counter: the first titles found replace the tiles, and their covers follow as they arrive.
     */
    private void loading(int found){
        if(!firstLoad)return;
        if(area.findViewWithTag(FINDING)==null){area.removeAllViews();heroTitle.setText("Your Films & TV");heroMeta.setText("");heroText.setText("");
            LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setTag(FINDING);
            // The words and Back first, so they always fit; the tiles below may run off the foot of the screen.
            TextView once=words("Your titles appear here as they are found. "+LibraryCollector.BACKGROUND,22,0xFFC3CEDD,false,2);once.setPadding(px(6),0,0,px(10));box.addView(once);
            Button back=pill("Back",this::finish);box.addView(back,new LinearLayout.LayoutParams(-2,-2));
            for(String label:new String[]{"Recently added","Films"}){
                TextView l=words(label,28,0x99F4F7FB,true,1);l.setPadding(px(6),px(14),0,px(6));box.addView(l);
                LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);row.setPadding(px(8),px(8),0,px(8));
                for(int i=0;i<7;i++){View tile=new View(this);GradientDrawable g=new GradientDrawable();g.setColor(0x1AFFFFFF);g.setStroke(Math.max(1,px(1.5f)),0x24FFFFFF);g.setCornerRadius(px(14));tile.setBackground(g);
                    tile.setFocusable(false);tile.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(tile,tileParams());}
                box.addView(row);
            }
            area.addView(box);back.requestFocus();handler.post(()->{if(back.isAttachedToWindow()&&getCurrentFocus()==null)back.requestFocus();});}
        setStatus(true,finding(found));
    }
    /** The calm line while the first list is made: "Finding your films…", then "Finding your films… 312 so far". */
    static String finding(int found){return found<=0?"Finding your films…":"Finding your films… "+LibraryCollector.number(found)+" so far";}
    /** For tests: whether the first-look tiles (nothing found yet) are showing. */
    boolean finding(){return area!=null&&area.findViewWithTag(FINDING)!=null;}
    private static final String FINDING="finding";
    /**
     * The background job moved on: the count, the progress line, the titles found so far (at most every
     * {@link #REBUILD_MS}, the tile in focus kept) and, when the list is done, the final rows.
     */
    private void collectorChanged(){
        if(isFinishing()||isDestroyed()||lib==null||!lib.ready)return;
        LibraryCollector.Status s=collector.status();
        if(firstLoad){loading(s.found);if(s.stalled)setStatus(false,"");}   // stuck: the words go (LibraryCollector.stallMs)
        else setStatus(s.moving(),s.busy()?s.line():s.stale&&s.phase!=LibraryCollector.Phase.IDLE?"Showing your saved list. Some folders didn't answer.":"");
        long now=android.os.SystemClock.uptimeMillis();
        if(s.scanning()&&s.found>0&&s.found!=shownFound&&(cat==null||now-rebuiltAt>=REBUILD_MS)){shownFound=s.found;rebuiltAt=now;rebuild(false);}
        if(!s.scanning()&&s.pass>finishedPass){finishedPass=s.pass;finished(s);}
    }
    private void finished(LibraryCollector.Status s){
        if(s.phase==LibraryCollector.Phase.FAILED){
            if(cat==null){firstLoad=false;setStatus(false,"");
                message("Your films and TV aren't answering.",DlnaClient.Failure.plain(s.problem==0?DlnaClient.Failure.UNREACHABLE:s.problem),"Try again",()->{firstLoad=true;loading(0);collector.start();});}
            else setStatus(false,"Showing your saved list. The media server isn't answering.");
            return;
        }
        rebuild(true);
    }
    /** The newest list (found so far, or saved) as rows; {@code last}: the list is done, so even an empty one is shown. */
    private void rebuild(boolean last){
        int mine=generation;
        quick.execute(()->{LibraryIndex.Index index=LibraryIndex.latest(getApplicationContext(),lib);
            LibraryCatalogue.Catalogue built=index.size()>0||last?build(index):null;
            handler.post(()->{if(mine!=generation||isFinishing())return;
                // The count can be ahead of the list it describes (the job says how many it has found a moment before it
                // hands the titles over): look again shortly rather than wait for the next page from the media server.
                if(built==null){if(!last){shownFound=-1;handler.removeCallbacks(collectorChanged);handler.postDelayed(collectorChanged,RETRY_MS);}return;}
                LibraryCatalogue.Catalogue old=cat;cat=built;
                if(old==null||firstLoad){firstLoad=false;topBar();show();LibraryCollector.Status s=collector.status();setStatus(s.moving(),s.busy()?s.line():"");}
                else if(changed(old,built)&&page()!=Kind.SEARCH)refreshPage();   // never under someone typing a search
            });});
    }
    private static boolean changed(LibraryCatalogue.Catalogue a,LibraryCatalogue.Catalogue b){
        if(a.titles.size()!=b.titles.size()||a.rows.size()!=b.rows.size())return true;
        for(int i=0;i<a.titles.size();i++)if(!a.titles.get(i).stableId.equals(b.titles.get(i).stableId))return true;return false;
    }
    /** Continue Watching after the player, or a Favourite changed: same page, same tile in focus. */
    private void again(){
        int mine=generation;
        quick.execute(()->{LibraryCatalogue.Catalogue built=build(LibraryIndex.latest(getApplicationContext(),lib));
            handler.post(()->{if(mine!=generation||isFinishing()||built.isEmpty())return;cat=built;refreshPage();});});
    }
    private void refreshPage(){View f=getCurrentFocus();if(f instanceof PosterView&&((PosterView)f).card!=null&&!stack.isEmpty())stack.peek().focus=((PosterView)f).card.key();show();}
    private LibraryCatalogue.Card findCard(String key){
        if(cat==null||key==null||key.isEmpty())return null;
        for(LibraryCatalogue.Row r:cat.rows)for(LibraryCatalogue.Card c:r.all)if(c.key().equals(key))return c;
        return cat.find(key);
    }

    // --- pages
    private void show(){
        if(cat==null||stack.isEmpty())return;Place p=stack.peek();area.removeAllViews();
        switch(p.kind){
            case ROWS:rows(p);break;
            case GRID:{LibraryCatalogue.Row r=cat.row(p.rowId);if(r==null){stack.pop();show();return;}grid(p,r.label,r.all);break;}
            case SHOW:{LibraryCatalogue.Show s=cat.shows.get(p.showKey);if(s==null){stack.pop();show();return;}season(p,s);break;}
            case SEARCH:search(p);break;
        }
    }
    private void rows(Place p){
        if(cat.isEmpty()){message(lib.kids?"Nothing in the Kids folders yet.":"No videos found in your folders yet.",lib.kids?"Ask an adult to add some.":"Check that the folders you chose hold your films and programmes.",lib.kids?null:"Your folders",lib.kids?null:(Runnable)this::setup);return;}
        ScrollView sv=new ScrollView(this);sv.setFocusable(false);sv.setVerticalScrollBarEnabled(false);sv.setClipToPadding(false);
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);list.setPadding(0,0,0,px(80));sv.addView(list);
        PosterView again=null,first=null;List<List<PosterView>> lines=new ArrayList<>();
        for(LibraryCatalogue.Row r:cat.rows){
            List<LibraryCatalogue.Card> cards=new ArrayList<>(r.shown());List<PosterView> drawn=new ArrayList<>();lines.add(drawn);
            TextView label=words(r.label+(r.all.size()>3&&!r.id.equals("continue")?"  ·  "+r.all.size():""),28,0xFFF4F7FB,true,1);label.setPadding(px(6),px(14),0,px(6));list.addView(label);
            HorizontalScrollView hs=new HorizontalScrollView(this);hs.setHorizontalScrollBarEnabled(false);hs.setFocusable(false);hs.setClipToPadding(false);hs.setPadding(px(8),px(8),px(80),px(8));
            LinearLayout line=new LinearLayout(this);line.setOrientation(LinearLayout.HORIZONTAL);hs.addView(line);
            for(int i=0;i<cards.size();i++){PosterView v=tile(cards.get(i),cards,i);drawn.add(v);line.addView(v,tileParams());if(first==null)first=v;if(cards.get(i).key().equals(p.focus))again=v;}
            if(!r.id.equals("continue")&&r.all.size()>3){PosterView all=action("All "+r.label.toLowerCase(Locale.ROOT).replace("tv","TV"),r.all.size()==1?"1 title":r.all.size()+" titles",()->{rememberFocus();stack.push(new Place(Kind.GRID,r.label,r.id,null));show();});line.addView(all,tileParams());}
            list.addView(hs);
        }
        area.addView(sv);
        PosterView target=again!=null?again:first;p.focus="";if(target!=null){PosterView t=target;t.requestFocus();handler.post(t::requestFocus);}
        askInOrder(lines,target);
    }
    private LinearLayout.LayoutParams tileParams(){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(px(208),px(312));lp.setMarginEnd(px(20));return lp;}
    private void grid(Place p,String title,List<LibraryCatalogue.Card> all){
        heading(title,all.size()==1?"1 title, A to Z":all.size()+" titles, A to Z");
        List<LibraryCatalogue.Card> sorted=new ArrayList<>(all);if(!"continue".equals(p.rowId))sorted.sort(LibraryCatalogue.A_TO_Z);
        cards(p,sorted,null);
    }
    private void season(Place p,LibraryCatalogue.Show s){
        heading(s.name,(s.year.isEmpty()?"":s.year+"  ·  ")+(s.episodes.size()==1?"1 episode":s.episodes.size()+" episodes"));
        ScrollView sv=new ScrollView(this);sv.setFocusable(false);sv.setVerticalScrollBarEnabled(false);LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);list.setPadding(0,0,0,px(80));sv.addView(list);
        PosterView again=null,first=null;List<List<PosterView>> lines=new ArrayList<>();
        for(int season:s.seasons()){
            List<LibraryCatalogue.Card> cards=new ArrayList<>();for(LibraryCatalogue.Title t:s.episodes)if(t.season==season)cards.add(new LibraryCatalogue.Card(t));
            List<PosterView> drawn=new ArrayList<>();lines.add(drawn);
            list.addView(words(season<0?"Episodes":season==0?"Specials":"Season "+season,28,0xFFF4F7FB,true,1));
            HorizontalScrollView hs=new HorizontalScrollView(this);hs.setHorizontalScrollBarEnabled(false);hs.setFocusable(false);hs.setClipToPadding(false);hs.setPadding(px(8),px(8),px(80),px(8));
            LinearLayout line=new LinearLayout(this);hs.addView(line);
            for(int i=0;i<cards.size();i++){PosterView v=tile(cards.get(i),cards,i);drawn.add(v);line.addView(v,tileParams());if(first==null)first=v;if(cards.get(i).key().equals(p.focus))again=v;}
            list.addView(hs);
        }
        area.addView(sv);PosterView target=again!=null?again:first;p.focus="";if(target!=null){PosterView t=target;t.requestFocus();handler.post(t::requestFocus);}
        askInOrder(lines,target);
    }
    private void search(Place p){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        EditText field=new EditText(this);field.setSingleLine(true);field.setText(p.query);field.setHint("Type a title, or speak into your remote");field.setTextColor(0xFFF4F7FB);field.setHintTextColor(0xFF93A5BC);
        field.setTextSize(TypedValue.COMPLEX_UNIT_PX,30*unit);field.setImeOptions(EditorInfo.IME_ACTION_SEARCH);field.setContentDescription("Search your films and TV");field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        GradientDrawable bg=new GradientDrawable();bg.setColor(0x33FFFFFF);bg.setCornerRadius(px(14));bg.setStroke(Math.max(1,px(2)),0x80FFFFFF);field.setBackground(bg);field.setPadding(px(24),px(14),px(24),px(14));
        LinearLayout.LayoutParams fl=new LinearLayout.LayoutParams(px(1100),-2);fl.bottomMargin=px(16);box.addView(field,fl);
        FrameLayout results=new FrameLayout(this);box.addView(results,new LinearLayout.LayoutParams(-1,0,1));
        area.addView(box);heading("Search","Your films and programmes, on this TV");
        int[] ticket={0};
        Runnable run=()->{int mine=++ticket[0];String q=p.query;
            if(q.trim().isEmpty()){results.removeAllViews();TextView t=words("Search your films and programmes by name.",24,0xFFC3CEDD,false,2);results.addView(t);return;}
            LibraryCatalogue.Catalogue c=cat;
            quick.execute(()->{List<LibraryCatalogue.Card> hits=LibraryCatalogue.search(c,q);
                handler.post(()->{if(mine!=ticket[0]||isFinishing()||stack.peek()!=p)return;results.removeAllViews();
                    if(hits.isEmpty()){results.addView(words("Nothing called “"+q.trim()+"” in your library.",24,0xFFC3CEDD,false,2));return;}
                    LinearLayout holder=new LinearLayout(this);holder.setOrientation(LinearLayout.VERTICAL);results.addView(holder);
                    cardsInto(holder,p,hits,(hits.size()==1?"1 result":hits.size()+" results"));});});
        };
        field.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int b,int c){}public void onTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable e){p.query=e.toString();handler.removeCallbacks(run);handler.postDelayed(run,250);}});
        field.setOnEditorActionListener((v,action,ev)->{handler.removeCallbacks(run);run.run();View f=results.findFocus();if(f==null){View first=firstPoster(results);if(first!=null)first.requestFocus();}return true;});
        run.run();
        if(p.focus.isEmpty())field.requestFocus();
    }
    private static View firstPoster(View v){if(v instanceof PosterView)return v;if(v instanceof ViewGroup)for(int i=0;i<((ViewGroup)v).getChildCount();i++){View f=firstPoster(((ViewGroup)v).getChildAt(i));if(f!=null)return f;}return null;}
    private void heading(String title,String meta){heroTitle.setText(title);heroMeta.setText(meta);heroText.setText("");}
    /** A grid of tiles, a chunk at a time ("More" adds the next): bounded views however large the library. */
    private void cards(Place p,List<LibraryCatalogue.Card> all,String caption){
        FrameLayout holder=new FrameLayout(this);area.addView(holder);LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);holder.addView(box);
        cardsInto(box,p,all,caption);
    }
    private void cardsInto(LinearLayout box,Place p,List<LibraryCatalogue.Card> all,String caption){
        box.removeAllViews();
        if(caption!=null){TextView c=words(caption,24,0xFFC3CEDD,false,1);c.setPadding(px(6),0,0,px(6));box.addView(c);}
        ScrollView sv=new ScrollView(this);sv.setFocusable(false);sv.setVerticalScrollBarEnabled(false);sv.setClipToPadding(false);
        LinearLayout grid=new LinearLayout(this);grid.setOrientation(LinearLayout.VERTICAL);grid.setPadding(px(8),px(8),0,px(80));sv.addView(grid);box.addView(sv,new LinearLayout.LayoutParams(-1,-1));
        int columns=Math.max(3,(getResources().getDisplayMetrics().widthPixels-px(160))/(px(208)+px(20)));
        int shown=Math.min(all.size(),Math.max(GRID_CHUNK,p.shown));List<LibraryCatalogue.Card> visible=all.subList(0,shown);
        PosterView again=null,first=null;LinearLayout line=null;List<PosterView> drawn=new ArrayList<>();
        for(int i=0;i<visible.size();i++){
            if(i%columns==0){line=new LinearLayout(this);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);lp.bottomMargin=px(20);grid.addView(line,lp);}
            PosterView v=tile(visible.get(i),visible,i);drawn.add(v);line.addView(v,tileParams());if(first==null)first=v;if(visible.get(i).key().equals(p.focus))again=v;
        }
        if(shown<all.size()){
            if(line==null||line.getChildCount()>=columns){line=new LinearLayout(this);grid.addView(line);}
            int more=Math.min(GRID_CHUNK,all.size()-shown);
            PosterView m=action("Show more",more+" more",()->{p.shown=shown+GRID_CHUNK;p.focus=visible.get(visible.size()-1).key();cardsInto(box,p,all,caption);});line.addView(m,tileParams());
        }
        PosterView target=again!=null?again:(p.kind==Kind.SEARCH?null:first);p.focus="";
        if(target!=null){PosterView t=target;t.requestFocus();handler.post(t::requestFocus);}
        askInOrder(Collections.singletonList(drawn),target);
    }

    // --- tiles
    /**
     * Where a tile in focus sends its neighbours in the picture queue, nearest first: itself, the next two to the right
     * (where the remote usually goes), the one to its left, then further out. Each is put at the front in turn, so this
     * list is walked backwards and the tile in focus ends up first.
     */
    private static final int[] NEAREST={0,1,2,-1,3,4,-2};
    /** The tile's picture now if it is in memory; otherwise it is asked for (at the back of the queue, or at the front). */
    private void ask(PosterView v,boolean urgent){
        LibraryCatalogue.Card card=v.card;if(card==null||v.hasArt())return;
        Bitmap b=posters.cachedPoster(card);if(b!=null){v.art(b);return;}
        posters.poster(card,udn,urgent,bmp->{if(v.card==card&&bmp!=null&&!v.hasArt())v.art(bmp);});
    }
    /**
     * After a page is drawn (owner, November 2026: "zero cover art" while the library filled): every tile's picture is
     * asked for in the order the household will see them. The row in focus first, from the tile in focus rightwards and
     * then back to its left, then the rows below it, then those above, nearest first. The tile in focus and its neighbours
     * have already gone to the front of the queue (its focus listener).
     */
    static <T> List<T> seeingOrder(List<List<T>> lines,T focused){
        int row=-1,col=0;
        for(int r=0;r<lines.size()&&row<0;r++){int i=lines.get(r).indexOf(focused);if(i>=0){row=r;col=i;}}
        List<T> out=new ArrayList<>();
        if(row>=0){List<T> l=lines.get(row);out.addAll(l.subList(col,l.size()));for(int i=col-1;i>=0;i--)out.add(l.get(i));}
        for(int r=row+1;r<lines.size();r++)out.addAll(lines.get(r));
        for(int r=row-1;r>=0;r--)out.addAll(lines.get(r));
        return out;
    }
    private void askInOrder(List<List<PosterView>> lines,PosterView focused){for(PosterView v:seeingOrder(lines,focused))ask(v,false);}
    private PosterView tile(LibraryCatalogue.Card card,List<LibraryCatalogue.Card> neighbours,int at){
        PosterView v=new PosterView(this,unit,calm);v.show(card);
        Bitmap b=posters.cachedPoster(card);if(b!=null)v.art(b);   // otherwise asked for once the page is drawn (askInOrder)
        v.setOnClickListener(x->open(card));
        v.setOnLongClickListener(x->{actions(card);return true;});   // hold OK
        v.setOnFocusChangeListener((x,focused)->{if(!focused)return;hero(card);
            // The tile in focus and its neighbours jump the picture queue, the tile in focus first (NEAREST).
            for(int k=NEAREST.length-1;k>=0;k--){int d=NEAREST[k],i=at+d;if(i<0||i>=neighbours.size())continue;LibraryCatalogue.Card n=neighbours.get(i);
                if(d==0)ask(v,true);else if(posters.cachedPoster(n)==null)posters.poster(n,udn,true,null);}});
        return v;
    }
    private PosterView action(String title,String detail,Runnable run){
        PosterView v=new PosterView(this,unit,calm);v.showAction(title,detail);v.setOnClickListener(x->run.run());
        v.setOnFocusChangeListener((x,f)->{if(f){heroTitle.setText(title);heroMeta.setText(detail);heroText.setText("");focusKey="";wantedBack="";handler.removeCallbacks(backdropLater);toBack(null,"");}});return v;
    }
    /**
     * The highlighted title's words at once; its own background at once when it is in memory, otherwise asked for after
     * SPEC 7.4's 135 ms settle (owner, build run 99: cheap on focus, fast scrolling doesn't thrash). The picture arrives
     * asynchronously and crossfades in 280 ms; only the newest request is kept (Posters.latestBackdrop). The TMDB backdrop,
     * or the title's poster softened; never another title's picture.
     */
    private void hero(LibraryCatalogue.Card c){
        if(c==null){focusKey="";return;}
        focusKey=c.key();heroTitle.setText(c.name());
        List<String> meta=new ArrayList<>();if(!c.year().isEmpty())meta.add(c.year());
        if(c.show!=null)meta.add(c.show.episodes.size()==1?"1 episode":c.show.episodes.size()+" episodes");else if(!c.detail().isEmpty())meta.add(c.detail());else meta.add("Film");
        if(c.kids()&&!lib.kids)meta.add("Kids");
        if(c.resume>0)meta.add("Resume from "+PlaybackPolicy.clock(c.resume)+" (on this TV)");
        heroMeta.setText(String.join("  ·  ",meta));
        String[] details=posters.details(c,udn);String overview=details==null?"":details[0];
        heroText.setText(overview);
        wantedBack=c.key();handler.removeCallbacks(backdropLater);
        Bitmap b=posters.cachedBackdrop(c,light);
        if(b!=null){toBack(b,c.key());return;}
        // Not ready: fade to the calm neutral scene at once (no stale picture), then ask for the title's own once focus has
        // settled (SPEC 7.4, 135 ms), so a run of fast presses decodes one background, not one per tile passed.
        if(!shownBack.isEmpty())toBack(null,"");
        handler.postDelayed(backdropLater,BACKDROP_SETTLE_MS);
    }
    private void backdrop(LibraryCatalogue.Card c){
        String key=c.key();
        posters.latestBackdrop(c,udn,light,bmp->{if(bmp!=null&&key.equals(wantedBack)&&key.equals(focusKey)){toBack(bmp,key);
            String[] details=posters.details(c,udn);if(details!=null&&!details[0].isEmpty()&&key.equals(focusKey))heroText.setText(details[0]);}});
    }
    /** Crossfades to a picture (null: the neutral scene). Reduce motion: no fade. */
    private void toBack(Bitmap b,String key){
        if(key.equals(shownBack)&&(b!=null||shownBack.isEmpty()))return;shownBack=key;
        ImageView from=backs[front],to=backs[1-front];front=1-front;
        to.animate().cancel();from.animate().cancel();to.setImageBitmap(b);
        if(calm||light){to.setAlpha(b==null?0f:1f);from.setAlpha(0f);if(b==null)to.setImageDrawable(null);from.setImageDrawable(null);return;}
        to.setAlpha(0f);if(b!=null)to.animate().alpha(1f).setDuration(280).start();
        from.animate().alpha(0f).setDuration(280).withEndAction(()->{if(backs[front]!=from)from.setImageDrawable(null);}).start();
    }
    private void open(LibraryCatalogue.Card c){
        rememberFocus();
        if(c.show!=null){stack.push(new Place(Kind.SHOW,c.show.name,null,c.show.key));show();return;}
        LibraryCatalogue.Title t=c.title;
        Intent play=PlaybackPrefs.player(this,t);   // with the following episodes, for SET-033's autoplay
        try{startActivity(play);}catch(RuntimeException e){note("Unable to play this title");}
    }
    /**
     * Hold OK on a tile (SET-032, SET-034): Favourites for this profile, kept by the title's server id; and, for Adults, the
     * "Wrong picture?" sidebar to choose the right poster or none. Kids can keep favourites but never change pictures.
     */
    private void actions(LibraryCatalogue.Card c){
        android.content.SharedPreferences prefs=getSharedPreferences(HouseholdSettings.PREFS,0);
        boolean favourite=Favourites.has(prefs,c.key());List<String> items=new ArrayList<>();items.add(Favourites.action(favourite));
        if(!lib.kids)items.add(PictureFixActivity.ACTION);items.add("Cancel");
        new android.app.AlertDialog.Builder(this).setTitle(c.name()+(c.year().isEmpty()?"":" ("+c.year()+")")).setItems(items.toArray(new String[0]),(d,n)->{
            String pick=items.get(n);
            if(pick.equals(PictureFixActivity.ACTION)){fixing=c.key();try{startActivity(PictureFixActivity.intent(this,c,udn));overridePendingTransition(0,0);}catch(RuntimeException e){fixing=null;note("Unable to open Wrong picture?");}}
            else if(!pick.equals("Cancel")){rememberFocus();boolean now=Favourites.toggle(prefs,c.key());note(now?"Added to Favourites":"Removed from Favourites");again();}
        }).show();
    }
    private void rememberFocus(){View f=getCurrentFocus();if(f instanceof PosterView&&((PosterView)f).card!=null&&!stack.isEmpty())stack.peek().focus=((PosterView)f).card.key();}
    @Override public void onBackPressed(){
        if(stack.size()>1){stack.pop();show();return;}
        super.onBackPressed();
    }
    /** For tests: the page now showing, and the catalogue. */
    Kind page(){return stack.isEmpty()?null:stack.peek().kind;}
    LibraryCatalogue.Catalogue catalogue(){return cat;}
}
