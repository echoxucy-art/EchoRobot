package com.aikeminit.robot;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.YuvImage;
import android.hardware.Camera;
import android.media.FaceDetector;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.Surface;
import android.view.TextureView;
import android.view.WindowManager;

import java.io.File;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@SuppressWarnings("deprecation")
final class RobotCamera implements TextureView.SurfaceTextureListener {
    interface Listener {
        void onCameraReady();
        void onCameraError(String message);
        void onFace(float horizontalPosition);
        void onSaved(String filename);
    }

    interface FrameListener { void onFrame(byte[] jpeg); }

    private final Context context;
    private final TextureView preview;
    private final Listener listener;
    private final boolean faceTracking;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Camera camera;
    private int requestedFacing = -1;
    private int generation;
    private int jpegRotation;
    private int previewWidth;
    private int previewHeight;
    private long lastSample;
    private boolean detecting;
    private boolean capturing;

    RobotCamera(Context context, TextureView preview, Listener listener) {
        this(context, preview, listener, true);
    }

    RobotCamera(Context context, TextureView preview, Listener listener, boolean faceTracking) {
        this.context = context;
        this.preview = preview;
        this.listener = listener;
        this.faceTracking = faceTracking;
        preview.setSurfaceTextureListener(this);
    }

    void open(boolean front) {
        close();
        requestedFacing = front ? Camera.CameraInfo.CAMERA_FACING_FRONT : Camera.CameraInfo.CAMERA_FACING_BACK;
        if (preview.isAvailable()) start(preview.getSurfaceTexture());
    }

    void close() {
        generation++;
        requestedFacing = -1;
        detecting = false;
        capturing = false;
        lastSample = 0;
        if (camera != null) {
            camera.setPreviewCallback(null);
            try { camera.stopPreview(); } catch (RuntimeException ignored) { }
            camera.release();
            camera = null;
        }
    }

    void destroy() {
        close();
        worker.shutdown();
    }

    void liveFrame(FrameListener receiver) {
        if (camera == null || capturing) {
            receiver.onFrame(null);
            return;
        }
        int token = generation;
        int width = previewWidth, height = previewHeight, rotation = jpegRotation;
        try {
            if (camera.getParameters().getPreviewFormat() != ImageFormat.NV21) {
                receiver.onFrame(null);
                return;
            }
            camera.setOneShotPreviewCallback((data, source) -> {
                if (token != generation || source != camera) return;
                worker.execute(() -> {
                    byte[] result = null;
                    try { result = encodeFrame(data, width, height, rotation); }
                    catch (RuntimeException ignored) { }
                    byte[] jpeg = result;
                    preview.post(() -> {
                        if (token == generation) receiver.onFrame(jpeg);
                    });
                });
            });
        } catch (RuntimeException error) {
            receiver.onFrame(null);
        }
    }

    private static byte[] encodeFrame(byte[] data, int width, int height, int rotation) {
        if (data == null || data.length < width * height * 3 / 2) return null;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        YuvImage frame = new YuvImage(data, ImageFormat.NV21, width, height, null);
        if (!frame.compressToJpeg(new Rect(0, 0, width, height), 75, output)) return null;
        byte[] original = output.toByteArray();
        if (rotation == 0) return original;
        Bitmap source = BitmapFactory.decodeByteArray(original, 0, original.length);
        if (source == null) return null;
        Bitmap rotated = null;
        try {
            Matrix transform = new Matrix();
            transform.postRotate(rotation);
            rotated = Bitmap.createBitmap(source, 0, 0, width, height, transform, true);
            output.reset();
            return rotated.compress(Bitmap.CompressFormat.JPEG, 75, output) ? output.toByteArray() : null;
        } finally {
            if (rotated != null && rotated != source) rotated.recycle();
            source.recycle();
        }
    }

