package io.github.magicbanana666.tn5250;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.hardware.Camera;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

/** Full-screen camera barcode scanner. Returns the text in extra "code". */
@SuppressWarnings("deprecation")
public final class ScanActivity extends Activity implements SurfaceHolder.Callback {
    private Camera camera;
    private SurfaceHolder holder;
    private boolean surfaceReady, done, torch, continuousFocus;
    private int pw, ph;
    private HandlerThread worker;
    private Handler workHandler;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MultiFormatReader reader = new MultiFormatReader();
    private int frame;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, EnumSet.of(BarcodeFormat.CODE_128, BarcodeFormat.CODE_39,
                BarcodeFormat.CODE_93, BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A,
                BarcodeFormat.UPC_E, BarcodeFormat.ITF, BarcodeFormat.CODABAR, BarcodeFormat.QR_CODE,
                BarcodeFormat.DATA_MATRIX, BarcodeFormat.PDF_417));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        reader.setHints(hints);

        FrameLayout root = new FrameLayout(this);
        SurfaceView sv = new SurfaceView(this);
        root.addView(sv);
        root.addView(new Overlay(this));
        TextView hint = new TextView(this);
        hint.setText("Richt de camera op de barcode");
        hint.setTextColor(Color.WHITE);
        hint.setTextSize(16);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(40), 0, 0);
        root.addView(hint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(0, 0, 0, dp(28));
        Button light = new Button(this);
        light.setText("Lamp");
        light.setOnClickListener(v -> toggleTorch());
        Button cancel = new Button(this);
        cancel.setText("Annuleer");
        cancel.setOnClickListener(v -> { setResult(RESULT_CANCELED); finish(); });
        bar.addView(light);
        bar.addView(cancel);
        root.addView(bar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        setContentView(root);

        holder = sv.getHolder();
        holder.addCallback(this);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
    }

    @Override public void onRequestPermissionsResult(int req, String[] p, int[] res) {
        if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) startCamera();
        else { setResult(RESULT_CANCELED); finish(); }
    }

    @Override protected void onResume() {
        super.onResume();
        worker = new HandlerThread("decode");
        worker.start();
        workHandler = new Handler(worker.getLooper());
        startCamera();
    }

    @Override protected void onPause() {
        super.onPause();
        stopCamera();
        worker.quitSafely();
    }

    @Override public void surfaceCreated(SurfaceHolder h) { surfaceReady = true; startCamera(); }
    @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) { }
    @Override public void surfaceDestroyed(SurfaceHolder h) { surfaceReady = false; stopCamera(); }

    private void startCamera() {
        if (camera != null || !surfaceReady || done) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            int id = 0;
            Camera.CameraInfo info = new Camera.CameraInfo();
            for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
                Camera.getCameraInfo(i, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) { id = i; break; }
            }
            Camera.getCameraInfo(id, info);
            camera = Camera.open(id);
            Camera.Parameters p = camera.getParameters();
            Camera.Size best = null;
            for (Camera.Size s : p.getSupportedPreviewSizes()) {
                if (best == null || Math.abs(s.width * s.height - 1280 * 720) < Math.abs(best.width * best.height - 1280 * 720)) best = s;
            }
            if (best != null) p.setPreviewSize(best.width, best.height);
            List<String> fm = p.getSupportedFocusModes();
            continuousFocus = fm.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            if (continuousFocus) p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            else if (fm.contains(Camera.Parameters.FOCUS_MODE_AUTO)) p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            camera.setParameters(p);
            Camera.Size ps = camera.getParameters().getPreviewSize();
            pw = ps.width;
            ph = ps.height;
            camera.setDisplayOrientation(info.orientation); // activity is locked to portrait
            camera.setPreviewDisplay(holder);
            camera.startPreview();
            if (!continuousFocus) autoFocusLoop();
            requestFrame();
        } catch (Exception e) {
            stopCamera();
            setResult(RESULT_CANCELED);
            finish();
        }
    }

    private void autoFocusLoop() {
        if (camera == null || done) return;
        try { camera.autoFocus((ok, c) -> { }); } catch (RuntimeException ignored) { }
        main.postDelayed(this::autoFocusLoop, 2000);
    }

    private void stopCamera() {
        if (camera == null) return;
        try {
            camera.setPreviewCallback(null);
            camera.stopPreview();
        } catch (RuntimeException ignored) { }
        camera.release();
        camera = null;
        torch = false;
    }

    private void toggleTorch() {
        if (camera == null) return;
        try {
            Camera.Parameters p = camera.getParameters();
            torch = !torch;
            p.setFlashMode(torch ? Camera.Parameters.FLASH_MODE_TORCH : Camera.Parameters.FLASH_MODE_OFF);
            camera.setParameters(p);
        } catch (RuntimeException ignored) { }
    }

    private void requestFrame() {
        if (camera == null || done) return;
        camera.setOneShotPreviewCallback((data, cam) -> {
            final int w = pw, h = ph, n = frame++;
            workHandler.post(() -> {
                String code = decode(data, w, h, (n & 1) == 1);
                main.post(() -> {
                    if (done) return;
                    if (code != null) found(code); else requestFrame();
                });
            });
        });
    }

    private String decode(byte[] data, int w, int h, boolean rotate) {
        try {
            PlanarYUVLuminanceSource src;
            if (rotate) {
                byte[] rot = new byte[w * h];
                for (int y = 0; y < h; y++) {
                    int row = y * w;
                    for (int x = 0; x < w; x++) rot[x * h + (h - 1 - y)] = data[row + x];
                }
                src = new PlanarYUVLuminanceSource(rot, h, w, 0, 0, h, w, false);
            } else {
                src = new PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false);
            }
            Result r = reader.decodeWithState(new BinaryBitmap(new HybridBinarizer(src)));
            return r.getText();
        } catch (Exception e) {
            return null;
        } finally {
            reader.reset();
        }
    }

    private void found(String code) {
        done = true;
        try {
            Vibrator v = getSystemService(Vibrator.class);
            if (v != null) v.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE));
            ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80);
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 150);
            main.postDelayed(tg::release, 300);
        } catch (RuntimeException ignored) { }
        setResult(RESULT_OK, new Intent().putExtra("code", code));
        finish();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    /** Darkens the screen around a target window with a red aiming line. */
    private static final class Overlay extends View {
        private final Paint dim = new Paint(), frame = new Paint(), line = new Paint();

        Overlay(Context c) {
            super(c);
            dim.setColor(0x88000000);
            frame.setColor(Color.WHITE);
            frame.setStyle(Paint.Style.STROKE);
            frame.setStrokeWidth(4);
            line.setColor(0xFFFF3030);
            line.setStrokeWidth(4);
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            float bw = w * 0.85f, bh = h * 0.28f, l = (w - bw) / 2, t = (h - bh) / 2;
            c.drawRect(0, 0, w, t, dim);
            c.drawRect(0, t + bh, w, h, dim);
            c.drawRect(0, t, l, t + bh, dim);
            c.drawRect(l + bw, t, w, t + bh, dim);
            c.drawRect(l, t, l + bw, t + bh, frame);
            c.drawLine(l + 10, t + bh / 2, l + bw - 10, t + bh / 2, line);
        }
    }
}
