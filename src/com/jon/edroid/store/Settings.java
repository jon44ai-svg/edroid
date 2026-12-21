package com.jon.edroid.store;

import android.content.Context;
import android.content.SharedPreferences;

/** User settings with Jon's defaults. */
public class Settings {
    private final SharedPreferences p;
    public Settings(Context ctx) { p = ctx.getSharedPreferences("edroid", Context.MODE_PRIVATE); }

    public String fdroidRepo() { return p.getString("fdroidRepo", "https://f-droid.org/repo"); }
    public void setFdroidRepo(String v) { p.edit().putString("fdroidRepo", v).apply(); }

    public String githubUser() { return p.getString("githubUser", "jon44ai-svg"); }
    public void setGithubUser(String v) { p.edit().putString("githubUser", v).apply(); }

    public String gradleTask() { return p.getString("gradleTask", "assembleDebug"); }
    public void setGradleTask(String v) { p.edit().putString("gradleTask", v).apply(); }

    public String computeProfile() { return p.getString("computeProfile", "balanced"); }
    public void setComputeProfile(String v) { p.edit().putString("computeProfile", v).apply(); }

    public String buildFolderUri() { return p.getString("buildFolderUri", ""); }
    public void setBuildFolderUri(String v) { p.edit().putString("buildFolderUri", v).apply(); }

    /** R22: show HH:mm next to dates (build history, zips, library). */
    public boolean showTimeNextToDates() { return p.getBoolean("showTimeNextToDates", true); }
    public void setShowTimeNextToDates(boolean v) {
        p.edit().putBoolean("showTimeNextToDates", v).apply();
    }

    /** R22: small UI animations (tab fade/slide, button press, pulse). */
    public boolean animations() { return p.getBoolean("animations", true); }
    public void setAnimations(boolean v) { p.edit().putBoolean("animations", v).apply(); }
}
