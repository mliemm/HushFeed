/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.settings.preference;

import android.content.Context;
import android.preference.Preference;
import android.view.View;

import app.morphe.extension.shared.settings.preference.ImmediateAction;
import app.morphe.extension.tiktok.live.LiveMicTest;
import app.morphe.extension.tiktok.settings.L10n;

/** Opens the microphone test, so the boost and the headset can be checked before going LIVE. */
@SuppressWarnings("deprecation")
public final class LiveMicTestPreference extends Preference implements ImmediateAction {
    @Override public boolean actsOnTap() {
        return true;
    }

    public LiveMicTestPreference(Context context) {
        super(context);
        // A key so the settings search can index this row; no Setting has it.
        setKey("action_live_mic_test");
        setTitle(L10n.t(context, "Test microphone"));
        setSummary(L10n.t(context, "Hear yourself through your earbuds with the boost on, the way your LIVE hears you."));
        setOnPreferenceClickListener(preference -> {
            LiveMicTest.show(context);
            return true;
        });
    }

    @Override
    protected void onBindView(View view) {
        super.onBindView(view);
        app.morphe.extension.tiktok.Utils.setTitleAndSummaryColor(view);
    }
}
