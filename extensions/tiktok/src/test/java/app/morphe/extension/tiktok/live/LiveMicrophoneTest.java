package app.morphe.extension.tiktok.live;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaRecorder.AudioSource;
import android.os.Looper;
import android.app.Activity;
import android.view.KeyEvent;
import android.view.Window;

import app.morphe.extension.shared.Utils;
import app.morphe.extension.tiktok.settings.Settings;

import com.ss.android.ugc.aweme.live.LivePlayActivity;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.AudioDeviceInfoBuilder;
import org.robolectric.shadows.ShadowAudioManager;

import java.nio.ByteBuffer;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class LiveMicrophoneTest {
    private final Object first = new Object();
    private final Object second = new Object();
    private AudioManager audio;
    private ShadowAudioManager shadowAudio;

    @Before public void setUp() {
        Context context = RuntimeEnvironment.getApplication();
        Utils.setContext(context);
        audio = context.getSystemService(AudioManager.class);
        shadowAudio = shadowOf(audio);
        Settings.LIVE_BLUETOOTH_MICROPHONE.save(true);
        Settings.LIVE_SOUND_ISOLATION.save(false);
        Settings.LIVE_PUSH_TO_TALK.save(false);
    }

    @After public void tearDown() {
        LiveMicrophone.end(first);
        LiveMicrophone.end(second);
        shadowOf(Looper.getMainLooper()).idle();
        Settings.LIVE_BLUETOOTH_MICROPHONE.save(false);
        Settings.LIVE_SOUND_ISOLATION.save(false);
        Settings.LIVE_PUSH_TO_TALK.save(false);
    }

    @Test public void classicHeadsetUsesVoiceCaptureUntilTheLastRecorderEnds() {
        AudioDeviceInfo headset = availableDevice(AudioDeviceInfo.TYPE_BLUETOOTH_SCO);
        assertTrue(LiveMicrophone.begin(first));
        assertTrue(LiveMicrophone.begin(second));
        assertFalse(LiveMicrophone.begin(first));
        assertSame(headset, audio.getCommunicationDevice());
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, audio.getMode());
        assertEquals(AudioSource.VOICE_COMMUNICATION, LiveMicrophone.captureSource(AudioSource.CAMCORDER));
        assertEquals(AudioSource.REMOTE_SUBMIX, LiveMicrophone.captureSource(AudioSource.REMOTE_SUBMIX));

        LiveMicrophone.end(first);
        assertSame(headset, audio.getCommunicationDevice());
        LiveMicrophone.end(second);
        assertNull(audio.getCommunicationDevice());
        assertEquals(AudioManager.MODE_NORMAL, audio.getMode());
        assertEquals(AudioSource.CAMCORDER, LiveMicrophone.captureSource(AudioSource.CAMCORDER));
    }

    @Test public void aVoiceChatRecorderRoutesWithoutTheEngineStart() {
        AudioDeviceInfo headset = availableDevice(AudioDeviceInfo.TYPE_BLUETOOTH_SCO);
        LiveMicrophone.route(first);
        assertSame(headset, audio.getCommunicationDevice());
        assertEquals(AudioSource.VOICE_COMMUNICATION, LiveMicrophone.captureSource(AudioSource.MIC));

        LiveMicrophone.unroute(first);
        assertNull(audio.getCommunicationDevice());
        assertEquals(AudioManager.MODE_NORMAL, audio.getMode());
        assertEquals(AudioSource.MIC, LiveMicrophone.captureSource(AudioSource.MIC));
    }

    @Test public void theAudioRouterKeepsTheHeadsetWhileItCarriesACapture() {
        assertEquals(2, LiveMicrophone.routerDevice(2));
        assertTrue(LiveMicrophone.routerMediaMode(true));

        availableDevice(AudioDeviceInfo.TYPE_BLUETOOTH_SCO);
        LiveMicrophone.route(first);
        assertEquals(LiveMicrophone.ROUTER_BLUETOOTH_HEADSET, LiveMicrophone.routerDevice(2));
        assertFalse(LiveMicrophone.routerMediaMode(true));

        LiveMicrophone.unroute(first);
        assertEquals(16, LiveMicrophone.routerDevice(16));
        assertTrue(LiveMicrophone.routerMediaMode(true));
    }

    @Test public void aHeadsetSetsTheEngineUpInVoipModeWithTheJavaRecorder() {
        assertTrue("no headset, media mode stays", LiveMicrophone.bundleBool(LiveMicrophone.FORCE_MEDIA_MODE, true));
        assertEquals("opensles", LiveMicrophone.bundleString(LiveMicrophone.RECORDING_TYPE, "opensles"));

        availableDevice(AudioDeviceInfo.TYPE_BLUETOOTH_SCO);
        assertFalse(LiveMicrophone.bundleBool(LiveMicrophone.FORCE_MEDIA_MODE, true));
        assertEquals("audiorecord", LiveMicrophone.bundleString(LiveMicrophone.RECORDING_TYPE, "opensles"));
        assertTrue("other keys pass", LiveMicrophone.bundleBool("adm_enable_ns", true));
        assertEquals("opensles", LiveMicrophone.bundleString("adm_player_type", "opensles"));

        Settings.LIVE_BLUETOOTH_MICROPHONE.save(false);
        assertTrue("switched off, media mode stays", LiveMicrophone.bundleBool(LiveMicrophone.FORCE_MEDIA_MODE, true));
        assertEquals("opensles", LiveMicrophone.bundleString(LiveMicrophone.RECORDING_TYPE, "opensles"));
    }

    @Test public void theBoostScalesSamplesAndClipsAtFullScale() {
        Settings.LIVE_MIC_BOOST.save("200");
        try {
            assertEquals(2f, LiveMicrophone.boost(), 0f);
            java.nio.ShortBuffer samples = java.nio.ShortBuffer.wrap(new short[]{1000, -1000, 20000, -20000, 0});
            assertEquals("the loudest sample after the boost", Short.MAX_VALUE, LiveMicrophone.amplify(samples, LiveMicrophone.boost()));
            assertEquals(2000, samples.get(0));
            assertEquals(-2000, samples.get(1));
            assertEquals(Short.MAX_VALUE, samples.get(2));
            assertEquals(Short.MIN_VALUE, samples.get(3));
            assertEquals(0, samples.get(4));

            Settings.LIVE_MIC_BOOST.save("not a choice");
            assertEquals("an unknown value is no boost", 1f, LiveMicrophone.boost(), 0f);
            java.nio.ShortBuffer quiet = java.nio.ShortBuffer.wrap(new short[]{1200, -300});
            assertEquals("no boost still measures the level", 1200, LiveMicrophone.amplify(quiet, 1f));
            assertEquals(1200, quiet.get(0));
        } finally {
            Settings.LIVE_MIC_BOOST.resetToDefault();
        }
    }

    @Test public void theBoostReachesTheFramesTheRecorderHandsOver() {
        Settings.LIVE_MIC_BOOST.save("300");
        try {
            ByteBuffer frame = ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder());
            frame.putShort(0, (short) 100);
            frame.putShort(2, (short) -100);
            frame.position(4);
            LiveMicrophone.processFrame(frame, 0, 1);
            assertEquals(300, frame.getShort(0));
            assertEquals(-300, frame.getShort(2));
            assertEquals("the recorder's own position is left alone", 4, frame.position());
        } finally {
            Settings.LIVE_MIC_BOOST.resetToDefault();
        }
    }

    @Test public void theRecorderHandsItsOwnBufferOver() {
        Settings.LIVE_MIC_BOOST.save("200");
        try {
            FakeRecorder recorder = new FakeRecorder();
            recorder.byteBuffer.putShort(0, (short) 50);
            LiveMicrophone.processRecord(recorder);
            assertEquals(100, recorder.byteBuffer.getShort(0));
        } finally {
            Settings.LIVE_MIC_BOOST.resetToDefault();
        }
    }

    @Test public void noiseSuppressionReachesTheFramesTheRecorderHandsOver() {
        Settings.LIVE_NOISE_SUPPRESSION.save("strong");
        try {
            java.util.Random random = new java.util.Random(4);
            ByteBuffer frame = ByteBuffer.allocateDirect(320).order(java.nio.ByteOrder.nativeOrder());
            double sum = 0;
            int counted = 0;
            for (int block = 0; block < 200; block++) {
                for (int i = 0; i < 160; i++) frame.putShort(i * 2, (short) (random.nextGaussian() * 1000));
                LiveMicrophone.processFrame(frame, 16000, 1);
                if (block < 100) continue;
                for (int i = 0; i < 160; i++) sum += Math.pow(frame.getShort(i * 2), 2);
                counted += 160;
            }
            assertTrue("noise left " + Math.sqrt(sum / counted), Math.sqrt(sum / counted) < 300);

            Settings.LIVE_NOISE_SUPPRESSION.save("off");
            frame.putShort(0, (short) 1000);
            LiveMicrophone.processFrame(frame, 16000, 1);
            assertEquals("off leaves the frame as recorded", 1000, frame.getShort(0));
        } finally {
            Settings.LIVE_NOISE_SUPPRESSION.resetToDefault();
        }
    }

    @Test public void soundIsolationKeepsTikToksNoiseSuppressionOnAHeadset() {
        Settings.LIVE_SOUND_ISOLATION.save(true);
        assertTrue(LiveMicrophone.bundleBool(LiveMicrophone.HEADSET_NOISE_SUPPRESSION, false));
        Settings.LIVE_SOUND_ISOLATION.save(false);
        try {
            assertFalse(LiveMicrophone.bundleBool(LiveMicrophone.HEADSET_NOISE_SUPPRESSION, false));
        } finally {
            Settings.LIVE_SOUND_ISOLATION.resetToDefault();
        }
    }

    @Test public void reconnectSelectsAnLeAudioHeadset() {
        AudioDeviceInfo headset = availableDevice(AudioDeviceInfo.TYPE_BLE_HEADSET);
        assertTrue(LiveMicrophone.begin(first));
        assertSame(headset, audio.getCommunicationDevice());

        shadowAudio.removeAvailableCommunicationDevice(headset, true);
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(audio.getCommunicationDevice());
        assertEquals(AudioManager.MODE_NORMAL, audio.getMode());

        shadowAudio.addAvailableCommunicationDevice(headset, true);
        shadowOf(Looper.getMainLooper()).idle();
        assertSame(headset, audio.getCommunicationDevice());
    }

    @Test public void aRejectedRouteRestoresTheAudioMode() {
        availableDevice(AudioDeviceInfo.TYPE_BLUETOOTH_SCO);
        shadowAudio.lockCommunicationDevice(true);
        assertTrue(LiveMicrophone.begin(first));

        assertNull(audio.getCommunicationDevice());
        assertEquals(AudioManager.MODE_NORMAL, audio.getMode());
        assertEquals(AudioSource.MIC, LiveMicrophone.captureSource(AudioSource.MIC));
    }

    @Test public void settingOffLeavesTheRecorderAndRouteAlone() {
        availableDevice(AudioDeviceInfo.TYPE_BLE_HEADSET);
        Settings.LIVE_BLUETOOTH_MICROPHONE.save(false);
        assertFalse(LiveMicrophone.begin(first));

        assertNull(audio.getCommunicationDevice());
        assertEquals(AudioManager.MODE_NORMAL, audio.getMode());
        assertEquals(AudioSource.MIC, LiveMicrophone.captureSource(AudioSource.MIC));
    }

    @Test public void aPhoneCallKeepsControlOfItsAudio() {
        availableDevice(AudioDeviceInfo.TYPE_BLUETOOTH_SCO);
        audio.setMode(AudioManager.MODE_IN_CALL);
        assertTrue(LiveMicrophone.begin(first));
        assertNull(audio.getCommunicationDevice());
        assertEquals(AudioManager.MODE_IN_CALL, audio.getMode());
        LiveMicrophone.end(first);

        assertNull(audio.getCommunicationDevice());
        assertEquals(AudioManager.MODE_IN_CALL, audio.getMode());
    }

    @Test public void anExistingBluetoothCallRouteStaysSelected() {
        AudioDeviceInfo headset = availableDevice(AudioDeviceInfo.TYPE_BLE_HEADSET);
        audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
        assertTrue(audio.setCommunicationDevice(headset));

        assertTrue(LiveMicrophone.begin(first));
        LiveMicrophone.end(first);
        assertSame(headset, audio.getCommunicationDevice());
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, audio.getMode());
    }

    @Test public void pushToTalkSilencesFramesUntilTheButtonIsHeld() {
        Settings.LIVE_PUSH_TO_TALK.save(true);
        Object recorder = new Object();
        LiveMicrophone.started(recorder);
        shadowOf(Looper.getMainLooper()).idle();

        ByteBuffer frame = ByteBuffer.allocateDirect(16);
        for (int i = 0; i < frame.capacity(); i++) {
            frame.put(i, (byte) (i + 1));
        }
        LiveMicrophone.processFrame(frame, 0, 1);
        for (int i = 0; i < frame.capacity(); i++) {
            assertEquals(0, frame.get(i));
        }

        LiveMicrophone.setTalking(true);
        frame.put(0, (byte) 7);
        LiveMicrophone.processFrame(frame, 0, 1);
        assertEquals(7, frame.get(0));

        LiveMicrophone.setTalking(false);
        LiveMicrophone.processFrame(frame, 0, 1);
        assertEquals(0, frame.get(0));

        LiveMicrophone.end(recorder);
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void pushToTalkSilencesFramesDuringNativeStartAndClearsAfterFailure() {
        Settings.LIVE_BLUETOOTH_MICROPHONE.save(false);
        Settings.LIVE_PUSH_TO_TALK.save(true);
        assertTrue(LiveMicrophone.begin(first));
        ByteBuffer frame = ByteBuffer.allocateDirect(8);
        frame.put(0, (byte) 5);
        LiveMicrophone.processFrame(frame, 0, 1);
        assertEquals(0, frame.get(0));
        LiveMicrophone.end(first);
        frame.put(0, (byte) 5);
        LiveMicrophone.processFrame(frame, 0, 1);
        assertEquals(5, frame.get(0));
    }

    @Test public void pushToTalkDoesNothingWhenTheSettingIsOff() {
        Object recorder = new Object();
        LiveMicrophone.started(recorder);
        shadowOf(Looper.getMainLooper()).idle();

        ByteBuffer frame = ByteBuffer.allocateDirect(8);
        frame.put(0, (byte) 5);
        LiveMicrophone.processFrame(frame, 0, 1);
        assertEquals(5, frame.get(0));

        LiveMicrophone.end(recorder);
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void leavingTheSeatKeepsTheCallModeUntilTheRoomCloses() {
        ActivityController<LivePlayActivity> room = Robolectric.buildActivity(LivePlayActivity.class).setup();
        Utils.setActivity(room.get());
        try {
            AudioDeviceInfo headset = availableDevice(AudioDeviceInfo.TYPE_BLUETOOTH_SCO);
            LiveMicrophone.route(first);
            LiveMicrophone.unroute(first);
            assertSame(headset, audio.getCommunicationDevice());
            assertEquals(AudioManager.MODE_IN_COMMUNICATION, audio.getMode());
            assertFalse(LiveMicrophone.routerMediaMode(true));

            assertEquals("a participant leaving cannot drop the call mode",
                    AudioManager.MODE_IN_COMMUNICATION, LiveMicrophone.audioMode(AudioManager.MODE_NORMAL));
            assertEquals("a phone call's mode passes", AudioManager.MODE_IN_CALL,
                    LiveMicrophone.audioMode(AudioManager.MODE_IN_CALL));

            room.pause().stop().destroy();
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(audio.getCommunicationDevice());
            assertEquals(AudioManager.MODE_NORMAL, audio.getMode());
        } finally {
            Utils.setActivity(null);
        }
    }

    @Test public void aListenerStaysInMediaModeAsParticipantsComeAndGo() {
        availableDevice(AudioDeviceInfo.TYPE_BLUETOOTH_SCO);
        assertEquals("outside a LIVE the engine decides", AudioManager.MODE_IN_COMMUNICATION,
                LiveMicrophone.audioMode(AudioManager.MODE_IN_COMMUNICATION));
        ActivityController<LivePlayActivity> room = Robolectric.buildActivity(LivePlayActivity.class).setup();
        Utils.setActivity(room.get());
        try {
            assertEquals(AudioManager.MODE_NORMAL, LiveMicrophone.audioMode(AudioManager.MODE_IN_COMMUNICATION));
            assertTrue(LiveMicrophone.routerMediaMode(false));
        } finally {
            Utils.setActivity(null);
            room.pause().stop().destroy();
        }
    }

    @Test public void aGuestSeatGetsPushToTalkFromItsFirstFrame() {
        Settings.LIVE_PUSH_TO_TALK.save(true);
        Settings.LIVE_BLUETOOTH_MICROPHONE.save(false);
        assertEquals("push to talk needs the Java recorder without a headset too",
                "audiorecord", LiveMicrophone.bundleString(LiveMicrophone.RECORDING_TYPE, "opensles"));
        ActivityController<LivePlayActivity> room = Robolectric.buildActivity(LivePlayActivity.class).setup();
        Utils.setActivity(room.get());
        FakeRecorder recorder = new FakeRecorder();
        try {
            recorder.byteBuffer.putShort(0, (short) 50);
            LiveMicrophone.processRecord(recorder);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(0, recorder.byteBuffer.getShort(0));

            Window window = room.get().getWindow();
            window.getCallback().dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP));
            recorder.byteBuffer.putShort(0, (short) 50);
            LiveMicrophone.processRecord(recorder);
            assertEquals("Volume Up opens the microphone", 50, recorder.byteBuffer.getShort(0));

            LiveMicrophone.unroute(recorder);
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(LiveMicrophone.isSilent());
        } finally {
            LiveMicrophone.unroute(recorder);
            shadowOf(Looper.getMainLooper()).idle();
            Utils.setActivity(null);
            room.pause().stop().destroy();
        }
    }

    @Test public void soundIsolationUsesTheEngineNoiseSuppression() {
        Settings.LIVE_SOUND_ISOLATION.save(true);
        FakeAudioDevice recorder = new FakeAudioDevice();
        LiveMicrophone.started(recorder);
        shadowOf(Looper.getMainLooper()).idle();

        assertTrue(recorder.configuration);
        assertTrue(recorder.suppression);

        LiveMicrophone.end(recorder);
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(recorder.configuration);
        assertFalse(recorder.suppression);
    }

    public static final class TestActivity extends Activity {
    }

    public static final class FakeRecorder {
        public ByteBuffer byteBuffer = ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder());
        public android.media.AudioRecord audioRecord;
    }

    public static final class FakeAudioDevice {
        public boolean configuration;
        public boolean suppression;

        public void enableAudioNoiseDetectionCfg(boolean value) {
            configuration = value;
        }

        public void enableANS(boolean value) {
            suppression = value;
        }
    }

    private AudioDeviceInfo availableDevice(int type) {
        AudioDeviceInfo device = AudioDeviceInfoBuilder.newBuilder().setType(type).build();
        shadowAudio.setAvailableCommunicationDevices(List.of(device));
        return device;
    }
}
