/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.settings;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.tiktok.settings.preference.SettingsUi;

/**
 * Tells the reader, in TikTok, when a newer build of this app is on patch.mliem.com, and installs
 * it from there.
 *
 * <p>{@link UpdateNotice} asks GitHub for a newer Hushfeed release and then sends the reader to
 * Morphe Manager to patch TikTok again. This asks our own site for the newest build of the app
 * itself and installs it in place, which is one tap and needs no Manager. It runs first: when the
 * site answers, the GitHub check is skipped, and when it doesn't (no token configured, offline,
 * an older build of the site) the GitHub card still works.
 *
 * <p>The site is behind a password, so the request carries the token the worker holds for this app
 * in {@code UPDATE_TOKENS}. The token is in the app, so it is not a secret from anyone who has the
 * app; it scopes the route to this app and can be rotated to stop the copies already out there.
 *
 * <p>It asks a server the reader didn't pick without being asked to, so it follows
 * {@link Settings#CHECK_SITE_UPDATES} and the same once-a-day rule as the GitHub check. The request
 * is one GET over HTTPS, with no redirect followed, no cookie, short timeouts, a cap on the answer
 * and a User-Agent naming Hushfeed and its version. Only the version, its code, the digest and the
 * address are read from the answer, and the address is checked to be on our own host before
 * anything is downloaded.
 */
public final class SiteUpdate {
    static final String LATEST = "https://patch.mliem.com/u/tiktok/latest.json";
    /** The host a download may come from. The answer's address is checked against it. */
    static final String HOST = "patch.mliem.com";
    /**
     * The token the worker holds for this app in UPDATE_TOKENS. The source carries a placeholder and
     * the private build puts the token in, so a build made from this source has none and never asks.
     * Tests set it.
     */
    static volatile String token = "@UPDATE_TOKEN@";
    static final String TOKEN_HEADER = "X-Update-Token";
    static final long INTERVAL_MS = TimeUnit.DAYS.toMillis(1);
    static final int TIMEOUT_MS = 15_000;
    /** The answer is a few hundred bytes. Nothing past this is read. */
    static final int MAX_BODY_BYTES = 64 * 1024;

    /** What the worker answers: the newest build, and where to get it. */
    static final class Latest {
        final String version;
        final long versionCode;
        final String url;
        final String sha256;
        final long size;
        /** The worker's name for this build, which Dismiss remembers. */
        final String key;
        /** When the build was made, in milliseconds, or -1 when the answer gave none. */
        final long builtAt;

        Latest(String version, long versionCode, String url, String sha256, long size,
               String key, long builtAt) {
            this.version = version;
            this.versionCode = versionCode;
            this.url = url;
            this.sha256 = sha256;
            this.size = size;
            this.key = key;
            this.builtAt = builtAt;
        }
    }

    /** Asks the site and answers the body. Tests put a fake in. */
    interface Fetcher {
        String fetch(String url, String token) throws IOException;
    }

    /** Wall time in milliseconds. Its own type, since java.util.function needs Android 7. */
    interface Clock {
        long now();
    }

    static volatile Fetcher fetcher = SiteUpdate::fetchLatest;
    static volatile Clock clock = System::currentTimeMillis;

    private SiteUpdate() {
    }

    /** Whether this build carries a token. Without one there is no update server to ask. */
    static boolean tokenSet() {
        return !token.startsWith("@");
    }

    /**
     * Called when TikTok opens, on the main thread, before the GitHub check. Returns whether a
     * check was started; false leaves the GitHub card to run as it did.
     */
    static boolean onOpening(Activity activity) {
        return onOpening(activity, installedVersionCode(activity), installedAt(activity));
    }

    static boolean onOpening(Activity activity, long installed, long installedAt) {
        try {
            if (!tokenSet() || !Settings.CHECK_SITE_UPDATES.get()) return false;
            long now = clock.now();
            long last = Settings.UPDATE_CHECKED_AT.get();
            // A clock set back past the last try doesn't hold the check off for days.
            if (last <= now && now - last < INTERVAL_MS) return false;
            if (installed <= 0) return false;
            Settings.UPDATE_CHECKED_AT.save(now);
            WeakReference<Activity> screen = new WeakReference<>(activity);
            return Utils.runOnBackgroundThread(() -> check(screen, installed, installedAt));
        } catch (RuntimeException failure) {
            Logger.printException(() -> "Could not start the site update check", failure);
            return false;
        }
    }

