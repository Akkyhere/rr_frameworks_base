/*
 * Copyright (C) 2026 AlphaDroid
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.server.soundtrigger_middleware;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.media.AudioManager;
import android.media.soundtrigger.ModelParameterRange;
import android.media.soundtrigger.PhraseRecognitionExtra;
import android.media.soundtrigger.PhraseSoundModel;
import android.media.soundtrigger.Properties;
import android.media.soundtrigger.RecognitionConfig;
import android.media.soundtrigger.RecognitionEvent;
import android.media.soundtrigger.RecognitionStatus;
import android.media.soundtrigger.SoundModel;
import android.media.soundtrigger.SoundModelType;
import android.media.soundtrigger_middleware.PhraseRecognitionEventSys;
import android.media.soundtrigger_middleware.RecognitionEventSys;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SharedMemory;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.SystemProperties;
import android.provider.Settings;
import android.system.ErrnoException;
import android.util.Slog;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.os.BackgroundThread;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

/**
 * Serves the ambient music model in software, forwarding every other model to the real HAL.
 *
 * <p>The model this intercepts is a TFLite blob built for a specific vendor's DSP, and no other
 * DSP will load it. The recognition it drives is not the DSP's either: the ambient music app opens
 * the mic itself once triggered and matches against its own catalogue on the CPU. All the sound
 * trigger layer ever contributes is the moment - so serving that moment here costs nothing the DSP
 * was providing, and works on any device with a microphone.
 *
 * <p>No detection happens here or anywhere else on such a device. Waking the app on a timer means
 * it also listens to empty rooms, which a real always-on model would have skipped. The gate below
 * is what keeps that bounded: it is user consent, and nothing listens without it. The timer also
 * sits out battery saver and slows down in Doze.
 *
 * <p>Where the audio DSP can tell music from other sound, as Qualcomm's audio context detector
 * can, the timer runs only while it hears music: silence and talk cost no wakeups, and a song
 * starting is heard at once.
 *
 * <p>That consent is read here, from the Secure setting, because this is what owns the
 * microphone. It used to arrive as a system property written by the app that renders the
 * results, which made a display surface the thing deciding whether the mic ran -- its teardown
 * disarmed recognition, and nothing re-armed it if that surface never came back.
 */
class SoftwareMusicHal implements ISoundTriggerHal {
    private static final String TAG = "SoftwareMusicHal";

    /** Pixel Now Playing music_detector. Its own DSP is the only one that can load the blob. */
    private static final String MUSIC_MODEL_VENDOR_UUID =
            "9f6ad62a-1f0b-11e7-87c5-40a8f03d3f15";

    /** User consent, read straight from the setting; nothing listens while this is false. */
    private static final String GATE_SETTING = "now_playing_enabled";

    private static final String POLL_INTERVAL_PROP = "sys.now_playing.poll_ms";
    private static final int DEFAULT_POLL_INTERVAL_MILLIS = 45_000;
    private static final int MIN_POLL_INTERVAL_MILLIS = 10_000;
    /** Doze means the phone has lain still with the screen off for a while; songs last minutes. */
    private static final int IDLE_POLL_INTERVAL_MILLIS = 180_000;
    /** Keeps the phone awake from a trigger until the app has the mic open. */
    private static final long TRIGGER_WAKE_MILLIS = 10_000;

    /** Kept clear of the vendor's handle space, which counts up from zero. */
    private static final int HANDLE_BASE = 0x10000000;

