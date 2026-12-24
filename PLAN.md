# eDroid — plan

APK manager for Jon's realme 11 Pro+ (12 GB): F-Droid + GitHub releases +
compile-in-Termux + zip copying + versioning + logs. Pure Java, zero
dependencies, no Gradle (aapt2/javac/d8/zipalign/apksigner), programmatic UI.

## Permissions — exactly 2 (R31, v1.2.0)
1. `android.permission.INTERNET` — F-Droid index/APKs, GitHub API/releases.
2. `com.termux.permission.RUN_COMMAND` — compile jobs in Termux, and
   install delegation: eDroid copies the APK to
   Downloads/ApkManager/apks/ and Termux opens it (termux-open), so
   Termux is the install originator and the system installer
   confirms. REQUEST_INSTALL_PACKAGES was removed after Play
   Protect hard-blocked v1.1.1/v1.1.2 as a hostile downloader
   (download+install in one unknown-signer app); scanning stays on.
No storage permission: app-private storage, SAF pickers, MediaStore Downloads
inserts (permission-free on API 29+), one optional persistable SAF folder
grant for `Downloads/ApkManager`. No QUERY_ALL_PACKAGES (`<queries>` for
com.termux + MAIN/LAUNCHER). No notifications, no foreground service.

## Modules (SOLID)
- `model/` — ApkEntry, FdroidApp(+Version), GhRepo/Release/Asset, VersionCmp, Names.
- `json/` — own streaming JSON reader (selective parse of the 79 MB F-Droid
  index without loading it) + generic parser + writer. JVM-testable.
- `net/` — Http (progress + sha256), FdroidRepo (entry.json check, gzip
  index download, sha256 verify, streaming catalog), GithubClient.
- `store/` — Library (canonical names, sidecar metadata), ZipStore, LogStore
  (rotating), Settings.
- `termux/` — TermuxBridge (RUN_COMMAND intent + result receiver, proven in
  llm-test), BuildScripts (git/zip/custom jobs, phone memory caps, logs and
  APK collection into Downloads/ApkManager).
- `provider/` — own ContentProvider for log-export share URIs (no AndroidX FileProvider).
- `ui/` — MainActivity + tab screens: Library, F-Droid, GitHub, Build, Zips, Logs.

## Versioning
Semver tags `vX.Y.Z` on GitHub releases of jon44ai-svg/edroid; versionCode
increments by 1 per release. App self-updates from those releases. Library
keeps every APK version per package with signer + sha256 recorded.
R30: eDroid Logger (logging/) releases as `logger-vX.Y.Z` /
`edroid-logger.apk` from the same repo on its own cadence, plus a
hot-updatable `logging/config.json` fetched in seconds. Each app's
self-update filters by tag prefix + exact asset name.

## Build / test
`./build.sh` (JDK17 + Android SDK build-tools 34 + platform 34) -> build/edroid.apk
`./test.sh` — JVM tests incl. parsing the real F-Droid index.
`./build-on-phone.sh` — rebuild inside Termux with Jon's installed toolchain.
