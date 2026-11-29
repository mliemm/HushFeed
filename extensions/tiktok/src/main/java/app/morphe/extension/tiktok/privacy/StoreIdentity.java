/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.privacy;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.util.Base64;

import androidx.annotation.Nullable;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.settings.BaseSettings;
import app.morphe.extension.tiktok.settings.Settings;

/**
 * Answers TikTok's own checks of how it was signed and installed the way the Play Store build
 * would. A patched TikTok is re-signed with the patcher's key and installed by Morphe Manager, and
 * both go out with TikTok's reports: AppLog's {@code sig_hash} and the security SDK's callbacks,
 * which hand its native side the signing certificate and the install source.
 *
 * <p>Every one of TikTok's own reads of its certificate goes through one {@code getPackageInfo}
 * wrapper, which caches some flag combinations and which the patch answers from
 * {@link #packageInfo}. Its reads of the installer go through {@link #installerFor} and, from
 * Android 11, {@link StoreInstallSource}. What TikTok's native code reads for itself, from the
 * APK on disk, is out of reach here.
 *
 * <p>Before Hushfeed has a context the setting can't be read, and every answer here is the
 * real one.
 */
@SuppressWarnings("unused")
public final class StoreIdentity {
    /** The Play Store, which installs the build a store user has. */
    static final String STORE = "com.android.vending";

    /**
     * The stores an installer read can name, the Play Store first. Each one ships TikTok, so a
     * store TikTok doesn't know never comes up. A saved value off this list reads as the Play Store.
     */
    private static final String[] INSTALLERS = {
            STORE,
            "com.sec.android.app.samsungapps",
            "com.huawei.appmarket",
            "com.amazon.venezia",
    };

    /** The choices for the settings row, in the order its labels name them. */
    public static String[] installers() {
        return INSTALLERS.clone();
    }

    /** The store picked under the switch, or the Play Store for anything not on the list. */
    static String installer() {
        String picked = Settings.STORE_IDENTITY_INSTALLER.get();
        for (String installer : INSTALLERS) {
            if (installer.equals(picked)) return installer;
        }
        return STORE;
    }

    /**
     * The declared build's own signing certificate (CN=Micro Cao, OU=ByteDance) as DER, the bytes
     * {@link Signature#toByteArray()} gives on a store build. Its SHA-256 is the
     * {@code d7811ec4...32b27} digest Morphe Manager holds a picked APK to.
     */
    static final String CERTIFICATE =
            "MIIDVjCCAj6gAwIBAgIETv7JajANBgkqhkiG9w0BAQUFADBtMQswCQYDVQQGEwJDTjEQMA4GA1UECBMH"
            + "QmVpamluZzEQMA4GA1UEBxMHQmVpamluZzESMBAGA1UEChMJQnl0ZURhbmNlMRIwEAYDVQQLEwlCeXRl"
            + "RGFuY2UxEjAQBgNVBAMTCU1pY3JvIENhbzAeFw0xMTEyMzEwODM1NTRaFw0zOTA1MTgwODM1NTRaMG0x"
            + "CzAJBgNVBAYTAkNOMRAwDgYDVQQIEwdCZWlqaW5nMRAwDgYDVQQHEwdCZWlqaW5nMRIwEAYDVQQKEwlC"
            + "eXRlRGFuY2UxEjAQBgNVBAsTCUJ5dGVEYW5jZTESMBAGA1UEAxMJTWljcm8gQ2FvMIIBIjANBgkqhkiG"
            + "9w0BAQEFAAOCAQ8AMIIBCgKCAQEApG0Qi+gnv/LBrHrZhsRjuM2p8OfdwhKVr1W9Fve/q7NvoztyqOdv"
            + "Wlm0iynLbjTDjQZViWNt0SDzk0bDezdTgwQizAyEJD/fDijT5ZcNzWQccMni4+xmrBSv01GrtZ1ohTcO"
            + "FrZLv7KPuyNN/+JfXPtmgMhBIXcM86F3vIoot4t8htMKYetnufv9kuDI/F64NGojjd/ghSLwkcYieJky"
            + "2d6+aRC0uQPQLl9t7Wn1wTpdF0LawhBQ37tfTqYVAo16hkLkqT4HXPjw4zpKZUrxH0+aSQXZF/C7uE5j"
            + "oaLpC4mX+Tblv1p16m0Z0dk9JneIblnpXAuzNQU2PAXhCjidCwIDAQABMA0GCSqGSIb3DQEBBQUAA4IB"
            + "AQCHBOU3WJB9tnhb7GXF9RrwUIc8SwpeCPkBkbkBxZlpzlN5QtvJMH+PzCOxwoGmb+RhNokFZPifsWg5"
            + "rGn4NqnqB06wPahXgzCrULGFvWkW8ZWmcDYGCgu/Ku0GmQ5yvE3t6JWuXmlTcapK0m781EtliRvanOAt"
            + "nnFUhZLClR4sti7UQI7sfoKM5XP/ugRYNBrvJZV7KnZAPaCRMi64RbapkD/mrtFDQBLUg/HGaOJGjOEp"
            + "gV4YKDuqXhxCCWkbNv+oZQb/akuD8k+qdEODt1loBGxpcD0sXfOLrWkg2RIssffHjov+KDhwNZwFMRXi"
            + "ugp6A8llai9aLYH2pvrV2yzX";

