package com.jon.edroid.logger;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.*;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.*;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import android.widget.Toast;
import com.jon.edroid.logging.BugReport;
import com.jon.edroid.logging.LoggingConfig;
import java.io.*;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.*;

/** Screen capture foreground service (R30): one-shot screenshot or
 *  screen recording of whatever app Jon is looking at, via
 *  MediaProjection (system consent dialog each session — Android
 *  requires it; no accessibility/overlay tricks).
 *
 *  Flow for seconds-fast reports: CaptureActivity gets consent over the
 *  buggy app, finishes (buggy app visible again), this service waits
 *  config.screenshot_delay_ms, captures into the draft report, then
 *  opens the composer. Recording runs until Jon taps Stop in the
 *  notification / QS tile / Logger, or the config max duration hits. */
public class CaptureService extends Service {
    public static final String ACTION_SCREENSHOT = "com.jon.edroid.logger.SHOOT";
    public static final String ACTION_RECORD = "com.jon.edroid.logger.RECORD";
    public static final String ACTION_STOP = "com.jon.edroid.logger.STOP";
    public static final String EXTRA_REPORT_ID = "report_id";
    public static final String EXTRA_RESULT_CODE = "result_code";
    public static final String EXTRA_RESULT_DATA = "result_data";
    public static final String EXTRA_DELAY_MS = "delay_ms";

    public static volatile boolean recording = false;
    public static volatile String recordingReportId = "";
    public static volatile long recordingStartedMs = 0;

    private static final int NOTIF_ID = 42;
    private static final String CHANNEL = "capture";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ReportStore store;
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private MediaRecorder recorder;
    private File recordFile;
    private String reportId = "";
    private boolean shotDone = false;