    /** The installed app's version code, or -1 when it can't be read. */
    static long installedVersionCode(Context activity) {
        try {
            PackageInfo info = activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? info.getLongVersionCode()
                    : info.versionCode;
        } catch (PackageManager.NameNotFoundException | RuntimeException failure) {
            return -1;
        }
    }

    /** When this build was installed or last updated, in milliseconds, or -1 when it can't be read. */
    static long installedAt(Context activity) {
        try {
            return activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0).lastUpdateTime;
        } catch (PackageManager.NameNotFoundException | RuntimeException failure) {
            return -1;
        }
    }

    /**
     * The Check now row: asks the site now, whatever the daily gap or the switch says, and says
     * what it found. A dismissed build shows its card again, since the reader asked. Returns whether
     * a check was started.
     */
    public static boolean checkNow(Context context) {
        return checkNow(context, installedVersionCode(context), installedAt(context));
    }

    static boolean checkNow(Context context, long installed, long installedAt) {
        try {
            if (!tokenSet()) {
                Utils.showToastLong(L10n.t(context, "This build has no update server set up"));
                return false;
            }
            if (installed <= 0) {
                Utils.showToastLong(L10n.t(context, "Couldn't read this app's version. Reopen TikTok."));
                return false;
            }
            Settings.UPDATE_CHECKED_AT.save(clock.now());
            Utils.showToastShort(L10n.t(context, "Checking patch.mliem.com"));
            WeakReference<Context> screen = new WeakReference<>(context);
            return Utils.runOnBackgroundThread(() -> checkNow(screen, installed, installedAt));
        } catch (RuntimeException failure) {
            Logger.printException(() -> "Could not start the site update check", failure);
            return false;
        }
    }

    /** On the worker: asks, and tells the reader the result, with the card when a build is newer. */
    static void checkNow(WeakReference<Context> screen, long installed, long installedAt) {
        Latest latest;
        try {
            latest = latestOf(fetcher.fetch(LATEST, token));
        } catch (IOException | RuntimeException failure) {
            Logger.printInfo(() -> "Site update check failed: " + failure.getClass().getSimpleName());
            tell(screen, "Could not reach patch.mliem.com");
            return;
        }
        if (latest == null) {
            tell(screen, "patch.mliem.com gave an answer this app can't read");
        } else if (!isNewer(latest, installed, installedAt)) {
            tell(screen, "You have the newest build");
        } else {
            Utils.runOnMainThread(() -> {
                Context context = screen.get();
                if (context instanceof Activity) show((Activity) context, latest, installed);
            });
        }
    }

    private static void tell(WeakReference<Context> screen, String text) {
        Context context = screen.get();
        if (context != null) Utils.showToastLong(L10n.t(context, text));
    }

    /** On the worker: asks, and posts the card when the answer is a newer build not dismissed. */
    static void check(WeakReference<Activity> screen, long installed, long installedAt) {
        Latest latest;
        try {
            latest = latestOf(fetcher.fetch(LATEST, token));
        } catch (IOException | RuntimeException failure) {
            Logger.printInfo(() -> "Site update check failed: " + failure.getClass().getSimpleName());
            return;
        }
        if (latest == null || !isNewer(latest, installed, installedAt)) return;
        if (latest.key.equals(Settings.UPDATE_DISMISSED.get())) return;
        Utils.runOnMainThread(() -> {
            Activity activity = screen.get();
            if (activity != null) show(activity, latest, installed);
        });
    }

    /**
     * Whether the answer is a build newer than the one installed. A patched app keeps the version
     * code of the app it was made from, so a build with the same code counts as newer when it was
     * made after this one was installed.
     */
    static boolean isNewer(Latest latest, long installed, long installedAt) {
        if (latest.versionCode != installed) return latest.versionCode > installed;
        return latest.builtAt > 0 && installedAt > 0 && latest.builtAt > installedAt;
    }

    /** The time of a worker timestamp such as 2026-12-01T09:19:51+00:00, or -1. The worker writes UTC. */
    static long timeOf(@Nullable String stamp) {
        if (stamp == null || stamp.length() < 19) return -1;
        try {
            SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            format.setTimeZone(TimeZone.getTimeZone("UTC"));
            return format.parse(stamp.substring(0, 19)).getTime();
        } catch (ParseException | RuntimeException failure) {
            return -1;
        }
    }

    /**
     * The answer as a build, or null when it isn't one: a missing or non-numeric version code, an
     * address that isn't on our host, or a digest that isn't a SHA-256.
     */
    @Nullable
    static Latest latestOf(@Nullable String body) {
        if (body == null) return null;
        try {
            JSONObject answer = new JSONObject(body);
            long versionCode = answer.optLong("versionCode", -1);
            String version = answer.optString("version", "").trim();
            String url = answer.optString("url", "").trim();
            String sha256 = answer.optString("sha256", "").trim();
            long size = answer.optLong("size", -1);
            String key = answer.optString("key", "").trim();
            long builtAt = timeOf(answer.optString("builtAt", ""));
            if (versionCode <= 0 || version.isEmpty() || key.isEmpty()) return null;
            if (!sha256.matches("[0-9a-fA-F]{64}")) return null;
            if (!onOurHost(url)) return null;
            return new Latest(version, versionCode, url, sha256, size, key, builtAt);
        } catch (JSONException failure) {
            return null;
        }
    }

    /** Whether {@code url} is https on {@link #HOST}, so a tampered answer can't point elsewhere. */
    static boolean onOurHost(@Nullable String url) {
        if (url == null) return false;
        try {
            URL parsed = new URL(url);
            return "https".equals(parsed.getProtocol()) && HOST.equals(parsed.getHost());
        } catch (IOException notAUrl) {
            return false;
        }
    }

    /** The card's text: the version line, then what Update does. */
    static String message(Activity activity, Latest latest, long installed) {
        return L10n.f(activity, "You have build %1$s. %2$s is on patch.mliem.com.",
                String.valueOf(installed), latest.version)
                + "\n\n" + L10n.t(activity, "Update downloads it and installs it over this app.");
    }

    static void show(Activity activity, Latest latest, long installed) {
        try {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            SettingsUi.syncDarkMode(activity);
            AlertDialog dialog = new AlertDialog.Builder(activity)
                    .setTitle(L10n.f(activity, "Hushfeed %1$s is out", latest.version))
                    .setMessage(message(activity, latest, installed))
                    .setPositiveButton(L10n.t(activity, "Update"), (ignored, which) ->
                            Utils.runOnBackgroundThread(() ->
                                    UpdateInstaller.install(activity, latest.url, latest.sha256, latest.size)))
                    .setNegativeButton(L10n.t(activity, "Dismiss"), (ignored, which) ->
                            Settings.UPDATE_DISMISSED.save(latest.key))
                    .create();
            dialog.setOnShowListener(ignored -> SettingsUi.styleStandardAlertDialog(dialog));
            dialog.show();
        } catch (RuntimeException failure) {
            Logger.printException(() -> "Could not show the site update card", failure);
        }
    }

    static String fetchLatest(String url, String token) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty(TOKEN_HEADER, token);
            connection.setRequestProperty("User-Agent", "Hushfeed/" + Utils.getPatchesReleaseVersion());
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("The site answered " + code);
            try (InputStream in = connection.getInputStream()) {
                return readCapped(in, MAX_BODY_BYTES);
            }
        } finally {
            connection.disconnect();
        }
    }

    static String readCapped(InputStream in, int cap) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int read; (read = in.read(buffer)) != -1; ) {
            if (out.size() + read > cap) throw new IOException("The answer ran past " + cap + " bytes");
            out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static void resetForTests() {
        fetcher = SiteUpdate::fetchLatest;
        clock = System::currentTimeMillis;
    }
}