    /** Qualcomm's audio context detector, which runs its models on the audio DSP. */
    private static final String ACD_VENDOR_UUID = "4e93281b-296e-4d73-9833-2710c3c7c1db";
    /** The detector picks its models by context, so this only has to be a UUID. */
    private static final String ACD_MODEL_UUID = "5b9a3f50-8c1e-4d2a-9e67-0f3c4b2a1d8e";
    private static final int ACD_CONTEXT_MUSIC = 0x08001336;
    private static final int ACD_EVENT_STOPPED = 0;
    private static final int ST_PARAM_KEY_CONTEXT_RECOGNITION_INFO = 5;
    /** The detector's confidence, out of 100, before it reports music. */
    private static final String ACD_THRESHOLD_PROP = "debug.now_playing.acd_threshold";
    private static final int DEFAULT_ACD_THRESHOLD = 50;
    /** Keeps a score drifting while music plays from raising an event each time. */
    private static final int ACD_STEP_SIZE = 100;

    private static final int ACD_OFF = 0;
    private static final int ACD_STARTING = 1;
    private static final int ACD_ON = 2;
    /** Loaded but not listening, while the gate is off. */
    private static final int ACD_IDLE = 3;
    /** For the rest of this HAL's life; the timer listens alone. */
    private static final int ACD_FAILED = 4;
    /** The app turns the gate off and on again at times; a stop this late never sees it. */
    private static final long ACD_STOP_DELAY_MILLIS = 10_000;

    private final @NonNull ISoundTriggerHal mDelegate;

    private final Object mLock = new Object();

    @GuardedBy("mLock")
    private final Map<Integer, Model> mModels = new HashMap<>();

    @GuardedBy("mLock")
    private int mNextHandle = HANDLE_BASE;

    @GuardedBy("mLock")
    private PowerManager.WakeLock mWakeLock;

    @GuardedBy("mLock")
    private ContentObserver mGateObserver;

    @GuardedBy("mLock")
    private BroadcastReceiver mPowerReceiver;

    @GuardedBy("mLock")
    private boolean mGateArmed;

    @GuardedBy("mLock")
    private boolean mDetached;

    @GuardedBy("mLock")
    private int mAcdState = ACD_OFF;

    /** The detector's handle in the vendor HAL, or -1. */
    @GuardedBy("mLock")
    private int mAcdHandle = -1;

    @GuardedBy("mLock")
    private boolean mAcdHearsMusic;

    /** HAL calls for the detector run here, never under mLock or on a shared thread. */
    @GuardedBy("mLock")
    private Handler mAcdHandler;

    /**
     * The app unloads and reloads the model around every recognition, so each cycle arrives as a
     * fresh session. Tracking the last trigger across all of them is what holds the cadence
     * steady; per-session state would restart the interval every few seconds.
     */
    @GuardedBy("mLock")
    private long mLastTriggerElapsed = -1;
    private final @NonNull Context mContext;

    private static final class Model {
        final @NonNull ModelCallback callback;
        boolean started;
        boolean captureRequested;
        @Nullable TriggerAlarm alarm;

        Model(@NonNull ModelCallback callback) {
            this.callback = callback;
        }
    }

    SoftwareMusicHal(@NonNull Context context, @NonNull ISoundTriggerHal delegate) {
        mContext = context;
        mDelegate = delegate;
    }

    private static boolean isMusicModel(@Nullable SoundModel model) {
        return model != null && MUSIC_MODEL_VENDOR_UUID.equalsIgnoreCase(model.vendorUuid);
    }

    private int pollIntervalMillis() {
        final int interval = Math.max(MIN_POLL_INTERVAL_MILLIS,
                SystemProperties.getInt(POLL_INTERVAL_PROP, DEFAULT_POLL_INTERVAL_MILLIS));
        final PowerManager pm = mContext.getSystemService(PowerManager.class);
        return pm != null && pm.isDeviceIdleMode()
                ? Math.max(IDLE_POLL_INTERVAL_MILLIS, interval) : interval;
    }

    private boolean isPowerSaving() {
        final PowerManager pm = mContext.getSystemService(PowerManager.class);
        return pm != null && pm.isPowerSaveMode();
    }

    private boolean acdSupported() {
        return mContext.getResources().getBoolean(
                com.android.internal.R.bool.config_backgroundMusicRecognitionUsesQcAcd);
    }

