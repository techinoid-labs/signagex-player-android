package com.signagex.ai.data.projection;

import android.os.Handler;

import androidx.annotation.CallSuper;

//  TODO - Not a public but default
public abstract class ScreenProjection implements IScreenProjection {

    private Handler mHandler;


    @CallSuper
    @Override
    public void start() throws Throwable {
        this.stop();
        mHandler = new Handler();
    }


    @CallSuper
    @Override
    public void stop() {
        if (mHandler != null) mHandler.removeCallbacksAndMessages(null);
    }


    public Handler getHandler() {
        return mHandler;
    }
}
