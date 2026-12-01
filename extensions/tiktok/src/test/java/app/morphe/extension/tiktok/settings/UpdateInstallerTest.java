/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** What the installer's answer does: the confirmation screen opens, and the listener goes away. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class UpdateInstallerTest {
    private final Application application = RuntimeEnvironment.getApplication();

    private void answer(int status, Intent confirm) {
        Intent answer = new Intent(UpdateInstaller.ACTION_INSTALL_RESULT)
                .setPackage(application.getPackageName())
                .putExtra(PackageInstaller.EXTRA_STATUS, status);
        if (confirm != null) answer.putExtra(Intent.EXTRA_INTENT, confirm);
        application.sendBroadcast(answer);
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void theConfirmationScreenOpensWhenTheInstallerAsksForTheReader() {
        UpdateInstaller.listen(application);
        Intent confirm = new Intent("android.intent.action.INSTALL_PACKAGE");
        answer(PackageInstaller.STATUS_PENDING_USER_ACTION, confirm);

        Intent started = shadowOf(application).getNextStartedActivity();
        assertNotNull("the installer's screen is started, or nothing is ever shown", started);
        assertEquals(confirm.getAction(), started.getAction());
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, started.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    @Test public void anAnswerWithNoScreenStartsNothing() {
        UpdateInstaller.listen(application);
        answer(PackageInstaller.STATUS_PENDING_USER_ACTION, null);
        assertNull(shadowOf(application).getNextStartedActivity());
    }

    @Test public void aFinalAnswerStopsTheListening() {
        BroadcastReceiver receiver = UpdateInstaller.listen(application);
        answer(PackageInstaller.STATUS_SUCCESS, null);

        // A second answer finds nobody: a screen it carries is not started.
        answer(PackageInstaller.STATUS_PENDING_USER_ACTION, new Intent("android.intent.action.INSTALL_PACKAGE"));
        assertNull(shadowOf(application).getNextStartedActivity());
        // Stopping again is harmless.
        UpdateInstaller.stopListening(application, receiver);
    }

    @Test public void aFailedInstallStopsTheListeningToo() {
        UpdateInstaller.listen(application);
        answer(PackageInstaller.STATUS_FAILURE, null);
        answer(PackageInstaller.STATUS_PENDING_USER_ACTION, new Intent("android.intent.action.INSTALL_PACKAGE"));
        assertNull(shadowOf(application).getNextStartedActivity());
    }
}