    private boolean gateArmed() {
        return mContext.getResources().getBoolean(
                        com.android.internal.R.bool.config_supportsBackgroundMusicRecognition)
                && Settings.Secure.getIntForUser(mContext.getContentResolver(), GATE_SETTING, 1,
                        UserHandle.USER_CURRENT) != 0;
    }

    // -- Interception --------------------------------------------------------------------------

    @Override
    public int loadSoundModel(SoundModel soundModel, ModelCallback callback) {
        if (!isMusicModel(soundModel)) {
            return mDelegate.loadSoundModel(soundModel, callback);
        }
        // Nothing below us will read the blob, and the descriptor is ours once we stop forwarding.
        if (soundModel.data != null) {
            try {
                soundModel.data.close();
            } catch (IOException e) {
                Slog.w(TAG, "Failed to close unused model data", e);
            }
            soundModel.data = null;
        }
        synchronized (mLock) {
            final int handle = mNextHandle++;
            mModels.put(handle, new Model(callback));
            ensureGateWatchedLocked();
            Slog.i(TAG, "Serving ambient music model in software, handle " + handle);
            return handle;
        }
    }

    @Override
    public void startRecognition(int modelHandle, int deviceHandle, int ioHandle,
            RecognitionConfig config) {
        synchronized (mLock) {
            final Model model = mModels.get(modelHandle);
            if (model != null) {
                model.started = true;
                model.captureRequested = config != null && config.captureRequested;
                mGateArmed = gateArmed();
                scheduleLocked(modelHandle, model);
                return;
            }
        }
        mDelegate.startRecognition(modelHandle, deviceHandle, ioHandle, config);
    }

    @Override
    public void stopRecognition(int modelHandle) {
        synchronized (mLock) {
            final Model model = mModels.get(modelHandle);
            if (model != null) {
                model.started = false;
                cancelLocked(model);
                return;
            }
        }
        mDelegate.stopRecognition(modelHandle);
    }

    @Override
    public void unloadSoundModel(int modelHandle) {
        synchronized (mLock) {
            final Model model = mModels.remove(modelHandle);
            if (model != null) {
                model.started = false;
                cancelLocked(model);
                return;
            }
        }
        mDelegate.unloadSoundModel(modelHandle);
    }

    @Override
    public void forceRecognitionEvent(int modelHandle) {
        if (!isSoftware(modelHandle)) {
            mDelegate.forceRecognitionEvent(modelHandle);
            return;
        }
        // The app polls this every few seconds as a liveness check, so honouring it literally
        // would open the mic at that rate. Honouring it no more often than the poll interval
        // costs nothing extra and makes the poke a recovery path: if a session ever loses its
        // timer, the app's own liveness check is what starts it listening again.
        synchronized (mLock) {
            final Model model = mModels.get(modelHandle);
            if (model == null || !model.started || !mGateArmed) {
                Slog.v(TAG, "Ignoring forced recognition on idle handle " + modelHandle);
                return;
            }
            // The DSP is the better judge of whether there's anything to hear.
            if (mAcdState == ACD_ON && !mAcdHearsMusic) {
                return;
            }
            if (mLastTriggerElapsed >= 0
                    && SystemClock.elapsedRealtime() - mLastTriggerElapsed
                            < pollIntervalMillis()) {
                return;
            }
            cancelLocked(model);
        }
        trigger(modelHandle);
    }

    @Override
    public ModelParameterRange queryParameter(int modelHandle, int param) {
        // Null reports the parameter as unsupported, which is true of every model we serve.
        return isSoftware(modelHandle) ? null : mDelegate.queryParameter(modelHandle, param);
    }

    @Override
    public int getModelParameter(int modelHandle, int param) {
        return isSoftware(modelHandle) ? 0 : mDelegate.getModelParameter(modelHandle, param);
    }

