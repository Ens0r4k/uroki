# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

«Звонок» (until 1.9.0 «Уроки») — a student's school schedule + grades on a Vivo phone (Android 17, OriginOS), three home-screen widgets, and a companion app on a **Xiaomi Smart Band 10** reached through the third-party **Notify for Xiaomi** app. Data comes from the federal «Моя школа» diary (via Госуслуги) or is typed in by hand. The user writes in Russian; answer in Russian. All UI strings are Russian.

- The app is shown as «Звонок»; package `com.school.urokiband`, class names (`UrokiApp`) and the repo's code keep the old name on purpose (changing the package breaks updates). The word «уроки» in texts like «Уроки закончились» is ordinary Russian, not the name.
- Public repo: https://github.com/nev33r/zvonok (MIT). README is written plainly in first person; the user disliked the earlier "AI-sounding" description.
- `phone-app/` — Android app, Kotlin, no AndroidX UI (plain `android.app.Activity`, views built in code + a few XML layouts). Package/applicationId `com.school.urokiband`.
- `band-app/` — Vela JS quick app (`.ux` + plain JS) for the band, built into a `.rpk`. Same package name `com.school.urokiband` — **must stay identical to the phone app**, Notify routes messages by it.
- `keys/` (not in git) — signing keys + README with passwords. `ready/` (not in git) — finished `Zvonok-phone-X.Y.Z.apk` / `Zvonok-band-X.Y.Z.rpk` + `previews/` screenshots handed to the user.

## Toolchain & commands (Windows)

The system Java (27) is too new for Gradle/AGP — always use the bundled JDK 21. Android SDK lives in `C:\Users\Administrator\AndroidTools\sdk` (`phone-app/local.properties`).

```bash
# phone app (from phone-app/)
export JAVA_HOME=/c/Users/Administrator/AndroidTools/jdk21
./gradlew testDebugUnitTest                              # all JVM/Robolectric tests
./gradlew testDebugUnitTest --tests '*WidgetModelTest*'  # one test class
./gradlew assembleRelease                                # signed APK -> app/build/outputs/apk/release/app-release.apk
# test results: app/build/test-results/testDebugUnitTest/*.xml (grep <failure> for stack traces)

# band app (from band-app/)
npm test          # node --test test/  (pure logic in src/common/school.js)
npm run build     # aiot build --enable-jsc -> dist/com.school.urokiband.debug.<ver>.rpk
```

- Only the **debug** `.rpk` (with `--enable-jsc`) can be sideloaded; never use `aiot release`.
- `ScreenshotTest` (Robolectric NATIVE graphics) renders the real activity and widgets to `phone-app/app/build/screens/*.png` — use it to check visual changes; it seeds demo data around the current time.
- Band UI preview: `.claude/launch.json` config `band-preview` serves `band-app/` on :8765; open `/preview/` for 4 day-states at 212×520. **The preview duplicates the `index.ux` template by hand** (CSS is pulled from the `.ux` at runtime) — when the template changes, update `preview/index.html` too.
- Release ritual: bump `versionName`/`versionCode` in `phone-app/app/build.gradle.kts` **and** `band-app/src/manifest.json` + `package.json` to the same version (user wants them equal; versionCode = e.g. 150 for 1.5.0), build both, copy to `ready/` under the names above, commit.
- Signing: `phone-app/keystore.properties` (gitignored) points at `keys/uroki-signing.keystore` — it is the original debug key every installed build used; changing it forces the user to reinstall and lose data. Band signing pem comes from `node_modules/@aiot-toolkit/aiotpack/...` (copy in `keys/`).
- Long inline Python heredocs in the Bash tool sometimes fail to parse; write patch scripts to the scratchpad and run them.
- Nothing can be verified on the real phone/band from here; the user installs from `ready/` and reports back (crash reports and the «Моя школа» diagnostic report are built in for that).

## Design rules (1.7.0, «дневник мелом»)

