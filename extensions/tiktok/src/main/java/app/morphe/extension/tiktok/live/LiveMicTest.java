/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.live;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.nio.ShortBuffer;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.tiktok.settings.L10n;
import app.morphe.extension.tiktok.settings.preference.SettingsUi;

/**
 * A microphone check like Discord's: it records through the same route and boost a LIVE uses
 * and plays it straight back on the call output, so with earbuds in you hear yourself the way
 * viewers would, with a level meter that shows how loud you are.
 */
public final class LiveMicTest {
    // Bluetooth call audio carries 16 kHz at most, so this is what a LIVE gets from earbuds.
    private static final int RATE = 16000;
    private static final int PERMISSION_REQUEST = 7311;
    // Android connects a classic headset's call link a moment after the route is asked for.
    private static final long HEADSET_WAIT_MS = 4000;

    private LiveMicTest() {
    }

    public static void show(Context context) {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (context instanceof Activity) {
                ((Activity) context).requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, PERMISSION_REQUEST);
            }
            Utils.showToastLong(L10n.t(context, "Allow the microphone first"));
            return;
        }
        ProgressBar meter = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        meter.setMax(100);
        TextView device = new TextView(context);
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = SettingsUi.dp(context, 24);
        layout.setPadding(pad, 0, pad, 0);
        layout.addView(meter);
        layout.addView(device);

        Object token = new Object();
        Loop loop = new Loop(context, meter, device);
        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(L10n.t(context, "Test microphone"))
                .setMessage(L10n.t(context, "Speak and you hear yourself the way your LIVE would, with the boost on. Use earbuds so the sound doesn't loop through the phone's speaker."))
                .setView(layout)
                .setPositiveButton(L10n.t(context, "Stop"), null)
                .create();
        dialog.setOnDismissListener(shown -> {
            loop.stop();
            LiveMicrophone.unroute(token);
        });
        // The route goes up first so the recorder below opens on the headset.
        LiveMicrophone.route(token);
        dialog.show();
        SettingsUi.styleStandardAlertDialog(dialog);
        loop.start();
    }

    private static final class Loop implements Runnable {
        private final Context context;
        private final ProgressBar meter;
        private final TextView device;
        private volatile boolean running = true;
        private Thread thread;

        Loop(Context context, ProgressBar meter, TextView device) {
            this.context = context;
            this.meter = meter;
            this.device = device;
        }

        void start() {
            thread = new Thread(this, "HushfeedMicTest");
            thread.start();
        }

        void stop() {
            running = false;
            if (thread != null) thread.interrupt();
        }

        @SuppressLint("MissingPermission") // checked in show()
        @Override
        public void run() {
            AudioRecord record = null;
            AudioTrack track = null;
            try {
                AudioDeviceInfo headset = awaitHeadset();
                if (!running) return;
                int source = LiveMicrophone.captureSource(MediaRecorder.AudioSource.MIC);
                int recordSize = Math.max(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT), RATE / 5 * 2);
                record = new AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, recordSize);
                int trackSize = Math.max(AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT), RATE / 5 * 2);
                track = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setSampleRate(RATE)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .build())
                        .setBufferSizeInBytes(trackSize)
                        .build();
                if (headset != null) {
                    record.setPreferredDevice(headset);
                }
                // The route can still move after the start, so the label follows it. The listener
                // and AudioRouting are API 24, so API 23 keeps the label the start gave it.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    record.addOnRoutingChangedListener(
                            (android.media.AudioRouting.OnRoutingChangedListener) routing -> showDevice(routing.getRoutedDevice()),
                            new Handler(Looper.getMainLooper()));
                }
                record.startRecording();
                track.play();
                showDevice(record.getRoutedDevice());

                float floor = LiveMicrophone.noiseFloor();
                LiveDenoiser denoiser = floor > 0 ? new LiveDenoiser(RATE, floor) : null;
                float gain = LiveMicrophone.boost();
                short[] frame = new short[RATE / 50];
                while (running) {
                    int read = record.read(frame, 0, frame.length);
                    if (read <= 0) continue;
                    int peak = LiveMicrophone.clean(ShortBuffer.wrap(frame, 0, read), 1, denoiser, gain);
                    track.write(frame, 0, read);
                    int level = peak * 100 / Short.MAX_VALUE;
                    Utils.runOnMainThread(() -> meter.setProgress(level));
                }
            } catch (RuntimeException failure) {
                Logger.printException(() -> "The microphone test could not run", failure);
                Utils.runOnMainThread(() -> device.setText(L10n.t(context, "The microphone couldn't start. Close apps that use it and try again.")));
            } finally {
                if (record != null) record.release();
                if (track != null) track.release();
            }
        }

        /**
         * Waits until Android has made the headset the call device, then returns its microphone,
         * or null if there is no headset route. Opening the recorder before that records from
         * the phone.
         */
        private AudioDeviceInfo awaitHeadset() {
            // No headset to wait for: the switch is off or none is connected for calls.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !LiveMicrophone.headsetForCalls()) return null;
            AudioManager manager = context.getSystemService(AudioManager.class);
            if (manager == null) return null;
            long deadline = SystemClock.uptimeMillis() + HEADSET_WAIT_MS;
            for (int tries = 0; running && SystemClock.uptimeMillis() < deadline; tries++) {
                // A request made while the last route was still closing can be dropped; ask again.
                if (tries % 10 == 9) LiveMicrophone.refreshRoute();
                AudioDeviceInfo current = manager.getCommunicationDevice();
                if (manager.getMode() == AudioManager.MODE_IN_COMMUNICATION && isHeadset(current)) {
                    for (AudioDeviceInfo input : manager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                        if (input.getType() == current.getType()) return input;
                    }
                }
                SystemClock.sleep(50);
            }
            return null;
        }

        private static boolean isHeadset(AudioDeviceInfo device) {
            int type = device == null ? -1 : device.getType();
            return type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || type == AudioDeviceInfo.TYPE_BLE_HEADSET;
        }

        private void showDevice(AudioDeviceInfo routed) {
            boolean headset = isHeadset(routed);
            String text = L10n.t(context, headset ? "Using the Bluetooth headset" : "Using the phone's microphone");
            Utils.runOnMainThread(() -> device.setText(text));
        }
    }
}