    @Override
    public void setModelParameter(int modelHandle, int param, int value) {
        if (isSoftware(modelHandle)) {
            return;
        }
        mDelegate.setModelParameter(modelHandle, param, value);
    }

    private boolean isSoftware(int modelHandle) {
        synchronized (mLock) {
            return mModels.containsKey(modelHandle);
        }
    }

    // -- Triggering ----------------------------------------------------------------------------

    @GuardedBy("mLock")
    private void scheduleLocked(int modelHandle, @NonNull Model model) {
        cancelLocked(model);
        // Battery saver stops the timer rather than waking the phone only to skip.
        if (!model.started || !mGateArmed || isPowerSaving()) {
            return;
        }
        // With the DSP listening, nothing needs a look until it hears music.
        if (mAcdState == ACD_ON && !mAcdHearsMusic) {
            return;
        }
        final AlarmManager alarms = mContext.getSystemService(AlarmManager.class);
        if (alarms == null) {
            return;
        }
        final int interval = pollIntervalMillis();
        // A session that has never triggered has no cadence to hold yet, so it starts listening
        // now rather than sitting through a full interval before the first recognition.
        long delay = 0;
        if (mLastTriggerElapsed >= 0) {
            delay = Math.max(0, interval - (SystemClock.elapsedRealtime() - mLastTriggerElapsed));
        }
        // A wakeup alarm keeps the cadence with the screen off, and the system's own alarms
        // aren't held back by Doze.
        model.alarm = new TriggerAlarm(modelHandle);
        alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + delay, TAG, model.alarm,
                BackgroundThread.getHandler());
    }

    @GuardedBy("mLock")
    private void cancelLocked(@NonNull Model model) {
        if (model.alarm != null) {
            final AlarmManager alarms = mContext.getSystemService(AlarmManager.class);
            if (alarms != null) {
                alarms.cancel(model.alarm);
            }
            model.alarm = null;
        }
    }

    private final class TriggerAlarm implements AlarmManager.OnAlarmListener {
        private final int mModelHandle;

        TriggerAlarm(int modelHandle) {
            mModelHandle = modelHandle;
        }

        @Override
        public void onAlarm() {
            synchronized (mLock) {
                final Model model = mModels.get(mModelHandle);
                // An alarm that fired just before it was cancelled still arrives.
                if (model == null || model.alarm != this) {
                    return;
                }
                model.alarm = null;
            }
            trigger(mModelHandle);
        }
    }

    @GuardedBy("mLock")
    private void rescheduleAllLocked() {
        for (Map.Entry<Integer, Model> entry : mModels.entrySet()) {
            scheduleLocked(entry.getKey(), entry.getValue());
        }
    }

    @GuardedBy("mLock")
    private void holdWakeLocked() {
        if (mWakeLock == null) {
            final PowerManager pm = mContext.getSystemService(PowerManager.class);
            if (pm == null) {
                return;
            }
            mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG);
            mWakeLock.setReferenceCounted(false);
        }
        mWakeLock.acquire(TRIGGER_WAKE_MILLIS);
    }

    private boolean isPhonePlaying() {
        final AudioManager audio = mContext.getSystemService(AudioManager.class);
        return audio != null && audio.isMusicActive();
    }

    private void trigger(int modelHandle) {
        final boolean playing = isPhonePlaying();
        final boolean saving = isPowerSaving();
        final ModelCallback callback;
        final boolean captureRequested;
        synchronized (mLock) {
            final Model model = mModels.get(modelHandle);
            if (model == null || !model.started || !mGateArmed) {
                return;
            }
            callback = model.callback;
            captureRequested = model.captureRequested;
            mLastTriggerElapsed = SystemClock.elapsedRealtime();
            if (playing || saving) {
                // The mic would only hear the phone's own speaker; in battery saver this is the
                // background work the user asked to stop, and the timer waits for it to end.
                scheduleLocked(modelHandle, model);
                return;
            }
            // With the screen off the phone would fall back asleep before the app opens the mic.
            holdWakeLocked();
        }

        final RecognitionEvent event = new RecognitionEvent();
        event.status = RecognitionStatus.SUCCESS;
        event.type = SoundModelType.GENERIC;
        event.captureAvailable = captureRequested;
        event.captureDelayMs = 0;
        event.capturePreambleMs = 0;
        event.triggerInData = false;
        // We buffered nothing to describe; the client records its own audio after this returns.
        event.audioConfig = null;
        event.data = new byte[0];
        // The client reloads and restarts around every cycle, so each trigger ends its session.
        event.recognitionStillActive = false;

        final RecognitionEventSys eventSys = new RecognitionEventSys();
        eventSys.recognitionEvent = event;
        eventSys.halEventReceivedMillis = SystemClock.elapsedRealtimeNanos();

        Slog.i(TAG, "Triggering ambient music recognition, handle " + modelHandle);
        callback.recognitionCallback(modelHandle, eventSys);
    }

    // -- Gate ----------------------------------------------------------------------------------

    @GuardedBy("mLock")
    private void ensureGateWatchedLocked() {
        if (mGateObserver != null) {
            return;
        }
        mGateArmed = gateArmed();
        mGateObserver = new ContentObserver(null) {
            @Override
            public void onChange(boolean selfChange) {
                synchronized (mLock) {
                    final boolean armed = gateArmed();
                    if (armed == mGateArmed) {
                        return;
                    }
                    mGateArmed = armed;
                    Slog.i(TAG, "Ambient music gate " + (armed ? "armed" : "disarmed"));
                    rescheduleAllLocked();
                    if (acdSupported()) {
                        postAcdLocked(SoftwareMusicHal.this::syncAcd,
                                armed ? 0 : ACD_STOP_DELAY_MILLIS);
                    }
                }
            }
        };
        mContext.getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(GATE_SETTING), false, mGateObserver,
                UserHandle.USER_ALL);
        mPowerReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                // Doze sets the interval and battery saver stops the timer; follow either now.
                synchronized (mLock) {
                    rescheduleAllLocked();
                }
            }
        };
        final IntentFilter filter = new IntentFilter(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
        filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        mContext.registerReceiver(mPowerReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        if (acdSupported()) {
            postAcdLocked(this::syncAcd, 0);
        }
    }

    @GuardedBy("mLock")
    private void releaseGateWatchLocked() {
        if (mGateObserver == null) {
            return;
        }
        mContext.getContentResolver().unregisterContentObserver(mGateObserver);
        mGateObserver = null;
        mContext.unregisterReceiver(mPowerReceiver);
        mPowerReceiver = null;
    }

    // -- DSP music detector --------------------------------------------------------------------

    @GuardedBy("mLock")
    private void postAcdLocked(@NonNull Runnable task, long delayMillis) {
        if (mAcdHandler == null) {
            final HandlerThread thread = new HandlerThread(TAG);
            thread.start();
            mAcdHandler = new Handler(thread.getLooper());
        }
        mAcdHandler.postDelayed(task, delayMillis);
    }

    /**
     * Runs the detector while the gate is armed. On the detector's thread, like all below.
     *
     * <p>Nothing here unloads the detector: closing it has crashed a vendor's audio HAL, and an
     * idle one only holds its memory.
     */
    private void syncAcd() {
        startAcd();
        stopAcd();
    }

    private void startAcd() {
        int handle;
        synchronized (mLock) {
            if ((mAcdState != ACD_OFF && mAcdState != ACD_IDLE) || !mGateArmed || mDetached) {
                return;
            }
            mAcdState = ACD_STARTING;
            mAcdHearsMusic = false;
            handle = mAcdHandle;
        }
        try {
            if (handle < 0) {
                final SoundModel model = acdModel();
                try {
                    handle = mDelegate.loadSoundModel(model, mAcdCallback);
                } finally {
                    model.data.close();
                }
                synchronized (mLock) {
                    mAcdHandle = handle;
                }
            }
            mDelegate.startRecognition(handle, 0, 0, acdRecognitionConfig());
        } catch (RuntimeException | ErrnoException | IOException e) {
            Slog.w(TAG, "DSP music detector unavailable, listening on the timer", e);
            synchronized (mLock) {
                mAcdHandle = -1;
                mAcdState = ACD_FAILED;
            }
            return;
        }
        synchronized (mLock) {
            mAcdState = ACD_ON;
            rescheduleAllLocked();
        }
        Slog.i(TAG, "DSP music detector listening, handle " + handle);
    }

    private void stopAcd() {
        final int handle;
        synchronized (mLock) {
            if (mAcdState != ACD_ON || (mGateArmed && !mDetached)) {
                return;
            }
            handle = mAcdHandle;
            mAcdState = ACD_IDLE;
            mAcdHearsMusic = false;
            rescheduleAllLocked();
        }
        try {
            mDelegate.stopRecognition(handle);
        } catch (RuntimeException e) {
            Slog.w(TAG, "DSP music detector failed, listening on the timer", e);
            synchronized (mLock) {
                if (handle == mAcdHandle) {
                    mAcdHandle = -1;
                    mAcdState = ACD_FAILED;
                }
            }
            return;
        }
        Slog.i(TAG, "DSP music detector stopped");
    }

    /** The detector holds every later event back until recognition restarts. */
    private void restartAcd(int handle) {
        synchronized (mLock) {
            if (handle != mAcdHandle || mAcdState != ACD_ON) {
                return;
            }
        }
        try {
            mDelegate.startRecognition(handle, 0, 0, acdRecognitionConfig());
        } catch (RuntimeException e) {
            Slog.w(TAG, "DSP music detector failed, listening on the timer", e);
            synchronized (mLock) {
                if (handle != mAcdHandle) {
                    return;
                }
                mAcdHandle = -1;
                mAcdState = ACD_FAILED;
                mAcdHearsMusic = false;
                rescheduleAllLocked();
            }
        }
    }

    /**
     * Called on the HAL's binder thread, which still carries the HAL's uid: the alarm service
     * refuses the system's alarms under it, so each callback clears it first.
     */
    private final ModelCallback mAcdCallback = new ModelCallback() {
        @Override
        public void recognitionCallback(int modelHandle, RecognitionEventSys event) {
            final RecognitionEvent recognition = event.recognitionEvent;
            final Boolean music = recognition.status == RecognitionStatus.SUCCESS
                    ? acdHearsMusic(recognition.data) : null;
            final long token = Binder.clearCallingIdentity();
            try {
                synchronized (mLock) {
                    // A stopped detector can still hand over an event it held back.
                    if (modelHandle != mAcdHandle
                            || (mAcdState != ACD_ON && mAcdState != ACD_STARTING)) {
                        return;
                    }
                    // Keeps the phone up for the restart, and for the first look if music
                    // started.
                    holdWakeLocked();
                    postAcdLocked(() -> restartAcd(modelHandle), 0);
                    if (music != null && music != mAcdHearsMusic) {
                        mAcdHearsMusic = music;
                        rescheduleAllLocked();
                    }
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public void phraseRecognitionCallback(int modelHandle, PhraseRecognitionEventSys event) {
        }

        @Override
        public void modelUnloaded(int modelHandle) {
            final long token = Binder.clearCallingIdentity();
            try {
                synchronized (mLock) {
                    if (modelHandle != mAcdHandle) {
                        return;
                    }
                    Slog.w(TAG, "HAL dropped the DSP music detector, listening on the timer");
                    mAcdHandle = -1;
                    mAcdState = ACD_FAILED;
                    mAcdHearsMusic = false;
                    rescheduleAllLocked();
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
    };

    private static SoundModel acdModel() throws ErrnoException, IOException {
        final SoundModel model = new SoundModel();
        model.type = SoundModelType.GENERIC;
        model.uuid = ACD_MODEL_UUID;
        model.vendorUuid = ACD_VENDOR_UUID;
        // The detector never reads this, but Qualcomm's HAL maps it and aborts on an empty one.
        final SharedMemory data = SharedMemory.create(TAG, Integer.BYTES);
        try {
            model.data = data.getFdDup();
        } finally {
            data.close();
        }
        model.dataSize = Integer.BYTES;
        return model;
    }

    /** An st_param_header, acd_recognition_cfg and acd_per_context_cfg, packed little-endian. */
    private static RecognitionConfig acdRecognitionConfig() {
        final RecognitionConfig config = new RecognitionConfig();
        config.phraseRecognitionExtras = new PhraseRecognitionExtra[0];
        config.data = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(ST_PARAM_KEY_CONTEXT_RECOGNITION_INFO).putInt(20)
                .putInt(1 /* version */).putInt(1 /* contexts */)
                .putInt(ACD_CONTEXT_MUSIC)
                .putInt(SystemProperties.getInt(ACD_THRESHOLD_PROP, DEFAULT_ACD_THRESHOLD))
                .putInt(ACD_STEP_SIZE)
                .array();
        return config;
    }

    /**
     * Whether the detector's event has music playing, or null if it doesn't say. The event is an
     * st_param_header and acd_context_event, then an acd_per_context_event_info per context.
     */
    private static @Nullable Boolean acdHearsMusic(@Nullable byte[] data) {
        if (data == null || data.length < 24) {
            return null;
        }
        final ByteBuffer event = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        event.position(20); // header, version, timestamp
        final int contexts = event.getInt();
        Boolean music = null;
        for (int i = 0; i < contexts && event.remaining() >= 20; i++) {
            final int context = event.getInt();
            final int type = event.getInt();
            final int confidence = event.getInt();
            event.getLong();
            if (context == ACD_CONTEXT_MUSIC) {
                music = type != ACD_EVENT_STOPPED;
                Slog.i(TAG, "DSP music event " + type + ", confidence " + confidence);
            }
        }
        return music;
    }

    // -- Pass-through --------------------------------------------------------------------------

    @Override
    public Properties getProperties() {
        return mDelegate.getProperties();
    }

    @Override
    public void registerCallback(GlobalCallback callback) {
        mDelegate.registerCallback(callback);
    }

    @Override
    public int loadPhraseSoundModel(PhraseSoundModel soundModel, ModelCallback callback) {
        return mDelegate.loadPhraseSoundModel(soundModel, callback);
    }

    @Override
    public String interfaceDescriptor() {
        return mDelegate.interfaceDescriptor();
    }

    @Override
    public void linkToDeath(IBinder.DeathRecipient recipient) {
        mDelegate.linkToDeath(recipient);
    }

    @Override
    public void unlinkToDeath(IBinder.DeathRecipient recipient) {
        mDelegate.unlinkToDeath(recipient);
    }

    @Override
    public void flushCallbacks() {
        mDelegate.flushCallbacks();
    }

    @Override
    public void clientAttached(IBinder token) {
        mDelegate.clientAttached(token);
    }

    @Override
    public void clientDetached(IBinder token) {
        mDelegate.clientDetached(token);
    }

    @Override
    public void reboot() {
        mDelegate.reboot();
    }

    @Override
    public void detach() {
        synchronized (mLock) {
            for (Model model : mModels.values()) {
                model.started = false;
                cancelLocked(model);
            }
            mModels.clear();
            releaseGateWatchLocked();
            mDetached = true;
            // Only a dead HAL is detached, and the detector went with it.
            mAcdHandle = -1;
            mAcdState = ACD_FAILED;
            mAcdHearsMusic = false;
            if (mAcdHandler != null) {
                mAcdHandler.getLooper().quitSafely();
            }
        }
        mDelegate.detach();
    }
}