The user explicitly rejects the "made by AI" look (a list of 30 signs: gradients, glow/blurred blobs, rainbow colours, shadows, card grids/bento, rounded pills everywhere, glass, neon, violet on black, pastel, emoji and ✓/→/›/✦ glyphs, checkmark lists, em dashes «—» in UI text, Inter/Geist fonts, a coloured side stripe, dot grids). Keep to the current language on phone, widgets and band:
- slate background (`bg` #121311; band pure black), chalk text, **one** accent = yellow chalk `accent` #E3C55F for "now" only;
- ruled hairlines (`rule`) instead of cards/boxes; square corners, no gradients/shadows; selected tab/chip = 2dp accent underline;
- headings and subject names in `serif` (`SERIF_BOLD`), numbers in `sans-serif-condensed`, body Roboto; labels in normal case, not spaced caps;
- marks: 5 and 4 in chalk (4 a bit dimmer), only 3 (ochre `grade3`) and 2 (red pen `grade2`) are coloured;
- done homework is crossed out (strikethrough), never ticked; «контрольная» is underlined red text;
- no em dashes in user-visible strings (use a comma, colon or a new sentence).
- **widgets (1.8.1) have their own palette** `w_*` in `colors.xml`: same slate, beige text `w_text` #ECDDC4 instead of chalk, burgundy `w_accent` #B8404F only for "Сейчас" and the lesson progress line (lesson name and countdown stay beige; burgundy titles looked too red next to a 2 / КР). Widget code uses `widgetGradeColorRes`, the app keeps `gradeColorRes`. The user tried a beige-paper widget and rejected it: keep widgets dark.

## Architecture (phone-app)

**One data model, two platforms.** `SchoolData` (`Data.kt`) serialises to a compact JSON that is both the on-disk store (`school.json`) and the payload sent to the band, parsed again in `band-app/src/common/school.js`. Keys: `d` weekly template (1=Mon), `dd`+`dr` real lessons by ISO date within a range, `g` grades, `h` homework `[subject,text,due,flags?]` (flags `d` done / `o` own), `ab` absences, `k` tests `[subject,date]`, `bl` bells `{n,s,sd}`, `q` terms `[from,to]`, `gl` goals; band payload only: `a` per-subject averages over *all* grades, `s` last diary sync ms.  `Bells.apply` (in `lessonsForAll`) rewrites lesson times: lesson N gets bell N, offset by bell periods that ended before the day's first lesson; mirrored as `applyBells` in school.js. `forBand()` resolves tests (diary + homework text via `looksLikeTest`) into `k`. Lessons are arrays `[subject, room, start, end, note?]`; `note` is `""`, `"отменён"`, or `"вместо: …"`. `lessonsFor(date)` (dated day if inside `dr`, else template; cancelled excluded) is what every countdown/widget/alarm must use — `lessonsOn(dow)` is only the editable template. `forBand()` trims to ~8 days before sending. Any format change has to be made in both `Data.kt` and `school.js`.

**Pure logic is mirrored.** `Status.kt` (`computeStatus`, `hero`, `widgetModel`, `levelOf`, `fivesNeeded`) and `school.js` `buildView` compute the same states (in lesson / break / before school / after school / no data). Grade rule: **5 from 4.51, 4 from 3.51, 3 from 2.51** (`levelOf`) — use it for any average colouring, never `Math.round`.

**Two processes.** Notify's `xms-wearable-lib` AAR (`app/libs`, Notify's build — the stock Xiaomi lib does not work with Notify) can throw inside its own `ServiceConnection` on the main thread, uncatchably. So everything that touches it runs in the `:band` process: `BandService` (optionally a foreground "connected device" service to keep the link alive), `BandSync`, and `SyncJob`. That process installs `installQuietCrashHandler`. Consequences:
- Cross-process state is in small files in `filesDir` (`settings.json` via `Settings`, `band_status.txt`, `ms_status.txt`, `ms_session.txt`, `new_grades.json`), not SharedPreferences or memory. In `:band` call `Repo.load(ctx, fresh = true)`; the main process calls `Repo.invalidate()` in `onResume`.
- Never touch WebView/`CookieManager` in `:band` (WebView data-dir conflict). Login cookies are captured in `LoginActivity` (main process) and written to `ms_session.txt`.
- `Repo.save` fans out: widgets update, after-lesson alarms re-arm, `BandService.request` pushes to the band.

**Phone ↔ band protocol** (`BandSync` ↔ `index.ux`): phone → band: the data JSON, or `{"t":"status","text"}`; band → phone: `{"t":"sync"}` (on open), `{"t":"ack"}` (data received → «данные на часах»), `{"t":"refresh"}` (re-download the diary, then send). The band only receives while its app is open; interactive sends call `launchWearApp` first. Notifications on the band go through `NotifyApi.sendNotify` (new grades from `GradeInbox`, bell alerts), falling back to a phone notification.

**«Моя школа»** (`MySchool.kt`): federal Госуслуги API as documented by OpenSchool-Bridge — `GET /api/myschool/v2/auth/student?role=student`, `POST /api/myschool/v1/datamart` with `[{interval_id, obj_type, student_id}]`; `interval_id` is `"{isoWeek}{year}"` without zero-padding; obj_types `student_lessons`, `student_marks`, `student_homeworks_materials`. Redirect/401/403/HTML ⇒ `AuthException` (re-login). `parseDatamart` is deliberately tolerant (several date formats and field names) and builds a privacy-safe `SchoolReport` (no names/comments) that the user copies from the app for diagnosis. Marks are de-duplicated on id+subject+date+value (two different marks can share an id). When the diary says the session is over, `SchoolSync` (in `:band`) first starts `ReloginJob` (main process): `SilentLogin` opens the diary in a hidden WebView, whose ESIA cookies usually still log it in without input, and syncs again; only after that one quiet attempt per expiry (`ReloginState`) does the "log in again" notice go out. `SessionLog` (`ms_sessions.txt`) records logins/expiries and adds "прожил N ч" lines to the copied report. Since 1.8.3 `SessionClock` renews the login *before* it runs out: end time from JWT cookies (`exp`, tokens living <45 min ignored), else from past lifetimes in `SessionLog`, else every 3 h; an inexact alarm (`SessionRefreshReceiver`) ~15 min earlier starts `ReloginJob` with `proactive` (logged as `refresh`/`refresh-failed`, never in a loop: 30 min after a renewal, 2 h after a failure). Re-armed after every successful sync, login and boot; the report shows token names with end times, never values. `SchoolSync` keeps old parts when the diary returns them empty (holidays); `GradeInbox` announces only marks that are new since the previous sync and stays silent on the very first one.

