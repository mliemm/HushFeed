/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.live;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.RequiresApi;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.tiktok.settings.Settings;

/**
 * The host side of a LIVE: which device captures, whether the LIVE engine isolates background
 * noise, and whether push to talk keeps the microphone silent between presses.
 *
 * <p>The recording bridge calls {@link #begin} before the engine starts, {@link #started} once
 * the native start returned success, and {@link #end} for every stop or release, including the
 * stop the engine schedules itself.
 */
public final class LiveMicrophone {
    private static final Set<Object> started = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Set<Object> pending = Collections.newSetFromMap(new IdentityHashMap<>());
    // Java recorders whose frames came through on a LIVE screen: push to talk can silence these.
    private static final Set<Object> heard = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Map<String, Method> METHODS = new ConcurrentHashMap<>();

    private static volatile boolean noiseSuppression;
    private static volatile boolean pushToTalk;
    private static volatile boolean talking;
    private static volatile boolean pendingPushToTalk;
    private static byte[] silence;

    private LiveMicrophone() {
    }

    public static boolean begin(Object recorder) {
        boolean pendingAdded = false;
        synchronized (started) {
            if (Settings.LIVE_PUSH_TO_TALK.get() && !started.contains(recorder)) {
                pendingAdded = pending.add(recorder);
                pendingPushToTalk = !pending.isEmpty();
            }
        }
        boolean routeAdded = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && Route.begin(recorder);
        return pendingAdded || routeAdded;
    }

