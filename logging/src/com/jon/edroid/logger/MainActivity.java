package com.jon.edroid.logger;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.view.*;
import android.widget.*;
import com.jon.edroid.logging.BugReport;
import com.jon.edroid.logging.BundleBuilder;
import com.jon.edroid.logging.LoggingConfig;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

/** eDroid Logger (R30): separated logging / bug-report layer.
 *  Seconds-fast flow: capture (tile/shortcut/share/button) -> composer
 *  opens with media attached -> one tap "Send bundle to agent" pulls
 *  fresh eDroid logs, zips media+report+logs (edroid.bug/1), saves a
 *  copy to Downloads/ApkManager/bug-reports and opens the share sheet.
 *  Notes are optional; media + logs are the report. */
public class MainActivity extends Activity {
    private static final int REQ_ATTACH = 11;
    private ReportStore store;
    private LoggingConfig cfg;
    private BugReport current; // composer target; null = draft list
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout content;
    private TextView statusView;
    private Net.Release updateRelease;
    private String logStatus = "";

    // composer fields (for autosave)
    private EditText fApp, fTitle, fWhat, fExpected, fSteps;
    // v1.0.1: severity is an app-styled chip row, not a native Spinner.
    private String selectedSeverity;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new ReportStore(this);
        cfg = store.config();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{"android.permission.POST_NOTIFICATIONS"}, 8);
        }
        buildLayout();
        handleIntent(getIntent());
        refresh();
        updateConfig(false);
        checkUpdate(false);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
        refresh();
    }

    @Override protected void onResume() {
        super.onResume();
        cfg = store.config();
        if (current != null) {
            BugReport fresh = store.load(current.id);
            if (fresh != null && fresh.media.size() != current.media.size())
                current = fresh;
        }
        refresh();
    }

    @Override protected void onPause() {
        saveFields();
        super.onPause();
    }

    @Override public void onBackPressed() {
        if (current != null) {
            saveFields();
            current = null;
            refresh();
        } else super.onBackPressed();
    }

    private void handleIntent(Intent in) {
        if (in == null) return;
        String action = in.getAction();
        if (Intent.ACTION_SEND.equals(action)
                || Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            importShared(in);
            return;
        }
        String rid = in.getStringExtra("report_id");
        if (rid != null && !rid.isEmpty()) {
            BugReport r = store.load(rid);
            if (r != null) current = r;
            return;
        }
        if ("com.jon.edroid.logger.action.NEW_REPORT".equals(action)) {
            current = store.create(in.getStringExtra("app") == null
                    ? "" : in.getStringExtra("app"));
        }
    }

    // ---------- layout helpers ----------

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void buildLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF121212);
        root.setPadding(dp(12), dp(12), dp(12), dp(8));
        TextView title = tv("🐞 eDroid Logger " + ReportStore.VERSION, 20, true, 0xFFFFFFFF);
        root.addView(title);
        statusView = tv("", 12, false, 0xFFCE93D8);
        root.addView(statusView);
        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private TextView tv(String s, int sp, boolean bold, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(2), 0, dp(2));
        return t;
    }

    private Button btn(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(0xFFFFFFFF);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(20));
        g.setColor(0xFF4A148C);
        b.setBackground(g);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), dp(3), dp(2), dp(3));
        b.setLayoutParams(lp);
        return b;
    }

    private Button bigBtn(String s, int color, View.OnClickListener l) {
        Button b = btn(s, l);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(24));
        g.setColor(color);
        b.setBackground(g);
        b.setTextSize(16);
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), dp(4), dp(2), dp(4));
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(14));
        g.setColor(0xFF1E1E1E);
        c.setBackground(g);
        c.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(4));
        c.setLayoutParams(lp);
        return c;
    }

    private LinearLayout row(View... views) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (View v : views) r.addView(v);
        return r;
    }

    private EditText input(String hint, String value, boolean multi) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(0xFF777777);
        e.setText(value == null ? "" : value);
        e.setTextColor(0xFFFFFFFF);
        e.setTextSize(14);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(10));
        g.setColor(0xFF262626);
        e.setBackground(g);
        e.setPadding(dp(10), dp(8), dp(10), dp(8));
        if (multi) {
            e.setMinLines(2);
            e.setGravity(Gravity.TOP);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(3), 0, dp(3));
        e.setLayoutParams(lp);
        return e;
    }

    private void status(String s) {
        if (statusView != null) statusView.setText(s);
    }

    private static String humanSize(long n) {
        if (n < 1024) return n + " B";
        if (n < 1048576) return String.format(Locale.US, "%.0f KB", n / 1024.0);
        return String.format(Locale.US, "%.1f MB", n / 1048576.0);
    }

    private static String date(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                .format(new Date(ms));
    }

    // ---------- screens ----------

    private void refresh() {
        if (content == null) return;
        content.removeAllViews();
        fApp = fTitle = fWhat = fExpected = fSteps = null;
        selectedSeverity = null;
        status("Logging config v" + cfg.version + " (" + cfg.updatedAt
                + ") · updates in seconds, no reinstall"
                + (updateRelease != null
                        ? "\n⬆ Logger " + updateRelease.tag + " available" : ""));
        if (CaptureService.recording) {
            long secs = (System.currentTimeMillis()
                    - CaptureService.recordingStartedMs) / 1000;
            content.addView(bigBtn("⏹ Stop recording (" + secs
                    + "s) & open report", 0xFFB71C1C, new View.OnClickListener() {
                public void onClick(View v) {
                    startService(new Intent(MainActivity.this, CaptureService.class)
                            .setAction(CaptureService.ACTION_STOP));
                }
            }));
        }
        if (current == null) buildList();
        else buildComposer();
    }

    private void buildList() {
        content.addView(tv("Capture a bug in seconds — from any app: "
                + "QS tiles “Bug screenshot / Bug record”, launcher "
                + "long-press shortcuts, or share a screenshot to Logger.",
                12, false, 0xFFAAAAAA));
        content.addView(row(
                btn("📸 Screenshot bug", new View.OnClickListener() {
                    public void onClick(View v) { capture(false, null); }
                }),
                btn("⏺ Record bug", new View.OnClickListener() {
                    public void onClick(View v) { capture(true, null); }
                }),
                btn("✏️ New report", new View.OnClickListener() {
                    public void onClick(View v) {
                        current = store.create("");
                        refresh();
                    }
                })));
        content.addView(row(
                btn("⟳ Update logging config", new View.OnClickListener() {
                    public void onClick(View v) { updateConfig(true); }
                }),
                btn(updateRelease == null ? "Check Logger update"
                        : "⬆ Install Logger " + updateRelease.tag,
                        new View.OnClickListener() {
                    public void onClick(View v) {
                        if (updateRelease == null) checkUpdate(true);
                        else downloadUpdate();
                    }
                })));
        List<BugReport> drafts = store.list();
        content.addView(tv("Reports (" + drafts.size() + ")", 15, true, 0xFFCE93D8));
        if (drafts.isEmpty())
            content.addView(tv("No reports yet. Capture one above — "
                    + "media + fresh eDroid logs bundle automatically.",
                    13, false, 0xFFAAAAAA));
        for (final BugReport r : drafts) {
            LinearLayout c = card();
            c.addView(tv((r.sent ? "✓ sent · " : "draft · ")
                    + (r.title.isEmpty() ? "(untitled)" : r.title),
                    15, true, 0xFFFFFFFF));
            c.addView(tv((r.app.isEmpty() ? "app?" : r.app) + " · " + r.severity
                    + " · " + date(r.createdAtMs) + " · " + r.media.size()
                    + " media (" + humanSize(r.mediaBytes()) + ")",
                    12, false, 0xFFAAAAAA));
            c.addView(row(
                    btn("Open", new View.OnClickListener() {
                        public void onClick(View v) { current = r; refresh(); }
                    }),
                    btn("Send bundle", new View.OnClickListener() {
                        public void onClick(View v) { current = r; sendBundle(); }
                    }),
                    btn("Delete", new View.OnClickListener() {
                        public void onClick(View v) {
                            confirm("Delete this report?",
                                    r.media.size() + " media file(s) go too.",
                                    new Runnable() { public void run() {
                                        store.delete(r);
                                        refresh();
                                    }});
                        }
                    })));
            content.addView(c);
        }
    }

    private void buildComposer() {
        final BugReport r = current;
        content.addView(row(
                btn("← Reports", new View.OnClickListener() {
                    public void onClick(View v) {
                        saveFields(); current = null; refresh();
                    }
                }),
                tv("  " + (r.sent ? "✓ sent" : "draft") + " · " + date(r.createdAtMs)
                        + " · " + r.id, 12, false, 0xFFAAAAAA)));
        // app presets from hot-updatable config
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        for (final String preset : cfg.appPresets) {
            chips.addView(btn(preset, new View.OnClickListener() {
                public void onClick(View v) {
                    if (fApp != null) fApp.setText(preset);
                }
            }));
        }
        hsv.addView(chips);
        content.addView(hsv);
        fApp = input("App (tap a preset or type)", r.app, false);
        content.addView(fApp);
        fTitle = input(cfg.prompt("title"), r.title, false);
        content.addView(fTitle);
        content.addView(tv("Severity", 13, false, 0xFFAAAAAA));
        List<String> sevs = new ArrayList<String>(cfg.severities);
        if (!sevs.contains(r.severity)) sevs.add(0, r.severity);
        selectedSeverity = r.severity;
        HorizontalScrollView sevScroll = new HorizontalScrollView(this);
        final LinearLayout sevChips = new LinearLayout(this);
        sevChips.setOrientation(LinearLayout.HORIZONTAL);
        for (final String sev : sevs) {
            final Button chip = btn(sev, null);
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    selectedSeverity = sev;
                    styleSeverityChips(sevChips, sevs);
                }
            });
            sevChips.addView(chip);
        }
        styleSeverityChips(sevChips, sevs);
        sevScroll.addView(sevChips);
        content.addView(sevScroll);
        fWhat = input(cfg.prompt("what"), r.what, true);
        content.addView(fWhat);
        fExpected = input(cfg.prompt("expected"), r.expected, true);
        content.addView(fExpected);
        fSteps = input(cfg.prompt("steps"), r.steps, true);
        content.addView(fSteps);

        content.addView(tv("Media (" + r.media.size() + ", "
                + humanSize(r.mediaBytes()) + ")", 15, true, 0xFFCE93D8));
        for (final BugReport.Media m : new ArrayList<BugReport.Media>(r.media)) {
            LinearLayout c = card();
            if (m.mime.startsWith("image/")) {
                try {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inSampleSize = 8;
                    Bitmap bmp = BitmapFactory.decodeFile(
                            new File(store.reportDir(r.id), m.fileName)
                                    .getAbsolutePath(), o);
                    if (bmp != null) {
                        ImageView iv = new ImageView(this);
                        iv.setImageBitmap(bmp);
                        iv.setAdjustViewBounds(true);
                        iv.setMaxHeight(dp(220));
                        c.addView(iv);
                    }
                } catch (Exception ignored) {}
            }
            c.addView(tv((m.kind.equals("recording") ? "🎬 " : "🖼 ")
                    + m.fileName + " · " + humanSize(m.size)
                    + (m.width > 0 ? " · " + m.width + "x" + m.height : "")
                    + (m.durationMs > 0
                            ? " · " + String.format(Locale.US, "%.1fs",
                                    m.durationMs / 1000.0) : ""),
                    12, false, 0xFFDDDDDD));
            c.addView(btn("Remove", new View.OnClickListener() {
                public void onClick(View v) {
                    saveFields();
                    store.removeMedia(r, m);
                    refresh();
                }
            }));
            content.addView(c);
        }
        content.addView(row(
                btn("📸 Screenshot", new View.OnClickListener() {
                    public void onClick(View v) { saveFields(); capture(false, r.id); }
                }),
                btn("⏺ Record", new View.OnClickListener() {
                    public void onClick(View v) { saveFields(); capture(true, r.id); }
                }),
                btn("📎 Attach", new View.OnClickListener() {
                    public void onClick(View v) { saveFields(); attach(); }
                })));
        if (!logStatus.isEmpty())
            content.addView(tv(logStatus, 12, false, 0xFFAAAAAA));
        content.addView(bigBtn("🚀 Send bundle to agent (media + report + fresh logs)",
                0xFF2E7D32, new View.OnClickListener() {
                    public void onClick(View v) { sendBundle(); }
                }));
        content.addView(row(
                btn("Save copy to Downloads", new View.OnClickListener() {
                    public void onClick(View v) { saveBundleOnly(); }
                }),
                btn("Delete draft", new View.OnClickListener() {
                    public void onClick(View v) {
                        confirm("Delete this draft?", "Media goes too.",
                                new Runnable() { public void run() {
                                    store.delete(r);
                                    current = null;
                                    refresh();
                                }});
                    }
                })));
        content.addView(tv("One zip: manifest.json (edroid.bug/1) + report.md "
                + "+ media/ + logs/edroid-logs.jsonl. Copy also lands in "
                + "Downloads/ApkManager/bug-reports.", 11, false, 0xFF888888));
    }

    private void saveFields() {
        if (current == null || fTitle == null) return;
        current.app = fApp.getText().toString().trim();
        current.title = fTitle.getText().toString().trim();
        current.what = fWhat.getText().toString().trim();
        current.expected = fExpected.getText().toString().trim();
        current.steps = fSteps.getText().toString().trim();
        if (selectedSeverity != null && !selectedSeverity.isEmpty())
            current.severity = selectedSeverity;
        current.configVersion = cfg.version;
        store.save(current);
    }

    /** Selected severity chip = bright purple, others dim (v1.0.1,
     *  replaces the native Spinner dropdown). */
    private void styleSeverityChips(LinearLayout chips, List<String> sevs) {
        for (int i = 0; i < chips.getChildCount(); i++) {
            Button chip = (Button) chips.getChildAt(i);
            boolean selected = sevs.get(i).equals(selectedSeverity);
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(dp(20));
            g.setColor(selected ? 0xFF7B1FA2 : 0xFF262626);
            if (selected) g.setStroke(dp(2), 0xFFCE93D8);
            chip.setBackground(g);
            chip.setTextColor(selected ? 0xFFFFFFFF : 0xFFAAAAAA);
        }
    }

    /** App-styled sheet, no native AlertDialog (v1.0.1). */
    private void confirm(String title, String msg, final Runnable yes) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(22));
        bg.setColor(0xFF1E1E1E);
        bg.setStroke(dp(1), 0xFF4A148C);
        root.setBackground(bg);
        root.setPadding(dp(18), dp(16), dp(18), dp(12));
        root.addView(tv(title, 17, true, 0xFFFFFFFF));
        TextView body = tv(msg, 14, false, 0xFFAAAAAA);
        body.setPadding(0, dp(6), 0, dp(10));
        root.addView(body);
        final Dialog dialog = new Dialog(this);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button cancel = bigBtn("Cancel", 0xFF262626, new View.OnClickListener() {
            public void onClick(View v) { dialog.dismiss(); }
        });
        Button ok = bigBtn("Yes", 0xFF7B1FA2, new View.OnClickListener() {
            public void onClick(View v) { dialog.dismiss(); yes.run(); }
        });
        actions.addView(cancel, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        actions.addView(ok, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(actions);
        dialog.setContentView(root);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(0x00000000));
            dialog.getWindow().setLayout(
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.92),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    // ---------- actions ----------

    private void capture(boolean record, String reportId) {
        Intent i = new Intent(this, CaptureActivity.class);
        i.setAction(record ? CaptureActivity.ACTION_RECORD
                : CaptureActivity.ACTION_SCREENSHOT);
        if (reportId != null) i.putExtra("report_id", reportId);
        else if (current != null) i.putExtra("report_id", current.id);
        // Launched from Logger UI: give Jon time to switch to the buggy
        // app. Tile/shortcut launches keep the fast config delay because
        // the buggy app is already on screen.
        i.putExtra("delay_ms", record ? 2000 : 3500);
        startActivity(i);
    }

    private void attach() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES,
                new String[]{"image/*", "video/*", "text/plain"});
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, REQ_ATTACH);
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_ATTACH || result != RESULT_OK || data == null
                || current == null) return;
        final List<Uri> uris = new ArrayList<Uri>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++)
                uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) uris.add(data.getData());
        final BugReport r = current;
        status("Attaching " + uris.size() + " file(s)…");
        exec.execute(new Runnable() { public void run() {
            int ok = 0;
            for (Uri u : uris) if (copyUriInto(r, u)) ok++;
            final int done = ok;
            main.post(new Runnable() { public void run() {
                status("Attached " + done + " file(s).");
                refresh();
            }});
        }});
    }

    private boolean copyUriInto(BugReport r, Uri uri) {
        try {
            String mime = getContentResolver().getType(uri);
            String name = displayName(uri);
            if (mime == null) mime = ReportStore.guessMime(name);
            String kind = mime.startsWith("image/") ? "screenshot"
                    : mime.startsWith("video/") ? "recording" : "attachment";
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) return false;
            try {
                store.addMedia(r, in, kind, mime,
                        ReportStore.extFor(mime, name));
            } finally { in.close(); }
            return true;
        } catch (Exception e) {
            store.log("attach failed " + uri + ": " + e);
            return false;
        }
    }

    private String displayName(Uri uri) {
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        String seg = uri.getLastPathSegment();
        return seg == null ? "file" : seg;
    }

    private void importShared(final Intent in) {
        final BugReport r = store.create("");
        current = r;
        String text = in.getStringExtra(Intent.EXTRA_TEXT);
        String subject = in.getStringExtra(Intent.EXTRA_SUBJECT);
        if (subject != null) r.title = subject;
        if (text != null) r.what = text;
        store.save(r);
        final List<Uri> uris = new ArrayList<Uri>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(in.getAction())) {
            ArrayList<Uri> list = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) uris.addAll(list);
        } else {
            Uri u = in.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        }
        if (uris.isEmpty()) return;
        status("Importing shared media…");
        exec.execute(new Runnable() { public void run() {
            int ok = 0;
            for (Uri u : uris) if (copyUriInto(r, u)) ok++;
            final int done = ok;
            main.post(new Runnable() { public void run() {
                status("Shared media attached (" + done
                        + ") — tap Send, or add a note.");
                refresh();
            }});
        }});
    }

    private interface BundleDone { void run(File zip, String summary); }

    /** Build the bundle (fresh logs pulled now) on a bg thread. */
    private void buildBundle(final BundleDone done) {
        saveFields();
        final BugReport r = current;
        if (r == null) return;
        status("Bundling media + report + fresh eDroid logs…");
        exec.execute(new Runnable() { public void run() {
            try {
                File logsFile = new File(store.reportDir(r.id), "edroid-logs.jsonl");
                LogFetcher.Result logs = cfg.includeEdroidLogs
                        ? LogFetcher.fetch(MainActivity.this, store, logsFile)
                        : new LogFetcher.Result();
                if (!cfg.includeEdroidLogs)
                    logs.status = "eDroid logs disabled by logging config";
                File zip = new File(store.bundlesDir(), r.bundleFileName());
                BundleBuilder.Result res = BundleBuilder.build(r,
                        store.reportDir(r.id), logs.file, cfg, zip);
                copyToDownloads(zip);
                r.sent = true;
                r.sentAtMs = System.currentTimeMillis();
                store.save(r);
                final String summary = "Bundle ready: " + zip.getName() + " ("
                        + humanSize(res.bytes) + ", " + r.media.size() + " media, "
                        + (res.logsIncluded
                                ? res.logEvents + " log events/" + res.logErrors + " errors"
                                : "no logs") + "). " + logs.status;
                logStatus = logs.status;
                store.log(summary);
                main.post(new Runnable() { public void run() {
                    status(summary);
                    refresh();
                    done.run(zip, summary);
                }});
            } catch (final Exception e) {
                store.log("bundle failed: " + e);
                main.post(new Runnable() { public void run() {
                    status("Bundle failed: " + e.getMessage());
                    Toast.makeText(MainActivity.this,
                            "Bundle failed: " + e.getMessage(),
                            Toast.LENGTH_LONG).show();
                }});
            }
        }});
    }

    private void sendBundle() {
        buildBundle(new BundleDone() {
            public void run(File zip, String summary) {
                BugReport r = current;
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("application/zip");
                i.putExtra(Intent.EXTRA_SUBJECT,
                        "Bug report: " + (r == null || r.title.isEmpty()
                                ? zip.getName() : r.title));
                i.putExtra(Intent.EXTRA_TEXT, summary
                        + "\nSaved copy: Downloads/ApkManager/bug-reports/"
                        + zip.getName());
                i.putExtra(Intent.EXTRA_STREAM,
                        BundleProvider.uriFor("bundles", zip.getName()));
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    startActivity(Intent.createChooser(i, "Send bug bundle to agent"));
                } catch (Exception e) {
                    status(summary + " (share failed: " + e.getMessage()
                            + " — copy is in Downloads/ApkManager/bug-reports)");
                }
            }
        });
    }

    private void saveBundleOnly() {
        buildBundle(new BundleDone() {
            public void run(File zip, String summary) {
                Toast.makeText(MainActivity.this,
                        "Saved Downloads/ApkManager/bug-reports/" + zip.getName(),
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    private void copyToDownloads(File src) throws IOException {
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Downloads.DISPLAY_NAME, src.getName());
        cv.put(MediaStore.Downloads.MIME_TYPE, "application/zip");
        cv.put(MediaStore.Downloads.RELATIVE_PATH,
                "Download/ApkManager/bug-reports");
        cv.put(MediaStore.Downloads.IS_PENDING, 1);
        ContentResolver cr = getContentResolver();
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) throw new IOException("MediaStore insert failed");
        try {
            OutputStream out = cr.openOutputStream(uri);
            InputStream in = new BufferedInputStream(new FileInputStream(src), 65536);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally { in.close(); out.close(); }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            cr.update(uri, done, null, null);
        } catch (IOException e) {
            cr.delete(uri, null, null);
            throw e;
        }
    }

    // ---------- config + self update ----------

    private void updateConfig(final boolean interactive) {
        exec.execute(new Runnable() { public void run() {
            try {
                final LoggingConfig fresh = Net.updateConfig(store);
                main.post(new Runnable() { public void run() {
                    boolean changed = fresh.version != cfg.version;
                    cfg = fresh;
                    if (interactive || changed) {
                        status("Logging config v" + cfg.version + " active ("
                                + cfg.updatedAt + ") — no reinstall needed.");
                        refresh();
                    }
                }});
            } catch (final Exception e) {
                store.log("config update failed: " + e);
                if (interactive) main.post(new Runnable() { public void run() {
                    status("Config update failed (" + e.getMessage()
                            + ") — keeping v" + cfg.version + ".");
                }});
            }
        }});
    }

    private void checkUpdate(final boolean interactive) {
        exec.execute(new Runnable() { public void run() {
            try {
                final Net.Release rel = Net.latestLoggerRelease();
                main.post(new Runnable() { public void run() {
                    if (rel != null && Net.compareVersions(rel.tag,
                            ReportStore.VERSION) > 0) {
                        updateRelease = rel;
                        status("⬆ eDroid Logger " + rel.tag + " available ("
                                + humanSize(rel.assetSize) + ").");
                        refresh();
                    } else if (interactive) {
                        status("eDroid Logger " + ReportStore.VERSION
                                + " is up to date"
                                + (rel == null ? " (no logger release yet)"
                                        : " (latest " + rel.tag + ")") + ".");
                    }
                }});
            } catch (final Exception e) {
                if (interactive) main.post(new Runnable() { public void run() {
                    status("Update check failed: " + e.getMessage());
                }});
            }
        }});
    }

    private void downloadUpdate() {
        final Net.Release rel = updateRelease;
        if (rel == null) return;
        status("Downloading Logger " + rel.tag + "…");
        exec.execute(new Runnable() { public void run() {
            try {
                File apk = new File(store.updatesDir(), "edroid-logger.apk");
                Net.download(rel.downloadUrl, apk);
                main.post(new Runnable() { public void run() {
                    Intent i = new Intent(Intent.ACTION_VIEW);
                    i.setDataAndType(BundleProvider.uriFor("updates", apk.getName()),
                            "application/vnd.android.package-archive");
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { startActivity(i); }
                    catch (Exception e) {
                        status("Downloaded, install failed: " + e.getMessage());
                    }
                }});
            } catch (final Exception e) {
                main.post(new Runnable() { public void run() {
                    status("Update download failed: " + e.getMessage());
                }});
            }
        }});
    }
}
