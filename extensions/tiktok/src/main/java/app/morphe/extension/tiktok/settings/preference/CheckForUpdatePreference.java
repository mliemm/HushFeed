/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.settings.preference;

import android.content.Context;
import android.preference.Preference;
import android.view.View;

import app.morphe.extension.shared.settings.preference.ImmediateAction;
import app.morphe.extension.tiktok.settings.L10n;
import app.morphe.extension.tiktok.settings.SiteUpdate;

/** Asks patch.mliem.com for a newer build of this app right now, instead of waiting for the daily check. */
@SuppressWarnings("deprecation")
public final class CheckForUpdatePreference extends Preference implements ImmediateAction {
    @Override public boolean actsOnTap() {
        return true;
    }

    public CheckForUpdatePreference(Context context) {
        super(context);
        // A key so the settings search can index this row; no Setting has it.
        setKey("action_check_for_update");
        setTitle(L10n.t(context, "Check for an update now"));
        setSummary(L10n.t(context, "Ask patch.mliem.com for a newer build of this app and offer to install it. Works even with the daily check off."));
        setOnPreferenceClickListener(preference -> {
            SiteUpdate.checkNow(context);
            return true;
        });
    }

    @Override
    protected void onBindView(View view) {
        super.onBindView(view);
        app.morphe.extension.tiktok.Utils.setTitleAndSummaryColor(view);
    }
}
