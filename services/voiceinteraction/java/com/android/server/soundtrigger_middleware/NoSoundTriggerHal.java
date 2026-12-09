/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.soundtrigger_middleware;

import android.media.soundtrigger.ModelParameterRange;
import android.media.soundtrigger.PhraseSoundModel;
import android.media.soundtrigger.Properties;
import android.media.soundtrigger.RecognitionConfig;
import android.media.soundtrigger.RecognitionMode;
import android.media.soundtrigger.SoundModel;
import android.media.soundtrigger.Status;
import android.os.IBinder;

/**
 * The sound trigger HAL of a device that has none.
 *
 * <p>It loads no model. {@link SoftwareMusicHal} wraps it as it would a vendor's, so that ambient
 * music has a module to load into on any device.
 */
public final class NoSoundTriggerHal implements ISoundTriggerHal {
    /**
     * The model architecture this reports. A hotword detector takes any module for a DSP to keep
     * its key phrase on, and this is what the module is kept from it by.
     */
    public static final String ARCH = "rr.software";

    @Override
    public Properties getProperties() {
        final Properties properties = new Properties();
        properties.implementor = "Resurrected Remix";
        properties.description = "Ambient music in software";
        properties.version = 1;
        properties.uuid = "c1f91523-fceb-4871-8cdb-44a8c2630fb7";
        properties.supportedModelArch = ARCH;
        properties.maxSoundModels = 1;
        properties.recognitionModes = RecognitionMode.GENERIC_TRIGGER;
        // Nothing here minds another recording.
        properties.concurrentCapture = true;
        return properties;
    }

    @Override
    public int loadSoundModel(SoundModel soundModel, ModelCallback callback) {
        throw unsupported();
    }

    @Override
    public int loadPhraseSoundModel(PhraseSoundModel soundModel, ModelCallback callback) {
        throw unsupported();
    }

    // Nothing loads, so there is no handle the next seven could be called with.

    @Override
    public void unloadSoundModel(int modelHandle) {
        throw unsupported();
    }

    @Override
    public void startRecognition(int modelHandle, int deviceHandle, int ioHandle,
            RecognitionConfig config) {
        throw unsupported();
    }

    @Override
    public void stopRecognition(int modelHandle) {
        throw unsupported();
    }

    @Override
    public void forceRecognitionEvent(int modelHandle) {
        throw unsupported();
    }

    @Override
    public ModelParameterRange queryParameter(int modelHandle, int param) {
        throw unsupported();
    }

    @Override
    public int getModelParameter(int modelHandle, int param) {
        throw unsupported();
    }

    @Override
    public void setModelParameter(int modelHandle, int param, int value) {
        throw unsupported();
    }

    /** Reaches the client as an error, where anything else would have the HAL restarted. */
    private static RecoverableException unsupported() {
        return new RecoverableException(Status.OPERATION_NOT_SUPPORTED);
    }

    @Override
    public String interfaceDescriptor() {
        return ARCH;
    }

    // There is no process behind this to call back, die or restart.

    @Override
    public void registerCallback(GlobalCallback callback) {
    }

    @Override
    public void linkToDeath(IBinder.DeathRecipient recipient) {
    }

    @Override
    public void unlinkToDeath(IBinder.DeathRecipient recipient) {
    }

    @Override
    public void flushCallbacks() {
    }

    @Override
    public void clientAttached(IBinder token) {
    }

    @Override
    public void clientDetached(IBinder token) {
    }

    @Override
    public void reboot() {
    }

    @Override
    public void detach() {
    }
}
