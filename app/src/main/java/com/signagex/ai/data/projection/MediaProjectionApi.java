package com.signagex.ai.data.projection;

import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.util.Log;
import android.view.Display;
import android.view.OrientationEventListener;
import android.view.WindowManager;

import java.nio.ByteBuffer;

public class MediaProjectionApi extends ScreenProjection {
    private static final String SCREEN_CAP_TAG = "screencap";
    private final MediaProjection mMediaProjection;
    private ImageReader mImageReader;
    private Display mDisplay;
    private VirtualDisplay mVirtualDisplay;
    private int mDensity;
    private int mWidth;
    private int mHeight;
    private int mRotation;
    private OrientationChangeCallback mOrientationChangeCallback;
    private final Context mContext;
    private boolean isActive = false;

    private IScreenCapture iScreenCapture;

    private static final String TAG = "MediaProjectionApi";


    public MediaProjectionApi(Context context, Intent intent, int code) {
        this.mContext = context;
        mMediaProjection = manager().getMediaProjection(code, intent);
    }

    private static final long SCREENSHOT_DELAY_MS = 30 * 1000L; // 2-second delay
    private Handler screenshotHandler;

    private class ImageAvailableListener implements ImageReader.OnImageAvailableListener {
        @Override
        public void onImageAvailable(ImageReader reader) {
            Bitmap bitmap = null;
            Bitmap croppedBitmap = null;
            try (Image image = mImageReader.acquireLatestImage()) {
                if (image != null) {

                    Image.Plane[] planes = image.getPlanes();
                    ByteBuffer buffer = planes[0].getBuffer();
                    int pixelStride = planes[0].getPixelStride();
                    int rowStride = planes[0].getRowStride();
                    int rowPadding = rowStride - pixelStride * mWidth;

                    // Create bitmap accounting for row padding
                    int bitmapWidth = mWidth + (rowPadding / pixelStride);
                    bitmap = Bitmap.createBitmap(bitmapWidth, mHeight, Bitmap.Config.ARGB_8888);
                    bitmap.copyPixelsFromBuffer(buffer);

                    // Crop to exact screen dimensions to remove any padding
                    if (bitmapWidth > mWidth) {
                        croppedBitmap = Bitmap.createBitmap(bitmap, 0, 0, mWidth, mHeight);
                        bitmap.recycle(); // Recycle the original bitmap
                        bitmap = croppedBitmap;
                    }

                    if (iScreenCapture != null && bitmap != null) {
                        iScreenCapture.onScreenCaptured(bitmap);
                    }

                    Log.d(TAG, "onImageAvailable: bitmap size " + bitmap.getWidth() + "x" + bitmap.getHeight());

                }

            } catch (Exception e) {
                Log.e(TAG, "Error processing image", e);
                e.printStackTrace();
            }
        }
    }

    @Override
    public void start() throws Throwable {
        super.start();
        try {
            screenshotHandler = new Handler();
            startProjection();
        } catch (Exception e) {
            Log.e(TAG, "start:", e);
        }
    }

    @Override
    public void stop() {
        super.stop();
        if (screenshotHandler != null) screenshotHandler.removeCallbacksAndMessages(null);
        stopProjection();
    }

    @Override
    public void configure() {

    }

    @Override
    public void setNewScreenListener(IScreenCapture newScreenCallback) {
        this.iScreenCapture = newScreenCallback;
    }

    public boolean isActive() {
        return isActive;
    }

    private class OrientationChangeCallback extends OrientationEventListener {
        OrientationChangeCallback(Context context) {
            super(context);
        }

        @Override
        public void onOrientationChanged(int orientation) {
            final int rotation = mDisplay.getRotation();

            if (rotation != mRotation) {

                if (mVirtualDisplay != null) mVirtualDisplay.release();
                if (mImageReader != null) mImageReader.setOnImageAvailableListener(null, null);

                mRotation = rotation;
                createVirtualDisplay();
            }
        }
    }

    private class MediaProjectionStopCallback extends MediaProjection.Callback {
        @Override
        public void onStop() {
            getHandler().post(() -> {

                if (mVirtualDisplay != null) mVirtualDisplay.release();
                if (mImageReader != null) mImageReader.setOnImageAvailableListener(null, null);
                if (mOrientationChangeCallback != null) mOrientationChangeCallback.disable();

                mMediaProjection.unregisterCallback(MediaProjectionStopCallback.this);
            });
        }
    }

    private void startProjection() {
        mDensity = Resources.getSystem().getDisplayMetrics().densityDpi;
        WindowManager windowManager = (WindowManager) mContext.getSystemService(Context.WINDOW_SERVICE);
        mDisplay = windowManager.getDefaultDisplay();

        createVirtualDisplay();
        mOrientationChangeCallback = new OrientationChangeCallback(mContext);

        if (mOrientationChangeCallback.canDetectOrientation()) {
            mOrientationChangeCallback.enable();
        }

        mMediaProjection.registerCallback(new MediaProjectionStopCallback(), getHandler());

        isActive = true;
    }

    private MediaProjectionManager manager() {
        return (MediaProjectionManager) mContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
    }

    private void stopProjection() {
        if (getHandler() != null) getHandler().post(() -> {
            if (mVirtualDisplay != null) mVirtualDisplay.release();
            if (mImageReader != null) mImageReader.setOnImageAvailableListener(null, null);
            if (mOrientationChangeCallback != null) mOrientationChangeCallback.disable();

            if (mMediaProjection != null) {
                mMediaProjection.unregisterCallback(new MediaProjectionStopCallback());
                mMediaProjection.stop();
            }
        });

        isActive = false;
    }

    private void createVirtualDisplay() {
        // Capture at full screen resolution for complete screenshots
        mWidth = Resources.getSystem().getDisplayMetrics().widthPixels;
        mHeight = Resources.getSystem().getDisplayMetrics().heightPixels;

        mImageReader = ImageReader.newInstance(mWidth, mHeight, PixelFormat.RGBA_8888, 2);
        mVirtualDisplay = mMediaProjection.createVirtualDisplay(
                SCREEN_CAP_TAG, mWidth, mHeight, mDensity,
                getVirtualDisplayFlags(), mImageReader.getSurface(), null, getHandler()
        );

        mImageReader.setOnImageAvailableListener(new ImageAvailableListener(), getHandler());
    }

    private static int getVirtualDisplayFlags() {
        return DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY | DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC;
    }

    public interface IScreenCapture {
        void onScreenCaptured(Bitmap bitmap);
    }
}