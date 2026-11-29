package io.unifiedtv.preview;

import static org.junit.Assert.*;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowPackageManager;

/**
 * Owner's Sony: ReamSmartz, built on IPTV Smarters, declares a VPN service for its own optional VPN. Unified TV counted it
 * as a VPN app, so the Live TV app list left it out. An app recognisably Live TV is never "the VPN" that protects it.
 */
@RunWith(RobolectricTestRunner.class) @org.robolectric.annotation.Config(sdk = 30)
public class LiveTvVpnOptionTest {
    private Context app() { return RuntimeEnvironment.getApplication(); }
    @Before public void fresh() { LaunchableApps.forget(); app().getSharedPreferences("unified-tv-preview", 0).edit().clear().commit(); }
    @After public void done() { LaunchableApps.forget(); }

    /** An app with a TV launcher entry and, optionally, a VPN service guarded by BIND_VPN_SERVICE. */
    private void install(String pkg, String label, boolean vpn) throws Exception {
        ShadowPackageManager pm = Shadows.shadowOf(app().getPackageManager());
        ComponentName main = new ComponentName(pkg, pkg + ".Main");
        pm.addActivityIfNotPresent(main).nonLocalizedLabel = label;
        IntentFilter f = new IntentFilter(Intent.ACTION_MAIN); f.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        pm.addIntentFilterForActivity(main, f);
        android.content.pm.PackageInfo pi = pm.getInternalMutablePackageInfo(pkg);
        if (pi != null && pi.applicationInfo != null) pi.applicationInfo.nonLocalizedLabel = label;
        if (vpn) {
            ComponentName svc = new ComponentName(pkg, pkg + ".Tunnel");
            ServiceInfo si = pm.addServiceIfNotPresent(svc); si.permission = android.Manifest.permission.BIND_VPN_SERVICE;
            pm.addIntentFilterForService(svc, new IntentFilter(android.net.VpnService.SERVICE_INTERFACE));
        }
        LaunchableApps.forget();
    }

    @Test public void anIptvAppWithItsOwnVpnOptionIsNotCountedAsTheVpn() throws Exception {
        install("com.example.reamsmartz", "ReamSmartz", true);
        install("com.example.tunnel", "Tunnel", true);
        LiveTvProtection.VpnApps v = LiveTvProtection.vpnAppsDetail(app());
        assertTrue("a plain VPN app still counts", v.counted.contains("com.example.tunnel"));
        assertFalse(v.counted.contains("com.example.reamsmartz"));
        assertEquals(LiveTvProtection.LIVE_APP, v.ignored.get("com.example.reamsmartz"));
    }
    @Test public void itIsRecognisedAsTheLiveTvApp() throws Exception {
        install("com.example.reamsmartz", "ReamSmartz", true);
        assertEquals("com.example.reamsmartz", LiveTvProtection.livePackage(app()));
    }
}
