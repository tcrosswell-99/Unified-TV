package io.unifiedtv.preview;

import android.content.Intent;
import android.widget.TextView;

/**
 * Settings &gt; Live TV &amp; Network Protection, inside the Settings sheet (OD-26 as amended 3 November 2026: Live TV opens
 * when a VPN is connected; not a kill switch), with Unified TV's own VPN (OD-29). Moved out of SettingsActivity unchanged.
 */
final class LiveTvPage {
    private final SettingsActivity a;
    LiveTvPage(SettingsActivity a){this.a=a;}

    /** An installed app's name, else its package. */
    private String appLabel(String pkg){try{android.content.pm.PackageManager pm=a.getPackageManager();return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)));}catch(Exception e){return pkg;}}

    void build(){
        String live=LiveTvProtection.livePackage(a);LiveTvProtection.State state=LiveTvProtection.now(a);
        TextView word=a.text("Live TV: "+LiveTvProtection.word(state),20);word.setFocusable(false);
        a.text(LiveTvProtection.message(state),16);
        // The household's Live TV app (DockPicker.LIVE_PREF; owner's Sony: ReamSmartz wasn't identified): Automatic keeps
        // Unified TV's own recognition; a choice is what the gate, the safety net and the cover treat as Live TV.
        String chosen=a.prefs().getString(DockPicker.LIVE_PREF,"");
        a.chevron(a.button("Live TV app: "+(chosen.isEmpty()?DockPicker.AUTOMATIC:appLabel(chosen)),()->EditLock.ask(a,()->AppPickerActivity.live(a,false))));
        a.text(!chosen.isEmpty()?"Live TV opens "+appLabel(chosen)+", only when a VPN is connected.":live.isEmpty()?"No single Live TV app was recognised on this TV. Choose yours above.":"Recognised: "+appLabel(live),15);
        a.button("Check again",()->{VpnGate.invalidate();a.show(SettingsActivity.LIVE_TV);});
        a.button("NordVPN",()->VpnGate.show(a));
        // OD-29: Unified TV runs NordVPN itself. The same page as holding OK on Home's shield (VpnActivity, the glass sidebar).
        a.section("Unified TV's VPN");
        boolean key=OwnVpn.saved(a);
        a.text(key?OwnVpn.status(a):"Unified TV can run NordVPN itself, so one press on Home's shield connects or disconnects. It needs a NordVPN access token, added on your phone.",16);
        if(key)a.chevron(a.button("VPN: "+(OwnVpn.on()?"On":"Off")+" · "+OwnVpn.countryWords(OwnVpn.chosen(a)),()->a.startActivity(new Intent(a,VpnActivity.class))));
        else a.chevron(a.button("Add your NordVPN token on your phone",()->EditLock.ask(a,()->a.expandTask(SettingsActivity.PHONE_NORDLYNX))));
        a.text(OwnVpn.LAN,15);
        a.section("About Live TV and the VPN");
        // NordVPN's own "Connected" notice (MediaWatch, NordCountry): only the country flag beside the shield; Live TV doesn't need it.
        if(LocalDiscovery.nordVpn(a)&&!MediaWatch.granted(a)){
            a.text("Allow notification access to show the country NordVPN is connected to, as a small flag beside the shield on Home. Live TV doesn't need it. The same access makes Now Playing work for Amazon Music.",15);
            // Owner's TCL, build run 99: no notification-access screen. Then through the TV's debugging prompt, or a computer.
            Intent screen=MediaWatch.accessScreen(a);
            if(screen!=null)a.button("Allow notification access",()->Launch.unlocked(a,screen,"This TV doesn't offer notification access"));
            else{if(NotificationAccessActivity.available(a))a.button(NotificationAccessActivity.DEBUG_ACCESS,()->NotificationAccessActivity.open(a));
                a.text("This TV has no notification-access screen. From a computer with ADB instead: "+MediaWatch.pcCommand(a),14).setTypeface(android.graphics.Typeface.MONOSPACE);}
        }
        a.text(NordConnect.AUTO_TIP,15);
        a.text(LiveTvProtection.RULE+" "+LiveTvProtection.COVERS+" "+LiveTvProtection.NOT_A_KILL_SWITCH,15);
        if(!TurnOn.permitted(a))a.text("Covering Live TV needs \"Display over other apps\" for Unified TV in the TV's own settings. Without it, a notification says NordVPN disconnected and Live TV stays on screen.",15);
    }
}
