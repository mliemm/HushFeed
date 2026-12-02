/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.settings;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
 * <p>Android answers a commit from an app that isn't the installer of record with "pending user
 * action" and an intent for its own confirmation screen, and shows nothing until the app starts
 * that intent. So a receiver listens for the answer while the install runs, starts the screen, and
 * goes away on any other answer.
 *
 * <p>Android asks the reader to allow installs from this app the first time, which needs
 * {@code REQUEST_INSTALL_PACKAGES} in the manifest (the Settings patch declares it). Without that
 * permission the session can't be created, so the reader is sent to the switch instead.
 */
public final class UpdateInstaller {
    /** The broadcast the installer answers on. A receiver is registered for the length of one install. */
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
            BroadcastReceiver listener = null;
            boolean committed = false;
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
                listener = listen(context);
                session.commit(result(context).getIntentSender());
                committed = true;
            } finally {
                if (!committed && listener != null) stopListening(context, listener);
            }
        } catch (IOException | RuntimeException failure) {
            Logger.printException(() -> "Could not install the update", failure);
        }
    }

    /**
     * The installer's answer goes to this app and nowhere else. The intent is mutable because the
     * system adds the status and the confirmation intent to it, which an immutable one can't take.
     */
    private static PendingIntent result(Context context) {
        Intent intent = new Intent(ACTION_INSTALL_RESULT).setPackage(context.getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0);
        return PendingIntent.getBroadcast(context, 0, intent, flags);
    }

    /** Listens for the installer's answer: starts its confirmation screen, and stops on any other answer. */
    static BroadcastReceiver listen(Context context) {
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context received, Intent answer) {
                int status = answer.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = confirmation(answer);
                    if (confirm == null) return;
                    try {
                        received.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (ActivityNotFoundException | SecurityException failure) {
                        Logger.printException(() -> "Could not open the install confirmation", failure);
                    }
                    return;
                }
                stopListening(context, this);
                if (status != PackageInstaller.STATUS_SUCCESS) {
                    Logger.printInfo(() -> "The update was not installed, status " + status);
                }
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_INSTALL_RESULT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter);
        }
        return receiver;
    }

    static void stopListening(Context context, BroadcastReceiver receiver) {
        try {
            context.unregisterReceiver(receiver);
        } catch (IllegalArgumentException alreadyGone) {
            // The receiver was already removed by an earlier answer.
        }
    }

    /** The screen the installer wants shown, or null when the answer carries none. */
    @SuppressWarnings("deprecation")
    static Intent confirmation(Intent answer) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? answer.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                : answer.getParcelableExtra(Intent.EXTRA_INTENT);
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
            connection.setRequestProperty(SiteUpdate.TOKEN_HEADER, SiteUpdate.token);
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
