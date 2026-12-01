/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Looper;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.settings.PausedProcess;
import app.morphe.extension.tiktok.SettingsContextRule;

/** The card that installs a newer build from patch.mliem.com. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class SiteUpdateTest {
    @Rule public final SettingsContextRule settingsContext = new SettingsContextRule();

    private static final long DAY = SiteUpdate.INTERVAL_MS;
    private static final long INSTALLED = 480002;
    private static final String DIGEST = "ab".repeat(32);

    /** The token of each request the fake site got. */
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private volatile long now = 30 * DAY;
    private volatile String latest = answer(480004, "48.0.4");

    private static String answer(long versionCode, String version) {
        return "{\"version\":\"" + version + "\",\"versionCode\":" + versionCode
                + ",\"key\":\"builds/tiktok-48.0.4-hushfeed-abc.apk\",\"sha256\":\"" + DIGEST + "\""
                + ",\"size\":255456463,\"builtAt\":\"2026-12-01T00:00:00+00:00\""
                + ",\"url\":\"https://patch.mliem.com/u/tiktok/builds/tiktok-48.0.4-hushfeed-abc.apk\"}";
    }

    @Before public void setUp() {
        ShadowAlertDialog.reset();
        SiteUpdate.resetForTests();
        SiteUpdate.clock = () -> now;
        SiteUpdate.fetcher = (url, token) -> {
            asked.add(token);
            return latest;
        };
        PausedProcess.set(false);
        Settings.CHECK_FOR_UPDATES.save(true);
    }

    @After public void tearDown() throws Exception {
        Utils.awaitBackgroundTasksForTests();
        SiteUpdate.resetForTests();
        PausedProcess.set(false);
        Settings.CHECK_FOR_UPDATES.resetToDefault();
        Settings.UPDATE_CHECKED_AT.resetToDefault();
        Settings.UPDATE_DISMISSED.resetToDefault();
    }

    private static ActivityController<Activity> screen() {
        return Robolectric.buildActivity(Activity.class).setup();
    }

    /** What an opening of TikTok does, then the worker's answer and the frames after it. */
    private static boolean open(Activity activity, long installed) throws Exception {
        boolean started = SiteUpdate.onOpening(activity, installed);
        Utils.awaitBackgroundTasksForTests();
        shadowOf(Looper.getMainLooper()).idle();
        return started;
    }

    @Test public void theAnswerIsReadAsABuild() {
        SiteUpdate.Latest build = SiteUpdate.latestOf(answer(480004, "48.0.4"));
        assertNotNull(build);
        assertEquals("48.0.4", build.version);
        assertEquals(480004, build.versionCode);
        assertEquals(DIGEST, build.sha256);
        assertEquals(255456463, build.size);
        assertEquals("https://patch.mliem.com/u/tiktok/builds/tiktok-48.0.4-hushfeed-abc.apk", build.url);
    }

    @Test public void anAnswerThatIsNotABuildIsRefused() {
        for (String body : new String[]{
                null, "", "not json", "[]", "null",
                // No version code, or one that isn't a number.
                "{\"version\":\"48.0.4\",\"sha256\":\"" + DIGEST + "\",\"url\":\"https://patch.mliem.com/u/tiktok/a.apk\"}",
                "{\"version\":\"48.0.4\",\"versionCode\":\"x\",\"sha256\":\"" + DIGEST + "\",\"url\":\"https://patch.mliem.com/u/tiktok/a.apk\"}",
                // No version name.
                "{\"versionCode\":480004,\"sha256\":\"" + DIGEST + "\",\"url\":\"https://patch.mliem.com/u/tiktok/a.apk\"}",
                // A digest that isn't a SHA-256.
                "{\"version\":\"48.0.4\",\"versionCode\":480004,\"sha256\":\"abc\",\"url\":\"https://patch.mliem.com/u/tiktok/a.apk\"}",
                // An address somewhere else, or not over https.
                "{\"version\":\"48.0.4\",\"versionCode\":480004,\"sha256\":\"" + DIGEST + "\",\"url\":\"https://evil.example/a.apk\"}",
                "{\"version\":\"48.0.4\",\"versionCode\":480004,\"sha256\":\"" + DIGEST + "\",\"url\":\"http://patch.mliem.com/u/tiktok/a.apk\"}",
                "{\"version\":\"48.0.4\",\"versionCode\":480004,\"sha256\":\"" + DIGEST + "\",\"url\":\"not a url\"}",
        }) {
            assertNull(String.valueOf(body), SiteUpdate.latestOf(body));
        }
    }

    @Test public void onlyOurOwnHostOverHttpsIsAccepted() {
        assertTrue(SiteUpdate.onOurHost("https://patch.mliem.com/u/tiktok/a.apk"));
        assertFalse(SiteUpdate.onOurHost("http://patch.mliem.com/u/tiktok/a.apk"));
        assertFalse(SiteUpdate.onOurHost("https://patch.mliem.com.evil.example/a.apk"));
        assertFalse(SiteUpdate.onOurHost("https://evil.example/patch.mliem.com/a.apk"));
        assertFalse(SiteUpdate.onOurHost(""));
        assertFalse(SiteUpdate.onOurHost(null));
    }

    @Test public void onlyANewerBuildCounts() {
        SiteUpdate.Latest build = SiteUpdate.latestOf(answer(480004, "48.0.4"));
        assertTrue(SiteUpdate.isNewer(build, 480002));
        assertFalse("the same build", SiteUpdate.isNewer(build, 480004));
        assertFalse("a newer install", SiteUpdate.isNewer(build, 480005));
    }

    @Test public void aNewerBuildShowsTheCard() throws Exception {
        try (ActivityController<Activity> controller = screen()) {
            assertTrue(open(controller.get(), INSTALLED));
            assertEquals("one request, carrying this app's token", List.of(SiteUpdate.TOKEN), asked);
            assertEquals("the try is kept", now, (long) Settings.UPDATE_CHECKED_AT.get());

            AlertDialog card = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull("no card for a newer build", card);
            assertTrue(card.isShowing());
            assertEquals("Hushfeed 48.0.4 is out", String.valueOf(shadowOf(card).getTitle()));
            assertEquals("Update", card.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
            assertEquals("Dismiss", card.getButton(AlertDialog.BUTTON_NEGATIVE).getText().toString());
        }
    }

    @Test public void theSameOrAnOlderBuildShowsNothing() throws Exception {
        for (long installed : new long[]{480004, 480005}) {
            ShadowAlertDialog.reset();
            try (ActivityController<Activity> controller = screen()) {
                open(controller.get(), installed);
                assertNull("a card for " + installed, ShadowAlertDialog.getLatestAlertDialog());
            }
        }
    }

    @Test public void dismissKeepsThatBuildAwayButNotTheNextOne() throws Exception {
        try (ActivityController<Activity> controller = screen()) {
            open(controller.get(), INSTALLED);
            AlertDialog card = ShadowAlertDialog.getLatestAlertDialog();
            card.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("480004", Settings.UPDATE_DISMISSED.get());
        }
        ShadowAlertDialog.reset();
        now += DAY;
        try (ActivityController<Activity> controller = screen()) {
            open(controller.get(), INSTALLED);
            assertNull("the dismissed build came back", ShadowAlertDialog.getLatestAlertDialog());
        }
        ShadowAlertDialog.reset();
        latest = answer(480006, "48.0.6");
        now += DAY;
        try (ActivityController<Activity> controller = screen()) {
            open(controller.get(), INSTALLED);
            assertNotNull("the next build was held back too", ShadowAlertDialog.getLatestAlertDialog());
        }
    }

    @Test public void theSwitchOffAsksNothing() throws Exception {
        Settings.CHECK_FOR_UPDATES.save(false);
        try (ActivityController<Activity> controller = screen()) {
            assertFalse(open(controller.get(), INSTALLED));
            assertTrue("asked with the switch off", asked.isEmpty());
        }
    }

    @Test public void atMostOnceADay() throws Exception {
        try (ActivityController<Activity> controller = screen()) {
            assertTrue(open(controller.get(), INSTALLED));
            assertFalse("a second opening the same day", open(controller.get(), INSTALLED));
            assertEquals(1, asked.size());
        }
        now += DAY;
        try (ActivityController<Activity> controller = screen()) {
            assertTrue("the next day", open(controller.get(), INSTALLED));
            assertEquals(2, asked.size());
        }
    }

    @Test public void aFailedTryWaitsItsDayToo() throws Exception {
        SiteUpdate.fetcher = (url, token) -> {
            asked.add(token);
            throw new java.io.IOException("offline");
        };
        try (ActivityController<Activity> controller = screen()) {
            assertTrue(open(controller.get(), INSTALLED));
            assertFalse("a retry the same day", open(controller.get(), INSTALLED));
            assertEquals(1, asked.size());
        }
    }

    @Test public void anUnreadableInstallAsksNothing() throws Exception {
        try (ActivityController<Activity> controller = screen()) {
            assertFalse(open(controller.get(), -1));
            assertTrue(asked.isEmpty());
        }
    }
}