    void snap() {
        if (camera == null || capturing) return;
        final int frame = generation;
        capturing = true;
        try {
            camera.setPreviewCallback(null);
            camera.takePicture(null, null, (data, source) -> {
                if (frame != generation || source != camera) return;
                worker.execute(() -> {
                    String filename = null;
                    try { filename = save(data); } catch (IOException | RuntimeException ignored) { }
                    final String result = filename;
                    preview.post(() -> {
                        if (frame != generation) return;
                        capturing = false;
                        try {
                            camera.startPreview();
                            attachFaceDetection();
                        } catch (RuntimeException exception) {
                            fail("无法恢复相机预览");
                            return;
                        }
                        if (result == null) listener.onCameraError("照片保存失败，请检查存储空间和权限");
                        else listener.onSaved(result);
                    });
                });
            });
        } catch (RuntimeException exception) {
            fail("相机拍摄失败");
        }
    }

    private void start(SurfaceTexture surface) {
        if (requestedFacing < 0 || camera != null) return;
        Camera.CameraInfo info = new Camera.CameraInfo();
        try {
            int cameraId = 0;
            int count = Camera.getNumberOfCameras();
            while (cameraId < count) {
                Camera.getCameraInfo(cameraId, info);
                if (info.facing == requestedFacing) break;
                cameraId++;
            }
            if (cameraId == count) {
                fail("系统没有找到这个相机");
                return;
            }
            camera = Camera.open(cameraId);
            Camera.Parameters parameters = camera.getParameters();
            Camera.Size chosenPreview = chooseSize(parameters.getSupportedPreviewSizes(), 640 * 480, 4f / 3f);
            Camera.Size picture = chooseSize(parameters.getSupportedPictureSizes(), 1600 * 1200, 4f / 3f);
            if (chosenPreview != null) parameters.setPreviewSize(chosenPreview.width, chosenPreview.height);
            if (picture != null) parameters.setPictureSize(picture.width, picture.height);
            List<Integer> formats = parameters.getSupportedPreviewFormats();
            if (formats != null && formats.contains(ImageFormat.NV21)) parameters.setPreviewFormat(ImageFormat.NV21);
            List<String> focus = parameters.getSupportedFocusModes();
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                parameters.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            int degrees = displayDegrees();
            boolean front = isFront();
            jpegRotation = (info.orientation + (front ? degrees : -degrees) + 360) % 360;
            parameters.setRotation(jpegRotation);
            try { camera.setParameters(parameters); } catch (RuntimeException ignored) { }
            int orientation = front ? (360 - jpegRotation) % 360 : jpegRotation;
            camera.setDisplayOrientation(orientation);
            Camera.Size size = camera.getParameters().getPreviewSize();
            previewWidth = size.width;
            previewHeight = size.height;
            resizePreview();
            camera.setErrorCallback((error, failed) -> fail("系统相机暂时不可用"));
            camera.setPreviewTexture(surface);
            camera.startPreview();
            attachFaceDetection();
            listener.onCameraReady();
        } catch (IOException | RuntimeException exception) {
            fail("无法打开相机，请检查权限或其他相机 App");
        }
    }

    private void attachFaceDetection() {
        if (!faceTracking || !isFront() || camera.getParameters().getPreviewFormat() != ImageFormat.NV21) return;
        camera.setPreviewCallback((frame, source) -> {
            long now = SystemClock.uptimeMillis();
            int size = previewWidth * previewHeight;
            if (frame == null || frame.length < size || detecting || now - lastSample < 700) return;
            lastSample = now;
            detecting = true;
            final int token = generation;
            final int width = previewWidth;
            final int height = previewHeight;
            final int angle = jpegRotation;
            final byte[] luma = Arrays.copyOf(frame, size);
            worker.execute(() -> {
                float position = Float.NaN;
                try { position = findFace(luma, width, height, angle); } catch (RuntimeException ignored) { }
                final float x = position;
                preview.post(() -> {
                    if (token != generation) return;
                    detecting = false;
                    if (!capturing) listener.onFace(x);
                });
            });
        });
    }

