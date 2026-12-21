package com.jon.edroid.termux;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import com.jon.edroid.store.LogStore;

/** Direct connection to Termux via the RUN_COMMAND intent (same proven
 *  approach as Jon's llm-test APK). Requires the
 *  com.termux.permission.RUN_COMMAND permission granted to eDroid and
 *  allow-external-apps=true in ~/.termux/termux.properties. */
public class TermuxBridge {
    public static final String PERMISSION = "com.termux.permission.RUN_COMMAND";

    public interface Callback {
        void onResult(String jobId, int exitCode, String stdout, String stderr, String error);
    }

    private final Activity activity;
    private final Callback callback;
    private BroadcastReceiver receiver;
    private int seq = 0;

    public TermuxBridge(Activity activity, Callback callback) {
        this.activity = activity;
        this.callback = callback;
    }

    public boolean isInstalled() {
        try { activity.getPackageManager().getPackageInfo("com.termux", 0); return true; }
        catch (Exception e) { return false; }
    }

    public String version() {
        try {
            String v = activity.getPackageManager().getPackageInfo("com.termux", 0).versionName;
            return v == null ? "" : v;
        } catch (Exception e) { return ""; }
    }

    public boolean hasPermission() {
        return activity.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    public void requestPermission(int requestCode) {
        activity.requestPermissions(new String[]{PERMISSION}, requestCode);
    }

    public void openTermux() {
        Intent i = activity.getPackageManager().getLaunchIntentForPackage("com.termux");
        if (i != null) activity.startActivity(i);
    }

    public void register() {
        if (receiver != null) return;
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                String id = i.getStringExtra("cbid");
                Bundle r = i.getBundleExtra("result");
                if (r != null) {
                    callback.onResult(id, r.getInt("exitCode", -1),
                            r.getString("stdout", ""), r.getString("stderr", ""),
                            r.getString("errmsg", ""));
                } else {
                    callback.onResult(id, -1, "", "",
                            "no result bundle (Termux older than 0.109?)");
                }
            }
        };
        String action = activity.getPackageName() + ".TERMUX_RESULT";
        if (Build.VERSION.SDK_INT >= 33)
            activity.registerReceiver(receiver, new IntentFilter(action), Context.RECEIVER_NOT_EXPORTED);
        else
            activity.registerReceiver(receiver, new IntentFilter(action));
    }

    public void unregister() {
        if (receiver != null) {
            try { activity.unregisterReceiver(receiver); } catch (Exception ignored) {}
            receiver = null;
        }
    }

    /** Runs a bash script in a foreground Termux session so Jon can watch it.
     *  Returns the job id used in the result callback. R23.3: the id
     *  embeds the start time so it stays unique across eDroid restarts
     *  / self-updates (a bare per-process counter repeated ids, which
     *  could match a late callback to the wrong history entry). */
    /** Unique job id; callers record history before run() so a
     *  synchronous error callback still finds its entry. */
    public String newJobId(String jobLabel) {
        return jobLabel + "-" + Long.toString(System.currentTimeMillis(), 36)
                + "-" + (++seq);
    }

    public String run(String jobLabel, String script) {
        return run(jobLabel, script, newJobId(jobLabel));
    }

    public String run(String jobLabel, String script, String id) {
        if (!isInstalled()) {
            callback.onResult(id, -1, "", "", "Termux is not installed");
            return id;
        }
        if (!hasPermission()) {
            callback.onResult(id, -1, "", "",
                    "RUN_COMMAND permission not granted (Build tab -> Grant)");
            return id;
        }
        Intent i = new Intent();
        i.setClassName("com.termux", "com.termux.app.RunCommandService");
        i.setAction("com.termux.RUN_COMMAND");
        i.putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash");
        i.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"-lc", script});
        i.putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home");
        i.putExtra("com.termux.RUN_COMMAND_BACKGROUND", false);
        i.putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0");
        Intent res = new Intent(activity.getPackageName() + ".TERMUX_RESULT");
        res.putExtra("cbid", id);
        res.setPackage(activity.getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        PendingIntent pi = PendingIntent.getBroadcast(activity, id.hashCode(), res, flags);
        i.putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi);
        try {
            if (Build.VERSION.SDK_INT >= 26) activity.startForegroundService(i);
            else activity.startService(i);
            if (LogStore.get() != null)
                LogStore.get().log("termux", "sent job " + id + ": "
                        + script.substring(0, Math.min(200, script.length())).replace('\n', ' '));
        } catch (Exception e) {
            callback.onResult(id, -1, "", "", "failed to start Termux service: " + e);
        }
        return id;
    }
}
