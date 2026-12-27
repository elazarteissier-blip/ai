package com.bare.aichat;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Быстрая камера: превью на весь экран, белая круглая кнопка чуть правее центра, громкость = снимок. */
public class CameraActivity extends Activity {

    public static final String EXTRA_PATH = "path";
    private static final int REQ_PERM = 10;

    private TextureView preview;
    private FrameLayout shutter;
    private HandlerThread bgThread;
    private Handler bg;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader reader;
    private Size previewSize;
    private int sensorOrientation = 90;
    private volatile boolean opening;
    private volatile boolean taking;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        preview = new TextureView(this);
        root.addView(preview, new FrameLayout.LayoutParams(-1, -1));

        // Белая круглая кнопка: кольцо + круг внутри, смещена вправо под большой палец.
        shutter = new FrameLayout(this);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(dp(4), Color.WHITE);
        shutter.setBackground(ring);
        View inner = new View(this);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(Color.WHITE);
        inner.setBackground(dot);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(66), dp(66), Gravity.CENTER);
        shutter.addView(inner, ip);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(dp(84), dp(84),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        sp.bottomMargin = dp(56);
        root.addView(shutter, sp);
        shutter.setTranslationX(dp(64));
        shutter.setOnClickListener(v -> takePicture());

        ImageView close = new ImageView(this);
        close.setImageResource(R.drawable.ic_close);
        close.setPadding(dp(12), dp(12), dp(12), dp(12));
        GradientDrawable cb = new GradientDrawable();
        cb.setShape(GradientDrawable.OVAL);
        cb.setColor(0x66000000);
        close.setBackground(cb);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP | Gravity.START);
        cp.topMargin = dp(20);
        cp.leftMargin = dp(16);
        root.addView(close, cp);
        close.setOnClickListener(v -> {
            setResult(RESULT_CANCELED);
            finish();
        });

        setContentView(root);
        preview.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> applyTransform());
    }

    @Override
    protected void onResume() {
        super.onResume();
        startBg();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_PERM);
            return;
        }
        if (preview.isAvailable()) {
            openCamera();
        } else {
            preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override
                public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                    openCamera();
                }

                @Override
                public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                    applyTransform();
                }

                @Override
                public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                    return true;
                }

                @Override
                public void onSurfaceTextureUpdated(SurfaceTexture st) {
                }
            });
        }
    }

    @Override
    protected void onPause() {
        closeCamera();
        stopBg();
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM
                && (grantResults.length == 0 || grantResults[0] != PackageManager.PERMISSION_GRANTED)) {
            Toast.makeText(this, "Нужно разрешение на камеру", Toast.LENGTH_LONG).show();
            setResult(RESULT_CANCELED);
            finish();
        }
        // Если разрешили — onResume вызовется снова и откроет камеру.
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == KeyEvent.KEYCODE_CAMERA) {
            if (event.getRepeatCount() == 0) takePicture();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    // ------------------------------------------------------------------ камера
    private void startBg() {
        if (bgThread != null) return;
        bgThread = new HandlerThread("camera");
        bgThread.start();
        bg = new Handler(bgThread.getLooper());
    }

    private void stopBg() {
        if (bgThread == null) return;
        bgThread.quitSafely();
        try {
            bgThread.join(500);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        bgThread = null;
        bg = null;
    }

    private static Size pickJpegSize(Size[] sizes) {
        Size best = null;
        for (Size s : sizes) {
            long area = (long) s.getWidth() * s.getHeight();
            if (area > 13_000_000L) continue;
            if (best == null || area > (long) best.getWidth() * best.getHeight()) best = s;
        }
        if (best == null) best = sizes[0];
        return best;
    }

    private static Size pickPreviewSize(Size[] sizes, Size jpeg) {
        float ratio = (float) jpeg.getWidth() / jpeg.getHeight();
        Size best = null;
        Size anyBest = null;
        for (Size s : sizes) {
            if (s.getWidth() > 1920 || s.getHeight() > 1080) continue;
            long area = (long) s.getWidth() * s.getHeight();
            if (anyBest == null || area > (long) anyBest.getWidth() * anyBest.getHeight()) anyBest = s;
            float r = (float) s.getWidth() / s.getHeight();
            if (Math.abs(r - ratio) > 0.03f) continue;
            if (best == null || area > (long) best.getWidth() * best.getHeight()) best = s;
        }
        if (best != null) return best;
        return anyBest != null ? anyBest : sizes[0];
    }

    private void openCamera() {
        if (camera != null || opening || bg == null) return;
        CameraManager mgr = (CameraManager) getSystemService(CAMERA_SERVICE);
        try {
            String id = null;
            CameraCharacteristics chars = null;
            for (String cid : mgr.getCameraIdList()) {
                CameraCharacteristics c = mgr.getCameraCharacteristics(cid);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    id = cid;
                    chars = c;
                    break;
                }
            }
            if (id == null) {
                String[] all = mgr.getCameraIdList();
                if (all.length == 0) throw new IllegalStateException("камера не найдена");
                id = all[0];
                chars = mgr.getCameraCharacteristics(id);
            }
            StreamConfigurationMap map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) throw new IllegalStateException("камера недоступна");
            Integer so = chars.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = so != null ? so : 90;
            Size jpeg = pickJpegSize(map.getOutputSizes(ImageFormat.JPEG));
            previewSize = pickPreviewSize(map.getOutputSizes(SurfaceTexture.class), jpeg);
            applyTransform();

            reader = ImageReader.newInstance(jpeg.getWidth(), jpeg.getHeight(), ImageFormat.JPEG, 2);
            reader.setOnImageAvailableListener(this::onJpeg, bg);
            opening = true;
            mgr.openCamera(id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice c) {
                    if (!opening) {          // активити уже на паузе
                        c.close();
                        return;
                    }
                    opening = false;
                    camera = c;
                    startPreview();
                }

                @Override
                public void onDisconnected(CameraDevice c) {
                    opening = false;
                    c.close();
                    camera = null;
                }

                @Override
                public void onError(CameraDevice c, int error) {
                    opening = false;
                    c.close();
                    camera = null;
                    fail("Ошибка камеры (" + error + ")");
                }
            }, bg);
        } catch (CameraAccessException | RuntimeException e) {
            opening = false;
            fail("Камера недоступна: " + e.getMessage());
        }
    }

    private void startPreview() {
        try {
            SurfaceTexture st = preview.getSurfaceTexture();
            if (st == null || camera == null) return;
            st.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            Surface surface = new Surface(st);
            final CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            b.addTarget(surface);
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            camera.createCaptureSession(Arrays.asList(surface, reader.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession s) {
                            if (camera == null) return;
                            session = s;
                            try {
                                s.setRepeatingRequest(b.build(), null, bg);
                            } catch (CameraAccessException | IllegalStateException e) {
                                fail("Не удалось запустить превью");
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession s) {
                            fail("Не удалось настроить камеру");
                        }
                    }, bg);
        } catch (CameraAccessException | IllegalStateException e) {
            fail("Не удалось запустить превью: " + e.getMessage());
        }
    }

    /** Center-crop: превью заполняет экран без растягивания. */
    private void applyTransform() {
        if (preview == null || previewSize == null) return;
        int w = preview.getWidth(), h = preview.getHeight();
        if (w == 0 || h == 0) return;
        // Экран в портрете, буфер камеры альбомный -> видимый контент = H x W буфера.
        float contentRatio = (float) previewSize.getHeight() / previewSize.getWidth();
        float viewRatio = (float) w / h;
        float sx = 1f, sy = 1f;
        if (viewRatio > contentRatio) sy = viewRatio / contentRatio;
        else sx = contentRatio / viewRatio;
        Matrix m = new Matrix();
        m.setScale(sx, sy, w / 2f, h / 2f);
        preview.setTransform(m);
    }

    private void takePicture() {
        if (taking || camera == null || session == null || reader == null) return;
        taking = true;
        shutter.animate().scaleX(0.85f).scaleY(0.85f).setDuration(80)
                .withEndAction(() -> shutter.animate().scaleX(1f).scaleY(1f).setDuration(120).start())
                .start();
        try {
            CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            b.addTarget(reader.getSurface());
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            b.set(CaptureRequest.JPEG_ORIENTATION, sensorOrientation);
            b.set(CaptureRequest.JPEG_QUALITY, (byte) 90);
            session.capture(b.build(), null, bg);
        } catch (CameraAccessException | IllegalStateException e) {
            taking = false;
            toast("Не удалось сделать снимок");
        }
    }

    private void onJpeg(ImageReader r) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null) return;
            ByteBuffer buf = img.getPlanes()[0].getBuffer();
            byte[] bytes = new byte[buf.remaining()];
            buf.get(bytes);
            File out = new File(getCacheDir(), "shot_" + System.currentTimeMillis() + ".jpg");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(bytes);
            }
            final String path = out.getAbsolutePath();
            runOnUiThread(() -> {
                Intent data = new Intent();
                data.putExtra(EXTRA_PATH, path);
                setResult(RESULT_OK, data);
                finish();
            });
        } catch (Exception e) {
            taking = false;
            toast("Ошибка сохранения фото");
        } finally {
            if (img != null) img.close();
        }
    }

    private void closeCamera() {
        try {
            if (session != null) session.close();
        } catch (Exception ignored) {
        }
        session = null;
        try {
            if (camera != null) camera.close();
        } catch (Exception ignored) {
        }
        camera = null;
        if (reader != null) {
            reader.close();
            reader = null;
        }
        opening = false;
        taking = false;
    }

    private void toast(String msg) {
        runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
    }

    private void fail(String msg) {
        runOnUiThread(() -> {
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            setResult(RESULT_CANCELED);
            finish();
        });
    }
}
