/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.soundtrigger_middleware;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.soundtrigger.PhraseRecognitionExtra;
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
import android.os.PowerManager;
import android.os.SharedMemory;
import android.os.SystemProperties;
import android.system.ErrnoException;
import android.util.Slog;

import com.android.internal.annotations.GuardedBy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Qualcomm's audio context detector, listening for music on the audio DSP.
 *
 * <p>It reports music starting and stopping, and nothing while either lasts. So each report of
 * music is good for one recognition: the owner {@link #spend}s it, and hears again only if the
 * music outlasted the recording. A recording that pauses the detector has it report afresh once
 * it ends, and {@link #recheck} asks where it doesn't.
 */
final class QcMusicDetector {
    private static final String TAG = "QcMusicDetector";

    private static final String VENDOR_UUID = "4e93281b-296e-4d73-9833-2710c3c7c1db";
    /** The detector picks its models by context, so this only has to be a UUID. */
    private static final String MODEL_UUID = "5b9a3f50-8c1e-4d2a-9e67-0f3c4b2a1d8e";
    private static final int CONTEXT_MUSIC = 0x08001336;
    private static final int EVENT_STOPPED = 0;
    private static final int ST_PARAM_KEY_CONTEXT_RECOGNITION_INFO = 5;
    /** The detector's confidence, out of 100, before it reports music. */
    private static final String THRESHOLD_PROP = "debug.now_playing.acd_threshold";
    private static final int DEFAULT_THRESHOLD = 50;
    /** Keeps a score drifting while music plays from raising an event each time. */
    private static final int STEP_SIZE = 100;

    private static final int OFF = 0;
    private static final int STARTING = 1;
    private static final int ON = 2;
    /** Loaded but not listening. */
    private static final int IDLE = 3;
    /** For the rest of this HAL's life. */
    private static final int FAILED = 4;

    /** The owner's models come and go around every recognition; a stop this late never sees it. */
    private static final long STOP_DELAY_MILLIS = 10_000;
    /** Released once the detector is listening again; this is for when that never happens. */
    private static final long WAKE_MILLIS = 5_000;
    private static final long RETRY_DELAY_MILLIS = 2_000;
    /** What the detector gets to report by itself after a recording. */
    private static final long RECHECK_DELAY_MILLIS = 2_000;

    /** Audio HAL deaths with a detector in use; this many and the timer listens until a reboot. */
    private static final int MAX_HAL_DEATHS = 3;
    private static final AtomicInteger sHalDeaths = new AtomicInteger();

    private final @NonNull Context mContext;
    private final @NonNull ISoundTriggerHal mHal;
    private final @NonNull Object mLock;
    /** Run with the lock held when {@link #alive} or {@link #heard} changes. */
    private final @NonNull Runnable mOnChange;

    @GuardedBy("mLock")
    private int mState = OFF;

    /** The detector's handle in the vendor HAL, or -1. */
    @GuardedBy("mLock")
    private int mHandle = -1;

    @GuardedBy("mLock")
    private boolean mWanted;

    @GuardedBy("mLock")
    private boolean mHeard;

    /** A report was spent, and nothing has been heard of the detector since. */
    @GuardedBy("mLock")
    private boolean mSpent;

    /** HAL calls run here, never under the lock or on a shared thread. */
    @GuardedBy("mLock")
    private Handler mHandler;

    @GuardedBy("mLock")
    private BroadcastReceiver mSaverReceiver;

    @GuardedBy("mLock")
    private PowerManager.WakeLock mWakeLock;

    private final Runnable mSync = this::sync;
    private final Runnable mRestart = () -> listenAgain(false);
    private final Runnable mRecheck = () -> listenAgain(true);

    QcMusicDetector(@NonNull Context context, @NonNull ISoundTriggerHal hal, @NonNull Object lock,
            @NonNull Runnable onChange) {
        mContext = context;
        mHal = hal;
        mLock = lock;
        mOnChange = onChange;
        if (sHalDeaths.get() >= MAX_HAL_DEATHS) {
            mState = FAILED;
        }
    }

    /** False once the detector has failed, which leaves the owner to its timer. */
    boolean alive() {
        synchronized (mLock) {
            return mState != FAILED;
        }
    }

    boolean heard() {
        synchronized (mLock) {
            return mHeard;
        }
    }

    /** Uses up the last report of music. */
    void spend() {
        synchronized (mLock) {
            mHeard = false;
            mSpent = true;
        }
    }

    /**
     * For when the recording a report was spent on is over. Where recording runs alongside the
     * detector it has nothing new to say of music that plays on, so it is asked.
     */
    void recheck() {
        synchronized (mLock) {
            if (!mSpent || mState != ON) {
                return;
            }
            mSpent = false;
            holdWakeLocked();
            mHandler.removeCallbacks(mRecheck);
            mHandler.postDelayed(mRecheck, RECHECK_DELAY_MILLIS);
        }
    }

    void setWanted(boolean wanted) {
        synchronized (mLock) {
            if (mState == FAILED || wanted == mWanted) {
                return;
            }
            mWanted = wanted;
            if (mHandler == null) {
                final HandlerThread thread = new HandlerThread(TAG);
                thread.start();
                mHandler = new Handler(thread.getLooper());
                mSaverReceiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        sync();
                    }
                };
                mContext.registerReceiver(mSaverReceiver,
                        new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), null,
                        mHandler, Context.RECEIVER_NOT_EXPORTED);
            }
            mHandler.removeCallbacks(mSync);
            mHandler.postDelayed(mSync, wanted ? 0 : STOP_DELAY_MILLIS);
        }
    }

    /** Only a dead HAL is detached, and the detector went with it. */
    void detach() {
        synchronized (mLock) {
            mWanted = false;
            mHandle = -1;
            mState = FAILED;
            mHeard = false;
            if (mHandler != null) {
                if (sHalDeaths.incrementAndGet() == MAX_HAL_DEATHS) {
                    Slog.w(TAG, "The audio HAL keeps dying, listening on the timer");
                }
                mContext.unregisterReceiver(mSaverReceiver);
                mHandler.getLooper().quitSafely();
            }
        }
    }

    /**
     * On the detector's thread, like every HAL call below. Nothing here unloads the detector:
     * closing it has crashed a vendor's audio HAL, and an idle one only holds its memory.
     */
    private void sync() {
        final PowerManager pm = mContext.getSystemService(PowerManager.class);
        final boolean saving = pm != null && pm.isPowerSaveMode();
        final boolean listen;
        synchronized (mLock) {
            listen = mWanted && !saving;
        }
        if (listen) {
            start();
        } else {
            stop();
        }
    }

    private void start() {
        int handle;
        synchronized (mLock) {
            if (mState != OFF && mState != IDLE) {
                return;
            }
            mState = STARTING;
            mSpent = false;
            handle = mHandle;
        }
        try {
            if (handle < 0) {
                final SoundModel model = model();
                try {
                    handle = mHal.loadSoundModel(model, mCallback);
                } finally {
                    model.data.close();
                }
                synchronized (mLock) {
                    if (mState != STARTING) {
                        return;
                    }
                    mHandle = handle;
                }
            }
            mHal.startRecognition(handle, 0, 0, recognitionConfig());
        } catch (RuntimeException | ErrnoException | IOException e) {
            Slog.w(TAG, "Music detector unavailable, listening on the timer", e);
            synchronized (mLock) {
                failLocked();
            }
            return;
        }
        synchronized (mLock) {
            if (mState != STARTING) {
                return;
            }
            mState = ON;
        }
        Slog.i(TAG, "Listening for music on the DSP, handle " + handle);
    }

    private void stop() {
        final int handle;
        synchronized (mLock) {
            if (mState != ON) {
                return;
            }
            handle = mHandle;
            mState = IDLE;
            if (mHeard) {
                mHeard = false;
                mOnChange.run();
            }
        }
        try {
            mHal.stopRecognition(handle);
        } catch (RuntimeException e) {
            Slog.w(TAG, "Music detector failed, listening on the timer", e);
            synchronized (mLock) {
                if (handle == mHandle) {
                    failLocked();
                }
            }
            return;
        }
        Slog.i(TAG, "Stopped listening for music");
    }

    /**
     * The detector holds every later event back until recognition starts again. Stopping it first
     * starts it over, which has it report music that is already playing.
     */
    private void listenAgain(boolean over) {
        final int handle;
        synchronized (mLock) {
            handle = mState == ON && !(over && mHeard) ? mHandle : -1;
        }
        try {
            if (handle >= 0) {
                if (over) {
                    mHal.stopRecognition(handle);
                }
                mHal.startRecognition(handle, 0, 0, recognitionConfig());
            }
        } catch (RuntimeException e) {
            Slog.w(TAG, "Music detector failed, listening on the timer", e);
            synchronized (mLock) {
                if (handle == mHandle) {
                    failLocked();
                }
            }
        } finally {
            synchronized (mLock) {
                // Unless more of this is waiting already.
                if (mWakeLock != null && !mHandler.hasCallbacks(mRestart)
                        && !mHandler.hasCallbacks(mRecheck)) {
                    mWakeLock.release();
                }
            }
        }
    }

    @GuardedBy("mLock")
    private void failLocked() {
        mHandle = -1;
        mState = FAILED;
        mHeard = false;
        mOnChange.run();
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
        mWakeLock.acquire(WAKE_MILLIS);
    }

    /**
     * Called on the HAL's binder thread, which still carries the HAL's uid: the alarm service
     * refuses the system's alarms under it, so each callback clears it first.
     */
    private final ISoundTriggerHal.ModelCallback mCallback = new ISoundTriggerHal.ModelCallback() {
        @Override
        public void recognitionCallback(int modelHandle, RecognitionEventSys event) {
            final RecognitionEvent recognition = event.recognitionEvent;
            final boolean ok = recognition.status == RecognitionStatus.SUCCESS;
            final Boolean music = ok ? hearsMusic(recognition.data) : null;
            final long token = Binder.clearCallingIdentity();
            try {
                synchronized (mLock) {
                    // A stopped detector can still hand over an event it held back.
                    if (modelHandle != mHandle || (mState != ON && mState != STARTING)) {
                        return;
                    }
                    if (music != null) {
                        // It has spoken for itself.
                        mSpent = false;
                        mHandler.removeCallbacks(mRecheck);
                    }
                    if (ok) {
                        // The phone was woken for this and would sleep again before the restart.
                        holdWakeLocked();
                    } else {
                        Slog.w(TAG, "Music detector event status " + recognition.status);
                    }
                    mHandler.removeCallbacks(mRestart);
                    mHandler.postDelayed(mRestart, ok ? 0 : RETRY_DELAY_MILLIS);
                    if (music != null && music != mHeard) {
                        mHeard = music;
                        mOnChange.run();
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
                    if (modelHandle != mHandle) {
                        return;
                    }
                    Slog.w(TAG, "HAL dropped the music detector, listening on the timer");
                    failLocked();
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
    };

    private static SoundModel model() throws ErrnoException, IOException {
        final SoundModel model = new SoundModel();
        model.type = SoundModelType.GENERIC;
        model.uuid = MODEL_UUID;
        model.vendorUuid = VENDOR_UUID;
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
    private static RecognitionConfig recognitionConfig() {
        final RecognitionConfig config = new RecognitionConfig();
        config.phraseRecognitionExtras = new PhraseRecognitionExtra[0];
        config.data = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(ST_PARAM_KEY_CONTEXT_RECOGNITION_INFO).putInt(20)
                .putInt(1 /* version */).putInt(1 /* contexts */)
                .putInt(CONTEXT_MUSIC)
                .putInt(SystemProperties.getInt(THRESHOLD_PROP, DEFAULT_THRESHOLD))
                .putInt(STEP_SIZE)
                .array();
        return config;
    }

    /**
     * Whether the detector's event has music playing, or null if it doesn't say. The event is an
     * st_param_header and acd_context_event, then an acd_per_context_event_info per context.
     */
    private static @Nullable Boolean hearsMusic(@Nullable byte[] data) {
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
            if (context == CONTEXT_MUSIC) {
                music = type != EVENT_STOPPED;
                Slog.i(TAG, "Music event " + type + ", confidence " + confidence);
            }
        }
        return music;
    }
}
