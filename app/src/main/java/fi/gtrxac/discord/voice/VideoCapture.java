package fi.gtrxac.discord.voice;

import android.annotation.TargetApi;
import android.content.Context;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Collections;

/**
 * Camera or screen to H.264. The source draws straight into the encoder's
 * input surface. Start and stop on the main thread.
 */
@TargetApi(21)
class VideoCapture {
    private static final String TAG = "Video";

    interface Sink {
        void onFrame(byte[] data, long timeUs);

        /** Called on any thread. */
        void onFailed(String reason);
    }

    final int width;
    final int height;
    final int fps;
    final int bitrate;

    private final Sink sink;
    private final MediaCodec encoder;
    private final Surface surface;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean stopped;
    private CameraDevice camera;
    private MediaProjection projection;
    private VirtualDisplay display;

    VideoCapture(int width, int height, int fps, int bitrate, Sink sink) throws IOException {
        this.width = width;
        this.height = height;
        this.fps = fps;
        this.bitrate = bitrate;
        this.sink = sink;

        MediaFormat format = MediaFormat.createVideoFormat("video/avc", width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        // New viewers and lost packets recover at the next key frame
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
        // A still screen gives no new frames by itself
        format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1000000L / fps);

        encoder = MediaCodec.createEncoderByType("video/avc");
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            surface = encoder.createInputSurface();
            encoder.start();
        }
        catch (RuntimeException e) {
            encoder.release();
            throw new IOException("Video encoder does not work: " + e.getMessage());
        }
        drain();
    }

    private void drain() {
        new Thread("video-encode") {
            public void run() {
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                byte[] config = new byte[0];
                try {
                    while (!stopped) {
                        int index = encoder.dequeueOutputBuffer(info, 100000);
                        if (index < 0) continue;
                        ByteBuffer buffer = encoder.getOutputBuffer(index);
                        byte[] data = new byte[info.size];
                        buffer.position(info.offset);
                        buffer.get(data);
                        encoder.releaseOutputBuffer(index, false);

                        if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            config = data;
                            continue;
                        }
                        // Repeat SPS and PPS with every key frame
                        if ((info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                            byte[] joined = new byte[config.length + data.length];
                            System.arraycopy(config, 0, joined, 0, config.length);
                            System.arraycopy(data, 0, joined, config.length, data.length);
                            data = joined;
                        }
                        sink.onFrame(data, System.nanoTime() / 1000);
                    }
                }
                catch (RuntimeException e) {
                    Log.e(TAG, "Video encoder failed", e);
                    if (!stopped) sink.onFailed("Video encoder failed");
                }
                finally {
                    encoder.release();
                    surface.release();
                }
            }
        }.start();
    }

    /** Falls back to the other camera if the wanted one is missing. The CAMERA permission must be granted. */
    void startCamera(Context context, boolean front) throws Exception {
        CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        String[] ids = manager.getCameraIdList();
        if (ids.length == 0) throw new IOException("No camera");
        String chosen = ids[0];
        int wanted = front ? CameraCharacteristics.LENS_FACING_FRONT :
            CameraCharacteristics.LENS_FACING_BACK;
        for (String id : ids) {
            Integer facing = manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == wanted) {
                chosen = id;
                break;
            }
        }
        manager.openCamera(chosen, new CameraDevice.StateCallback() {
            public void onOpened(CameraDevice device) {
                if (stopped) {
                    device.close();
                    return;
                }
                camera = device;
                preview(device);
            }

            public void onDisconnected(CameraDevice device) {
                device.close();
                if (!stopped) sink.onFailed("Camera disconnected");
            }

            public void onError(CameraDevice device, int error) {
                device.close();
                if (!stopped) sink.onFailed("Camera error " + error);
            }
        }, main);
    }

    private void preview(final CameraDevice device) {
        try {
            final CaptureRequest.Builder request =
                device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            request.addTarget(surface);
            device.createCaptureSession(Collections.singletonList(surface),
                new CameraCaptureSession.StateCallback() {
                    public void onConfigured(CameraCaptureSession session) {
                        if (stopped) return;
                        try {
                            session.setRepeatingRequest(request.build(), null, main);
                        }
                        catch (Exception e) {
                            sink.onFailed("Could not start the camera");
                        }
                    }

                    public void onConfigureFailed(CameraCaptureSession session) {
                        if (!stopped) sink.onFailed("Could not start the camera");
                    }
                }, main);
        }
        catch (Exception e) {
            Log.e(TAG, "Camera failed", e);
            sink.onFailed("Could not start the camera");
        }
    }

    void startScreen(MediaProjection source, int density) {
        projection = source;
        // Required before createVirtualDisplay on Android 14
        source.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                if (!stopped) sink.onFailed(null);
            }
        }, main);
        display = source.createVirtualDisplay("discofi", width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null);
    }

    void stop() {
        if (stopped) return;
        stopped = true;
        if (camera != null) camera.close();
        if (display != null) display.release();
        if (projection != null) projection.stop();
    }
}
