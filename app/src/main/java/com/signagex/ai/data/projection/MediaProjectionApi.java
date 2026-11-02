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
    private final MediaProjectionStopCallback projectionCallback = new MediaProjectionStopCallback();

    private IScreenCapture iScreenCapture;

    private static final String TAG = "MediaProjectionApi";


    public MediaProjectionApi(Context context, Intent intent, int code) {
        this.mContext = context;
        mMediaProjection = manager().getMediaProjection(code, intent);
    }

    private static final long SCREENSHOT_DELAY_MS = 30 * 1000L; // 2-second delay
    private Handler screenshotHandler;

    // SGX-FTV: a mirrored VirtualDisplay fires onImageAvailable at the display refresh
    // rate. Turning every one of those frames into a 1920x1080 ARGB_8888 bitmap is ~8 MB
    // of allocation per frame, which OOMs a 1 GB Fire TV Stick within seconds — and the
    // consumer only samples one frame every 2 s anyway. Drop frames at the source.
    private static final long MIN_FRAME_INTERVAL_MS = 1000L;
    private long mLastFrameAt = 0L;

    private class ImageAvailableListener implements ImageReader.OnImageAvailableListener {
        @Override
        public void onImageAvailable(ImageReader reader) {
            captureFrame(false);
        }
    }

    /**
     * Pulls the newest mirrored frame and hands it to the listener.
     *
     * @param force ignore the frame-interval throttle (used for the very first frame).
     */
    private void captureFrame(boolean force) {
        if (mImageReader == null) return;

        Bitmap bitmap = null;
        Bitmap croppedBitmap = null;
        try (Image image = mImageReader.acquireLatestImage()) {
            final long now = System.currentTimeMillis();
                if (!force && image != null && now - mLastFrameAt < MIN_FRAME_INTERVAL_MS) {
                    return; // try-with-resources still closes the image
                }
                mLastFrameAt = now;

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

                    Log.d(TAG, "captureFrame: bitmap size " + bitmap.getWidth() + "x" + bitmap.getHeight());

                }

        } catch (Exception e) {
            Log.e(TAG, "Error processing image", e);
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

                mRotation = rotation;
                createVirtualDisplay();
            }
        }
    }

    private Runnable onStopped;
    public void setOnStoppedListener(Runnable listener) { onStopped = listener; }
    private class MediaProjectionStopCallback extends MediaProjection.Callback {
        @Override
        public void onStop() {
            getHandler().post(() -> {

                if (mVirtualDisplay != null) { mVirtualDisplay.release(); mVirtualDisplay = null; }
                if (mImageReader != null) { mImageReader.setOnImageAvailableListener(null, null); mImageReader.close(); mImageReader = null; }
                if (mOrientationChangeCallback != null) mOrientationChangeCallback.disable();

                isActive = false;
                mMediaProjection.unregisterCallback(MediaProjectionStopCallback.this);
                if (onStopped != null) { Runnable listener = onStopped; onStopped = null; listener.run(); }
            });
        }
    }

    private void startProjection() {
        mDensity = Resources.getSystem().getDisplayMetrics().densityDpi;
        WindowManager windowManager = (WindowManager) mContext.getSystemService(Context.WINDOW_SERVICE);
        mDisplay = windowManager.getDefaultDisplay();

        mMediaProjection.registerCallback(projectionCallback, getHandler());
        createVirtualDisplay();
        mOrientationChangeCallback = new OrientationChangeCallback(mContext);

        if (mOrientationChangeCallback.canDetectOrientation()) {
            mOrientationChangeCallback.enable();
        }



        isActive = true;
    }

    private MediaProjectionManager manager() {
        return (MediaProjectionManager) mContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
    }

    private void stopProjection() {
        onStopped = null;
        isActive = false;
        if (getHandler() != null) getHandler().post(() -> {
            if (mVirtualDisplay != null) { mVirtualDisplay.release(); mVirtualDisplay = null; }
            if (mImageReader != null) { mImageReader.setOnImageAvailableListener(null, null); mImageReader.close(); mImageReader = null; }
            if (mOrientationChangeCallback != null) mOrientationChangeCallback.disable();

            if (mMediaProjection != null) {
                mMediaProjection.unregisterCallback(projectionCallback);
                mMediaProjection.stop();
            }
        });

        isActive = false;
    }

    private void createVirtualDisplay() {
        // Capture at full screen resolution for complete screenshots
        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        ((android.view.WindowManager) mContext.getSystemService(Context.WINDOW_SERVICE))
                .getDefaultDisplay().getRealMetrics(metrics);
        mWidth = metrics.widthPixels;
        mHeight = metrics.heightPixels;

        ImageReader oldReader = mImageReader;
        mImageReader = ImageReader.newInstance(mWidth, mHeight, PixelFormat.RGBA_8888, 2);
        if (mVirtualDisplay == null) {
            mVirtualDisplay = mMediaProjection.createVirtualDisplay(
                    SCREEN_CAP_TAG, mWidth, mHeight, mDensity,
                    getVirtualDisplayFlags(), mImageReader.getSurface(), null, getHandler());
        } else {
            // Android 14+ permits only one virtual display per consent token.
            mVirtualDisplay.resize(mWidth, mHeight, mDensity);
            mVirtualDisplay.setSurface(mImageReader.getSurface());
        }
        if (oldReader != null) {
            oldReader.setOnImageAvailableListener(null, null);
            oldReader.close();
        }

        mImageReader.setOnImageAvailableListener(new ImageAvailableListener(), getHandler());

        // SGX-FTV: a mirroring VirtualDisplay only pushes a frame when the screen content
        // changes, and a signage screen can sit perfectly still for minutes (image campaign,
        // pairing screen). Without this kick the dashboard stays blank until something moves,
        // which reads as "remote view is broken". Pull the first frame ourselves — the frame
        // produced while the display was being set up is already queued in the ImageReader.
        Handler handler = getHandler();
        if (handler != null) handler.postDelayed(() -> captureFrame(true), 500);
    }

    private static int getVirtualDisplayFlags() {
        // Flags MUST be 0 for a MediaProjection screen-capture display.
        // VIRTUAL_DISPLAY_FLAG_PUBLIC on a same-resolution display blacks out the
        // physical screen on Android 5.x/6.x (the box reconfigures its single display
        // controller), and VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY tells the display NOT
        // to mirror the screen — both are wrong here. 0 gives a private mirror into the
        // ImageReader without affecting the real display.
        return 0;
    }

    public interface IScreenCapture {
        void onScreenCaptured(Bitmap bitmap);
    }
}