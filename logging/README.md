# eDroid Logger — separated logging layer (R30)

The logging / bug-report layer, split out of the eDroid app manager so
it updates much more frequently than the manager, and bug reports
submit in seconds, not minutes. Jon is the main user and developer;
reports go to his agent (Quill).

## Two update speeds

1. **Config (seconds, no reinstall)** — `logging/config.json` in this
   repo: app presets, composer prompts, severities, capture defaults
   (screenshot delay/quality, recording fps/bitrate/max duration),
   bundle contents/cap, redaction rules. Logger fetches it on launch
   and on tap (GitHub API, raw), validates + clamps it
   (`LoggingConfig.parse`), caches it, and falls back to bundled
   defaults on any failure. Quill pushes a config change → Jon opens
   Logger (or taps *Update logging config*) → active. Schema
   `edroid.logging-config/1`, integer `version` bump per change.
2. **APK (rare)** — capture code changes ship as `logger-vX.Y.Z`
   GitHub releases of `jon44ai-svg/edroid` with asset
   `edroid-logger.apk`. Logger self-updates from those tags only;
   eDroid manager self-updates from `vX.Y.Z` tags only. Independent
   cadences, same repo, same signing key (required, see below).

## Seconds-fast submission

- **Capture from any app**: Quick Settings tiles (*Bug screenshot* /
  *Bug record* — add them once from the QS edit screen), launcher
  long-press shortcuts, sharing a screenshot/recording to Logger, or
  the buttons in Logger / eDroid's Logs tab. One system consent tap
  (MediaProjection — Android requires it per session), capture lands
  in a draft, composer opens with media attached.
- **Record toggle**: tap *Bug record* again, the notification
  *Stop & report*, or Logger's stop button. Auto-stop at config max.
- **Send**: one tap *Send bundle to agent*. Fresh eDroid logs are
  pulled at that moment, everything is zipped, a copy is saved to
  `Downloads/ApkManager/bug-reports/`, and the share sheet opens.
  Title/notes are optional — media + logs are the report.

## Bundle format (`edroid.bug/1`)

One zip `bug-report-<id>-<slug>.zip`:

- `manifest.json` — schema, reporter, app, severity, device, logger +
  config versions, log counts, per-file size + sha256.
- `report.md` — human/agent-readable report (redacted).
- `media/NNN-<file>` — screenshots (JPEG), recordings (MP4, H.264, no
  mic), attachments, verbatim.
- `logs/edroid-logs.jsonl` — schema `edroid.log/1`, pulled fresh from
  eDroid at send time. Absent only if eDroid is missing/too old, with
  the reason in the manifest; the bundle still sends.

Text entries are redacted with the config rules (GitHub tokens,
Bearer, secret assignments by default). Media is never altered.

## Permissions — capture lives here, not in the manager

eDroid manager stays at exactly 3 permissions. Logger carries only
what capture needs: `INTERNET` (config + self-update),
`REQUEST_INSTALL_PACKAGES` (self-update), `FOREGROUND_SERVICE` +
`FOREGROUND_SERVICE_MEDIA_PROJECTION` (capture), `POST_NOTIFICATIONS`
(recording stop control), and `com.jon.edroid.permission.READ_LOGS`
(signature-level, defined by eDroid — granted only because both apps
share Jon's signing key; no other app can read eDroid's logs).
No storage, no microphone, no accessibility, no overlay.

## Layout (SOLID)

- `src/com/jon/edroid/logging/` — pure-Java core, JVM-tested:
  `LoggingConfig` (parse/clamp/redact), `BugReport` (model, markdown,
  slug, sha256), `BundleBuilder` (zip aggregation + manifest).
- `src/com/jon/edroid/logger/` — Android app: `MainActivity`
  (drafts + composer + one-tap send), `CaptureActivity` (translucent
  consent trampoline), `CaptureService` (MediaProjection screenshot /
  recording foreground service), QS tiles, `ReportStore`,
  `LogFetcher` (signature-provider log pull), `Net` (config hot
  update + `logger-v*` self-update), `BundleProvider`.
- `config.json` — the hot-updatable layer. `tests/` + `test.sh` —
  core tests. `build.sh` — no-Gradle APK build, same keystore as
  eDroid (`../build/debug.keystore`; the build refuses any other key).

Package `com.jon.edroid.logger`, minSdk 29, targetSdk 34, pure Java,
zero dependencies.