    @Nullable
    private static volatile Signature[] original;
    /** TikTok's own package with GET_SIGNATURES alone, which is how every reader of it asks. */
    @Nullable
    private static volatile PackageInfo signedOnly;
    private static volatile boolean logged;
    /** The store the last logged installer read answered. Tests clear it. */
    @Nullable
    static volatile String loggedInstaller;

    private StoreIdentity() {
    }

    /**
     * From the head of TikTok's cached {@code getPackageInfo}: TikTok's own package asked for with
     * its signatures comes back carrying TikTok's certificate. Null lets TikTok's lookup run.
     */
    @Nullable
    public static PackageInfo packageInfo(PackageManager manager, String packageName, int flags) {
        if ((flags & PackageManager.GET_SIGNATURES) == 0 || !answersFor(packageName)) return null;
        try {
            if (flags == PackageManager.GET_SIGNATURES) {
                PackageInfo cached = signedOnly;
                if (cached != null) return cached;
            }
            PackageInfo info = manager.getPackageInfo(packageName, flags);
            info.signatures = signatures();
            if (flags == PackageManager.GET_SIGNATURES) signedOnly = info;
            if (!logged) {
                logged = true;
                Logger.printInfo(() -> "Store identity: the store build's certificate answered a signature read");
            }
            return info;
        } catch (Exception ex) {
            Logger.printException(() -> "Store identity: package lookup failed", ex);
            return null;
        }
    }

    /**
     * In place of {@link PackageManager#getInstallerPackageName(String)}: the picked store for
     * TikTok's own package, and the real installer for anything else it asks about. The patch
     * puts this in place of each call site, so anything else, and everything with the switch
     * off, gets the real call with whatever it throws.
     */
    @Nullable
    public static String installerFor(PackageManager manager, String packageName) {
        if (!answersFor(packageName)) return manager.getInstallerPackageName(packageName);
        return logged(installer());
    }

    /**
     * {@code store}, after Log diagnostics names it once per store rather than once per read.
     * Every installer answer goes through here, {@link StoreInstallSource}'s included, since from
     * Android 11 TikTok asks that one first. A read with logging off doesn't count, so turning
     * logging on mid-session still shows the store.
     */
    static String logged(String store) {
        if (BaseSettings.DEBUG.get() && !store.equals(loggedInstaller)) {
            loggedInstaller = store;
            Logger.printDebug(() -> "Store identity: TikTok's installer read answered " + store);
        }
        return store;
    }

    /** Whether the switch is on and {@code packageName} is TikTok's own. */
    static boolean answersFor(@Nullable String packageName) {
        Context context = Utils.getContext();
        if (context == null || packageName == null || !Settings.STORE_IDENTITY.get()) return false;
        return packageName.equals(context.getPackageName());
    }

    /** The certificate of the store build of the app this runs in, which can't change while it runs. */
    static Signature[] signatures() {
        Signature[] known = original;
        if (known == null) {
            known = new Signature[]{new Signature(Base64.decode(CERTIFICATE, Base64.DEFAULT))};
            original = known;
        }
        return known.clone();
    }
}
