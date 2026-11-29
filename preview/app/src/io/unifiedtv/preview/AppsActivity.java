package io.unifiedtv.preview;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.*;
import android.os.*;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import android.graphics.drawable.Drawable;
import java.util.*;

/**
 * P05-03: every installed app, in a compact grid of one tile per app (its banner, or its icon and name in one card:
 * appTile()). Hold OK for Open, Add to / Remove from Home and App information.
 * Unified TV's own entries come first (Library, and Live TV, Xbox or TV Plus where the room has them), so a removed one
 * can always be put back. In Kids only the apps an adult approved are listed; opening is still checked by Launch, because
 * a hidden tile is not a lock.
 *
 * Dock size (v3.4.6 UX-DOCK-08, SET-BUILD-04): "On Home" means on this profile's visible dock (DockCapacity, 6 or 8
 * places). Adding to a full dock never overwrites a tile by itself: the household picks the tile to replace (it stays
 * installed and here in Apps), or keeps the app in Apps.
 *
 * OD-19 (owner, 25 October 2026): the grid is content and fills the screen, but managing an app or the dock (Hold OK:
 * Open, Add to / Remove from Home, App information; and choosing the tile to replace) happens in the module 13 glass
 * sidebar from the right, over the grid, which stays still and can't take focus until the sidebar closes (Back).
 */
public final class AppsActivity extends Screen {
    private SharedPreferences prefs;private String room;
    @Override public void onCreate(Bundle b){super.onCreate(b);prefs=getSharedPreferences("unified-tv-preview",0);room=HouseholdSettings.room(prefs);
        // Efficiency pass (2 GB TVs): the apps are read once, off the main thread, and drawn when they arrive. With the
        // shared snapshot already fresh (Home has just read it) the grid draws at once, with no "Looking" step.
        LaunchableApps.Snapshot warm=LaunchableApps.kept(this);
        if(warm!=null){read(warm);show(null);}else{show(null);load(null);}
    }
    /** Back from App information, a store or Settings: an app may have gone or arrived, so the list is read again. */
    @Override protected void onRestart(){super.onRestart();if(side==null)reloadIfChanged(null);}
    /** Reads the apps again (off the main thread) only when the shared list changed since this grid was drawn. */
    private void reloadIfChanged(String back){LaunchableApps.Snapshot now=LaunchableApps.kept(this);if(now==null||now!=drawn)load(back);}
    @Override protected void onDestroy(){gone=true;own.shutdownNow();main.removeCallbacksAndMessages(null);super.onDestroy();}
    private List<String> dock(){return HouseholdSettings.dock(this,room);}
    private int capacity(){return DockCapacity.get(prefs,Profiles.current(prefs));}
    /** The tiles this profile's Home shows. */
    private List<String> onHome(){return DockPolicy.visible(dock(),capacity());}