    @Override public void onCreate() {
        super.onCreate();
        store = new ReportStore(this);
        NotificationManager nm = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL,
                    "Bug capture", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        String action = intent.getAction();
        try {
            if (ACTION_STOP.equals(action)) {
                finishRecording(true);
                return START_NOT_STICKY;
            }
            reportId = intent.getStringExtra(EXTRA_REPORT_ID);
            if (reportId == null) reportId = "";
            int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED);
            Intent data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
            boolean record = ACTION_RECORD.equals(action);
            startForegroundWithType(notification(record
                    ? "Recording bug — tap to stop & report"
                    : "Capturing screenshot…", record));
            if (data == null || resultCode != Activity.RESULT_OK) {
                fail("screen capture consent missing");
                return START_NOT_STICKY;
            }
            MediaProjectionManager mpm = (MediaProjectionManager)
                    getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = mpm.getMediaProjection(resultCode, data);
            if (projection == null) { fail("MediaProjection unavailable"); return START_NOT_STICKY; }
            projection.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() {
                    // System revoked capture (e.g. Jon tapped Stop in the
                    // system UI). Finalise whatever we have.
                    if (recording) finishRecording(true);
                }
            }, handler);
            final LoggingConfig cfg = store.config();
            final boolean doRecord = record;
            int delayOverride = intent.getIntExtra(EXTRA_DELAY_MS, -1);
            final int delayMs = delayOverride >= 0
                    ? Math.min(delayOverride, 15000) : cfg.screenshotDelayMs;
            handler.postDelayed(new Runnable() {
                public void run() {
                    try {
                        if (doRecord) startRecording(cfg);
                        else takeScreenshot(cfg);
                    } catch (Exception e) {
                        fail("capture failed: " + e.getMessage());
                    }
                }
            }, Math.max(0, delayMs));
        } catch (Exception e) {
            fail("capture failed: " + e.getMessage());
        }
        return START_NOT_STICKY;
    }

    private void startForegroundWithType(Notification n) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private Notification notification(String text, boolean withStop) {
        Intent open = new Intent(this, MainActivity.class);
        if (!reportId.isEmpty()) open.putExtra("report_id", reportId);
        PendingIntent pi = PendingIntent.getActivity(this, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("eDroid Logger")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true);
        if (withStop) {
            Intent stop = new Intent(this, CaptureService.class)
                    .setAction(ACTION_STOP);
            PendingIntent spi = PendingIntent.getService(this, 2, stop,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(
                    android.R.drawable.ic_media_pause, "Stop & report", spi).build());
        }
        return b.build();
    }

    private int[] screenSize() {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        if (wm != null) wm.getDefaultDisplay().getRealMetrics(dm);
        else dm = getResources().getDisplayMetrics();
        return new int[]{dm.widthPixels, dm.heightPixels, dm.densityDpi};
    }

    // ---- screenshot ----

    private void takeScreenshot(final LoggingConfig cfg) {
        final int[] s = screenSize();
        reader = ImageReader.newInstance(s[0], s[1], PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            public void onImageAvailable(ImageReader r) {
                if (shotDone) return;
                Image image = null;
                try {
                    image = r.acquireLatestImage();
                    if (image == null) return;
                    shotDone = true;
                    Bitmap bmp = bitmapFrom(image, s[0], s[1]);
                    BugReport report = ensureReport();
                    String name = "screenshot-"
                            + new SimpleDateFormat("HHmmss", Locale.US).format(new Date())
                            + ".jpg";
                    File out = new File(store.reportDir(report.id), name);
                    OutputStream os = new BufferedOutputStream(
                            new FileOutputStream(out), 65536);
                    try {
                        bmp.compress(Bitmap.CompressFormat.JPEG,
                                cfg.screenshotQuality, os);
                    } finally { os.close(); bmp.recycle(); }
                    store.registerMedia(report, out, "screenshot", "image/jpeg");
                    store.log("screenshot captured -> report " + report.id);
                    cleanup();
                    openComposer(report.id, "Screenshot added — tap Send, or add a note");
                } catch (Exception e) {
                    fail("screenshot failed: " + e.getMessage());
                } finally {
                    if (image != null) image.close();
                }
            }
        }, handler);
        display = projection.createVirtualDisplay("edroid-logger-shot",
                s[0], s[1], s[2],
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.getSurface(), null, handler);
        handler.postDelayed(new Runnable() {
            public void run() {
                if (!shotDone) fail("screenshot timed out (no frame)");
            }
        }, 5000);
    }

    private Bitmap bitmapFrom(Image image, int width, int height) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        int rowPadding = rowStride - pixelStride * width;
        Bitmap bmp = Bitmap.createBitmap(width + rowPadding / pixelStride,
                height, Bitmap.Config.ARGB_8888);
        bmp.copyPixelsFromBuffer(buf);
        if (rowPadding == 0) return bmp;
        Bitmap cropped = Bitmap.createBitmap(bmp, 0, 0, width, height);
        bmp.recycle();
        return cropped;
    }

    // ---- recording ----

    private void startRecording(LoggingConfig cfg) throws IOException {
        int[] s = screenSize();
        int w = s[0], h = s[1];
        if (w > cfg.recordMaxWidth) {
            h = (int) ((long) h * cfg.recordMaxWidth / w);
            w = cfg.recordMaxWidth;
        }
        w = Math.max(320, w - (w % 2));
        h = Math.max(320, h - (h % 2));
        BugReport report = ensureReport();
        reportId = report.id;
        String name = "recording-"
                + new SimpleDateFormat("HHmmss", Locale.US).format(new Date()) + ".mp4";
        recordFile = new File(store.reportDir(report.id), name);
        recorder = new MediaRecorder();
        recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        recorder.setOutputFile(recordFile.getAbsolutePath());
        recorder.setVideoSize(w, h);
        recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
        recorder.setVideoEncodingBitRate(cfg.recordBitrate);
        recorder.setVideoFrameRate(cfg.recordFps);
        recorder.prepare();
        display = projection.createVirtualDisplay("edroid-logger-record",
                w, h, s[2], DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                recorder.getSurface(), null, handler);
        recorder.start();
        recording = true;
        recordingReportId = report.id;
        recordingStartedMs = System.currentTimeMillis();
        store.log("recording started -> report " + report.id + " " + w + "x" + h);
        Toast.makeText(this, "Recording bug — stop from notification / tile",
                Toast.LENGTH_SHORT).show();
        handler.postDelayed(new Runnable() {
            public void run() { if (recording) finishRecording(true); }
        }, (long) cfg.recordMaxSeconds * 1000L);
    }

    private synchronized void finishRecording(boolean openComposer) {
        if (!recording) { cleanup(); stopSelf(); return; }
        recording = false;
        long durMs = System.currentTimeMillis() - recordingStartedMs;
        String rid = recordingReportId;
        recordingReportId = "";
        try {
            if (recorder != null) {
                try { recorder.stop(); } catch (Exception e) {
                    store.log("recorder stop: " + e);
                }
            }
        } finally {
            cleanup();
        }
        try {
            BugReport report = store.load(rid);
            if (report != null && recordFile != null && recordFile.isFile()
                    && recordFile.length() > 0) {
                BugReport.Media m = store.registerMedia(report, recordFile,
                        "recording", "video/mp4");
                if (m.durationMs <= 0) { m.durationMs = durMs; store.save(report); }
                store.log("recording saved " + recordFile.length() + " B, "
                        + durMs + " ms -> report " + rid);
                if (openComposer)
                    openComposer(rid, "Recording added — tap Send, or add a note");
            } else {
                fail("recording produced no file");
                return;
            }
        } catch (Exception e) {
            fail("saving recording failed: " + e.getMessage());
            return;
        }
        stopSelf();
    }

    private BugReport ensureReport() {
        BugReport r = reportId.isEmpty() ? null : store.load(reportId);
        if (r == null) {
            r = store.create("");
            reportId = r.id;
        }
        return r;
    }

    private void openComposer(String rid, String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra("report_id", rid);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(i);
        stopSelf();
    }

    private void fail(String msg) {
        store.log("capture fail: " + msg);
        Toast.makeText(this, "eDroid Logger: " + msg, Toast.LENGTH_LONG).show();
        cleanup();
        stopSelf();
    }

    private void cleanup() {
        try { if (display != null) display.release(); } catch (Exception ignored) {}
        display = null;
        try { if (reader != null) reader.close(); } catch (Exception ignored) {}
        reader = null;
        try {
            if (recorder != null) { recorder.reset(); recorder.release(); }
        } catch (Exception ignored) {}
        recorder = null;
        try { if (projection != null) projection.stop(); } catch (Exception ignored) {}
        projection = null;
        try { stopForeground(true); } catch (Exception ignored) {}
    }

    @Override public void onDestroy() {
        if (recording) finishRecording(false);
        cleanup();
        super.onDestroy();
    }
}