**Scheduling.** `WidgetUpdater` sets an exact alarm for the next status change (plus a 5-min inexact tick during lessons). `AfterLesson` is the planner: one alarm for the next of `SYNC` (end+1/+5), `BREAK`, `PREBELL` (end−2), `SILENT_ON/OFF` (vibrate mode via `Silence`, only undoes its own change), `EVENING` (day before a school day, `Settings.eveningAt`), `WEEKLY` (Sunday 18:00). On fire, `due(last, now)` handles everything since `planner_last.txt`; notification kinds go to `SyncJob.runNow(kind)` → texts from `Extras.kt` (`breakText`, `preBellText`, `eveningReminder`, `weeklySummary`) → `BandSync.notifyWatch` (phone fallback for evening/weekly). `SyncJob` also runs periodically every 2 h. Boot/time-change broadcasts (`LessonWidget.onReceive`) re-arm widgets, alarms and the link service. Jobs with a network constraint need `ACCESS_NETWORK_STATE` (Android 17 crashes without it).

**Notices.** Besides `GradeInbox`, `Notices` (file inbox) carries schedule changes (`scheduleChanges` old vs new diary, today/tomorrow), the "log in again" alert (once per expiry, `SchoolStatus.authNoticeDue`) and "За контрольную: N". `BandSync.announce` sends them all; `announceOnPhone` is the fallback.

**1.6.0 UI** lives mostly in `MainExtras.kt` (extension functions on `MainActivity`, whose helpers are `internal`): ДЗ tab, dictated homework (`parseSpoken`, `RecognizerIntent`), subject sheet (`TrendView`, what-if, goals via `goalState`/`lessonsLeft`, notes = `Notes` photos/text in `filesDir/notes`), bells/terms editors, `Reliability` checks (battery, vivo autostart), `Backup` export/import via SAF. Activity results for these go through `pending` + `REQ_OTHER`. Pure logic for all of it is in `Extras.kt` (unit-tested in `V16Test`).

**Widgets** are RemoteViews: `LessonWidget` (4×2/4×3, 1.8.0 "лёгкий": one column, date + `nextLine` header, focus lesson + light `Chronometer` countdown hidden after school, one thin progress line, timetable rows time/subject/room via `upcomingRows`, then a hairline and `marksText` + `widgetHomeworkLine`), `LessonWidgetSmall` (2×2; stretched to `SMALL_TALL_DP`+ it shows the same rows, marks and homework, row count from the measured height), both built from `widgetModel()`, and `HomeworkWidget` (task list; a row tap broadcasts `TICK_HW` and toggles done). The user found the two-column, bold, segmented look "перегруженно": keep widgets light (no bold big blocks, few type sizes). Since 1.8.2 every widget is sent as a size map (`sized`, Android 12+: one RemoteViews per height in `BIG_HEIGHTS`/`SMALL_HEIGHTS`, the launcher picks the one for the real size) because vivo reports a larger max height than it shows, which clipped the countdown; `bigLayout(h)` drops rows, then the header, then the bottom line by measured dp costs (tested in `WidgetLayoutTest`); after a layout change re-measure on `ScreenshotTest` renders. The big widget's date line shows `freshness()` (stale diary / login expired). Tapping the big widget opens `OpenGeminiActivity` (phone camera → share the photo to Gemini, a copy goes to the current lesson's notes; the hidden Gemini Live camera shortcut is server-gated and doesn't work for this user), the header opens the app. Background drawable comes from `Settings.widgetBg`.

**Crash visibility.** `UrokiApp` saves uncaught crashes via `CrashLog`; `MainActivity.onCreate` shows a pending report first, and `onResume` steps run inside `safely {}` so a failure shows its stack trace instead of killing the app. Keep new startup work inside `safely`.

## Architecture (band-app)

Single page `src/pages/index/index.ux` with four screens (Сейчас / Завтра / ДЗ / Оценки) switched by tapping the header or the bottom button — a sideways swipe is the system "back" on the band, so no swiper. Tapping a task on ДЗ calls `toggleHomework` and sends `{"t":"hw",s,d,x,v}` to the phone (`BandSync.tickFromBand`). All logic in `src/common/school.js` (unit-tested with Node). Screen 212×520 (`designWidth: 212`, px are design px). Vela CSS quirks: `div` defaults to `flex-direction: row`; use `lines`/`text-overflow` for clamping; keep text ≥15px (sized for the wrist). The page redraws once per minute aligned to the clock, stops its timer in `onHide`, and only reassigns list arrays when their JSON signature changes. Data is persisted with `@system.storage` under key `school`. A small diagnostics line (`dbg`) is shown only while no data has arrived.