    /**
     * A Lyrax capture outside the engine module {@link #begin} follows is starting: the Java
     * recorder picking its source, or a native capture start in the audio core, live core or
     * interact client. In communication mode Android routes their microphone input to the
     * communication device.
     */
    public static void route(Object recorder) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            boolean started = Route.begin(recorder);
            Logger.printInfo(() -> "LIVE capture started in " + recorder.getClass().getName()
                    + (started ? ", Bluetooth route on" : ", no Bluetooth route"));
        }
    }

    static final String FORCE_MEDIA_MODE = "adm_audio_player_force_media_mode";
    static final String RECORDING_TYPE = "adm_recording_type";
    static final String JAVA_RECORDER = "audiorecord";
    static final String HEADSET_NOISE_SUPPRESSION = "adm_enable_ns_on_headset";

    /**
     * Lyrax sets up a LIVE's audio engine through a TEBundle. By default the engine is forced
     * into media mode and records through native OpenSL ES, where the call route never reaches
     * the microphone. With a headset available for calls, the engine runs in its VoIP mode and
     * records through the Java recorder, whose source and route this class controls.
     */
    public static boolean bundleBool(String key, boolean value) {
        // TikTok skips its own noise suppression on a headset unless the server says otherwise.
        if (!value && HEADSET_NOISE_SUPPRESSION.equals(key) && Settings.LIVE_SOUND_ISOLATION.get()) {
            return true;
        }
        if (value && FORCE_MEDIA_MODE.equals(key) && headsetForCalls()) {
            Logger.printInfo(() -> "LIVE audio engine set to VoIP mode for the Bluetooth headset");
            return false;
        }
        return value;
    }

    public static String bundleString(String key, String value) {
        // Push to talk can only silence the Java recorder, so it needs it with any microphone.
        if (RECORDING_TYPE.equals(key) && !JAVA_RECORDER.equals(value)
                && (Settings.LIVE_PUSH_TO_TALK.get() || headsetForCalls())) {
            Logger.printInfo(() -> "LIVE audio engine records through the Java recorder instead of " + value);
            return JAVA_RECORDER;
        }
        return value;
    }

    static boolean headsetForCalls() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !Settings.LIVE_BLUETOOTH_MICROPHONE.get()) {
            return false;
        }
        try {
            Context context = Utils.getContext();
            AudioManager manager = context == null ? null : context.getSystemService(AudioManager.class);
            if (manager == null) {
                return false;
            }
            for (AudioDeviceInfo device : manager.getAvailableCommunicationDevices()) {
                int type = device.getType();
                if (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                    return true;
                }
            }
        } catch (RuntimeException failure) {
            Logger.printException(() -> "Could not list the Bluetooth headsets for the LIVE", failure);
        }
        return false;
    }

    /** Lyrax's audio router code for a Bluetooth headset, which it routes through SCO. */
    static final int ROUTER_BLUETOOTH_HEADSET = 8;

    /**
     * Lyrax's audio router asks for a device and a media mode. In media mode it puts the call
     * mode back to normal and stops SCO, which takes the headset's microphone away again. While
     * a headset carries a capture, the router is asked for the headset in communication mode.
     */
    public static int routerDevice(int device) {
        if (!headsetCaptures()) {
            return device;
        }
        Logger.printInfo(() -> "LIVE audio router asked for device " + device + ", routed to the Bluetooth headset");
        return ROUTER_BLUETOOTH_HEADSET;
    }

    public static boolean routerMediaMode(boolean mediaMode) {
        if (headsetCaptures()) {
            return false;
        }
        return mediaMode || listeningOnHeadset();
    }

    /**
     * Every audio mode change TikTok asks for, from the router or the native engine, which asks
     * again as other participants connect and leave. With a headset on a LIVE screen the mode
     * follows the headset route instead: call mode while it is held, media mode while listening.
     */
    public static int audioMode(int mode) {
        if (mode != AudioManager.MODE_NORMAL && mode != AudioManager.MODE_IN_COMMUNICATION) {
            return mode;
        }
        if (headsetCaptures()) {
            return AudioManager.MODE_IN_COMMUNICATION;
        }
        return listeningOnHeadset() ? AudioManager.MODE_NORMAL : mode;
    }

    private static boolean listeningOnHeadset() {
        return headsetForCalls() && isLiveScreen(Utils.getVisibleActivity());
    }

    private static boolean headsetCaptures() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && Route.isSelected();
    }

    /** Asks for the headset route again, for a capture that found it not connected yet. */
    static void refreshRoute() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Route.refresh();
        }
    }

    /** A capture {@link #route} followed is stopping or being released. */
    public static void unroute(Object recorder) {
        boolean silent;
        synchronized (started) {
            silent = heard.remove(recorder) && heard.isEmpty() && started.isEmpty();
        }
        if (silent) {
            stopPushToTalk();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Route.end(recorder);
            Logger.printInfo(() -> "LIVE capture ended in " + recorder.getClass().getName());
        }
    }

    /** The engine has started; the settings that run on top of capture can be applied now. */
    public static void started(Object recorder) {
        boolean first;
        synchronized (started) {
            first = started.add(recorder);
        }
        if (!first) {
            return;
        }
        if (Settings.LIVE_SOUND_ISOLATION.get()) {
            noiseSuppression = true;
            invoke(recorder, "enableAudioNoiseDetectionCfg", new Class<?>[]{boolean.class}, true);
            invoke(recorder, "enableANS", new Class<?>[]{boolean.class}, true);
        }
        if (Settings.LIVE_PUSH_TO_TALK.get()) {
            pushToTalk = true;
            talking = false;
            LivePushToTalk.start();
        }
        synchronized (started) {
            pending.remove(recorder);
            pendingPushToTalk = !pending.isEmpty();
        }
    }

    public static void end(Object recorder) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Route.end(recorder);
        }
        boolean last;
        synchronized (started) {
            pending.remove(recorder);
            pendingPushToTalk = !pending.isEmpty();
            started.remove(recorder);
            last = started.isEmpty();
        }
        if (!last) {
            return;
        }
        boolean silent;
        synchronized (started) {
            silent = heard.isEmpty();
        }
        if (noiseSuppression) {
            noiseSuppression = false;
            invoke(recorder, "enableANS", new Class<?>[]{boolean.class}, false);
            invoke(recorder, "enableAudioNoiseDetectionCfg", new Class<?>[]{boolean.class}, false);
        }
        if (silent) {
            stopPushToTalk();
        }
    }

    private static void stopPushToTalk() {
        if (pushToTalk) {
            pushToTalk = false;
            talking = false;
            LivePushToTalk.stop();
        }
    }

    /**
     * A voice chat or guest seat captures without {@link #started}, so the first frame a Java
     * recorder hands over on a LIVE screen turns push to talk on, before that frame is sent.
     */
    private static void armPushToTalk(Object recorder) {
        if (!Settings.LIVE_PUSH_TO_TALK.get() || !isLiveScreen(Utils.getVisibleActivity())) {
            return;
        }
        synchronized (started) {
            if (!heard.add(recorder)) {
                return;
            }
        }
        if (!pushToTalk) {
            talking = false;
            pushToTalk = true;
            LivePushToTalk.start();
        }
    }

    /** TikTok's LIVE room and broadcast screens, as a host, guest or viewer. */
    static boolean isLiveScreen(Activity activity) {
        return activity != null && activity.getClass().getName().startsWith("com.ss.android.ugc.aweme.live.");
    }

    /** True while push to talk is on and the button is not held. */
    public static boolean isSilent() {
        return pendingPushToTalk || (pushToTalk && !talking);
    }

    public static void setTalking(boolean value) {
        talking = value;
    }

    /**
     * The engine's Java recorder hands each captured frame to this before the encoder sees it,
     * with the buffer it read into. Push to talk zeroes
     * the frame between presses; the app's own mute still zeroes it when TikTok is muted.
     */
    public static void processRecord(Object recorder) {
        ByteBuffer buffer;
        AudioRecord record;
        try {
            Class<?> type = recorder.getClass();
            if (bufferField == null) {
                bufferField = type.getField("byteBuffer");
                recordField = type.getField("audioRecord");
            }
            buffer = (ByteBuffer) bufferField.get(recorder);
            record = (AudioRecord) recordField.get(recorder);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            Logger.printException(() -> "Could not read the LIVE recorder's buffer", failure);
            return;
        }
        armPushToTalk(recorder);
        processFrame(buffer, record == null ? 0 : record.getSampleRate(),
                record == null ? 1 : record.getChannelCount());
    }

    // The recorder is Lyrax's WebRtcAudioRecord; the extension compiles without it.
    private static Field bufferField;
    private static Field recordField;

    // Only the recorder thread touches this.
    private static LiveDenoiser liveDenoiser;

    /** A {@code rate} of 0 means the format is unknown, so the noise suppression is skipped. */
    static void processFrame(ByteBuffer buffer, int rate, int channels) {
        if (buffer == null) {
            return;
        }
        if (!isSilent()) {
            float gain = boost();
            float floor = noiseFloor();
            LiveDenoiser denoiser = null;
            if (floor > 0 && rate > 0) {
                denoiser = liveDenoiser;
                if (denoiser == null || denoiser.rate != rate || denoiser.floor != floor) {
                    denoiser = new LiveDenoiser(rate, floor);
                    liveDenoiser = denoiser;
                }
            }
            if (gain != 1f || denoiser != null) {
                // The recorder reads 16-bit PCM into the buffer in the phone's own byte order.
                ByteBuffer samples = buffer.duplicate();
                samples.clear();
                clean(samples.order(ByteOrder.nativeOrder()).asShortBuffer(), channels, denoiser, gain);
            }
            return;
        }
        int capacity = buffer.capacity();
        byte[] zeros = silence;
        if (zeros == null || zeros.length != capacity) {
            zeros = new byte[capacity];
            silence = zeros;
        }
        buffer.clear();
        buffer.put(zeros);
    }

    public static final String[] BOOST_LABELS = {"Off", "1.5x", "2x", "3x", "4x"};
    public static final String[] BOOST_VALUES = {"100", "150", "200", "300", "400"};

    /** The microphone boost as a factor, 1 when it is off or the saved value is not a choice. */
    public static float boost() {
        String value = Settings.LIVE_MIC_BOOST.get();
        for (String choice : BOOST_VALUES) {
            if (choice.equals(value)) {
                return Integer.parseInt(choice) / 100f;
            }
        }
        return 1f;
    }

    public static final String[] NOISE_LABELS = {"Off", "Standard", "Strong"};
    public static final String[] NOISE_VALUES = {"off", "standard", "strong"};

    /** The level the noise suppression leaves the noise at, as a gain; 0 when it is off. */
    static float noiseFloor() {
        String value = Settings.LIVE_NOISE_SUPPRESSION.get();
        if (NOISE_VALUES[1].equals(value)) return LiveDenoiser.STANDARD;
        if (NOISE_VALUES[2].equals(value)) return LiveDenoiser.STRONG;
        return 0;
    }

    /**
     * Suppresses the noise with {@code denoiser} when there is one, then applies the boost, and
     * returns the loudest sample for a level meter. Interleaved channels are mixed to one.
     */
    static int clean(ShortBuffer samples, int channels, LiveDenoiser denoiser, float gain) {
        if (denoiser != null && channels > 0) {
            int end = samples.limit();
            for (int i = samples.position(); i + channels <= end; i += channels) {
                int sum = 0;
                for (int c = 0; c < channels; c++) sum += samples.get(i + c);
                short out = denoiser.next((short) (sum / channels));
                for (int c = 0; c < channels; c++) samples.put(i + c, out);
            }
        }
        return amplify(samples, gain);
    }

    /**
     * Multiplies each sample by {@code gain}, clamped to the 16-bit range, and returns the
     * loudest sample afterwards (0 to 32767) for a level meter.
     */
    // ponytail: hard clipping at full scale; a soft limiter if 3x and 4x sound harsh.
    public static int amplify(ShortBuffer samples, float gain) {
        int peak = 0;
        int end = samples.limit();
        for (int i = samples.position(); i < end; i++) {
            int value = Math.round(samples.get(i) * gain);
            if (value > Short.MAX_VALUE) value = Short.MAX_VALUE;
            else if (value < Short.MIN_VALUE) value = Short.MIN_VALUE;
            if (gain != 1f) samples.put(i, (short) value);
            int level = Math.min(Math.abs(value), Short.MAX_VALUE);
            if (level > peak) peak = level;
        }
        return peak;
    }

    public static int captureSource(int source) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && Route.isSelected()) {
            switch (source) {
                case MediaRecorder.AudioSource.DEFAULT:
                case MediaRecorder.AudioSource.MIC:
                case MediaRecorder.AudioSource.CAMCORDER:
                case MediaRecorder.AudioSource.VOICE_RECOGNITION:
                case MediaRecorder.AudioSource.UNPROCESSED:
                case MediaRecorder.AudioSource.VOICE_PERFORMANCE:
                    return MediaRecorder.AudioSource.VOICE_COMMUNICATION;
            }
        }
        return source;
    }

    /**
     * Calls one of the engine's public controls. The recorder is the audio engine's own module;
     * the extension compiles separately, so the methods are reached by name.
     */
    private static void invoke(Object recorder, String name, Class<?>[] parameters, Object value) {
        try {
            String key = name + java.util.Arrays.toString(parameters);
            Method method = METHODS.get(key);
            if (method == null) {
                method = recorder.getClass().getMethod(name, parameters);
                method.setAccessible(true);
                METHODS.put(key, method);
            }
            method.invoke(recorder, value);
        } catch (Throwable failure) {
            Logger.printException(() -> "Could not call the LIVE audio control " + name, failure);
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private static final class Route {
        private static final Set<Object> active = Collections.newSetFromMap(new IdentityHashMap<>());
        private static final AudioDeviceCallback devices = new AudioDeviceCallback() {
            @Override
            public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
                refresh();
            }

            @Override
            public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
                refresh();
            }
        };

        // A LIVE screen sits in {@code active} beside its captures, so leaving the mic seat
        // keeps the call mode and only leaving the room releases it.
        private static final Application.ActivityLifecycleCallbacks leaving =
                new Application.ActivityLifecycleCallbacks() {
                    @Override public void onActivityDestroyed(Activity activity) {
                        end(activity);
                    }

                    @Override public void onActivityCreated(Activity activity, Bundle state) { }
                    @Override public void onActivityStarted(Activity activity) { }
                    @Override public void onActivityResumed(Activity activity) { }
                    @Override public void onActivityPaused(Activity activity) { }
                    @Override public void onActivityStopped(Activity activity) { }
                    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
                };
        private static Application watched;

        private static AudioManager audio;
        private static boolean listening;
        private static boolean ownsMode;
        private static boolean ownsDevice;
        private static int selectedDevice = -1;

        static synchronized boolean begin(Object recorder) {
            if (!Settings.LIVE_BLUETOOTH_MICROPHONE.get() || active.contains(recorder)) {
                return false;
            }
            try {
                if (audio == null) {
                    Context context = Utils.getContext();
                    if (context == null) {
                        return false;
                    }
                    audio = context.getSystemService(AudioManager.class);
                    if (audio == null) {
                        return false;
                    }
                    audio.registerAudioDeviceCallback(devices, new Handler(Looper.getMainLooper()));
                    listening = true;
                }
                active.add(recorder);
                holdForRoom();
                refresh();
                return true;
            } catch (RuntimeException failure) {
                Logger.printException(() -> "Could not start LIVE Bluetooth routing", failure);
                if (active.isEmpty()) {
                    close();
                }
                return false;
            }
        }

        private static void holdForRoom() {
            Activity screen = Utils.getVisibleActivity();
            if (!isLiveScreen(screen) || screen.isDestroyed()) {
                return;
            }
            if (watched != screen.getApplication()) {
                watched = screen.getApplication();
                watched.registerActivityLifecycleCallbacks(leaving);
            }
            active.add(screen);
        }

        static synchronized void end(Object recorder) {
            if (active.remove(recorder) && active.isEmpty()) {
                close();
            }
        }

        static synchronized boolean isSelected() {
            return selectedDevice != -1;
        }

        static synchronized void refresh() {
            if (active.isEmpty()) {
                return;
            }
            try {
                int mode = audio.getMode();
                if (!Settings.LIVE_BLUETOOTH_MICROPHONE.get()
                        || (mode != AudioManager.MODE_NORMAL
                        && mode != AudioManager.MODE_IN_COMMUNICATION)) {
                    clearSelection();
                    return;
                }

                AudioDeviceInfo current = audio.getCommunicationDevice();
                AudioDeviceInfo headset = null;
                for (AudioDeviceInfo device : audio.getAvailableCommunicationDevices()) {
                    int type = device.getType();
                    if (type != AudioDeviceInfo.TYPE_BLE_HEADSET && type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                        continue;
                    }
                    if (mode == AudioManager.MODE_IN_COMMUNICATION && current != null
                            && current.getId() == device.getId()) {
                        selectedDevice = device.getId();
                        return;
                    }
                    if (headset == null || type == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                        headset = device;
                    }
                }
                if (headset == null) {
                    clearSelection();
                    return;
                }
                if (mode == AudioManager.MODE_IN_COMMUNICATION && headset.getId() == selectedDevice && ownsDevice) {
                    return;
                }
                if (mode == AudioManager.MODE_NORMAL) {
                    audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
                    ownsMode = true;
                }
                if (audio.setCommunicationDevice(headset)) {
                    selectedDevice = headset.getId();
                    ownsDevice = true;
                    final int type = headset.getType();
                    Logger.printInfo(() -> "Requested LIVE Bluetooth audio device type " + type);
                } else {
                    clearSelection();
                    Logger.printInfo(() -> "Android declined the LIVE Bluetooth audio route");
                }
            } catch (RuntimeException failure) {
                clearSelection();
                Logger.printException(() -> "Could not select a LIVE Bluetooth audio route", failure);
            }
        }

        private static void clearSelection() {
            selectedDevice = -1;
            if (ownsDevice) {
                ownsDevice = false;
                try {
                    audio.clearCommunicationDevice();
                } catch (RuntimeException failure) {
                    Logger.printException(() -> "Could not clear the LIVE Bluetooth audio route", failure);
                }
            }
            if (ownsMode) {
                ownsMode = false;
                try {
                    audio.setMode(AudioManager.MODE_NORMAL);
                } catch (RuntimeException failure) {
                    Logger.printException(() -> "Could not restore the audio mode after LIVE", failure);
                }
            }
        }

        private static void close() {
            clearSelection();
            if (listening) {
                listening = false;
                try {
                    audio.unregisterAudioDeviceCallback(devices);
                } catch (RuntimeException failure) {
                    Logger.printException(() -> "Could not unregister the LIVE audio device callback", failure);
                }
            }
            audio = null;
        }
    }
}
