package com.jon.edroid.ui;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.view.*;
import android.widget.*;
import com.jon.edroid.json.Json;
import com.jon.edroid.model.*;
import com.jon.edroid.net.*;
import com.jon.edroid.provider.ApkFileProvider;
import com.jon.edroid.store.*;
import com.jon.edroid.termux.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

/** eDroid main screen: Library | F-Droid | GitHub | Build | Zips | Logs.
 *  Programmatic UI, zero dependencies. All network/file work runs on a
 *  single background executor; errors land in the status line + log. */
public class MainActivity extends Activity {
    static final String VERSION = "1.2.0";
    // Must match AndroidManifest versionCode (was 8 vs manifest 9 in
    // v1.0.8, so log exports understated the installed build).
    static final int VERSION_CODE = 15;
    static final String SELF_OWNER = "jon44ai-svg";
    static final String SELF_REPO = "edroid";

    private static final int REQ_IMPORT_APK = 1, REQ_IMPORT_ZIP = 2,
            REQ_FOLDER = 3, REQ_TERMUX_PERM = 4, REQ_IMPORT_LOG = 5,
            REQ_UPLOAD_REPLACEMENT = 6, REQ_UPLOAD_PATCH = 7;

    private com.jon.edroid.store.Settings settings;
    private Library library;
    private ZipStore zipStore;
    private BuildHistory buildHistory;
    private PatchStore patchStore;
    private ZipStore.ZipEntry pendingUploadZip;
    private final Map<String, String> pendingJobs = new HashMap<String, String>();
    private TermuxBridge termux;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final ExecutorService pollExec = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    // R22 live build views: elapsed/step text updated once a second
    // without rebuilding the screen (scroll/inputs stay put).
    private static class LiveView {
        String entryId;
        TextView elapsedView;
        TextView stepView;
        TextView metaView;
    }
    private final List<LiveView> liveViews = new ArrayList<LiveView>();
    private TextView detailLiveView;
    private String detailEntryId = "";
    private boolean pollingSteps = false;
    private int liveTick = 0;
    private final Runnable liveTicker = new Runnable() {
        public void run() {
            liveTick++;
            updateLiveViews();
            if (liveTick % 2 == 0) pollRunningSteps();
            main.postDelayed(this, 1000);
        }
    };

    private TextView statusView;
    private ProgressBar progress;
    private LinearLayout content;
    private final List<Button> tabButtons = new ArrayList<Button>();
    private String tab = "Library";

    private Map<String, List<ApkEntry>> libraryGrouped = new LinkedHashMap<String, List<ApkEntry>>();
    private List<ZipStore.ZipEntry> zips = new ArrayList<ZipStore.ZipEntry>();
    private List<FdroidApp> catalog = new ArrayList<FdroidApp>();
    private String fdroidQuery = "";
    private List<Github.Repo> repos = new ArrayList<Github.Repo>();
    private final Map<String, List<Github.Release>> releasesCache =
            new HashMap<String, List<Github.Release>>();
    // v1.1.1: the cache above used to be write-once per process, so a
    // release published while eDroid stayed open never appeared (Jon:
    // out-of-pitch stuck at v0.7.16 while GitHub had v0.7.18). Track
    // fetch time + in-flight per repo: expanding / re-entering the tab
    // refetches (15 s guard only, unauthenticated GitHub allows
    // 60 req/h), Refresh and Load repos always refetch.
    private final Map<String, Long> releasesFetchedAt =
            new HashMap<String, Long>();
    private final java.util.Set<String> releasesInFlight =
            new java.util.HashSet<String>();
    private String expandedRepo = "";
    // R24 structured log viewer state
    private String logFilter = "all";
    private String logQuery = "";
    private final java.util.Set<String> expandedLogKeys =
            new java.util.HashSet<String>();

