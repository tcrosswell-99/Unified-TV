package io.unifiedtv.preview;

import android.app.Application;
import android.content.Intent;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowSettings;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/**
 * Rule 7, alerts never silently off: a force-stop (the PC speed check's cold starts), a crash or an update ends
 * HouseholdService, and Android doesn't restart a stopped app's sticky service. When Home starts and household alerts are
 * set up (not stopped by an adult, allowed over other apps, Home Assistant set up: the setup paths' own condition), the
 * service is started again; otherwise it isn't.
 */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 30)
public class HouseholdAlertsOnLaunchTest {
    Application app;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences(HouseholdSettings.PREFS, 0).edit().clear().putString("dock", RemoteJourneyTest.SEEDED).commit();
        HouseholdService.ensureLane = Runnable::run;
        HouseholdService.running = false;
        drain();
    }
    @After public void tearDown() {
        HouseholdService.ensureLane = Lanes.io(); HouseholdService.running = false;
        SettingsActivity.haForTests = null; ShadowSettings.setCanDrawOverlays(false);
    }
    private void drain() { while (Shadows.shadowOf(app).getNextStartedService() != null) {} }
    /** The household services asked for since the last drain. */
    private List<Intent> household() {
        List<Intent> out = new ArrayList<>(); Intent i;
        while ((i = Shadows.shadowOf(app).getNextStartedService()) != null)
            if (i.getComponent() != null && HouseholdService.class.getName().equals(i.getComponent().getClassName())) out.add(i);
        return out;
    }
    private void openHome() {
        try (ActivityController<UnifiedPreviewActivity> c = Robolectric.buildActivity(UnifiedPreviewActivity.class).setup()) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            c.pause().stop().destroy();
        }
    }

    @Test public void homeStartsTheAlertsAgainWhenTheyAreSetUp() {
        SettingsActivity.haForTests = true; ShadowSettings.setCanDrawOverlays(true);
        openHome();
        List<Intent> started = household();
        assertEquals("the alerts are started once as Home starts", 1, started.size());
        assertNull("the plain start, not a test or a camera request", started.get(0).getAction());
    }

    @Test public void notWhenTheyAreNotSetUp() {
        SettingsActivity.haForTests = false; ShadowSettings.setCanDrawOverlays(true);
        openHome();
        assertTrue("no Home Assistant: nothing to listen to", household().isEmpty());
        SettingsActivity.haForTests = true; ShadowSettings.setCanDrawOverlays(false);
        openHome();
        assertTrue("not allowed over other apps: the setup paths don't start it either", household().isEmpty());
    }

    @Test public void notWhenAnAdultStoppedThem() {
        SettingsActivity.haForTests = true; ShadowSettings.setCanDrawOverlays(true);
        app.getSharedPreferences(HouseholdSettings.PREFS, 0).edit().putBoolean(AlarmWatch.STOPPED, true).commit();
        openHome();
        assertTrue("stopped on purpose (adult PIN) stays stopped", household().isEmpty());
    }

    @Test public void notWhenTheyAreAlreadyRunning() {
        SettingsActivity.haForTests = true; ShadowSettings.setCanDrawOverlays(true);
        HouseholdService.running = true;
        openHome();
        assertTrue(household().isEmpty());
        assertFalse(HouseholdService.ensureNow(app));
    }

    @Test public void homeOnlyQueuesTheCheckTheStoreIsReadOnTheWorker() {
        SettingsActivity.haForTests = true; ShadowSettings.setCanDrawOverlays(true);
        List<Runnable> queued = new ArrayList<>();
        HouseholdService.ensureLane = queued::add;
        HouseholdService.ensure(app);
        assertEquals("one job queued for the worker", 1, queued.size());
        assertTrue("nothing read or started on the calling thread", household().isEmpty());
        queued.get(0).run();
        assertEquals(1, household().size());
    }
}
