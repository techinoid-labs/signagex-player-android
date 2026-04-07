package com.signagex.ai.data.projection;

import androidx.annotation.WorkerThread;

/**
 * (Remarks) - Sample Interface
 */
public interface IScreenProjection {

    public void configure(/* Params */);

    @WorkerThread
    public void start() throws Throwable;

    @WorkerThread
    public void stop();

    public void setNewScreenListener(MediaProjectionApi.IScreenCapture newScreenCallback);

    public boolean isActive();

}
