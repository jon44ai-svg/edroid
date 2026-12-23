package com.jon.edroid.logger;

import android.app.Activity;
import android.content.*;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;
import com.jon.edroid.logging.BugReport;

/** Translucent consent trampoline (R30): launched from QS tile /
 *  launcher shortcut / Logger buttons while Jon is looking at the buggy
 *  app. Shows only the system screen-capture consent, hands the result
 *  to CaptureService, and finishes — revealing the buggy app again
 *  before the capture delay elapses. Total added friction: one tap on
 *  the system dialog. */
public class CaptureActivity extends Activity {
    public static final String ACTION_SCREENSHOT =
            "com.jon.edroid.logger.action.SCREENSHOT";
    public static final String ACTION_RECORD =
            "com.jon.edroid.logger.action.RECORD";
    private static final int REQ_CAPTURE = 7;
    private boolean record = false;
    private String reportId = "";
    private boolean createdReport = false;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Intent in = getIntent();
        record = ACTION_RECORD.equals(in.getAction())
                || in.getBooleanExtra("record", false);
        reportId = in.getStringExtra("report_id");
        if (reportId == null) reportId = "";
        if (record && CaptureService.recording) {
            // Tapping Record again = stop. Seconds-fast toggle.
            startService(new Intent(this, CaptureService.class)
                    .setAction(CaptureService.ACTION_STOP));
            finish();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{"android.permission.POST_NOTIFICATIONS"}, 8);
        }
        if (reportId.isEmpty()) {
            BugReport r = new ReportStore(this).create(
                    in.getStringExtra("app") == null ? "" : in.getStringExtra("app"));
            reportId = r.id;
            createdReport = true;
        }
        MediaProjectionManager mpm = (MediaProjectionManager)
                getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) {
            Toast.makeText(this, "Screen capture unavailable on this device",
                    Toast.LENGTH_LONG).show();
            abandonEmptyReport();
            finish();
            return;
        }
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_CAPTURE) { finish(); return; }
        if (result != RESULT_OK || data == null) {
            Toast.makeText(this, "Capture cancelled", Toast.LENGTH_SHORT).show();
            abandonEmptyReport();
            finish();
            return;
        }
        Intent svc = new Intent(this, CaptureService.class);
        svc.setAction(record ? CaptureService.ACTION_RECORD
                : CaptureService.ACTION_SCREENSHOT);
        svc.putExtra(CaptureService.EXTRA_REPORT_ID, reportId);
        svc.putExtra(CaptureService.EXTRA_RESULT_CODE, result);
        svc.putExtra(CaptureService.EXTRA_RESULT_DATA, data);
        int delay = getIntent().getIntExtra("delay_ms", -1);
        if (delay >= 0) {
            svc.putExtra(CaptureService.EXTRA_DELAY_MS, delay);
            if (delay > 1000)
                Toast.makeText(this, "Switch to the buggy app now — capturing in "
                        + (delay / 1000) + "s", Toast.LENGTH_LONG).show();
        }
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
        else startService(svc);
        finish();
    }

    private void abandonEmptyReport() {
        if (!createdReport || reportId.isEmpty()) return;
        ReportStore store = new ReportStore(this);
        BugReport r = store.load(reportId);
        if (r != null && r.media.isEmpty() && r.title.isEmpty() && r.what.isEmpty())
            store.delete(r);
    }
}