    // --- Reading the apps (once, on the worker) and their art (at the tile's size, on the worker)
    /** For tests: run the worker's jobs here instead (null: Apps' own background thread). */
    static java.util.concurrent.Executor testWorker;
    private final java.util.concurrent.ExecutorService own=java.util.concurrent.Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private volatile boolean gone;
    private void work(Runnable job){try{(testWorker!=null?testWorker:own).execute(job);}catch(java.util.concurrent.RejectedExecutionException ignored){}}
    /** One app as Apps lists it. */
    private static final class Entry{final String pkg,label;final ResolveInfo info;Entry(String pkg,String label,ResolveInfo info){this.pkg=pkg;this.label=label;this.info=info;}}
    /** The installed apps by name (null until read) and Kids' Live TV app ("" when none). */
    private List<Entry> apps;private String livePkg="";
    /** The shared list this grid was drawn from. */
    private LaunchableApps.Snapshot drawn;
    /** What each tile shows now, by Unified TV id or package, so an edit changes only the tiles it affects. */
    private static final class Shown{final String label;final boolean shortcut;final TextView name;final View tile;final ImageView art;boolean onHome;
        Shown(String label,boolean shortcut,TextView name,View tile,ImageView art,boolean onHome){this.label=label;this.shortcut=shortcut;this.name=name;this.tile=tile;this.art=art;this.onHome=onHome;}}
    private final Map<String,Shown> tiles=new LinkedHashMap<>();
    private View first;
    private void load(String back){
        android.content.Context app=getApplicationContext();boolean kids=Profiles.kids(prefs);
        work(()->{
            LaunchableApps.Snapshot s=LaunchableApps.get(app);
            List<Entry> list=entries(s,app.getPackageName());String live=kids?live(app):"";
            main.post(()->{if(gone)return;drawn=s;apps=list;livePkg=live;show(back);});
        });
    }
    private void read(LaunchableApps.Snapshot s){drawn=s;apps=entries(s,getPackageName());livePkg=Profiles.kids(prefs)?live(this):"";}
    private static String live(android.content.Context c){try{return LiveTvProtection.livePackage(c);}catch(RuntimeException e){return "";}}
    /** Every app but Unified TV, by its shown name (DockLabels), each package once: as Apps always listed them. */
    private static List<Entry> entries(LaunchableApps.Snapshot s,String self){
        Map<String,LaunchableApps.App> byName=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for(LaunchableApps.App a:s.all){if(a.pkg.equals(self))continue;String key=DockLabels.shown(a.pkg,a.label)+"\u0000"+a.pkg;if(!byName.containsKey(key))byName.put(key,a);}
        List<Entry> out=new ArrayList<>();Set<String> seen=new HashSet<>();
        for(Map.Entry<String,LaunchableApps.App> e:byName.entrySet()){String pkg=e.getValue().pkg;if(!seen.add(pkg))continue;out.add(new Entry(pkg,e.getKey().substring(0,e.getKey().indexOf('\u0000')),e.getValue().info));}
        return out;
    }
    /** Each tile's banner (else its icon), drawn once at the tile's size on the worker, in grid order. */
    private void loadArt(List<Entry> wanted){
        if(wanted.isEmpty())return;
        PackageManager pm=getApplicationContext().getPackageManager();android.content.res.Resources res=getResources();int bannerH=dp(72),iconH=dp(56);
        work(()->{
            for(Entry e:wanted){if(gone)return;
                Drawable banner=null,icon=null;
                try{banner=e.info.activityInfo.loadBanner(pm);}catch(RuntimeException ignored){}
                if(banner==null)try{icon=pm.getApplicationIcon(e.pkg);}catch(Exception ignored){}
                Drawable small=null;try{small=banner!=null?atSize(res,banner,bannerH*4,bannerH):icon!=null?atSize(res,icon,iconH,iconH):null;}catch(RuntimeException ignored){}
                Drawable shown=small;boolean isBanner=banner!=null&&small!=null;
                main.post(()->{if(!gone)art(e.pkg,shown,isBanner);});
            }
        });
    }
    /** A drawable drawn once into a bitmap that fits {@code maxW} by {@code h}, keeping its shape. */
    static Drawable atSize(android.content.res.Resources res,Drawable d,int maxW,int h){
        int iw=d.getIntrinsicWidth(),ih=d.getIntrinsicHeight(),w,hh;
        if(iw>0&&ih>0){float s=Math.min(maxW/(float)iw,h/(float)ih);w=Math.max(1,Math.round(iw*s));hh=Math.max(1,Math.round(ih*s));}
        else{w=maxW==h?h:Math.min(maxW,Math.round(h*16f/9));hh=h;}
        android.graphics.Bitmap bm=android.graphics.Bitmap.createBitmap(w,hh,android.graphics.Bitmap.Config.ARGB_8888);
        d.setBounds(0,0,w,hh);d.draw(new android.graphics.Canvas(bm));
        android.graphics.drawable.BitmapDrawable out=new android.graphics.drawable.BitmapDrawable(res,bm);out.setBounds(0,0,w,hh);return out;
    }
    /** The art arrived: a banner fills the art band; an icon sits centred in it (the same 72 dp, so nothing moves). */
    private void art(String pkg,Drawable d,boolean banner){
        Shown s=tiles.get(pkg);if(s==null||s.art==null)return;
        if(!banner){LinearLayout.LayoutParams ip=new LinearLayout.LayoutParams(dp(56),dp(56));ip.topMargin=dp(8);ip.bottomMargin=dp(8);s.art.setLayoutParams(ip);}
        s.art.setImageDrawable(d);
    }