    private static float findFace(byte[] luma, int width, int height, int angle) {
        boolean quarterTurn = angle == 90 || angle == 270;
        int factor = Math.max(2, Math.max(width, height) / 250);
        int w = ((quarterTurn ? height : width) / factor) & ~1;
        int h = (quarterTurn ? width : height) / factor;
        int[] pixels = new int[w * h];
        for (int row = 0; row < h; row++) {
            int y = row * factor;
            for (int col = 0; col < w; col++) {
                int x = col * factor;
                int index;
                switch (angle) {
                    case 90: index = (height - 1 - x) * width + y; break;
                    case 180: index = (height - 1 - y) * width + (width - 1 - x); break;
                    case 270: index = x * width + (width - 1 - y); break;
                    default: index = y * width + x;
                }
                int gray = luma[index] & 0xff;
                pixels[row * w + col] = 0xff000000 | (gray << 16) | (gray << 8) | gray;
            }
        }
        Bitmap bitmap = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.RGB_565);
        try {
            FaceDetector.Face[] faces = new FaceDetector.Face[1];
            if (new FaceDetector(w, h, 1).findFaces(bitmap, faces) == 0) return Float.NaN;
            PointF center = new PointF();
            faces[0].getMidPoint(center);
            return 1f - 2f * center.x / w;
        } finally {
            bitmap.recycle();
        }
    }

    private String save(byte[] data) throws IOException {
        if (data == null || data.length < 4) throw new IOException("Camera returned no JPEG");
        String filename = "MiniT_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date()) + ".jpg";
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, filename);
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Mini T");
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
            ContentResolver resolver = context.getContentResolver();
            Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("Could not create photo");
            try {
                try (OutputStream output = resolver.openOutputStream(uri)) {
                    if (output == null) throw new IOException("Could not open photo");
                    output.write(data);
                }
                values.clear();
                values.put(MediaStore.Images.Media.IS_PENDING, 0);
                resolver.update(uri, values, null, null);
            } catch (IOException | RuntimeException exception) {
                resolver.delete(uri, null, null);
                throw exception;
            }
        } else {
            File folder = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Mini T");
            if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Could not open Pictures/Mini T");
            File temporary = new File(folder, filename + ".part");
            File photo = new File(folder, filename);
            try {
                try (FileOutputStream output = new FileOutputStream(temporary)) { output.write(data); }
                if (!temporary.renameTo(photo)) throw new IOException("Could not finish writing photo");
            } finally {
                if (temporary.exists()) temporary.delete();
            }
            MediaScannerConnection.scanFile(context, new String[]{photo.getAbsolutePath()}, null, null);
        }
        return filename;
    }

    private boolean isFront() { return requestedFacing == Camera.CameraInfo.CAMERA_FACING_FRONT; }

    private int displayDegrees() {
        WindowManager manager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        switch (manager.getDefaultDisplay().getRotation()) {
            case Surface.ROTATION_90: return 90;
            case Surface.ROTATION_180: return 180;
            case Surface.ROTATION_270: return 270;
            default: return 0;
        }
    }

    private static Camera.Size chooseSize(List<Camera.Size> options, int pixels, float aspect) {
        if (options == null || options.isEmpty()) return null;
        Camera.Size best = options.get(0);
        double bestError = Double.POSITIVE_INFINITY;
        for (Camera.Size size : options) {
            double error = Math.abs(Math.log((double) size.width * size.height / pixels))
                    + 3 * Math.abs((float) size.width / size.height - aspect);
            if (error < bestError) {
                best = size;
                bestError = error;
            }
        }
        return best;
    }

    private void resizePreview() {
        boolean rotated = jpegRotation == 90 || jpegRotation == 270;
        int width = rotated ? previewHeight : previewWidth;
        int height = rotated ? previewWidth : previewHeight;
        if (width <= 0 || height <= 0 || preview.getWidth() == 0 || preview.getHeight() == 0) return;
        float surfaceRatio = (float) preview.getWidth() / preview.getHeight();
        float frameRatio = (float) width / height;
        Matrix transform = new Matrix();
        transform.setScale(Math.max(1f, frameRatio / surfaceRatio), Math.max(1f, surfaceRatio / frameRatio),
                preview.getWidth() * 0.5f, preview.getHeight() * 0.5f);
        preview.setTransform(transform);
    }

    private void fail(String message) {
        close();
        listener.onCameraError(message);
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) { start(surface); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) { resizePreview(); }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) { close(); return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) { }
}
