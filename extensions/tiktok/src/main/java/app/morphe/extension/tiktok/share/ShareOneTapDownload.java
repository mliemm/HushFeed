/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.share;

import android.app.Activity;
import android.content.Context;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.tiktok.download.OriginalPhotos;
import app.morphe.extension.tiktok.settings.Settings;
import app.morphe.extension.tiktok.settings.SettingsStatus;

/**
 * The share sheet's Download saves in one tap: every photo of a carousel, the image of a photo
 * post (its sound only when Save the sound as well is on), or the video, each through the
 * reader's own save settings, with none of TikTok's pickers and questions in between. Off, or
 * when a save isn't wanted here, the tap stays TikTok's own flow.
 */
public final class ShareOneTapDownload {
    private ShareOneTapDownload() {}

    /**
     * True when Hushfeed took the save, so the native click must not run after it. A post that
     * can't be saved says so itself, so the tap still answers, and an unexpected failure hands the
     * tap back to TikTok rather than leaving it dead.
     */
    public static boolean click(Object aweme) {
        try {
            if (aweme == null || !SettingsStatus.advancedDownloadsEnabled || !Settings.ONE_TAP_DOWNLOAD.get()) {
                return false;
            }
            Activity activity = Utils.getVisibleActivity();
            Context context = activity != null ? activity : Utils.getContext();
            OriginalPhotos.startFromButton(aweme, context);
            return true;
        } catch (Throwable error) {
            Logger.printException(() -> "Could not save from the Download action", error);
            return false;
        }
    }
}