    private void show(String focus){
        boolean kids=Profiles.kids(prefs);java.util.Set<String> approved=KidsPolicy.apps(prefs.getString(KidsPolicy.APPS_PREF,""));
        page("Apps");text(kids?"Apps an adult has allowed for Kids. Ask an adult to add more.":"Hold OK on an app to add it to Home or remove it.",17);
        tiles.clear();first=null;
        if(apps==null){text(AppPickerActivity.LOOKING,20);button("Back to Home",this::finish);stage();return;}
        List<String> home=onHome();LinearLayout row=null;int n=0;View target=null;
        // Unified TV's own shortcuts (no app of their own) come first, so a removed one can always be put back.
        List<String> own=DockPolicy.shortcuts(room);
        for(String id:own){String label=SHORTCUTS.getOrDefault(id,id);
            if(kids&&!id.equals(DockPolicy.LIBRARY)&&!(id.equals("live")?approved.contains(livePkg):approved.contains(id)))continue;
            if(n++%5==0){row=new LinearLayout(this);column.addView(row);}
            boolean onHome=home.contains(id);Button open=styled(label+(onHome?"  ·  On Home":""),()->shortcut(id));open.setTextSize(16);open.setOnLongClickListener(v->{menu(id,label);return true;});
            open.setContentDescription(label+(onHome?", on Home":"")+". Hold OK for options.");row.addView(open,new LinearLayout.LayoutParams(0,-2,1));if(id.equals(focus)||(target==null&&n==1))target=open;
            tiles.put(id,new Shown(label,true,open,open,null,onHome));if(first==null)first=open;}
        List<Entry> wanted=new ArrayList<>();
        for(Entry e:apps){String pkg=e.pkg;if(kids&&!approved.contains(pkg))continue;String label=e.label;
            if(n++%5==0){row=new LinearLayout(this);column.addView(row);}
            boolean onHome=home.contains(DockPolicy.canonical(pkg));
            View tile=appTile(pkg,label,onHome);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-1,1);lp.setMargins(dp(6),dp(6),dp(6),dp(6));
            row.addView(tile,lp);if(pkg.equals(focus))target=tile;else if(target==null&&n==1)target=tile;
            if(first==null)first=tile;wanted.add(e);
        }
        if(apps.isEmpty())text("No apps found.",20);
        button("Back to Home",this::finish);if(target!=null)target.requestFocus();
        stage();loadArt(wanted);
    }
    /** After an edit: only the tiles whose "On Home" changed are redrawn (no new read of the TV, no new art). */
    private void refreshHome(){
        List<String> home=onHome();
        for(Map.Entry<String,Shown> e:tiles.entrySet()){Shown s=e.getValue();boolean now=home.contains(s.shortcut?e.getKey():DockPolicy.canonical(e.getKey()));
            if(now==s.onHome)continue;s.onHome=now;
            String words=s.label+(now?"  ·  On Home":"");s.name.setText(words);s.tile.setContentDescription(s.label+(now?", on Home":"")+". Hold OK for options.");}
    }
    /**
     * One app, one tile (owner's Sony: an icon floating above a separate name button read as two unrelated things): its
     * own Android TV banner (16:9) if it has one, else its icon centred, on one dark glass card with its name below inside
     * the same card (two lines at most, then an ellipsis). The whole tile takes focus: it lifts a little and brightens.
     * OK opens the app; Hold OK opens the management sidebar. The art band is kept empty until the art is drawn (loadArt).
     */
    View appTile(String pkg,String label,boolean onHome){
        LinearLayout tile=new LinearLayout(this);tile.setOrientation(LinearLayout.VERTICAL);tile.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        tile.setPadding(dp(10),dp(10),dp(10),dp(8));tile.setFocusable(true);tile.setFocusableInTouchMode(true);tile.setClickable(true);tile.setLongClickable(true);
        android.graphics.drawable.StateListDrawable bg=new android.graphics.drawable.StateListDrawable();
        android.graphics.drawable.GradientDrawable lit=new android.graphics.drawable.GradientDrawable();lit.setColor(0x4DFFFFFF);lit.setCornerRadius(dp(14));lit.setStroke(dp(3),prefs.getBoolean("highContrast",false)?0xFFFFFFFF:0xD9F4F1F2);
        android.graphics.drawable.GradientDrawable rest=new android.graphics.drawable.GradientDrawable();rest.setColor(0xCC1B2333);rest.setCornerRadius(dp(14));rest.setStroke(Math.max(1,dp(1)),0x40FFFFFF);
        bg.addState(new int[]{android.R.attr.state_focused},lit);bg.addState(new int[]{android.R.attr.state_pressed},lit);bg.addState(new int[]{},rest);tile.setBackground(bg);
        ImageView art=new ImageView(this);art.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);art.setScaleType(ImageView.ScaleType.FIT_CENTER);art.setDuplicateParentStateEnabled(true);
        tile.addView(art,new LinearLayout.LayoutParams(-1,dp(72)));
        TextView name=new TextView(this);name.setText(label+(onHome?"  ·  On Home":""));name.setTextColor(0xFFFAFAFC);name.setTextSize(15);name.setGravity(android.view.Gravity.CENTER);
        name.setMaxLines(2);name.setEllipsize(android.text.TextUtils.TruncateAt.END);name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);name.setDuplicateParentStateEnabled(true);
        LinearLayout.LayoutParams np=new LinearLayout.LayoutParams(-1,-2);np.topMargin=dp(6);tile.addView(name,np);
        tile.setContentDescription(label+(onHome?", on Home":"")+". Hold OK for options.");
        tile.setOnClickListener(v->launch(pkg,label));tile.setOnLongClickListener(v->{menu(pkg,label);return true;});
        tile.setOnFocusChangeListener((v,f)->{float to=f?1.06f:1f;if(calm()){v.setScaleX(to);v.setScaleY(to);}else v.animate().scaleX(to).scaleY(to).setDuration(SettingsOverlay.FOCUS_MS).start();});
        tiles.put(pkg,new Shown(label,false,name,tile,art,onHome));
        return tile;
    }
    // --- The management sidebar (OD-19)
    private FrameLayout stage;private View grid,side;private LinearLayout rows;private String sideFor;
    /** Puts the grid on a stage, so the sidebar can come in over it. */
    private void stage(){
        ViewGroup content=findViewById(android.R.id.content);grid=(View)column.getParent();content.removeView(grid);
        stage=new FrameLayout(this);stage.addView(grid,new FrameLayout.LayoutParams(-1,-1));setContentView(stage);side=null;sideFor=null;
    }
    private float unit(){android.util.DisplayMetrics m=getResources().getDisplayMetrics();return Math.max(.5f,Math.min(m.widthPixels/1920f,m.heightPixels/1080f));}
    private int px(float at1080){return Math.round(at1080*unit());}
    private boolean calm(){return prefs.getBoolean("reduceMotion",false)||!AmbientLayer.tvAnimations();}
    /** Opens (or refills) the sidebar for this app: its name, then one row per action. */
    private void sidebar(String title,String sub){
        if(side==null){
            int screen=getResources().getDisplayMetrics().widthPixels;float dp=screen/getResources().getDisplayMetrics().density;
            // Nearly solid here: behind it is the busy grid, not Home's quiet light, so the actions stay easy to read.
            FrameLayout sheet=new FrameLayout(this);View glass=new View(this);glass.setBackground(new SettingsGlass.Sheet(px(28),px(24),true));glass.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);sheet.addView(glass,new FrameLayout.LayoutParams(-1,-1));
            ScrollView scroll=new ScrollView(this);scroll.setFocusable(false);rows=new LinearLayout(this);rows.setOrientation(LinearLayout.VERTICAL);rows.setPadding(px(84),px(44),px(56),px(24));scroll.addView(rows);
            sheet.addView(scroll,new FrameLayout.LayoutParams(-1,-1));
            stage.addView(sheet,new FrameLayout.LayoutParams(Math.round(SettingsOverlay.fraction(false,dp)*screen+px(28)),-1,android.view.Gravity.END));side=sheet;
            if(calm()){sheet.setAlpha(0);sheet.animate().alpha(1).setDuration(SettingsOverlay.CROSSFADE_MS).start();}
            else{sheet.setTranslationX(screen);sheet.animate().translationX(0).setDuration(SettingsOverlay.OPEN_MS).setInterpolator(new android.view.animation.DecelerateInterpolator(2f)).start();}
        }
        ((ViewGroup)grid).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);grid.setAlpha(.45f);rows.removeAllViews();
        TextView t=new TextView(this);t.setText(title);t.setTextColor(SettingsGlass.TEXT);t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,px(36));t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);rows.addView(t);
        if(sub!=null){TextView u=new TextView(this);u.setText(sub);u.setTextColor(SettingsGlass.SECONDARY);u.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,px(21));u.setPadding(0,px(6),0,px(10));rows.addView(u);}
    }
    private Button row(String words,Runnable action){
        Button b=new Button(this);b.setText(words);b.setAllCaps(false);b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,px(24));b.setTextColor(SettingsGlass.textColours());
        b.setBackground(SettingsGlass.row(px(20),Math.max(2,px(2)),prefs.getBoolean("highContrast",false),calm()?0:SettingsOverlay.FOCUS_MS));b.setStateListAnimator(null);
        b.setGravity(android.view.Gravity.CENTER_VERTICAL|android.view.Gravity.START);b.setPadding(px(24),px(12),px(24),px(12));b.setMinHeight(px(64));b.setMinimumHeight(px(64));
        b.setOnClickListener(v->action.run());LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=px(10);rows.addView(b,lp);
        if(rows.findFocus()==null)b.requestFocus();return b;
    }
    /** Closes the sidebar; focus goes back to the app it was opened for. */
    private void closeSide(){
        if(side==null)return;stage.removeView(side);side=null;grid.setAlpha(1f);((ViewGroup)grid).setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        // Only what the edit changed is redrawn (efficiency pass): focus goes back to the tile the sidebar was for.
        String back=sideFor;sideFor=null;if(back==null)return;refreshHome();
        Shown s=tiles.get(back);View to=s!=null?s.tile:first;if(to!=null)to.requestFocus();
        reloadIfChanged(back);
    }
    /** For tests: whether the management sidebar is open. */
    boolean sideOpen(){return side!=null;}
    @Override public void onBackPressed(){if(side!=null)closeSide();else super.onBackPressed();}
    private static final Map<String,String> SHORTCUTS=new HashMap<>();
    static{SHORTCUTS.put(DockPolicy.LIBRARY,"Library");SHORTCUTS.put("live","Live TV");SHORTCUTS.put("xbox","Xbox");SHORTCUTS.put("tvplus","Samsung TV Plus");}
    private void shortcut(String id){
        if(id.equals(DockPolicy.LIBRARY)){Launch.library(this);return;}
        if(id.equals("live")){String why=Launch.live(this);if(why!=null&&!why.isEmpty())note(why);return;}
        String no=Launch.kidsRefusal(this,id,SHORTCUTS.getOrDefault(id,id));if(no!=null){note(no);return;}
        HouseholdActivity.action(this,id);
    }
    private void launch(String pkg,String label){String why=Launch.open(this,pkg,label);if(why!=null&&!why.isEmpty())note(why);}
    private void menu(String pkg,String label){
        boolean onHome=onHome().contains(DockPolicy.canonical(pkg));
        sidebar(label,onHome?"On Home":null);sideFor=pkg;
        row("Open",()->{closeSide();if(SHORTCUTS.containsKey(pkg))shortcut(pkg);else launch(pkg,label);});
        row(onHome?"Remove from Home":"Add to Home",()->EditLock.ask(this,()->{String next=onHome?DockPolicy.remove(dock(),pkg):DockPolicy.add(room,dock(),pkg,capacity());
            if(next==null){full(pkg,label);return;}
            prefs.edit().putString("dock",next).apply();note(onHome?"Removed from Home":"Added to Home");closeSide();}));
        row("App information",()->{if(SHORTCUTS.containsKey(pkg))note(label+" is a Unified TV shortcut");else Launch.info(this,pkg);});
        row("Cancel",this::closeSide);
    }
    /** Home is full: replace a tile the household picks, or keep the app in Apps. Keep in Apps or Back changes nothing. */
    private void full(String pkg,String label){
        List<String> shown=onHome();
        sidebar("Home is full","Replace which tile with "+label+"? It stays installed and here in Apps. ("+shown.size()+" of "+capacity()+" places)");sideFor=pkg;
        for(String id:shown){String name=DockCapacity.name(this,id);row(name,()->{
            prefs.edit().putString("dock",DockPolicy.replace(room,dock(),id,pkg)).apply();
            note(name+" left Home and stays here in Apps");closeSide();});}
        row("Keep in Apps",this::closeSide);
    }
}