    // ---------- lifecycle ----------

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LogStore.init(this);
        settings = new com.jon.edroid.store.Settings(this);
        library = new Library(this);
        zipStore = new ZipStore(this);
        buildHistory = new BuildHistory(new File(getFilesDir(), "build-history.json"));
        patchStore = new PatchStore(getFilesDir());
        logMigrationNotes();
        int interrupted = buildHistory.markInterrupted();
        if (interrupted > 0)
            log("build", interrupted + " previous build(s) marked interrupted (no result reported)");
        // R23.3: recent running entries survive the restart pending
        // reconciliation (Termux may still be building; callback or
        // log activity will settle them). They hold the build slot.
        BuildHistory.Entry pending = buildHistory.activeEntry(System.currentTimeMillis());
        if (pending != null)
            log("build", "previous build " + pending.name + " (" + pending.id
                    + ") still active after restart; waiting for Termux result/log");
        termux = new TermuxBridge(this, new TermuxBridge.Callback() {
            public void onResult(String jobId, int exitCode, String stdout,
                                 String stderr, String error) {
                pendingJobs.remove(jobId);
                // R23.4: log excerpt keeps the FAILURE/root-cause block,
                // not just the stack tail (job-1's cause was lost that way).
                String tail = BuildHistory.excerptFor(
                        (stdout == null ? "" : stdout)
                        + (stderr == null || stderr.isEmpty() ? "" : "\nstderr: " + stderr));
                Map<String, Object> d = new LinkedHashMap<String, Object>();
                d.put("job", jobId);
                d.put("exit_code", exitCode);
                if (error != null && !error.isEmpty()) d.put("error", error);
                if (LogStore.get() != null) LogStore.get().log(
                        exitCode == 0 ? "info" : "error", "termux",
                        "job " + jobId + " exit=" + exitCode
                        + (error == null || error.isEmpty() ? "" : " error=" + error)
                        + "\n" + tail, d);
                BuildHistory.Entry finished = buildHistory.finish(jobId, exitCode,
                        (stdout == null ? "" : stdout) + "\n" + (stderr == null ? "" : stderr));
                if (finished != null && LogStore.get() != null) {
                    Map<String, Object> hd = new LinkedHashMap<String, Object>();
                    hd.put("name", finished.name);
                    hd.put("status", finished.status);
                    hd.put("exit_code", (long) finished.exitCode);
                    hd.put("duration_ms", finished.durationMs());
                    hd.put("compute_profile", finished.computeProfile);
                    hd.put("zip_sha256", finished.zipSha256);
                    hd.put("script_sha256", finished.scriptSha256);
                    hd.put("log_path", finished.logPath);
                    LogStore.get().log(exitCode == 0 ? "info" : "error", "build-history",
                            "build " + finished.name + " " + finished.status
                            + " exit=" + finished.exitCode
                            + " duration=" + (finished.durationMs() / 1000) + "s"
                            + " profile=" + finished.computeProfile, hd);
                }
                final String msg = exitCode == 0
                        ? "Termux job finished OK: " + jobId
                        : "Termux job " + jobId + " exit " + exitCode
                          + (error == null || error.isEmpty() ? "" : " — " + error);
                main.post(new Runnable() { public void run() {
                    status(msg);
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                    if (tab.equals("Build") || tab.equals("Logs")) refresh();
                }});
            }
        });
        termux.register();
        buildLayout();
        main.postDelayed(liveTicker, 1000);
        log("app", "eDroid " + VERSION + " started; Termux "
                + (termux.isInstalled() ? termux.version() : "not installed")
                + ", RUN_COMMAND " + (termux.hasPermission() ? "granted" : "not granted"));
        status("eDroid " + VERSION + " — loading…");
        reloadAll(new Runnable() { public void run() {
            status("Ready. Library: " + countLibrary() + " APKs, " + zips.size()
                    + " zips, F-Droid catalog: " + catalog.size() + " apps.");
            refresh();
            checkSelfUpdate(false);
        }});
    }

    @Override protected void onDestroy() {
        main.removeCallbacks(liveTicker);
        termux.unregister();
        exec.shutdownNow();
        pollExec.shutdownNow();
        super.onDestroy();
    }

    private int countLibrary() {
        int n = 0;
        for (List<ApkEntry> l : libraryGrouped.values()) n += l.size();
        return n;
    }

    private void reloadAll(final Runnable done) {
        bg(new Task() { public void run() throws Exception {
            libraryGrouped = library.grouped();
            zips = zipStore.list();
            logMigrationNotes();
            FdroidRepo repo = new FdroidRepo(settings.fdroidRepo(), getFilesDir());
            catalog = repo.loadCachedCatalog();
        }}, done);
    }

    // ---------- layout helpers (R22 polish: rounded pills/cards) ----------

    private static final int COL_BG = 0xFF0F1411;
    private static final int COL_SURFACE = 0xFF1C2420;
    private static final int COL_SURFACE2 = 0xFF26312B;
    private static final int COL_STROKE = 0xFF334139;
    private static final int COL_ACCENT = 0xFFA5D6A7;
    private static final int COL_ACCENT_DARK = 0xFF1B2E1F;
    private static final int COL_TEXT = 0xFFF2F5F2;
    private static final int COL_MUTED = 0xFFAAB5AD;

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private GradientDrawable rounded(int fill, int stroke, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }

    private RippleDrawable ripple(int fill, int stroke, int radiusDp) {
        GradientDrawable mask = rounded(0xFFFFFFFF, 0, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(0x40A5D6A7),
                rounded(fill, stroke, radiusDp), mask);
    }

    private void stylePill(Button b, boolean selected) {
        b.setBackground(selected
                ? ripple(COL_ACCENT, 0, 999)
                : ripple(COL_SURFACE2, COL_STROKE, 999));
        b.setTextColor(selected ? COL_ACCENT_DARK : COL_TEXT);
        if (selected) b.setTypeface(Typeface.DEFAULT_BOLD);
        else b.setTypeface(Typeface.DEFAULT);
    }

    private void pressAnim(final View v) {
        if (settings == null || !settings.animations()) return;
        v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(70)
                .withEndAction(new Runnable() { public void run() {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(110).start();
                }}).start();
    }

    private void buildLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COL_BG);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(10), dp(10), dp(2));
        TextView title = tv("eDroid  v" + VERSION, 21, true, COL_ACCENT);
        header.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button settingsBtn = btn("Settings", new View.OnClickListener() {
            public void onClick(View v) { showSettings(); }
        });
        settingsBtn.setTextSize(12);
        settingsBtn.setMinHeight(dp(40));
        header.addView(settingsBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(header);

        statusView = tv("", 13, false, 0xFFD7E2D9);
        statusView.setBackground(rounded(COL_SURFACE, COL_STROKE, 16));
        statusView.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.setMargins(dp(10), dp(4), dp(10), dp(4));
        root.addView(statusView, statusLp);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        // App colors, not the system teal (v1.1.1 native-UI sweep).
        progress.setProgressTintList(ColorStateList.valueOf(COL_ACCENT));
        progress.setProgressBackgroundTintList(
                ColorStateList.valueOf(COL_SURFACE2));
        progress.setIndeterminateTintList(ColorStateList.valueOf(COL_ACCENT));
        progress.setVisibility(View.GONE);
        root.addView(progress);

        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(10), dp(6), dp(10), dp(16));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setBackgroundColor(COL_SURFACE);
        tabs.setPadding(dp(6), dp(6), dp(6), dp(8));
        String[] names = {"Library", "F-Droid", "GitHub", "Build", "Zips", "Logs"};
        for (final String name : names) {
            Button b = new Button(this);
            b.setText(name);
            b.setTextSize(11);
            b.setAllCaps(false);
            b.setSingleLine(true);
            b.setMinHeight(dp(44));
            b.setMinWidth(0);
            b.setPadding(dp(2), dp(6), dp(2), dp(6));
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    pressAnim(v);
                    if (!tab.equals(name)) {
                        tab = name;
                        refresh();
                        // Coming back to GitHub with a repo open means
                        // "anything new?" — refetch its releases.
                        if (tab.equals("GitHub")) {
                            Github.Repo open = repoByFullName(expandedRepo);
                            if (open != null) fetchReleases(open, false);
                        }
                    }
                }
            });
            tabButtons.add(b);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(2), 0, dp(2), 0);
            tabs.addView(b, lp);
        }
        root.addView(tabs);
        setContentView(root);
    }

    /** R22 settings: date-time display + animations. */
    private void showSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final TextView example = tv("", 12, false, COL_MUTED);
        example.setPadding(dp(2), 0, 0, dp(8));
        final Runnable updateExample = new Runnable() { public void run() {
            example.setText("Example: " + date(System.currentTimeMillis()));
        }};
        box.addView(toggleRow("Show time next to dates",
                settings.showTimeNextToDates(), new ToggleListener() {
                    public void onToggle(boolean on) {
                        settings.setShowTimeNextToDates(on);
                        updateExample.run();
                        refresh();
                    }
                }));
        box.addView(example);
        updateExample.run();
        box.addView(toggleRow("Animations", settings.animations(),
                new ToggleListener() {
                    public void onToggle(boolean on) {
                        settings.setAnimations(on);
                        refresh();
                    }
                }));
        box.addView(tv("Small fade/slide on tab changes, button press "
                + "feedback, and a pulsing dot on running builds.",
                12, false, COL_MUTED));
        sheet("Settings", box, new String[]{"Done"}, null);
    }

    private TextView tv(String text, int sp, boolean bold, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.08f);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button btn(String text, final View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setMinHeight(dp(48));
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        stylePill(b, false);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                pressAnim(v);
                if (l != null) l.onClick(v);
            }
        });
        return b;
    }

    private LinearLayout buttonRow(Button... buttons) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(3), 0, dp(3));
        for (Button b : buttons) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            row.addView(b, lp);
        }
        return row;
    }

    private EditText input(String hint, String value, boolean multiline) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setTextSize(14);
        e.setTextColor(COL_TEXT);
        e.setHintTextColor(0xFF7E8A81);
        e.setBackground(rounded(COL_SURFACE2, COL_STROKE, 16));
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(3), dp(4), dp(3), dp(4));
        e.setLayoutParams(lp);
        if (multiline) { e.setMinLines(2); e.setGravity(Gravity.TOP); }
        else e.setSingleLine(true);
        return e;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rounded(COL_SURFACE, COL_STROKE, 22));
        c.setPadding(dp(14), dp(12), dp(14), dp(12));
        c.setElevation(dp(2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(5), 0, dp(5));
        c.setLayoutParams(lp);
        return c;
    }

    private void refresh() {
        for (Button b : tabButtons)
            stylePill(b, b.getText().toString().equals(tab));
        liveViews.clear();
        content.removeAllViews();
        if (tab.equals("Library")) buildLibraryScreen(content);
        else if (tab.equals("F-Droid")) buildFdroidScreen(content);
        else if (tab.equals("GitHub")) buildGithubScreen(content);
        else if (tab.equals("Build")) buildBuildScreen(content);
        else if (tab.equals("Zips")) buildZipsScreen(content);
        else buildLogsScreen(content);
        if (settings != null && settings.animations()) {
            for (int i = 0; i < content.getChildCount(); i++) {
                View child = content.getChildAt(i);
                child.setAlpha(0f);
                child.setTranslationY(dp(10));
                child.animate().alpha(1f).translationY(0)
                        .setDuration(180).setStartDelay(Math.min(i * 28, 220)).start();
            }
        }
        updateLiveViews();
    }

    // ---------- async / status / log ----------

    private interface Task { void run() throws Exception; }

    private void bg(final Task task, final Runnable done) {
        exec.execute(new Runnable() { public void run() {
            try {
                task.run();
                if (done != null) main.post(done);
            } catch (final Exception e) {
                log("error", e.toString());
                main.post(new Runnable() { public void run() {
                    hideProgress();
                    status("Error: " + e.getMessage());
                }});
            }
        }});
    }

    private void status(final String msg) {
        main.post(new Runnable() { public void run() { statusView.setText(msg); } });
    }

    private void showProgress(final long done, final long total) {
        main.post(new Runnable() { public void run() {
            progress.setVisibility(View.VISIBLE);
            if (total > 0) {
                progress.setIndeterminate(false);
                progress.setProgress((int) Math.min(100, done * 100 / total));
            } else progress.setIndeterminate(true);
        }});
    }

    private void hideProgress() {
        main.post(new Runnable() { public void run() {
            progress.setVisibility(View.GONE);
            progress.setIndeterminate(false);
        }});
    }

    private Http.Progress downloadProgress(final String label) {
        return new Http.Progress() {
            public void onProgress(long done, long total) {
                showProgress(done, total);
                status(label + " " + Names.humanSize(done)
                        + (total > 0 ? " / " + Names.humanSize(total) : ""));
            }
        };
    }

    private void log(String tag, String msg) {
        if (LogStore.get() != null) LogStore.get().log(tag, msg);
    }

    /** Drain R21 duplicate-name migration notes into the log, once each. */
    private void logMigrationNotes() {
        for (String note : zipStore.migrationNotes) log("zips", note);
        zipStore.migrationNotes.clear();
        for (String note : patchStore.migrationNotes) log("patches", note);
        patchStore.migrationNotes.clear();
    }

    private static String tail(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : "…" + s.substring(s.length() - max);
    }

    /** Date, with HH:mm when the Settings toggle is on (R22). */
    private String date(long ms) {
        if (ms <= 0) return "";
        String pattern = settings != null && settings.showTimeNextToDates()
                ? "yyyy-MM-dd HH:mm" : "yyyy-MM-dd";
        return new SimpleDateFormat(pattern, Locale.US).format(new Date(ms));
    }

    /** v1.1.1: every dialog is an app-styled sheet — no native
     *  AlertDialog/Switch/setItems anywhere (Jon screenshot
     *  2026-12-24: gray system Settings dialog). Body scrolls;
     *  action buttons are the app's pill buttons and dismiss first,
     *  then run their listener (null listener = just dismiss). */
    private Dialog sheet(String title, View body, String[] labels,
                         final View.OnClickListener[] listeners) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(rounded(COL_SURFACE, COL_STROKE, 22));
        root.setPadding(dp(18), dp(16), dp(18), dp(12));
        TextView head = tv(title, 17, true, COL_TEXT);
        head.setPadding(0, 0, 0, dp(10));
        root.addView(head);
        if (body != null) {
            ScrollView sv = new ScrollView(this);
            sv.addView(body);
            root.addView(sv, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        final Dialog dialog = new Dialog(this);
        if (labels != null && labels.length > 0) {
            Button[] actions = new Button[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                actions[i] = btn(labels[i], new View.OnClickListener() {
                    public void onClick(View v) {
                        dialog.dismiss();
                        if (listeners != null && listeners[idx] != null)
                            listeners[idx].onClick(v);
                    }
                });
            }
            root.addView(buttonRow(actions));
        }
        dialog.setContentView(root);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(0x00000000));
            dialog.getWindow().setLayout(
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.92),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
        return dialog;
    }

    private interface ItemPick { void onPick(int which); }

    /** App-styled replacement for AlertDialog.setItems. */
    private void listSheet(String title, String[] items, final ItemPick pick) {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        final Dialog[] holder = new Dialog[1];
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            Button b = btn(items[i], new View.OnClickListener() {
                public void onClick(View v) {
                    if (holder[0] != null) holder[0].dismiss();
                    pick.onPick(idx);
                }
            });
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            body.addView(b, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        holder[0] = sheet(title, body, new String[]{"Cancel"}, null);
    }

    private interface ToggleListener { void onToggle(boolean on); }

    /** App-styled replacement for the native Switch: label + pill. */
    private View toggleRow(String label, boolean initial,
                           final ToggleListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));
        row.addView(tv(label, 15, false, COL_TEXT),
                new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final boolean[] state = {initial};
        final Button pill = btn(initial ? "On" : "Off", null);
        pill.setMinHeight(dp(40));
        stylePill(pill, initial);
        pill.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                pressAnim(v);
                state[0] = !state[0];
                pill.setText(state[0] ? "On" : "Off");
                stylePill(pill, state[0]);
                listener.onToggle(state[0]);
            }
        });
        row.addView(pill, new LinearLayout.LayoutParams(
                dp(76), LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private void confirm(String title, String msg, final Runnable yes) {
        sheet(title, wrapText(msg, 14, COL_MUTED),
                new String[]{"Cancel", "Yes"},
                new View.OnClickListener[]{null, new View.OnClickListener() {
                    public void onClick(View v) { yes.run(); }
                }});
    }

    private void copyToClipboard(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager)
                    getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            status("Copied to clipboard.");
        } catch (Exception e) { status("Copy failed: " + e.getMessage()); }
    }

    /** R24: full-screen readable detail sheet replacing raw-text
     *  AlertDialogs. Wraps text, scrolls vertically only, Copy + Close. */
    private Dialog detailSheet(String title, View body, final String copyText) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COL_BG);
        root.setPadding(dp(16), dp(14), dp(16), dp(10));
        TextView head = tv(title, 18, true, COL_TEXT);
        head.setPadding(0, 0, 0, dp(8));
        root.addView(head);
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        final Dialog dialog = new Dialog(this);
        LinearLayout actions = buttonRow(
                btn("Copy", new View.OnClickListener() {
                    public void onClick(View v) {
                        copyToClipboard("eDroid", copyText == null ? "" : copyText);
                    }
                }),
                btn("Close", new View.OnClickListener() {
                    public void onClick(View v) { dialog.dismiss(); }
                }));
        root.addView(actions);
        dialog.setContentView(root);
        if (dialog.getWindow() != null)
            dialog.getWindow().setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
        dialog.show();
        return dialog;
    }

    private TextView wrapText(String text, int sp, int color) {
        TextView t = tv(text == null ? "" : text, sp, false, color);
        t.setTextIsSelectable(true);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    /** Label/value rows card for structured details (R24). */
    private LinearLayout detailRows(String[][] rows) {
        LinearLayout c = card();
        for (String[] r : rows) {
            if (r[1] == null || r[1].isEmpty()) continue;
            TextView label = tv(r[0], 11, true, COL_MUTED);
            c.addView(label);
            TextView value = wrapText(r[1], 14, COL_TEXT);
            value.setPadding(0, 0, 0, dp(8));
            c.addView(value);
        }
        return c;
    }

    private void showText(String title, String text) {
        // R24: an edroid.log/1 file opens as a structured timeline,
        // never as raw JSONL (Jon screenshot 2026-12-22).
        LogViewer.Parsed parsed = LogViewer.parse(text);
        if (parsed.looksLikeEdroidLog && !parsed.events.isEmpty()) {
            showLogTimeline(title, parsed, text);
            return;
        }
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        String excerpt = BuildHistory.excerptFor(text == null ? "" : text);
        if (text != null && text.contains("FAILURE:")
                && excerpt.length() < text.length()) {
            body.addView(tv("Root cause first", 13, true, COL_ACCENT));
            LinearLayout c = card();
            c.addView(wrapText(excerpt, 12, COL_TEXT));
            body.addView(c);
            body.addView(tv("Full text", 13, true, COL_ACCENT));
        }
        LinearLayout c2 = card();
        TextView t = wrapText(text, 12, COL_TEXT);
        t.setTypeface(Typeface.MONOSPACE);
        c2.addView(t);
        body.addView(c2);
        detailSheet(title, body, text);
    }

    /** R24 structured log timeline (also used for picked .jsonl files). */
    private void showLogTimeline(String title, final LogViewer.Parsed parsed,
                                 final String rawText) {
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        final String[] filter = {"all"};
        final String[] query = {""};
        String summary = LogViewer.headerSummary(parsed.header);
        if (!summary.isEmpty()) body.addView(wrapText(summary, 13, COL_MUTED));
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        final Runnable[] renderRef = new Runnable[1];
        final Runnable render = new Runnable() { public void run() {
            list.removeAllViews();
            addLogCards(list, parsed.events, filter[0], query[0], renderRef[0]);
        }};
        renderRef[0] = render;
        body.addView(logFilterRow(filter, query, render));
        body.addView(list);
        body.addView(buttonRow(btn("Raw JSONL (on demand)",
                new View.OnClickListener() {
                    public void onClick(View v) {
                        LinearLayout b = new LinearLayout(MainActivity.this);
                        b.setOrientation(LinearLayout.VERTICAL);
                        LinearLayout c = card();
                        TextView t = wrapText(rawText, 11, COL_TEXT);
                        t.setTypeface(Typeface.MONOSPACE);
                        c.addView(t); b.addView(c);
                        detailSheet("Raw JSONL", b, rawText);
                    }
                })));
        render.run();
        detailSheet(title, body, rawText);
    }

    private LinearLayout logFilterRow(final String[] filter,
                                      final String[] query,
                                      final Runnable render) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final Button[] chips = new Button[3];
        final String[] names = {"all", "errors", "builds"};
        final String[] labels = {"All", "Errors", "Builds"};
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            chips[i] = btn(labels[i], new View.OnClickListener() {
                public void onClick(View v) {
                    filter[0] = names[idx];
                    for (int j = 0; j < 3; j++)
                        stylePill(chips[j], j == idx);
                    render.run();
                }
            });
            stylePill(chips[i], names[i].equals(filter[0]));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(2), dp(2), dp(2), dp(2));
            row.addView(chips[i], lp);
        }
        box.addView(row);
        final EditText search = input("Search log…", query[0], false);
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                query[0] = s.toString();
                render.run();
            }
            public void afterTextChanged(android.text.Editable s) {}
        });
        box.addView(search);
        return box;
    }

    /** Timeline cards grouped by session, newest first (R24). */
    private void addLogCards(LinearLayout list,
                             List<LogViewer.Event> events,
                             String filter, String query,
                             final Runnable rerender) {
        List<LogViewer.Event> shown = LogViewer.filter(events, filter, query);
        if (shown.isEmpty()) {
            list.addView(wrapText("No log events match.", 13, COL_MUTED));
            return;
        }
        String lastSession = null;
        int count = 0;
        for (final LogViewer.Event e : shown) {
            if (++count > 300) {
                list.addView(wrapText("…older events hidden (300 shown). "
                        + "Use search/filter or export for the full log.",
                        12, COL_MUTED));
                break;
            }
            if (!e.session.equals(lastSession)) {
                lastSession = e.session;
                list.addView(tv("Session " + e.session + " · "
                        + e.humanTime().substring(0,
                                Math.min(10, e.humanTime().length())),
                        12, true, COL_ACCENT));
            }
            LinearLayout c = card();
            int chipColor = e.isError() ? 0xFFEF9A9A
                    : e.isBuild() ? 0xFF90CAF9 : COL_MUTED;
            c.addView(tv(e.clockTime() + "  ·  " + e.level.toUpperCase()
                    + "  ·  " + e.cat, 11, true, chipColor));
            c.addView(wrapText(e.msg, 14, COL_TEXT));
            final boolean expanded = expandedLogKeys.contains(e.key());
            if (expanded) {
                String d = e.prettyData();
                if (!d.isEmpty()) {
                    TextView dv = wrapText(d, 12, COL_MUTED);
                    dv.setTypeface(Typeface.MONOSPACE);
                    c.addView(dv);
                }
                c.addView(buttonRow(
                        btn("Copy event", new View.OnClickListener() {
                            public void onClick(View v) {
                                copyToClipboard("eDroid log event", e.copyText());
                            }
                        }),
                        btn("Raw JSON", new View.OnClickListener() {
                            public void onClick(View v) {
                                copyToClipboard("eDroid log event JSON", e.raw);
                            }
                        })));
            } else {
                c.addView(tv("Tap to expand", 11, false, COL_MUTED));
            }
            c.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (expandedLogKeys.contains(e.key()))
                        expandedLogKeys.remove(e.key());
                    else expandedLogKeys.add(e.key());
                    if (rerender != null) rerender.run();
                }
            });
            list.addView(c);
        }
    }

    // ---------- Library tab ----------

    private void buildLibraryScreen(LinearLayout root) {
        root.addView(buttonRow(
                btn("Import APK", new View.OnClickListener() {
                    public void onClick(View v) { pickFile(REQ_IMPORT_APK,
                            new String[]{"application/vnd.android.package-archive", "*/*"}); }
                }),
                btn("Import built APKs", new View.OnClickListener() {
                    public void onClick(View v) { importBuiltApks(); }
                }),
                btn("Check updates", new View.OnClickListener() {
                    public void onClick(View v) { checkUpdates(); }
                })));
        if (libraryGrouped.isEmpty()) {
            root.addView(tv("\nLibrary is empty.\n\nDownload from F-Droid or GitHub, "
                    + "import an APK, or compile one in Termux (Build tab) and import it here.",
                    14, false, 0xFFAAAAAA));
            return;
        }
        for (Map.Entry<String, List<ApkEntry>> en : libraryGrouped.entrySet()) {
            String pkg = en.getKey();
            List<ApkEntry> versions = en.getValue();
            ApkEntry newest = versions.get(0);
            long installed = library.installedVersionCode(pkg);
            FdroidApp fd = findInCatalog(pkg);
            long fdLatest = fd != null && fd.latest() != null ? fd.latest().versionCode : -1;
            boolean update = fdLatest > Math.max(installed, newest.versionCode);

            LinearLayout c = card();
            c.addView(tv(newest.label + (update ? "   ⬆ UPDATE" : ""), 16, true,
                    update ? 0xFFFFCC80 : 0xFFFFFFFF));
            StringBuilder info = new StringBuilder(pkg);
            info.append("\ninstalled: ").append(installed < 0 ? "no"
                    : library.installedVersionName(pkg) + " (" + installed + ")");
            info.append("   library newest: ").append(newest.versionName)
                    .append(" (").append(newest.versionCode).append(")");
            if (fd != null && fd.latest() != null)
                info.append("\nF-Droid latest: ").append(fd.latest().versionName)
                        .append(" (").append(fd.latest().versionCode).append(")");
            c.addView(tv(info.toString(), 12, false, 0xFFAAAAAA));
            for (final ApkEntry e : versions) {
                c.addView(tv("• " + e.versionName + " (" + e.versionCode + ")  "
                        + Names.humanSize(e.size) + "  " + date(e.addedAt)
                        + "\n  " + e.source + "  sha " + Names.shortSha(e.sha256)
                        + (e.signerSha256.isEmpty() ? "" : "  signer " + Names.shortSha(e.signerSha256)),
                        12, false, 0xFFDDDDDD));
                c.addView(buttonRow(
                        btn("Install", new View.OnClickListener() {
                            public void onClick(View v) { install(e); }
                        }),
                        btn("Copy to Downloads", new View.OnClickListener() {
                            public void onClick(View v) { copyToDownloads(e.file, "apks",
                                    "application/vnd.android.package-archive"); }
                        }),
                        btn("Delete", new View.OnClickListener() {
                            public void onClick(View v) {
                                confirm("Delete " + e.fileName + "?", "This removes it from the library.",
                                        new Runnable() { public void run() {
                                            bg(new Task() { public void run() {
                                                library.delete(e);
                                                log("library", "deleted " + e.fileName);
                                                libraryGrouped = library.grouped();
                                            }}, new Runnable() { public void run() { refresh(); } });
                                        }});
                            }
                        })));
            }
            root.addView(c);
        }
    }

    private FdroidApp findInCatalog(String pkg) {
        for (FdroidApp a : catalog) if (a.pkg.equals(pkg)) return a;
        return null;
    }

    private void install(final ApkEntry e) {
        // R23.2 self-update guard: installing eDroid over itself
        // restarts the app mid-build. Termux keeps building, but the
        // result callback/history can be delayed or lost and the new
        // instance used to mark the build interrupted. Defer unless
        // Jon explicitly overrides.
        if (getPackageName().equals(e.pkg)) {
            final BuildHistory.Entry active =
                    buildHistory.activeEntry(System.currentTimeMillis());
            if (active != null) {
                log("update", "self-update install deferred: build " + active.name
                        + " still active");
                sheet("Build still running",
                        wrapText("'" + active.name + "' is still building in Termux"
                                + " (started " + date(active.startedAt) + ", "
                                + Names.humanDuration(active.durationMs()) + " so far).\n\n"
                                + "Updating eDroid now restarts eDroid. Termux keeps "
                                + "building, but the result callback and build history "
                                + "may be delayed or lost. Recommended: wait until the "
                                + "build finishes, then install the update from the library.",
                                14, COL_MUTED),
                        new String[]{"Wait for build", "Install anyway"},
                        new View.OnClickListener[]{null, new View.OnClickListener() {
                            public void onClick(View v) {
                                log("update", "self-update install override during build "
                                        + active.name);
                                doInstall(e);
                            }
                        }});
                return;
            }
        }
        doInstall(e);
    }

    /** R31: eDroid holds no install permission (Play Protect
     *  classified download+install as a hostile downloader and
     *  hard-blocked v1.1.1/v1.1.2). Copy the APK to
     *  Downloads/ApkManager/apks/ and let Termux open it, so Termux
     *  is the install originator and the system installer confirms.
     *  Fallback if Termux is unavailable: the copy still lands in
     *  Downloads for a manual tap there. */
    private void doInstall(final ApkEntry e) {
        log("install", "install via Termux: " + e.fileName
                + " (" + e.pkg + " " + e.versionName + ")");
        status("Copying " + e.fileName + " to Downloads, then opening via Termux…");
        bg(new Task() { public void run() throws Exception {
            Downloads.copyIn(MainActivity.this, e.file, "apks",
                    "application/vnd.android.package-archive");
        }}, new Runnable() { public void run() {
            if (!termux.isInstalled() || !termux.hasPermission()) {
                String why = !termux.isInstalled() ? "Termux is not installed"
                        : "RUN_COMMAND permission not granted (Build tab -> Grant)";
                log("install", "Termux route unavailable: " + why
                        + "; APK is in Downloads/ApkManager/apks/");
                status(why + ". " + e.fileName
                        + " is in Downloads/ApkManager/apks/ — tap it there to install.");
                return;
            }
            String jobId = termux.newJobId("install");
            pendingJobs.put(jobId, "install");
            termux.run("install", InstallScripts.openApk(e.fileName), jobId);
            status("Opening " + e.fileName + " via Termux — confirm in the"
                    + " system installer. If Android asks, allow Termux to"
                    + " install unknown apps (one-time).");
        }});
    }

    private void copyToDownloads(final File f, final String subdir, final String mime) {
        bg(new Task() { public void run() throws Exception {
            Downloads.copyIn(MainActivity.this, f, subdir, mime);
            log("copy", f.getName() + " -> Downloads/ApkManager/" + subdir);
        }}, new Runnable() { public void run() {
            status("Copied " + f.getName() + " to Downloads/ApkManager/" + subdir);
        }});
    }

    private void checkUpdates() {
        status("Checking updates…");
        bg(new Task() { public void run() throws Exception {
            StringBuilder report = new StringBuilder();
            GithubClient gh = new GithubClient();
            Set<String> ghChecked = new HashSet<String>();
            for (Map.Entry<String, List<ApkEntry>> en : libraryGrouped.entrySet()) {
                ApkEntry newest = en.getValue().get(0);
                long installed = library.installedVersionCode(en.getKey());
                FdroidApp fd = findInCatalog(en.getKey());
                if (fd != null && fd.latest() != null
                        && fd.latest().versionCode > Math.max(installed, newest.versionCode))
                    report.append("⬆ ").append(newest.label).append(": F-Droid ")
                            .append(fd.latest().versionName).append(" available\n");
                // GitHub-sourced entries: source = "GitHub owner/repo tag"
                if (newest.source.startsWith("GitHub ")) {
                    String[] parts = newest.source.split(" ");
                    if (parts.length >= 2 && ghChecked.add(parts[1])) {
                        String[] or = parts[1].split("/");
                        if (or.length == 2) {
                            Github.Release rel = gh.latestRelease(or[0], or[1]);
                            if (rel != null && VersionCmp.isNewer(rel.tag, newest.versionName))
                                report.append("⬆ ").append(parts[1]).append(": release ")
                                        .append(rel.tag).append(" (library has ")
                                        .append(newest.versionName).append(")\n");
                        }
                    }
                }
            }
            Github.Release self = gh.latestReleaseFor(SELF_OWNER, SELF_REPO, "v", "edroid.apk");
            if (self != null && VersionCmp.isNewer(self.tag, VERSION))
                report.append("⬆ eDroid itself: ").append(self.tag)
                        .append(" (GitHub tab -> Check self-update)\n");
            final String text = report.length() == 0
                    ? "Everything is up to date (checked F-Droid catalog"
                      + (catalog.isEmpty() ? " — not synced yet!" : " of " + catalog.size() + " apps")
                      + ", GitHub-sourced entries, and eDroid itself)."
                    : report.toString();
            log("updates", text.replace('\n', ' '));
            main.post(new Runnable() { public void run() {
                status("Update check done.");
                showText("Updates", text);
            }});
        }}, null);
    }

    // ---------- F-Droid tab ----------

    private void buildFdroidScreen(LinearLayout root) {
        final EditText repoInput = input("F-Droid repo URL", settings.fdroidRepo(), false);
        root.addView(repoInput);
        Map<String, Object> meta = new FdroidRepo(settings.fdroidRepo(), getFilesDir()).cachedMeta();
        String metaText = catalog.isEmpty()
                ? "Catalog not synced yet. First sync downloads the repo index "
                  + "(~79 MB raw, much less gzipped) and caches it on-device."
                : "Catalog: " + catalog.size() + " apps, synced "
                  + date(Json.asLong(meta.get("syncedAt"))) + " from " + Json.asString(meta.get("repo"));
        root.addView(tv(metaText, 12, false, 0xFFAAAAAA));
        root.addView(buttonRow(btn("Sync index", new View.OnClickListener() {
            public void onClick(View v) {
                settings.setFdroidRepo(FdroidRepo.trimSlash(repoInput.getText().toString()));
                syncFdroid();
            }
        })));
        final EditText searchInput = input("Search name / package / summary", fdroidQuery, false);
        root.addView(searchInput);
        root.addView(buttonRow(btn("Search", new View.OnClickListener() {
            public void onClick(View v) {
                fdroidQuery = searchInput.getText().toString();
                refresh();
            }
        })));
        if (catalog.isEmpty()) return;
        List<FdroidApp> results;
        if (fdroidQuery.trim().isEmpty()) {
            results = new ArrayList<FdroidApp>(catalog);
            Collections.sort(results, new Comparator<FdroidApp>() {
                public int compare(FdroidApp a, FdroidApp b) {
                    return Long.compare(b.lastUpdated, a.lastUpdated);
                }
            });
            results = results.subList(0, Math.min(50, results.size()));
            root.addView(tv("Recently updated (search to find more):", 13, true, 0xFFA5D6A7));
        } else {
            results = FdroidRepo.search(catalog, fdroidQuery, 100);
            root.addView(tv(results.size() + " result(s) for \"" + fdroidQuery + "\"",
                    13, true, 0xFFA5D6A7));
        }
        for (final FdroidApp app : results) {
            final FdroidApp.Version latest = app.latest();
            long installed = library.installedVersionCode(app.pkg);
            LinearLayout c = card();
            c.addView(tv(app.name, 16, true, 0xFFFFFFFF));
            StringBuilder info = new StringBuilder(app.pkg);
            if (!app.summary.isEmpty()) info.append("\n").append(app.summary);
            if (latest != null)
                info.append("\nlatest: ").append(latest.versionName)
                        .append(" (").append(latest.versionCode).append(")  ")
                        .append(Names.humanSize(latest.size));
            info.append(installed < 0 ? "   not installed"
                    : "   installed " + library.installedVersionName(app.pkg)
                      + (latest != null && latest.versionCode > installed ? "  ⬆ UPDATE" : "  ✓"));
            if (!app.license.isEmpty()) info.append("\n").append(app.license);
            if (!app.categories.isEmpty()) info.append("  ·  ").append(app.categories);
            c.addView(tv(info.toString(), 12, false, 0xFFAAAAAA));
            List<Button> buttons = new ArrayList<Button>();
            if (latest != null) buttons.add(btn("Download", new View.OnClickListener() {
                public void onClick(View v) { downloadFdroid(app, latest); }
            }));
            buttons.add(btn("Versions (" + app.versions.size() + ")", new View.OnClickListener() {
                public void onClick(View v) { showFdroidVersions(app); }
            }));
            if (app.sourceCode.startsWith("http")) buttons.add(btn("Build source",
                    new View.OnClickListener() {
                        public void onClick(View v) {
                            runTermuxJob(Names.jobName(app.sourceCode),
                                    BuildScripts.gitBuild(app.sourceCode, settings.gradleTask()));
                        }
                    }));
            c.addView(buttonRow(buttons.toArray(new Button[0])));
            root.addView(c);
        }
    }

    private void syncFdroid() {
        status("Checking F-Droid repo…");
        final FdroidRepo repo = new FdroidRepo(settings.fdroidRepo(), getFilesDir());
        bg(new Task() { public void run() throws Exception {
            final FdroidRepo.Entry entry = repo.fetchEntry();
            Map<String, Object> meta = repo.cachedMeta();
            if (!catalog.isEmpty()
                    && Json.asLong(meta.get("timestamp")) == entry.timestamp
                    && settings.fdroidRepo().equals(Json.asString(meta.get("repo")))) {
                log("fdroid", "index unchanged (timestamp " + entry.timestamp + ")");
                main.post(new Runnable() { public void run() {
                    status("F-Droid index already up to date (" + catalog.size() + " apps).");
                }});
                return;
            }
            main.post(new Runnable() { public void run() {
                confirm("Download F-Droid index?",
                        entry.numPackages + " packages, index " + Names.humanSize(entry.indexSize)
                                + " raw (gzipped in transit, sha256-verified, cached on-device).",
                        new Runnable() { public void run() {
                            bg(new Task() { public void run() throws Exception {
                                List<FdroidApp> apps = repo.sync(entry,
                                        downloadProgress("Downloading F-Droid index…"));
                                catalog = apps;
                                log("fdroid", "synced " + apps.size() + " apps from " + repo.baseUrl);
                            }}, new Runnable() { public void run() {
                                hideProgress();
                                status("F-Droid synced: " + catalog.size() + " apps.");
                                refresh();
                            }});
                        }});
            }});
        }}, null);
    }

    private void showFdroidVersions(final FdroidApp app) {
        final String[] items = new String[app.versions.size()];
        for (int i = 0; i < items.length; i++) {
            FdroidApp.Version v = app.versions.get(i);
            items[i] = v.versionName + " (" + v.versionCode + ")  "
                    + Names.humanSize(v.size) + "  " + date(v.added);
        }
        listSheet(app.name + " — versions", items, new ItemPick() {
            public void onPick(int which) {
                downloadFdroid(app, app.versions.get(which));
            }
        });
    }

    private void downloadFdroid(final FdroidApp app, final FdroidApp.Version v) {
        final FdroidRepo repo = new FdroidRepo(settings.fdroidRepo(), getFilesDir());
        status("Downloading " + app.name + " " + v.versionName + "…");
        bg(new Task() { public void run() throws Exception {
            File tmp = new File(getCacheDir(), "fdroid-download.apk");
            Http.download(repo.apkUrl(v), tmp, v.sha256,
                    downloadProgress("Downloading " + app.name + "…"));
            final ApkEntry e = library.importFile(tmp,
                    "F-Droid " + v.versionName, v.sha256);
            tmp.delete();
            log("fdroid", "downloaded " + e.fileName + " sha256 verified");
            libraryGrouped = library.grouped();
            main.post(new Runnable() { public void run() {
                hideProgress();
                status("In library: " + e.fileName);
                confirm("Install " + e.label + " " + e.versionName + "?",
                        "Downloaded from F-Droid, sha256 verified against the index.",
                        new Runnable() { public void run() { install(e); } });
            }});
        }}, null);
    }

    // ---------- GitHub tab ----------

    private void buildGithubScreen(LinearLayout root) {
        LinearLayout self = card();
        self.addView(tv("eDroid self-update", 16, true, 0xFFFFFFFF));
        self.addView(tv("Installed: v" + VERSION + "  ·  source: github.com/"
                + SELF_OWNER + "/" + SELF_REPO + " releases", 12, false, 0xFFAAAAAA));
        self.addView(buttonRow(btn("Check self-update", new View.OnClickListener() {
            public void onClick(View v) { checkSelfUpdate(true); }
        })));
        root.addView(self);

        final EditText userInput = input("GitHub username", settings.githubUser(), false);
        root.addView(userInput);
        root.addView(buttonRow(btn("Load repos", new View.OnClickListener() {
            public void onClick(View v) {
                settings.setGithubUser(userInput.getText().toString().trim());
                loadRepos();
            }
        })));
        for (final Github.Repo repo : repos) {
            LinearLayout c = card();
            c.addView(tv(repo.fullName + (repo.fork ? "  (fork)" : ""), 16, true, 0xFFFFFFFF));
            StringBuilder info = new StringBuilder();
            if (!repo.description.isEmpty()) info.append(repo.description).append("\n");
            if (!repo.language.isEmpty()) info.append(repo.language).append("  ·  ");
            info.append("pushed ").append(repo.pushedAt.length() >= 10
                    ? repo.pushedAt.substring(0, 10) : repo.pushedAt);
            c.addView(tv(info.toString(), 12, false, 0xFFAAAAAA));
            c.addView(buttonRow(
                    btn(expandedRepo.equals(repo.fullName) ? "Hide releases" : "Releases",
                            new View.OnClickListener() {
                                public void onClick(View v) { toggleReleases(repo); }
                            }),
                    btn("Compile in Termux", new View.OnClickListener() {
                        public void onClick(View v) {
                            runTermuxJob(repo.name, BuildScripts.gitBuild(
                                    repo.cloneUrl, settings.gradleTask()));
                        }
                    })));
            if (expandedRepo.equals(repo.fullName)) {
                Long checkedAt = releasesFetchedAt.get(repo.fullName);
                c.addView(buttonRow(btn("Refresh releases",
                        new View.OnClickListener() {
                            public void onClick(View v) { fetchReleases(repo, true); }
                        })));
                if (checkedAt != null)
                    c.addView(tv("checked " + new java.text.SimpleDateFormat(
                            "HH:mm:ss", java.util.Locale.US)
                            .format(new java.util.Date(checkedAt.longValue()))
                            + (releasesInFlight.contains(repo.fullName)
                               ? " · refreshing…" : ""),
                            11, false, 0xFF888888));
                List<Github.Release> rels = releasesCache.get(repo.fullName);
                if (rels == null) c.addView(tv("loading releases…", 12, false, 0xFFAAAAAA));
                else if (rels.isEmpty()) c.addView(tv("no releases", 12, false, 0xFFAAAAAA));
                else for (final Github.Release rel : rels) {
                    c.addView(tv("🏷 " + rel.tag + (rel.prerelease ? " (pre)" : "") + "  "
                            + (rel.publishedAt.length() >= 10
                               ? rel.publishedAt.substring(0, 10) : rel.publishedAt),
                            13, true, 0xFFA5D6A7));
                    if (rel.assets.isEmpty())
                        c.addView(tv("   (no assets)", 12, false, 0xFFAAAAAA));
                    for (final Github.Asset a : rel.assets) {
                        if (!a.isApk() && !a.isZip()) {
                            c.addView(tv("   " + a.name + "  " + Names.humanSize(a.size),
                                    12, false, 0xFF888888));
                            continue;
                        }
                        c.addView(buttonRow(btn("⬇ " + a.name + "  " + Names.humanSize(a.size),
                                new View.OnClickListener() {
                                    public void onClick(View v) {
                                        downloadGithubAsset(repo, rel, a);
                                    }
                                })));
                    }
                }
            }
            root.addView(c);
        }
    }

    private void loadRepos() {
        status("Loading GitHub repos for " + settings.githubUser() + "…");
        bg(new Task() { public void run() throws Exception {
            repos = new GithubClient().listRepos(settings.githubUser());
            log("github", "loaded " + repos.size() + " repos for " + settings.githubUser());
        }}, new Runnable() { public void run() {
            // Load repos is the user's "show me current state" action:
            // drop every cached release list and refetch the open one.
            releasesCache.clear();
            releasesFetchedAt.clear();
            status(repos.size() + " repos for " + settings.githubUser());
            refresh();
            Github.Repo open = repoByFullName(expandedRepo);
            if (open != null) fetchReleases(open, true);
        }});
    }

    private Github.Repo repoByFullName(String fullName) {
        for (Github.Repo r : repos) if (r.fullName.equals(fullName)) return r;
        return null;
    }

    private void toggleReleases(final Github.Repo repo) {
        if (expandedRepo.equals(repo.fullName)) { expandedRepo = ""; refresh(); return; }
        expandedRepo = repo.fullName;
        refresh();
        fetchReleases(repo, false);
    }

    /** Refetch a repo's releases, keeping the cached list on screen
     *  until the fresh one lands. Skips only when a fetch is already
     *  running or finished <15 s ago (unless force). On error the
     *  cached list stays and bg() reports the failure. */
    private void fetchReleases(final Github.Repo repo, boolean force) {
        if (releasesInFlight.contains(repo.fullName)) return;
        Long at = releasesFetchedAt.get(repo.fullName);
        if (!force && at != null
                && System.currentTimeMillis() - at.longValue() < 15000) return;
        releasesInFlight.add(repo.fullName);
        if (releasesCache.containsKey(repo.fullName))
            status("Refreshing releases for " + repo.fullName + "…");
        bg(new Task() { public void run() throws Exception {
            try {
                String[] or = repo.fullName.split("/");
                List<Github.Release> rels =
                        new GithubClient().listReleases(or[0], or[1]);
                releasesCache.put(repo.fullName, rels);
                releasesFetchedAt.put(repo.fullName,
                        Long.valueOf(System.currentTimeMillis()));
                log("github", "releases " + repo.fullName + ": " + rels.size()
                        + (rels.isEmpty() ? "" : ", newest " + rels.get(0).tag));
            } finally {
                releasesInFlight.remove(repo.fullName);
            }
        }}, new Runnable() { public void run() {
            if (!tab.equals("GitHub")) return;
            List<Github.Release> rels = releasesCache.get(repo.fullName);
            if (expandedRepo.equals(repo.fullName) && rels != null
                    && !rels.isEmpty())
                status(repo.fullName + " · newest release " + rels.get(0).tag);
            refresh();
        }});
    }

    private void downloadGithubAsset(final Github.Repo repo, final Github.Release rel,
                                     final Github.Asset a) {
        status("Downloading " + a.name + "…");
        bg(new Task() { public void run() throws Exception {
            File tmp = new File(getCacheDir(), Names.sanitize(a.name));
            Http.download(a.downloadUrl, tmp, "", downloadProgress("Downloading " + a.name + "…"));
            final String doneMsg;
            if (a.isApk()) {
                ApkEntry e = library.importFile(tmp,
                        "GitHub " + repo.fullName + " " + rel.tag, "");
                libraryGrouped = library.grouped();
                doneMsg = "In library: " + e.fileName;
                log("github", "downloaded " + a.name + " -> " + e.fileName);
            } else {
                InputStream in = new BufferedInputStream(new FileInputStream(tmp), 65536);
                ZipStore.ZipEntry z;
                try { z = zipStore.importZip(in, a.name); } finally { in.close(); }
                zips = zipStore.list();
                logMigrationNotes();
                doneMsg = "In Zips: " + z.name
                        + (z.unchanged ? " (already stored, identical)" : "");
                log("github", "downloaded zip " + a.name
                        + (a.name.equals(z.name) ? "" : " -> stored as " + z.name)
                        + (z.unchanged ? " (identical copy already stored)" : ""));
            }
            tmp.delete();
            main.post(new Runnable() { public void run() {
                hideProgress();
                status(doneMsg);
            }});
        }}, null);
    }

    private void checkSelfUpdate(final boolean interactive) {
        bg(new Task() { public void run() throws Exception {
            final Github.Release rel = new GithubClient().latestReleaseFor(SELF_OWNER, SELF_REPO, "v", "edroid.apk");
            main.post(new Runnable() { public void run() {
                if (rel == null) {
                    String msg = "No eDroid release yet at github.com/" + SELF_OWNER + "/"
                            + SELF_REPO + " (create the repo + v" + VERSION + " release).";
                    log("update", msg);
                    if (interactive) showText("Self-update", msg);
                    return;
                }
                if (!VersionCmp.isNewer(rel.tag, VERSION)) {
                    log("update", "eDroid up to date (latest " + rel.tag + ")");
                    if (interactive) showText("Self-update",
                            "eDroid v" + VERSION + " is up to date (latest release " + rel.tag + ").");
                    return;
                }
                Github.Asset apk = null;
                for (Github.Asset a : rel.assets)
                    if (a.name.equals("edroid.apk")) { apk = a; break; }
                final Github.Asset asset = apk;
                log("update", "eDroid " + rel.tag + " available");
                status("⬆ eDroid " + rel.tag + " available (GitHub tab).");
                if (asset == null) {
                    if (interactive) showText("Self-update", "Release " + rel.tag
                            + " has no APK asset.");
                    return;
                }
                BuildHistory.Entry activeBuild =
                        buildHistory.activeEntry(System.currentTimeMillis());
                confirm("Update eDroid to " + rel.tag + "?",
                        "Downloads " + asset.name + " (" + Names.humanSize(asset.size)
                                + ") from GitHub into the library, then offers install."
                                + (activeBuild == null ? ""
                                   : "\n\n⚠ A build ('" + activeBuild.name + "') is still "
                                     + "running in Termux. Downloading is safe, but do not "
                                     + "install the update until the build finishes — "
                                     + "installing restarts eDroid and can lose the build "
                                     + "result callback."),
                        new Runnable() { public void run() {
                            Github.Repo self = new Github.Repo();
                            self.fullName = SELF_OWNER + "/" + SELF_REPO;
                            self.name = SELF_REPO;
                            downloadGithubAsset(self, rel, asset);
                        }});
            }});
        }}, null);
    }

    // ---------- Build tab ----------

    private void runTermuxJob(String label, String script) {
        runTermuxJob(label, script, "", true);
    }

    private void runTermuxJob(String label, String script, String zipSha256) {
        runTermuxJob(label, script, zipSha256, true);
    }

    /**
     * R23.1 single-flight: one build at a time. Two Gradle builds in
     * the same Termux tree collide (2026-12-22 log: job-2 started
     * while job-1 still ran). A reconciled entry from before a
     * restart (Termux may or may not still be building it) can be
     * explicitly marked interrupted by Jon, who can see the Termux
     * session. R27: the same escape hatch applies to a build started
     * by THIS process once its step/log heartbeat is stale
     * (BuildHistory.STALE_HEARTBEAT_MS) — Termux exited / the phone
     * was closed mid-build, so no callback will ever arrive and the
     * slot would otherwise be held until an eDroid restart. While
     * the heartbeat is fresh the refusal stands, no button. The
     * stale case warns Jon to confirm in Termux first; the per-tree
     * flock in the generated script is the second guard. Setup-check
     * is exempt and not recorded in build history.
     */
    private void runTermuxJob(final String label, final String script,
                              final String zipSha256, boolean recordHistory) {
        if (recordHistory) {
            final long now = System.currentTimeMillis();
            final BuildHistory.Entry active = buildHistory.activeEntry(now);
            if (active != null) {
                final boolean startedHere = pendingJobs.containsKey(active.id);
                final boolean canMark =
                        active.canMarkInterruptedByUser(startedHere, now);
                final long heartbeatAge = active.heartbeatAgeMs(now);
                final String heartbeat = heartbeatAge == Long.MAX_VALUE
                        ? "no step/log heartbeat ever recorded"
                        : "last step/log update "
                          + Names.humanDuration(heartbeatAge) + " ago"
                          + (active.lastActivityAt() > 0
                             ? " (" + date(active.lastActivityAt()) + ")" : "");
                log("build", "refused second build '" + label + "': '" + active.name
                        + "' (" + active.id + ") still active; startedHere="
                        + startedHere + ", heartbeatAgeMs="
                        + (heartbeatAge == Long.MAX_VALUE ? "none" : heartbeatAge)
                        + ", markInterruptedOffered=" + canMark);
                status("Build already running: " + active.name
                        + " — wait for it to finish.");
                String message = "'" + active.name + "' is still building in Termux"
                        + " (started " + date(active.startedAt) + ", "
                        + Names.humanDuration(active.durationMs()) + " so far"
                        + (active.currentStep.isEmpty() ? ""
                           : ", step: " + active.currentStep)
                        + "; " + heartbeat + ").\n\n"
                        + "Starting '" + label + "' now would run two "
                        + "builds in the same Termux tree and they would collide.";
                if (canMark && startedHere) {
                    message += "\n\nBut that heartbeat is stale (over "
                            + Names.humanDuration(BuildHistory.STALE_HEARTBEAT_MS)
                            + " with no step/log update), so Termux may have "
                            + "been closed or killed and no result will ever "
                            + "arrive. Check the Termux session first: only "
                            + "mark it interrupted if no build is running there.";
                } else if (canMark) {
                    message += "\n\nThis build was started before eDroid "
                            + "restarted, so eDroid cannot tell whether "
                            + "Termux is still building it. Check the Termux "
                            + "session: only mark it interrupted if it is "
                            + "really done there.";
                } else {
                    message += " Wait for the running build to finish. "
                            + "(If Termux died, marking it interrupted "
                            + "becomes available after "
                            + Names.humanDuration(BuildHistory.STALE_HEARTBEAT_MS)
                            + " with no step/log update.)";
                }
                if (canMark) {
                    sheet("Build already running",
                            wrapText(message, 14, COL_MUTED),
                            new String[]{"Wait", startedHere
                                    ? "Checked Termux — mark interrupted & start"
                                    : "It's done — mark interrupted & start"},
                            new View.OnClickListener[]{null,
                                    new View.OnClickListener() {
                                public void onClick(View v) {
                                    pendingJobs.remove(active.id);
                                    buildHistory.markInterruptedById(active.id);
                                    log("build", (startedHere
                                            ? "stale-heartbeat build " : "previous build ")
                                            + active.name
                                            + " marked interrupted by user ("
                                            + heartbeat + "); starting " + label);
                                    runTermuxJob(label, script, zipSha256, true);
                                }
                            }});
                } else {
                    sheet("Build already running",
                            wrapText(message, 14, COL_MUTED),
                            new String[]{"Wait"}, null);
                }
                return;
            }
        }
        status("Sent to Termux: " + label + " (watch the Termux session)");
        String jobId = termux.newJobId(label);
        if (recordHistory) {
            // Record before sending: an error callback can fire
            // synchronously inside run() and must find its entry.
            pendingJobs.put(jobId, label);
            buildHistory.start(jobId, label, zipSha256, settings.computeProfile());
            log("build", "build started: " + label + " profile=" + settings.computeProfile()
                    + (zipSha256.isEmpty() ? "" : " zip sha " + Names.shortSha(zipSha256)));
        } else {
            log("build", "job started (not a build): " + label);
        }
        termux.run(label, script, jobId);
        if (tab.equals("Build")) refresh();
    }

    private void buildBuildScreen(LinearLayout root) {
        LinearLayout running = runningCard();
        if (running != null) root.addView(running);
        root.addView(computeCard());
        root.addView(historyCard());
        LinearLayout st = card();
        st.addView(tv("Termux connection", 16, true, 0xFFFFFFFF));
        st.addView(tv("Termux: " + (termux.isInstalled() ? "installed " + termux.version() : "NOT installed")
                + "\nRUN_COMMAND permission: " + (termux.hasPermission() ? "granted ✓" : "not granted")
                + "\nAlso required in Termux: allow-external-apps=true in ~/.termux/termux.properties",
                12, false, 0xFFAAAAAA));
        st.addView(buttonRow(
                btn("Grant permission", new View.OnClickListener() {
                    public void onClick(View v) { termux.requestPermission(REQ_TERMUX_PERM); }
                }),
                btn("Open Termux", new View.OnClickListener() {
                    public void onClick(View v) { termux.openTermux(); }
                }),
                btn("Setup check", new View.OnClickListener() {
                    public void onClick(View v) {
                        runTermuxJob("setup-check", BuildScripts.setupCheck(), "", false);
                    }
                })));
        root.addView(st);

        LinearLayout git = card();
        git.addView(tv("Compile a git repo", 16, true, 0xFFFFFFFF));
        git.addView(tv("Clone-or-pull into ~/edroid-builds/<repo>, build with phone memory "
                + "caps (1 worker, 2 GB Gradle heap), APKs collected to "
                + "Downloads/ApkManager/apks, full log in Downloads/ApkManager/logs.",
                12, false, 0xFFAAAAAA));
        final EditText urlInput = input("https://github.com/jon44ai-svg/<repo>.git", "", false);
        git.addView(urlInput);
        final EditText taskInput = input("Gradle task", settings.gradleTask(), false);
        git.addView(taskInput);
        git.addView(buttonRow(btn("Clone & build in Termux", new View.OnClickListener() {
            public void onClick(View v) {
                String url = urlInput.getText().toString().trim();
                if (url.isEmpty()) { status("Enter a git URL first."); return; }
                settings.setGradleTask(taskInput.getText().toString().trim());
                runTermuxJob(Names.jobName(url),
                        BuildScripts.gitBuild(url, settings.gradleTask(), settings.computeProfile()));
            }
        })));
        root.addView(git);

        LinearLayout zip = card();
        zip.addView(tv("Compile a zip", 16, true, 0xFFFFFFFF));
        if (zips.isEmpty())
            zip.addView(tv("No zips yet — import one in the Zips tab.", 12, false, 0xFFAAAAAA));
        for (final ZipStore.ZipEntry z : zips) {
            zip.addView(buttonRow(btn("Unzip & build: " + z.name,
                    new View.OnClickListener() {
                        public void onClick(View v) { buildZip(z); }
                    })));
        }
        root.addView(zip);

        root.addView(scriptPatchesCard());
        LinearLayout custom = card();
        custom.addView(tv("Custom Termux command", 16, true, 0xFFFFFFFF));
        final EditText cmdInput = input("e.g. cd ~/edroid-builds/edroid && ./build-on-phone.sh", "", true);
        custom.addView(cmdInput);
        custom.addView(buttonRow(btn("Run in Termux", new View.OnClickListener() {
            public void onClick(View v) {
                String cmd = cmdInput.getText().toString().trim();
                if (cmd.isEmpty()) { status("Enter a command first."); return; }
                runTermuxJob("custom", BuildScripts.custom(cmd));
            }
        })));
        root.addView(custom);

        LinearLayout out = card();
        out.addView(tv("Build output", 16, true, 0xFFFFFFFF));
        out.addView(tv("Built APKs land in Downloads/ApkManager/apks. Grant eDroid that "
                + "folder once (pick Downloads/ApkManager) and import them into the library. "
                + (settings.buildFolderUri().isEmpty() ? "Folder not granted yet." : "Folder granted ✓"),
                12, false, 0xFFAAAAAA));
        out.addView(buttonRow(
                btn("Grant output folder", new View.OnClickListener() {
                    public void onClick(View v) {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                        startActivityForResult(i, REQ_FOLDER);
                    }
                }),
                btn("Import built APKs", new View.OnClickListener() {
                    public void onClick(View v) { importBuiltApks(); }
                })));
        root.addView(out);
    }

    /** R19 compute choice: Eco / Balanced / Max, persisted, passed to
     *  build-on-phone.sh via GRAYJAY_BUILD_PROFILE env. */
    private LinearLayout computeCard() {
        LinearLayout c = card();
        c.addView(tv("Compute", 16, true, 0xFFFFFFFF));
        c.addView(tv("Eco: lower heaps + nice (cooler, slower). Balanced: proven "
                + "phone values (1 worker, Gradle 2 GB / Kotlin 4 GB, package 4 GB). "
                + "Max: 2 workers + bigger heaps — OOM risk on 12 GB.",
                12, false, 0xFFAAAAAA));
        final String[] profiles = {"eco", "balanced", "max"};
        final String[] labels = {"Eco", "Balanced", "Max"};
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < profiles.length; i++) {
            final String profile = profiles[i];
            Button b = btn(labels[i], new View.OnClickListener() {
                public void onClick(View v) {
                    settings.setComputeProfile(profile);
                    status("Compute profile: " + profile);
                    refresh();
                }
            });
            stylePill(b, settings.computeProfile().equals(profile));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), dp(4), dp(3), dp(2));
            row.addView(b, lp);
        }
        c.addView(row);
        return c;
    }

    /** R22 running-build card: live elapsed + current step. */
    private LinearLayout runningCard() {
        BuildHistory.Entry running = null;
        for (BuildHistory.Entry e : buildHistory.list())
            if (e.isRunning()) { running = e; break; }
        if (running == null) return null;
        final BuildHistory.Entry e = running;
        LinearLayout c = card();
        c.setBackground(rounded(COL_SURFACE, COL_ACCENT, 22));
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView dot = tv("●", 14, true, COL_ACCENT);
        titleRow.addView(dot);
        if (settings.animations()) {
            dot.animate().alpha(0.25f).setDuration(650)
                    .withEndAction(new Runnable() { public void run() {
                        if (dot.isAttachedToWindow())
                            dot.animate().alpha(1f).setDuration(650)
                                    .withEndAction(this).start();
                    }}).start();
        }
        TextView title = tv("  Building now — " + e.name, 16, true, COL_TEXT);
        titleRow.addView(title);
        c.addView(titleRow);
        TextView elapsed = tv(Names.humanDuration(e.durationMs()), 26, true, COL_ACCENT);
        c.addView(elapsed);
        TextView step = tv(stepText(e), 14, false, COL_TEXT);
        c.addView(step);
        c.addView(tv("Started " + date(e.startedAt) + " · " + e.computeProfile
                + (e.zipSha256.isEmpty() ? "" : " · zip " + Names.shortSha(e.zipSha256)),
                12, false, COL_MUTED));
        if (settings.buildFolderUri().isEmpty()) {
            c.addView(tv("Live step needs the output folder grant "
                    + "(Downloads/ApkManager) so eDroid can read the build "
                    + "status/log Termux writes there.", 12, false, COL_MUTED));
            c.addView(buttonRow(btn("Grant output folder", new View.OnClickListener() {
                public void onClick(View v) {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    startActivityForResult(i, REQ_FOLDER);
                }
            })));
        }
        c.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showHistoryDetail(e); }
        });
        LiveView lv = new LiveView();
        lv.entryId = e.id; lv.elapsedView = elapsed; lv.stepView = step;
        liveViews.add(lv);
        return c;
    }

    private String stepText(BuildHistory.Entry e) {
        if (e.currentStep != null && !e.currentStep.isEmpty())
            return "Step: " + e.currentStep;
        return e.isRunning() ? "Step: waiting for Termux…" : "";
    }

    private String historyMeta(BuildHistory.Entry e) {
        StringBuilder sb = new StringBuilder();
        sb.append(e.status);
        if (!e.isRunning() && e.exitCode != -999)
            sb.append(" (exit ").append(e.exitCode).append(")");
        sb.append(" · ").append(date(e.startedAt));
        sb.append(" · ").append(Names.humanDuration(e.durationMs()));
        if (e.currentStep != null && !e.currentStep.isEmpty())
            sb.append(" · ").append(e.currentStep);
        sb.append(" · ").append(e.computeProfile);
        return sb.toString();
    }

    /** R19 build history: previous builds, success/failure, tap for detail. */
    private LinearLayout historyCard() {
        LinearLayout c = card();
        c.addView(tv("Build history", 16, true, COL_TEXT));
        final List<BuildHistory.Entry> entries = buildHistory.list();
        if (entries.isEmpty()) {
            c.addView(tv("No builds yet. Builds you start here are recorded with "
                    + "duration, current step, compute profile and success/failure.",
                    12, false, COL_MUTED));
            return c;
        }
        int shown = 0;
        for (final BuildHistory.Entry e : entries) {
            if (++shown > 15) break;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(ripple(COL_SURFACE2, COL_STROKE, 18));
            row.setPadding(dp(12), dp(9), dp(12), dp(9));
            row.setMinimumHeight(dp(56));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(2), dp(4), dp(2), dp(4));
            row.setLayoutParams(lp);
            String icon = "success".equals(e.status) ? "✓ "
                    : "failure".equals(e.status) ? "✗ "
                    : "running".equals(e.status) ? "● " : "? ";
            int iconColor = "success".equals(e.status) ? COL_ACCENT
                    : "failure".equals(e.status) ? 0xFFEF9A9A
                    : "running".equals(e.status) ? 0xFFFFCC80 : COL_MUTED;
            LinearLayout nameRow = new LinearLayout(this);
            nameRow.setOrientation(LinearLayout.HORIZONTAL);
            nameRow.addView(tv(icon, 14, true, iconColor));
            nameRow.addView(tv(e.name, 14, true, COL_TEXT));
            row.addView(nameRow);
            TextView meta = tv(historyMeta(e), 12, false, COL_MUTED);
            row.addView(meta);
            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    pressAnim(v);
                    showHistoryDetail(e);
                }
            });
            c.addView(row);
            if (e.isRunning()) {
                LiveView lv = new LiveView();
                lv.entryId = e.id; lv.metaView = meta;
                liveViews.add(lv);
            }
        }
        if (entries.size() > 15)
            c.addView(tv("…and " + (entries.size() - 15) + " older builds.",
                    12, false, COL_MUTED));
        c.addView(buttonRow(btn("Clear history", new View.OnClickListener() {
            public void onClick(View v) {
                confirm("Clear build history?", "Removes all recorded builds (logs stay).",
                        new Runnable() { public void run() {
                            buildHistory.clear();
                            refresh();
                        }});
            }
        })));
        return c;
    }

    private String formatHistoryDetail(BuildHistory.Entry e) {
        StringBuilder sb = new StringBuilder();
        sb.append(e.name).append("\n");
        sb.append("Status: ").append(e.status);
        if (!e.isRunning() && e.exitCode != -999)
            sb.append(" (exit ").append(e.exitCode).append(")");
        sb.append("\n");
        sb.append("Started: ").append(date(e.startedAt)).append("\n");
        if (e.finishedAt > e.startedAt)
            sb.append("Finished: ").append(date(e.finishedAt)).append("\n");
        sb.append(e.isRunning() ? "Elapsed: " : "Duration: ")
          .append(Names.humanDuration(e.durationMs())).append("\n");
        if (e.currentStep != null && !e.currentStep.isEmpty()) {
            sb.append(e.isRunning() ? "Current step: " : "Last step: ")
              .append(e.currentStep);
            if (e.stepUpdatedAt > 0)
                sb.append(" (").append(date(e.stepUpdatedAt)).append(")");
            sb.append("\n");
        }
        sb.append("Compute: ").append(e.computeProfile).append("\n");
        if (!e.zipSha256.isEmpty()) sb.append("Zip sha256: ").append(e.zipSha256).append("\n");
        if (!e.scriptSha256.isEmpty())
            sb.append("build-on-phone.sh sha256: ").append(e.scriptSha256).append("\n");
        if (!e.apkPath.isEmpty()) sb.append("APK: ").append(e.apkPath).append("\n");
        if (!e.logPath.isEmpty()) sb.append("Log: ").append(e.logPath).append("\n");
        if (!e.excerpt.isEmpty()) sb.append("\n--- output tail ---\n").append(e.excerpt);
        return sb.toString();
    }

    private void showHistoryDetail(final BuildHistory.Entry e) {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        final TextView live = wrapText("", 13, COL_ACCENT);
        body.addView(live);
        body.addView(detailRows(new String[][]{
            {"Status", e.status + (!e.isRunning() && e.exitCode != -999
                    ? " (exit " + e.exitCode + ")" : "")},
            {"Started", date(e.startedAt)},
            {"Finished", e.finishedAt > e.startedAt ? date(e.finishedAt) : ""},
            {e.isRunning() ? "Elapsed" : "Duration",
                    Names.humanDuration(e.durationMs())},
            {e.isRunning() ? "Current step" : "Last step", e.currentStep},
            {"Compute", e.computeProfile},
            {"Zip sha256", e.zipSha256},
            {"build-on-phone.sh sha256", e.scriptSha256},
            {"APK", e.apkPath},
            {"Log", e.logPath},
        }));
        if (!e.excerpt.isEmpty()) {
            body.addView(tv(e.isRunning() ? "Output so far"
                    : "Output — root cause first", 13, true, COL_ACCENT));
            LinearLayout c = card();
            TextView t = wrapText(e.excerpt, 12, COL_TEXT);
            t.setTypeface(Typeface.MONOSPACE);
            c.addView(t);
            body.addView(c);
        }
        detailLiveView = live;
        detailEntryId = e.id;
        Dialog dialog = detailSheet("Build: " + e.name, body,
                formatHistoryDetail(e));
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) {
                if (e.id.equals(detailEntryId)) {
                    detailLiveView = null;
                    detailEntryId = "";
                }
            }
        });
    }

    /** Once-a-second refresh of elapsed/step text (no screen rebuild). */
    private void updateLiveViews() {
        if (buildHistory == null) return;
        for (LiveView lv : liveViews) {
            BuildHistory.Entry e = buildHistory.find(lv.entryId);
            if (e == null) continue;
            if (lv.elapsedView != null)
                lv.elapsedView.setText(Names.humanDuration(e.durationMs()));
            if (lv.stepView != null) lv.stepView.setText(stepText(e));
            if (lv.metaView != null) lv.metaView.setText(historyMeta(e));
        }
        if (detailLiveView != null && !detailEntryId.isEmpty()) {
            BuildHistory.Entry e = buildHistory.find(detailEntryId);
            if (e != null) detailLiveView.setText(stepText(e) + " · "
                    + Names.humanDuration(e.durationMs()));
        }
    }

    /**
     * R22: poll Downloads/ApkManager/logs (via the SAF output-folder grant)
     * for the wrapper status file + build-log tail, and record the current
     * step. Also revives an entry marked interrupted by an eDroid restart
     * when the log shows Termux is still building. Without the grant there
     * is nothing readable — the running card explains and offers the grant.
     */
    private void pollRunningSteps() {
        if (pollingSteps || buildHistory == null) return;
        final String treeStr = settings.buildFolderUri();
        if (treeStr.isEmpty()) return;
        final List<BuildHistory.Entry> targets = new ArrayList<BuildHistory.Entry>();
        long now = System.currentTimeMillis();
        for (BuildHistory.Entry e : buildHistory.list()) {
            if (e.isRunning()) targets.add(e);
            else if ("interrupted".equals(e.status)
                    && now - e.startedAt < 6L * 3600 * 1000) targets.add(e);
        }
        if (targets.isEmpty()) return;
        pollingSteps = true;
        pollExec.execute(new Runnable() { public void run() {
            try {
                Uri tree = Uri.parse(treeStr);
                String rootId = DocumentsContract.getTreeDocumentId(tree);
                List<String[]> logs = null;
                for (String[] child : treeChildren(tree, rootId)) {
                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(child[2])
                            && "logs".equals(child[1])) {
                        logs = treeChildren(tree, child[0]);
                        break;
                    }
                }
                if (logs == null) return;
                for (BuildHistory.Entry e : targets) {
                    String job = Names.sanitize(e.name);
                    String statusStep = "";
                    String logName = "";
                    long updatedAt = 0;
                    for (String[] doc : logs) {
                        if (doc[1] != null && doc[1].equals(job + ".status")) {
                            String text = readTreeDocTail(treeStr, doc, 8192);
                            Map<String, String> st = BuildStep.parseStatus(text);
                            statusStep = st.get("step") == null ? "" : st.get("step");
                            logName = st.get("log") == null ? "" : st.get("log");
                            try {
                                updatedAt = Long.parseLong(st.get("updated")) * 1000L;
                            } catch (Exception ignored) {}
                        }
                    }
                    String[] logDoc = null;
                    for (String[] doc : logs) {
                        if (doc[1] == null) continue;
                        if (!logName.isEmpty() && doc[1].equals(logName)) logDoc = doc;
                        else if (logName.isEmpty() && doc[1].startsWith(job + "-")
                                && doc[1].endsWith(".log")
                                && (logDoc == null || doc[1].compareTo(logDoc[1]) > 0))
                            logDoc = doc;
                    }
                    String inferred = "";
                    long logModified = 0;
                    if (logDoc != null) {
                        inferred = BuildStep.inferFromLogTail(
                                readTreeDocTail(treeStr, logDoc, 65536));
                        logModified = treeDocModified(treeStr, logDoc);
                    }
                    String step = !inferred.isEmpty() ? inferred : statusStep;
                    long at = Math.max(updatedAt, logModified);
                    if (step.isEmpty()) continue;
                    if (e.isRunning()) {
                        buildHistory.updateStep(e.id, step,
                                at > 0 ? at : System.currentTimeMillis());
                    } else if (!"Finished".equals(step) && !"Failed".equals(step)
                            && at > e.stepUpdatedAt) {
                        if (buildHistory.revive(e.id, step, at))
                            log("build", "build " + e.name
                                    + " still running in Termux; revived from interrupted");
                    }
                }
            } catch (Exception ignored) {
            } finally {
                pollingSteps = false;
                main.post(new Runnable() { public void run() { updateLiveViews(); } });
            }
        }});
    }

    private long treeDocModified(String treeStr, String[] doc) {
        Uri uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(treeStr), doc[0]);
        Cursor c = getContentResolver().query(uri, new String[]{
                DocumentsContract.Document.COLUMN_LAST_MODIFIED}, null, null, null);
        if (c == null) return 0;
        try {
            return c.moveToFirst() ? c.getLong(0) : 0;
        } catch (Exception e) {
            return 0;
        } finally { c.close(); }
    }

    /** Last maxBytes of a SAF document, without reading the whole log. */
    private String readTreeDocTail(String treeStr, String[] doc, int maxBytes) {
        Uri uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(treeStr), doc[0]);
        ParcelFileDescriptor pfd = null;
        try {
            pfd = getContentResolver().openFileDescriptor(uri, "r");
            if (pfd == null) return "";
            long size = pfd.getStatSize();
            FileInputStream in = new FileInputStream(pfd.getFileDescriptor());
            if (size > maxBytes) in.getChannel().position(size - maxBytes);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0 && out.size() < maxBytes)
                out.write(buf, 0, Math.min(n, maxBytes - out.size()));
            return out.toString("UTF-8");
        } catch (Exception e) {
            return "";
        } finally {
            if (pfd != null) try { pfd.close(); } catch (Exception ignored) {}
        }
    }

    /** R20 script editing / replacements / patches / diffs per zip. */
    private LinearLayout scriptPatchesCard() {
        LinearLayout c = card();
        c.addView(tv("Script, replacements & patches", 16, true, 0xFFFFFFFF));
        c.addView(tv("Edit build-on-phone.sh, upload replacement files or unified "
                + "patches, view diffs. Applied on build with backups; never "
                + "silently overwritten by re-import.", 12, false, 0xFFAAAAAA));
        if (zips.isEmpty()) {
            c.addView(tv("Import a zip first (Zips tab).", 12, false, 0xFFAAAAAA));
            return c;
        }
        for (final ZipStore.ZipEntry z : zips) {
            final String job = Names.jobName(z.name);
            c.addView(tv(z.name, 14, true, 0xFFA5D6A7));
            c.addView(buttonRow(
                    btn("Edit build-on-phone.sh", new View.OnClickListener() {
                        public void onClick(View v) { editScript(z); }
                    }),
                    btn("View diff", new View.OnClickListener() {
                        public void onClick(View v) { showScriptDiff(z); }
                    })));
            c.addView(buttonRow(
                    btn("Upload replacement…", new View.OnClickListener() {
                        public void onClick(View v) {
                            pendingUploadZip = z;
                            pickFile(REQ_UPLOAD_REPLACEMENT, new String[]{"*/*"});
                        }
                    }),
                    btn("Upload patch…", new View.OnClickListener() {
                        public void onClick(View v) {
                            pendingUploadZip = z;
                            pickFile(REQ_UPLOAD_PATCH, new String[]{"*/*"});
                        }
                    })));
            for (final PatchStore.Item item : patchStore.list(job)) {
                c.addView(tv("• " + item.kind + ": " + item.name + " → "
                        + item.targetPath + " · sha " + Names.shortSha(item.sha256)
                        + " · " + date(item.addedAt), 12, false, 0xFFCCCCCC));
                c.addView(buttonRow(btn("Remove " + item.name,
                        new View.OnClickListener() {
                            public void onClick(View v) {
                                bg(new Task() { public void run() throws Exception {
                                    patchStore.remove(job, item);
                                    log("patches", "removed " + item.kind + " " + item.name);
                                }}, new Runnable() { public void run() { refresh(); } });
                            }
                        })));
            }
        }
        return c;
    }

    private void editScript(final ZipStore.ZipEntry z) {
        final String job = Names.jobName(z.name);
        bg(new Task() { public void run() throws Exception {
            final String original = PatchStore.readZipEntry(z.file, "build-on-phone.sh");
            final String override = patchStore.scriptOverride(job, "build-on-phone.sh");
            main.post(new Runnable() { public void run() {
                if (original == null && override == null) {
                    status("No build-on-phone.sh in " + z.name);
                    return;
                }
                final EditText editor = new EditText(MainActivity.this);
                editor.setText(override != null ? override : original);
                editor.setTypeface(Typeface.MONOSPACE);
                editor.setTextSize(12);
                editor.setTextColor(0xFFEEEEEE);
                editor.setGravity(Gravity.TOP);
                editor.setMinLines(20);
                HorizontalScrollView hsv = new HorizontalScrollView(MainActivity.this);
                hsv.addView(editor);
                // R24: full-screen editor sheet, not a cramped dialog.
                LinearLayout body = new LinearLayout(MainActivity.this);
                body.setOrientation(LinearLayout.VERTICAL);
                body.addView(hsv);
                final Dialog dialog = detailSheet(
                        "build-on-phone.sh — " + z.name
                                + (override != null ? " (edited)" : " (original)"),
                        body, override != null ? override : original);
                LinearLayout actions = buttonRow(
                        btn("Diff vs original", new View.OnClickListener() {
                            public void onClick(View v) {
                                showDiff("build-on-phone.sh diff",
                                        DiffUtil.unified(
                                                original == null ? "" : original,
                                                editor.getText().toString(),
                                                "original (zip)", "edited"));
                            }
                        }),
                        btn("Save edit", new View.OnClickListener() {
                            public void onClick(View v) {
                                final String content = editor.getText().toString();
                                String check = DiffUtil.basicShellCheck(content);
                                if (check != null) {
                                    status("Syntax check: " + check + " — not saved.");
                                    return;
                                }
                                dialog.dismiss();
                                bg(new Task() { public void run() throws Exception {
                                    PatchStore.Item item = patchStore
                                            .saveScriptOverride(job,
                                                    "build-on-phone.sh", content);
                                    log("patches", "script edited for " + z.name
                                            + " sha " + Names.shortSha(item.sha256));
                                }}, new Runnable() { public void run() {
                                    status("Script edit saved (backup kept). "
                                            + "bash -n runs in Termux at build.");
                                    refresh();
                                }});
                            }
                        }));
                body.addView(actions);
            }});
        }}, null);
    }

    private void showScriptDiff(final ZipStore.ZipEntry z) {
        final String job = Names.jobName(z.name);
        bg(new Task() { public void run() throws Exception {
            final String original = PatchStore.readZipEntry(z.file, "build-on-phone.sh");
            final String override = patchStore.scriptOverride(job, "build-on-phone.sh");
            main.post(new Runnable() { public void run() {
                if (override == null) {
                    status("No edits yet for " + z.name + " — script is as imported.");
                    return;
                }
                showDiff("build-on-phone.sh — " + z.name,
                        DiffUtil.unified(original == null ? "" : original, override,
                                "original (zip)", "edited (yours)"));
            }});
        }}, null);
    }

    /** Colored unified diff viewer, monospace, horizontal scroll. */
    private void showDiff(String title, String diff) {
        android.text.SpannableStringBuilder sb =
                new android.text.SpannableStringBuilder();
        for (String line : diff.split("\n", -1)) {
            int start = sb.length();
            sb.append(line).append("\n");
            int color = line.startsWith("+") && !line.startsWith("+++") ? 0xFFA5D6A7
                    : line.startsWith("-") && !line.startsWith("---") ? 0xFFEF9A9A
                    : line.startsWith("@@") ? 0xFF90CAF9 : 0xFFEEEEEE;
            sb.setSpan(new android.text.style.ForegroundColorSpan(color),
                    start, sb.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        TextView t = tv("", 12, false, 0xFFEEEEEE);
        t.setText(sb);
        t.setTypeface(Typeface.MONOSPACE);
        t.setPadding(dp(12), dp(8), dp(12), dp(8));
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.addView(t);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.addView(hsv);
        detailSheet(title, body, diff);
    }

    private void buildZip(final ZipStore.ZipEntry z) {
        status("Copying " + z.name + " to Downloads for Termux…");
        bg(new Task() { public void run() throws Exception {
            // unique name so MediaStore never renames it behind our back
            String unique = "edroid-" + System.currentTimeMillis() + "-" + z.name;
            File staged = new File(getCacheDir(), unique);
            InputStream in = new BufferedInputStream(new FileInputStream(z.file), 65536);
            try {
                OutputStream out = new BufferedOutputStream(new FileOutputStream(staged), 65536);
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
                } finally { out.close(); }
            } finally { in.close(); }
            Downloads.copyIn(MainActivity.this, staged, "zips", "application/zip");
            staged.delete();
            log("build", "staged zip " + unique + " for Termux build of " + z.name);
            // R20: stage enabled overrides/patches for Termux to apply.
            String job = Names.jobName(z.name);
            java.util.List<String[]> applyItems = new ArrayList<String[]>();
            for (PatchStore.Item item : patchStore.list(job)) {
                if (!item.enabled) continue;
                File src = patchStore.fileFor(job, item);
                if (!src.isFile()) continue;
                File stagedItem = new File(getCacheDir(), item.fileName);
                InputStream pin = new BufferedInputStream(new FileInputStream(src), 65536);
                try {
                    OutputStream pout = new BufferedOutputStream(
                            new FileOutputStream(stagedItem), 65536);
                    try {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = pin.read(buf)) >= 0) pout.write(buf, 0, n);
                    } finally { pout.close(); }
                } finally { pin.close(); }
                Downloads.copyIn(MainActivity.this, stagedItem, "overrides",
                        "application/octet-stream");
                stagedItem.delete();
                applyItems.add(new String[]{item.kind, item.fileName,
                        item.targetPath, item.name});
                log("patches", "staged " + item.kind + " " + item.name
                        + " sha " + Names.shortSha(item.sha256)
                        + " target " + item.targetPath);
            }
            final String script = BuildScripts.zipBuild(unique, job,
                    settings.gradleTask(), settings.computeProfile(),
                    BuildScripts.applyOverrides(applyItems));
            main.post(new Runnable() { public void run() {
                runTermuxJob(Names.jobName(z.name), script, z.sha256);
            }});
        }}, null);
    }

    // ---------- Zips tab ----------

    private void buildZipsScreen(LinearLayout root) {
        root.addView(buttonRow(btn("Import zip (e.g. from Downloads)", new View.OnClickListener() {
            public void onClick(View v) {
                pickFile(REQ_IMPORT_ZIP, new String[]{"application/zip", "*/*"});
            }
        })));
        root.addView(tv("Duplicate-download names are normalised: "
                + "\"name (5).zip\" is stored as \"name.zip\" and replaces the "
                + "previous copy, keeping the same build job/cache. Renamed "
                + "Grayjay packages (\"Grayjay v0.7.5 zip.zip\") are stored as "
                + "\"grayjay-pitch-phone-v0.7.5.zip\" so they reuse the warm "
                + "build tree.",
                12, false, 0xFFAAAAAA));
        if (zips.isEmpty()) {
            root.addView(tv("\nNo zips yet.\n\nImport a zip Quill sent you (it lands in "
                    + "Downloads), or download a .zip asset from GitHub releases. "
                    + "From here: copy to Downloads, inspect contents, unzip & build in Termux.",
                    14, false, 0xFFAAAAAA));
            return;
        }
        for (final ZipStore.ZipEntry z : zips) {
            LinearLayout c = card();
            c.addView(tv(z.name, 16, true, 0xFFFFFFFF));
            c.addView(tv(Names.humanSize(z.size) + "  ·  " + date(z.addedAt)
                    + "  ·  sha " + Names.shortSha(z.sha256), 12, false, 0xFFAAAAAA));
            c.addView(buttonRow(
                    btn("Copy to Downloads", new View.OnClickListener() {
                        public void onClick(View v) {
                            copyToDownloads(z.file, "zips", "application/zip");
                        }
                    }),
                    btn("Contents", new View.OnClickListener() {
                        public void onClick(View v) {
                            bg(new Task() { public void run() throws Exception {
                                final List<String> lines = zipStore.contents(z.file, 200);
                                main.post(new Runnable() { public void run() {
                                    StringBuilder sb = new StringBuilder();
                                    for (String l : lines) sb.append(l).append('\n');
                                    showText(z.name, sb.toString());
                                }});
                            }}, null);
                        }
                    })));
            c.addView(buttonRow(
                    btn("Unzip & build in Termux", new View.OnClickListener() {
                        public void onClick(View v) { buildZip(z); }
                    }),
                    btn("Delete", new View.OnClickListener() {
                        public void onClick(View v) {
                            confirm("Delete " + z.name + "?", "Removes it from eDroid's zip store.",
                                    new Runnable() { public void run() {
                                        bg(new Task() { public void run() {
                                            zipStore.delete(z);
                                            log("zips", "deleted " + z.name);
                                            zips = zipStore.list();
                                        }}, new Runnable() { public void run() { refresh(); } });
                                    }});
                        }
                    })));
            root.addView(c);
        }
    }

    // ---------- Logs tab ----------

    private void buildLogsScreen(LinearLayout root) {
        // R30: logging/bug reports live in eDroid Logger (separate APK,
        // updates independently + hot-updatable config). This tab keeps
        // the stable shim: view/export here, capture/send in Logger.
        root.addView(buttonRow(
                btn("🐞 New bug report (Logger)", new View.OnClickListener() {
                    public void onClick(View v) { openLogger(); }
                }),
                btn("📸 Screenshot bug", new View.OnClickListener() {
                    public void onClick(View v) { openLoggerCapture(false); }
                }),
                btn("⏺ Record bug", new View.OnClickListener() {
                    public void onClick(View v) { openLoggerCapture(true); }
                })));
        root.addView(tv("Bug reports (screenshot/recording + fresh logs, "
                + "one-tap bundle to your agent) live in eDroid Logger — "
                + "the separated logging layer. It updates on its own "
                + "cadence; its config updates in seconds.", 12, false, 0xFFCE93D8));
        root.addView(buttonRow(
                btn("Export logs for Quill (.jsonl)", new View.OnClickListener() {
                    public void onClick(View v) { exportLogs(); }
                })));
        root.addView(tv("Structured export (schema edroid.log/1): header with "
                + "app/device/Termux/state, one JSON event per line, footer "
                + "with counts. Saved to Downloads/ApkManager/logs and "
                + "offered via share sheet — send that file to Quill.",
                12, false, 0xFFAAAAAA));
        root.addView(buttonRow(
                btn("Refresh", new View.OnClickListener() {
                    public void onClick(View v) { refresh(); }
                }),
                btn("Copy to Downloads", new View.OnClickListener() {
                    public void onClick(View v) {
                        if (LogStore.get() != null)
                            copyToDownloads(LogStore.get().file(), "logs", "text/plain");
                    }
                }),
                btn("Share", new View.OnClickListener() {
                    public void onClick(View v) {
                        Intent i = new Intent(Intent.ACTION_SEND);
                        i.setType("text/plain");
                        i.putExtra(Intent.EXTRA_SUBJECT, "eDroid log");
                        i.putExtra(Intent.EXTRA_TEXT,
                                LogStore.get() == null ? "" : LogStore.get().tail(32768));
                        startActivity(Intent.createChooser(i, "Share eDroid log"));
                    }
                }),
                btn("Clear", new View.OnClickListener() {
                    public void onClick(View v) {
                        confirm("Clear app log?", "Build logs in Downloads/ApkManager/logs are kept.",
                                new Runnable() { public void run() {
                                    if (LogStore.get() != null) LogStore.get().clear();
                                    refresh();
                                }});
                    }
                })));
        root.addView(buttonRow(
                btn("View a build log (pick file)", new View.OnClickListener() {
                    public void onClick(View v) {
                        pickFile(REQ_IMPORT_LOG, new String[]{"text/plain", "*/*"});
                    }
                }),
                btn("Build logs in output folder", new View.OnClickListener() {
                    public void onClick(View v) { listBuildLogs(); }
                })));
        root.addView(tv("App log timeline (newest first; tap a card to "
                + "expand/copy. Termux build logs are in "
                + "Downloads/ApkManager/logs):", 12, false, 0xFFAAAAAA));
        final String[] filter = {logFilter};
        final String[] query = {logQuery};
        final LogViewer.Parsed parsed = LogViewer.parse(
                LogStore.get() == null ? "" : LogStore.get().eventsText(262144));
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        final Runnable[] renderRef = new Runnable[1];
        final Runnable render = new Runnable() { public void run() {
            logFilter = filter[0]; logQuery = query[0];
            list.removeAllViews();
            addLogCards(list, parsed.events, filter[0], query[0], renderRef[0]);
        }};
        renderRef[0] = render;
        root.addView(logFilterRow(filter, query, render));
        root.addView(list);
        root.addView(buttonRow(btn("Raw log text (on demand)",
                new View.OnClickListener() {
                    public void onClick(View v) {
                        LinearLayout b = new LinearLayout(MainActivity.this);
                        b.setOrientation(LinearLayout.VERTICAL);
                        LinearLayout c = card();
                        TextView t = wrapText(LogStore.get() == null ? ""
                                : LogStore.get().tail(65536), 11, COL_TEXT);
                        t.setTypeface(Typeface.MONOSPACE);
                        c.addView(t); b.addView(c);
                        detailSheet("Raw app log", b,
                                LogStore.get() == null ? ""
                                        : LogStore.get().tail(65536));
                    }
                })));
        render.run();
    }

    /** R30: hand off to eDroid Logger; if it is not installed yet,
     *  fetch its latest logger-v* release into the library to install. */
    private void openLogger() {
        Intent i = new Intent("com.jon.edroid.logger.action.NEW_REPORT");
        i.setPackage("com.jon.edroid.logger");
        try {
            startActivity(i);
            log("logs", "opened eDroid Logger new-report");
        } catch (Exception e) {
            offerLoggerDownload();
        }
    }

    private void openLoggerCapture(boolean record) {
        Intent i = new Intent(record
                ? "com.jon.edroid.logger.action.RECORD"
                : "com.jon.edroid.logger.action.SCREENSHOT");
        i.setPackage("com.jon.edroid.logger");
        try {
            startActivity(i);
            log("logs", "opened eDroid Logger " + (record ? "record" : "screenshot"));
        } catch (Exception e) {
            offerLoggerDownload();
        }
    }

    private void offerLoggerDownload() {
        confirm("Install eDroid Logger?",
                "The separated logging/bug-report app is not installed yet. "
                + "Download its latest release into the library, then "
                + "install it from the Library tab (same signing key, so "
                + "it can pull eDroid logs into bug bundles).",
                new Runnable() { public void run() {
                    status("Finding latest eDroid Logger release…");
                    bg(new Task() { public void run() throws Exception {
                        final Github.Release rel = new GithubClient()
                                .latestReleaseFor(SELF_OWNER, SELF_REPO,
                                        "logger-v", "edroid-logger.apk");
                        main.post(new Runnable() { public void run() {
                            if (rel == null) {
                                status("No Logger release found yet.");
                                return;
                            }
                            Github.Asset asset = null;
                            for (Github.Asset a : rel.assets)
                                if (a.name.equals("edroid-logger.apk")) asset = a;
                            if (asset == null) {
                                status("Logger release has no APK asset.");
                                return;
                            }
                            Github.Repo self = new Github.Repo();
                            self.fullName = SELF_OWNER + "/" + SELF_REPO;
                            self.name = SELF_REPO;
                            downloadGithubAsset(self, rel, asset);
                        }});
                    }}, null);
                }});
    }

    /** Builds the edroid.log/1 JSONL bundle, copies it to
     *  Downloads/ApkManager/logs, and opens the share sheet for it. */
    private void exportLogs() {
        final String name = LogExport.fileName();
        log("logs", "exporting log bundle " + name);
        bg(new Task() { public void run() throws Exception {
            Map<String, Object> app = new LinkedHashMap<String, Object>();
            app.put("name", "eDroid");
            app.put("version", VERSION);
            app.put("version_code", VERSION_CODE);
            app.put("package", getPackageName());
            Map<String, Object> device = new LinkedHashMap<String, Object>();
            device.put("manufacturer", Build.MANUFACTURER);
            device.put("model", Build.MODEL);
            device.put("android", Build.VERSION.RELEASE);
            device.put("sdk", Build.VERSION.SDK_INT);
            device.put("abi", Build.SUPPORTED_ABIS.length > 0
                    ? Build.SUPPORTED_ABIS[0] : "");
            Map<String, Object> termuxInfo = new LinkedHashMap<String, Object>();
            termuxInfo.put("installed", termux.isInstalled());
            termuxInfo.put("version", termux.isInstalled() ? termux.version() : "");
            termuxInfo.put("run_command_granted", termux.hasPermission());
            Map<String, Object> state = new LinkedHashMap<String, Object>();
            state.put("library_apks", countLibrary());
            state.put("zips", zips.size());
            state.put("fdroid_catalog_apps", catalog.size());
            state.put("fdroid_repo", settings.fdroidRepo());
            state.put("github_user", settings.githubUser());
            state.put("gradle_task", settings.gradleTask());
            state.put("build_folder_granted",
                    !settings.buildFolderUri().isEmpty());
            Map<String, Object> header = new LinkedHashMap<String, Object>();
            header.put("app", app);
            header.put("device", device);
            header.put("termux", termuxInfo);
            header.put("state", state);

            File dir = new File(getFilesDir(), "logs");
            dir.mkdirs();
            File out = new File(dir, name);
            int[] counts = LogExport.export(
                    LogStore.get() == null ? null : LogStore.get().eventsFile(),
                    out, header);
            Downloads.copyIn(MainActivity.this, out, "logs",
                    "application/x-ndjson");
            log("logs", "exported " + name + ": " + counts[0] + " events, "
                    + counts[1] + " errors, " + counts[2] + " warnings");
        }}, new Runnable() { public void run() {
            status("Exported " + name + " to Downloads/ApkManager/logs");
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("application/x-ndjson");
            i.putExtra(Intent.EXTRA_SUBJECT, name);
            i.putExtra(Intent.EXTRA_STREAM, ApkFileProvider.uriFor("logs", name));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivity(Intent.createChooser(i, "Send eDroid logs to Quill"));
            } catch (Exception e) {
                status("Exported to Downloads/ApkManager/logs/" + name
                        + " (share failed: " + e.getMessage() + ")");
            }
        }});
    }

    // ---------- SAF pickers / folder grant ----------

    private void pickFile(int requestCode, String[] mimeTypes) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes);
        startActivityForResult(i, requestCode);
    }

    private String displayName(Uri uri) {
        Cursor c = getContentResolver().query(uri, null, null, null, null);
        if (c != null) {
            try {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && c.moveToFirst()) return c.getString(idx);
            } finally { c.close(); }
        }
        String seg = uri.getLastPathSegment();
        return seg == null ? "file" : seg;
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        if (requestCode == REQ_IMPORT_APK) {
            status("Importing APK…");
            bg(new Task() { public void run() throws Exception {
                InputStream in = getContentResolver().openInputStream(uri);
                if (in == null) throw new IOException("cannot open picked file");
                try {
                    ApkEntry e = library.importApk(in, "Import " + displayName(uri), "");
                    log("library", "imported " + e.fileName);
                } finally { in.close(); }
                libraryGrouped = library.grouped();
            }}, new Runnable() { public void run() {
                status("APK imported into library.");
                refresh();
            }});
        } else if (requestCode == REQ_IMPORT_ZIP) {
            status("Importing zip…");
            final String[] importedMsg = {"Zip imported."};
            bg(new Task() { public void run() throws Exception {
                String picked = displayName(uri);
                InputStream in = getContentResolver().openInputStream(uri);
                if (in == null) throw new IOException("cannot open picked file");
                try {
                    ZipStore.ZipEntry z = zipStore.importZip(in, picked);
                    boolean renamed = !picked.equals(z.name);
                    importedMsg[0] = "Zip imported as " + z.name
                            + (renamed ? " (duplicate counter removed)" : "")
                            + (z.unchanged ? " — identical copy already stored" : "")
                            + ".";
                    log("zips", "imported " + picked
                            + (renamed ? " -> stored as " + z.name : "")
                            + " (" + Names.humanSize(z.size) + ")"
                            + (z.unchanged ? " (identical copy already stored)" : ""));
                } finally { in.close(); }
                zips = zipStore.list();
                logMigrationNotes();
            }}, new Runnable() { public void run() {
                status(importedMsg[0]);
                refresh();
            }});
        } else if (requestCode == REQ_IMPORT_LOG) {
            bg(new Task() { public void run() throws Exception {
                InputStream in = getContentResolver().openInputStream(uri);
                if (in == null) throw new IOException("cannot open picked file");
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) >= 0 && out.size() < 131072) out.write(buf, 0, n);
                } finally { in.close(); }
                final String text = out.toString("UTF-8");
                final String name = displayName(uri);
                main.post(new Runnable() { public void run() {
                    showText(name, tail(text, 60000));
                }});
            }}, null);
        } else if (requestCode == REQ_UPLOAD_REPLACEMENT
                || requestCode == REQ_UPLOAD_PATCH) {
            final boolean isPatch = requestCode == REQ_UPLOAD_PATCH;
            final ZipStore.ZipEntry targetZip = pendingUploadZip;
            if (targetZip == null) return;
            final String pickedName = displayName(uri);
            // R23.5: suggested target strips the download duplicate
            // counter ("build-on-phone (4).sh" -> "build-on-phone.sh");
            // the display name keeps the picked name.
            final String suggestedTarget = Names.canonicalReplacementTarget(pickedName);
            final EditText targetInput = input(
                    isPatch ? "Strip level (-pN, usually 1)"
                            : "Target path in build tree (e.g. grayjay-pitch/app/src/…/File.kt)",
                    isPatch ? "1" : suggestedTarget, false);
            LinearLayout layout = new LinearLayout(this);
            layout.setOrientation(LinearLayout.VERTICAL);
            layout.setPadding(dp(16), dp(8), dp(16), dp(8));
            layout.addView(tv((isPatch ? "Apply patch " : "Replace file with ")
                    + pickedName + " in " + targetZip.name
                    + (!isPatch && !suggestedTarget.equals(pickedName)
                       ? "\nSuggested target: " + suggestedTarget
                         + " (duplicate counter stripped)" : "")
                    + "\nDry-run first for patches; backups .edroid-bak; "
                    + "recorded in history/log.", 13, false, 0xFFCCCCCC));
            layout.addView(targetInput);
            sheet(isPatch ? "Upload patch" : "Upload replacement", layout,
                    new String[]{"Cancel", "Add"},
                    new View.OnClickListener[]{null, new View.OnClickListener() {
                        public void onClick(View v) {
                            final String target = targetInput.getText().toString().trim();
                            bg(new Task() { public void run() throws Exception {
                                InputStream in = getContentResolver().openInputStream(uri);
                                if (in == null) throw new IOException("cannot open picked file");
                                try {
                                    PatchStore.Item item = patchStore.addUpload(
                                            Names.jobName(targetZip.name),
                                            isPatch ? "patch" : "replacement",
                                            pickedName,
                                            target.isEmpty() ? (isPatch ? "1" : suggestedTarget) : target,
                                            in);
                                    log("patches", "added " + item.kind + " " + item.name
                                            + " sha " + Names.shortSha(item.sha256)
                                            + " target " + item.targetPath);
                                } finally { in.close(); }
                            }}, new Runnable() { public void run() {
                                status("Added " + pickedName + " — applies on next build.");
                                refresh();
                            }});
                        }
                    }});
        } else if (requestCode == REQ_FOLDER) {
            try {
                getContentResolver().takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception e) { log("folder", "persist grant failed: " + e); }
            settings.setBuildFolderUri(uri.toString());
            log("folder", "build output folder granted: " + uri);
            status("Output folder granted. Importing built APKs…");
            importBuiltApks();
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode,
            String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_TERMUX_PERM) {
            boolean ok = grantResults.length > 0
                    && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
            log("termux", "RUN_COMMAND permission " + (ok ? "granted" : "denied"));
            status(ok ? "Termux RUN_COMMAND granted ✓"
                    : "Denied — grant it in Settings > Apps > eDroid > Permissions > Additional");
            refresh();
        }
    }

    /** Children of a SAF tree directory: list of [docId, name, mime]. */
    private List<String[]> treeChildren(Uri tree, String parentDocId) {
        List<String[]> out = new ArrayList<String[]>();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId);
        Cursor c = getContentResolver().query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null);
        if (c == null) return out;
        try {
            while (c.moveToNext())
                out.add(new String[]{c.getString(0), c.getString(1), c.getString(2)});
        } finally { c.close(); }
        return out;
    }

    private void importBuiltApks() {
        final String treeStr = settings.buildFolderUri();
        if (treeStr.isEmpty()) {
            status("Grant the Downloads/ApkManager folder first (Build tab).");
            tab = "Build";
            refresh();
            return;
        }
        status("Importing built APKs from output folder…");
        bg(new Task() { public void run() throws Exception {
            Uri tree = Uri.parse(treeStr);
            String rootId = DocumentsContract.getTreeDocumentId(tree);
            List<String[]> candidates = new ArrayList<String[]>();
            for (String[] child : treeChildren(tree, rootId)) {
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(child[2])
                        && "apks".equals(child[1]))
                    candidates.addAll(treeChildren(tree, child[0]));
                else if (child[1] != null && child[1].toLowerCase().endsWith(".apk"))
                    candidates.add(child);
            }
            int imported = 0;
            StringBuilder names = new StringBuilder();
            for (String[] doc : candidates) {
                if (doc[1] == null || !doc[1].toLowerCase().endsWith(".apk")) continue;
                Uri docUri = DocumentsContract.buildDocumentUriUsingTree(tree, doc[0]);
                InputStream in = getContentResolver().openInputStream(docUri);
                if (in == null) continue;
                try {
                    ApkEntry e = library.importApk(in, "Termux build " + doc[1], "");
                    imported++;
                    names.append(e.fileName).append(' ');
                } catch (Exception e) {
                    log("build", "skipped " + doc[1] + ": " + e.getMessage());
                } finally { in.close(); }
            }
            libraryGrouped = library.grouped();
            final int n = imported;
            log("build", "imported " + n + " built APKs: " + names);
            main.post(new Runnable() { public void run() {
                status(n == 0 ? "No APKs found in output folder (build something first)."
                        : "Imported " + n + " built APK(s) into library.");
                tab = "Library";
                refresh();
            }});
        }}, null);
    }

    private void listBuildLogs() {
        final String treeStr = settings.buildFolderUri();
        if (treeStr.isEmpty()) {
            status("Grant the Downloads/ApkManager folder first (Build tab).");
            return;
        }
        bg(new Task() { public void run() throws Exception {
            Uri tree = Uri.parse(treeStr);
            String rootId = DocumentsContract.getTreeDocumentId(tree);
            final List<String[]> logs = new ArrayList<String[]>();
            for (String[] child : treeChildren(tree, rootId)) {
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(child[2])
                        && "logs".equals(child[1])) {
                    for (String[] doc : treeChildren(tree, child[0]))
                        if (doc[1] != null && doc[1].toLowerCase().endsWith(".log"))
                            logs.add(doc);
                }
            }
            Collections.sort(logs, new Comparator<String[]>() {
                public int compare(String[] a, String[] b) { return b[1].compareTo(a[1]); }
            });
            main.post(new Runnable() { public void run() {
                if (logs.isEmpty()) { status("No build logs in output folder yet."); return; }
                String[] items = new String[logs.size()];
                for (int i = 0; i < items.length; i++) items[i] = logs.get(i)[1];
                listSheet("Build logs", items, new ItemPick() {
                    public void onPick(int which) {
                        viewTreeDoc(treeStr, logs.get(which));
                    }
                });
            }});
        }}, null);
    }

    private void viewTreeDoc(final String treeStr, final String[] doc) {
        bg(new Task() { public void run() throws Exception {
            Uri uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(treeStr), doc[0]);
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) throw new IOException("cannot open " + doc[1]);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) >= 0 && out.size() < 262144) out.write(buf, 0, n);
            } finally { in.close(); }
            final String text = out.toString("UTF-8");
            main.post(new Runnable() { public void run() {
                showText(doc[1], tail(text, 60000));
            }});
        }}, null);
    }
}
