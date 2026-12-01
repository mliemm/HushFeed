/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.settings;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;

/**
 * Downloads a newer build from patch.mliem.com and hands it to Android's installer.
 *
 * <p>The bytes go straight into a {@link PackageInstaller} session, so nothing is written to
 * storage and no content provider is needed. The digest the worker published is checked as the
 * bytes arrive, and a session that doesn't match is abandoned before it can be committed.
 *
 * <p>Android asks the reader to allow installs from this app the first time, which needs
 * {@code REQUEST_INSTALL_PACKAGES} in the manifest (the Settings patch declares it). Without that
 * permission the session can't be created, so the reader is sent to the switch instead.
 */
public final class UpdateInstaller {
    /** The broadcast the installer answers on. Nothing listens; the system UI shows the result. */
    static final String ACTION_INSTALL_RESULT = "app.morphe.extension.tiktok.UPDATE_INSTALLED";
    static final int TIMEOUT_MS = 30_000;

    private UpdateInstaller() {
    }

    /**
     * Downloads {@code url} and installs it, on a worker. {@code sha256} is the digest the worker
     * published, and {@code size} its length, or -1 when it wasn't given.
     */
    static void install(Activity activity, String url, String sha256, long size) {
        Context context = activity.getApplicationContext();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && !context.getPackageManager().canRequestPackageInstalls()) {
                Utils.runOnMainThread(() -> askForPermission(activity));
                return;
            }
            PackageInstaller installer = context.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params =
                    new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            if (size > 0) params.setSize(size);
            int id = installer.createSession(params);
            try (PackageInstaller.Session session = installer.openSession(id)) {
                String digest;
                try (OutputStream out = session.openWrite("hushfeed.apk", 0, size)) {
                    digest = download(url, out);
                    if (!digest.equalsIgnoreCase(sha256)) {
                        session.abandon();
                        Logger.printInfo(() -> "Update download did not match its digest");
                        return;
                    }
                    session.fsync(out);
                }
                session.commit(result(context).getIntentSender());
            }
        } catch (IOException | RuntimeException failure) {
            Logger.printException(() -> "Could not install the update", failure);
        }
    }

    /** The installer's answer goes to this app and nowhere else. */
    private static PendingIntent result(Context context) {
        Intent intent = new Intent(ACTION_INSTALL_RESULT).setPackage(context.getPackageName());
        return PendingIntent.getBroadcast(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Sends the reader to the "install unknown apps" switch for this app. */
    static void askForPermission(Activity activity) {
        try {
            activity.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName())));
        } catch (ActivityNotFoundException | SecurityException failure) {
            Logger.printException(() -> "Could not open the install permission", failure);
        }
    }

    /** Copies the answer into {@code out} and answers its SHA-256 in lower case hex. */
    static String download(String url, OutputStream out) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty(SiteUpdate.TOKEN_HEADER, SiteUpdate.TOKEN);
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("The download answered " + code);
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            try (InputStream in = connection.getInputStream()) {
                byte[] buffer = new byte[64 * 1024];
                for (int read; (read = in.read(buffer)) != -1; ) {
                    sha256.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                }
            }
            return hex(sha256.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 is not available", impossible);
        } finally {
            connection.disconnect();
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) text.append(String.format("%02x", value));
        return text.toString();
    }
}
