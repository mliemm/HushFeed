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
    /**
     * The build the reader has, one release behind the one the fake site offers. The retarget to
     * 48.0.4 moved this to 480004 as well, which made every "a newer build shows the card" test
     * ask about the build it was already running.
     */
    private static final long INSTALLED = 480002;
    /** The build the fake site offers, and the one a rebuild of it keeps. */
    private static final long OFFERED = 480004;
    private static final String DIGEST = "ab".repeat(32);

    /** The token of each request the fake site got. */
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private volatile long now = 30 * DAY;
    private volatile String latest = answer(480004, "48.0.4");

    /** 2026-12-01T00:00:00Z, the time the fake site says its build was made. */
    private static final long BUILT_AT = 1796083200000L;

    private static String answer(long versionCode, String version) {
        return answer(versionCode, version, "abc");
    }

    /** A build of {@code version} made by the patch bundle {@code tag}. */
    private static String answer(long versionCode, String version, String tag) {
        String file = "tiktok-" + version + "-hushfeed-" + tag + ".apk";
        return "{\"version\":\"" + version + "\",\"versionCode\":" + versionCode
                + ",\"key\":\"builds/" + file + "\",\"sha256\":\"" + DIGEST + "\""
                + ",\"size\":255456463,\"builtAt\":\"2026-12-01T00:00:00+00:00\""
                + ",\"url\":\"https://patch.mliem.com/u/tiktok/builds/" + file + "\"}";
    }

    @Before public void setUp() {
        ShadowAlertDialog.reset();
        SiteUpdate.resetForTests();
        SiteUpdate.token = "test-token";
        SiteUpdate.clock = () -> now;
        SiteUpdate.fetcher = (url, token) -> {
            asked.add(token);
            return latest;
        };
        PausedProcess.set(false);
        Settings.CHECK_SITE_UPDATES.save(true);
    }

    @After public void tearDown() throws Exception {
        Utils.awaitBackgroundTasksForTests();
        SiteUpdate.resetForTests();
        PausedProcess.set(false);
        Settings.CHECK_FOR_UPDATES.resetToDefault();
        Settings.CHECK_SITE_UPDATES.resetToDefault();
        Settings.UPDATE_CHECKED_AT.resetToDefault();
        Settings.UPDATE_DISMISSED.resetToDefault();
    }

    private static ActivityController<Activity> screen() {
        return Robolectric.buildActivity(Activity.class).setup();
    }

    /** What an opening of TikTok does, then the worker's answer and the frames after it. */
    private static boolean open(Activity activity, long installed) throws Exception {
        return open(activity, installed, -1);
    }

    private static boolean open(Activity activity, long installed, long installedAt) throws Exception {
        boolean started = SiteUpdate.onOpening(activity, installed, installedAt);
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
        assertEquals("builds/tiktok-48.0.4-hushfeed-abc.apk", build.key);
        assertEquals(BUILT_AT, build.builtAt);
        assertEquals("https://patch.mliem.com/u/tiktok/builds/tiktok-48.0.4-hushfeed-abc.apk", build.url);
    }

    @Test public void anAnswerThatIsNotABuildIsRefused() {
        for (String body : new String[]{
                null, "", "not json", "[]", "null",
                // No version code, or one that isn't a number.
                "{\"version\":\"48.0.4\",\"sha256\":\"" + DIGEST + "\",\"url\":\"https://patch.mliem.com/u/tiktok/a.apk\"}",
                "{\"version\":\"48.0.4\",\"versionCode\":\"x\",\"sha256\":\"" + DIGEST + "\",\"url\":\"https://patch.mliem.com/u/tiktok/a.apk\"}",
                // No key to remember a dismissal by.
                "{\"version\":\"48.0.4\",\"versionCode\":480004,\"sha256\":\"" + DIGEST + "\",\"url\":\"https://patch.mliem.com/u/tiktok/a.apk\"}",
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
        SiteUpdate.Latest build = SiteUpdate.latestOf(answer(OFFERED, "48.0.4"));
        assertTrue(SiteUpdate.isNewer(build, INSTALLED, -1));
        assertFalse("the same version, install time unknown", SiteUpdate.isNewer(build, OFFERED, -1));
        assertFalse("a newer install", SiteUpdate.isNewer(build, OFFERED + 1, -1));
    }

    /** A patched app keeps its source app's version code, so a rebuild is told apart by its time. */
    @Test public void aRebuildOfTheSameVersionCountsWhenItWasMadeAfterTheInstall() {
        SiteUpdate.Latest rebuild = SiteUpdate.latestOf(answer(OFFERED, "48.0.4", "def"));
        assertTrue("installed before the rebuild was made", SiteUpdate.isNewer(rebuild, OFFERED, BUILT_AT - 1));
        assertFalse("installed after it was made", SiteUpdate.isNewer(rebuild, OFFERED, BUILT_AT + 1));
        assertFalse("install time unknown", SiteUpdate.isNewer(rebuild, OFFERED, -1));
        assertFalse("a newer install", SiteUpdate.isNewer(rebuild, OFFERED + 1, BUILT_AT - 1));
    }

    @Test public void aTimestampIsReadAsUtc() {
        assertEquals(BUILT_AT, SiteUpdate.timeOf("2026-12-01T00:00:00+00:00"));
        assertEquals(BUILT_AT + 1000, SiteUpdate.timeOf("2026-12-01T00:00:01Z"));
        assertEquals(-1, SiteUpdate.timeOf(""));
        assertEquals(-1, SiteUpdate.timeOf(null));
        assertEquals(-1, SiteUpdate.timeOf("yesterday at noon, roughly"));
    }

    @Test public void aRebuildOfTheSameVersionShowsTheCard() throws Exception {
        latest = answer(OFFERED, "48.0.4", "def");
        try (ActivityController<Activity> controller = screen()) {
            assertTrue(open(controller.get(), OFFERED, BUILT_AT - 1));
            assertNotNull("no card for a rebuild", ShadowAlertDialog.getLatestAlertDialog());
        }
        ShadowAlertDialog.reset();
        now += DAY;
        try (ActivityController<Activity> controller = screen()) {
            open(controller.get(), OFFERED, BUILT_AT + 1);
            assertNull("a card for a build already installed", ShadowAlertDialog.getLatestAlertDialog());
        }
    }

    @Test public void aNewerBuildShowsTheCard() throws Exception {
        try (ActivityController<Activity> controller = screen()) {
            assertTrue(open(controller.get(), INSTALLED));
            assertEquals("one request, carrying this app's token", List.of(SiteUpdate.token), asked);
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
        for (long installed : new long[]{OFFERED, OFFERED + 1}) {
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
            assertEquals("builds/tiktok-48.0.4-hushfeed-abc.apk", Settings.UPDATE_DISMISSED.get());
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
        Settings.CHECK_SITE_UPDATES.save(false);
        try (ActivityController<Activity> controller = screen()) {
            assertFalse(open(controller.get(), INSTALLED));
            assertTrue("asked with the switch off", asked.isEmpty());
        }
    }

    /** The GitHub check keeps its own switch, off by default, and does not gate this one. */
    @Test public void theSiteCheckStartsOnWhileTheGitHubCheckStartsOff() throws Exception {
        assertTrue(Settings.CHECK_SITE_UPDATES.defaultValue);
        assertFalse(Settings.CHECK_FOR_UPDATES.defaultValue);
        Settings.CHECK_FOR_UPDATES.save(false);
        try (ActivityController<Activity> controller = screen()) {
            assertTrue(open(controller.get(), INSTALLED));
        }
    }

    @Test public void aRebuildAfterADismissedOneShowsAgain() throws Exception {
        latest = answer(OFFERED, "48.0.4", "def");
        try (ActivityController<Activity> controller = screen()) {
            open(controller.get(), OFFERED, BUILT_AT - 1);
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
        }
        ShadowAlertDialog.reset();
        now += DAY;
        try (ActivityController<Activity> controller = screen()) {
            open(controller.get(), OFFERED, BUILT_AT - 1);
            assertNull("the dismissed rebuild came back", ShadowAlertDialog.getLatestAlertDialog());
        }
        ShadowAlertDialog.reset();
        latest = answer(OFFERED, "48.0.4", "ghi");
        now += DAY;
        try (ActivityController<Activity> controller = screen()) {
            open(controller.get(), OFFERED, BUILT_AT - 1);
            assertNotNull("the next rebuild was held back", ShadowAlertDialog.getLatestAlertDialog());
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

    /** What the Check now row does, then the worker's answer and the frames after it. */
    private static boolean checkNow(Activity activity) throws Exception {
        boolean started = SiteUpdate.checkNow(activity, INSTALLED, -1);
        Utils.awaitBackgroundTasksForTests();
        shadowOf(Looper.getMainLooper()).idle();
        return started;
    }

    @Test public void checkNowAsksAtOnceWithTheSwitchOffAndTheDayNotUp() throws Exception {
        Settings.CHECK_SITE_UPDATES.save(false);
        Settings.UPDATE_CHECKED_AT.save(now);
        try (ActivityController<Activity> controller = screen()) {
            checkNow(controller.get());
            assertEquals("asked once", 1, asked.size());
            assertEquals(SiteUpdate.token, asked.get(0));
            assertNotNull(ShadowAlertDialog.getLatestAlertDialog());
        }
    }

    @Test public void checkNowShowsADismissedBuildAgain() throws Exception {
        Settings.UPDATE_DISMISSED.save("builds/tiktok-48.0.4-hushfeed-abc.apk");
        try (ActivityController<Activity> controller = screen()) {
            checkNow(controller.get());
            assertEquals("asked once", 1, asked.size());
            assertNotNull("a dismissed build stayed hidden", ShadowAlertDialog.getLatestAlertDialog());
        }
    }

    @Test public void checkNowSaysSoWhenTheSiteCannotBeReached() throws Exception {
        SiteUpdate.fetcher = (url, token) -> {
            throw new java.io.IOException("down");
        };
        java.util.List<String> toasts = new CopyOnWriteArrayList<>();
        Utils.setToastObserver(toasts::add);
        try (ActivityController<Activity> controller = screen()) {
            checkNow(controller.get());
            assertTrue(toasts.toString(), toasts.contains("Could not reach patch.mliem.com"));
            assertNull(ShadowAlertDialog.getLatestAlertDialog());
        } finally {
            Utils.setToastObserver(null);
        }
    }
}
