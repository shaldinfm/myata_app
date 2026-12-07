# PROJECT_STATUS.md — MyataRadio

Last updated: 2026-09-11.

## Current canonical state

- **GitHub `main` (https://github.com/shaldinfm/myata_app) is the single source of truth** — see [SOURCE_OF_TRUTH.md](SOURCE_OF_TRUTH.md).
- `main` builds **versionName 3.6.6 / versionCode 202612**.
- **API 36**: `compileSdk 36`, `targetSdk 36`, `minSdk 24`.
- **Networking is secure**: full TLS validation with per-domain bundled trust anchors (`SecureNetModule`, `network_security_config.xml`). The old trust-all `UnsafeNetModule` is gone. Cleartext remains permitted for the audio stream host only, as a TV/legacy fallback that is now TV-only, TLS-triggered and episode-scoped.
- **Play App Signing is resolved and documented** — see [PLAY_APP_SIGNING_CHECK.md](PLAY_APP_SIGNING_CHECK.md). Release signing comes from a local untracked `keystore.properties` ([RELEASE_SIGNING.md](RELEASE_SIGNING.md)), and the build refuses to produce an unsigned release artifact.
- **Last.fm runs without Last.fm Pro**: only `auth.getToken`, `auth.getSession`, `track.updateNowPlaying` and `track.scrobble` are called, all free after the 1 December 2026 API change; the Pro-only lifetime count (`user.getInfo`) is gone — see [LASTFM-FREE-API.md](LASTFM-FREE-API.md).
- Local folders D / A / B are **read-only archives**, not development sources.
- All new work: branch off `main` → draft PR → owner merges. Agents follow [../CLAUDE.md](../CLAUDE.md) and [../AGENTS.md](../AGENTS.md).

## Google Play

**Version 3.6.6 / 202612 is handled outside this repository workflow.** Do not modify, build or upload a release from repository tasks. No release AAB is produced by agent work.

## Closed work

- **Issue #1 — source of truth.** Resolved; GitHub `main` declared canonical.
- **Issue #2 — key rotation / repo privacy / history.** Closed.
- **Issue #9 — endless splash screen.** Splash now waits a bounded time, retries with backoff, and shows an offline/error state with Retry.
- **Issue #10 — release signing guard.** The guard fails when the task graph is ready, before any task runs, so no unsigned `.aab` reaches disk.
- **Issue #13 — headphones disconnect.** Playback pauses when the audio output disappears instead of continuing on the phone speaker.
- **Issue #14 — Play sometimes did nothing.** Silent failure paths in the UI → service start sequence removed: stream ids come from an allow-list, invalid/missing keys fall back instead of leaving an empty player, a Play arriving before the MediaController is ready is queued and run once, and service-start failures are recorded.
- **Issue #16 — cleartext downgrade.** A stream error can no longer latch the app into plain HTTP for the session.

## Open work

- **Issue #15 — playback can stop by itself during continuous listening. OPEN.** Recovery was substantially improved (bounded, network-aware reconnect; `STATE_ENDED` on a live stream now treated as a disconnect), but **the root cause of the user reports is not proven**. Closing it needs a `MyataPlayback` log from a real affected device showing the stop with its cause and then automatic recovery.
- **Playback diagnostics are in `main`**: every playback decision is logged under one tag — `adb logcat | grep MyataPlayback`. This is what #15 will be diagnosed with.
- **Phase 2 / 3.6.6 — in progress.** Design source lives in `tools/figma-export/` (approved dark screens, light/dark semantic tokens, plugin sources, rendered previews). The line that used to stand here — "no Phase 2 code exists yet ... no `values-night/` and no `dimens.xml`" — has been false since the token migration: `values/` and `values-night/` now carry the paired semantic roles, `dimens.xml` and `typography.xml` exist, and phases A-F plus G-A2..G-A8 and G1 have landed. The app is still Material Components (M2) and XML Views, which has not changed and is not planned to.
- **`liked_at` positional memory is asymmetric across devices. UNRESOLVED product/ordering decision — no code change proposed.**
  Recorded during G-A7 live validation and deliberately left alone by the follow-up
  PR: nothing about Room, the schema or sync behaviour was touched for it.
  A local neutralisation keeps the row's `liked_at`
  (`ReactionDao`'s NEUTRAL update sets `reaction` and `updated_at` only), which is
  what lets a track that is liked again return to where it sat rather than jumping
  to the top — the same positional memory a DISLIKE keeps on purpose. The server
  side of a NEUTRAL does not keep it, so a **cross-device** NEUTRAL pulled back
  restores `liked_at` as NULL and the position is gone.
  The result is that the same action produces different Collection ordering
  depending on whether the other device saw it, which is a question about what a
  Collection's order *means* rather than a defect with an obvious fix. Both
  behaviours are defensible; picking one is an owner call, and implementing it
  changes either the local write or the server contract.
  **Needs a decision before it needs code.**
- **Repository hygiene, needs owner decision**: `app/release/` and `app/src_backup_best_version/` are still tracked; no release runbook. (The "no CI" half of this line was stale and is removed: `.github/workflows/android-ci.yml` runs `testDebugUnitTest`, `lintDebug` and `assembleDebug` on every pull request.)
- **Typography audit — RecyclerView rows never receive the typography contract. FUTURE, not fixed.**
  `MyataTypography.Factory` is installed on the Activity's inflater in
  `MainActivity.onCreate`. Adapters inflate their rows with
  `LayoutInflater.from(parent.context)`, which is a **different** inflater object
  and carries no factory, so those rows get neither the token's line height nor
  `includeFontPadding=false` — the two halves the factory exists to add, since
  `android:lineHeight` is unreadable below API 28 and `includeFontPadding` is not a
  text-appearance attribute at all.
  Measured on device while fixing the PLAYER History row (PR #54): its title had
  `includeFontPadding=true` and `lineSpacingExtra=0`, and its height came from
  `minHeight` dimens alone, with the font's overshoot adding 2px to the title and
  3px to the artist. PR #54 set both explicitly in `PlayerHistoryAdapter`'s
  ViewHolder for that one row and deliberately did **not** widen.
  Still on the old path: `FavoritesAdapter`, `HistoryAdapter`, `PlaylistAdapter`.
  Fixing them by routing the inflater through the factory would apply the shared
  tokens' Figma leading, which changes row heights on COLLECTION, the History
  bottom sheet and the HOME playlist row — so this is a measure-then-decide audit
  per surface, not a one-line change, and it needs owner approval before any of
  those surfaces move.
- **Startup performance — deferring the MediaController connection. FUTURE, deliberately not done.**
  `StreamsViewModel.init` calls `setupMediaController()`, which binds to the
  in-process `MediaPlayerService`; that binding creates the service, and its
  `onCreate` builds the whole ExoPlayer stack — `DefaultLoadControl`,
  `AudioAttributes`, the OkHttp data source, `ExoPlayer.Builder`, session and
  notification provider — synchronously on the main thread, between
  `activityResume` and the first drawn frame. Traced at **447ms** on a debug APK
  with no dexopt and **105ms** with dex verified at install
  ([`tools/qa/splash/`](../tools/qa/splash/)).
  It is the only app-controlled main-thread blocker before first frame, and it was
  **not** changed in PR #53 by owner decision: it is 3-12% of a launch whose cost
  is dominated by debug/emulator class loading, and it touches the playback and
  session-restoration ordering that CLAUDE.md flags as fragile. Any attempt needs
  its own plan and a re-run of the launch-with-surviving-playback checks.
- **Cold-start timing must be re-measured on a release build before any startup work. RC/release gate.**
  Every number recorded so far is from a `debuggable` debug APK on a software-GL
  emulator, and that is not a startup measurement. Two findings make it
  unusable as a baseline: `adb install -r` leaves the app at
  `[status=run-from-apk]` with no dexopt, which alone cost **~1.7s of a ~3.9s
  launch** (median 3939ms un-dexopted vs 2222ms verified, 7 and 6 cold launches);
  and ART refuses to AOT-compile a debuggable app at all — a forced
  `compile -m speed` stopped at `verify`. A release build additionally gets R8
  shrinking, which cuts the class graph that dominates `bindApplication`.
  **Decide whether startup optimisation is required only after measuring a
  release / non-debuggable build on a real device.** Owner action: agents cannot
  run `assembleRelease`.

## G1 — settings shell and appearance (landed)

Two pushed destinations, `settings` and `settings_appearance`.

**Settings is reached from the one 40x40 person control the frozen header draws**,
on HOME, ABOUT US and the empty COLLECTION alike, and the profile is one level
down, through Settings' own `Row / Профиль`, which is where the frozen `settings`
frame puts it. That is the owner's G4a decision. G1b's second control, a gear
beside the person, is gone: the `.fig` draws no gear anywhere, and the file has no
prototype links, so the person's destination is owner-decided rather than read
from the design.

G1 briefly retargeted the profile control itself, and G1a briefly put `Настройки`
on the PLAYER and COLLECTION overflows. Both were withdrawn; those menus are for
their own screens' actions.

Settings renders **only** the sections whose features exist — Аккаунт and Внешний
вид at G1, Воспроизведение with the sleep timer at G2, Прочее with
report-a-problem at G3. Stream quality, Last.fm and the about-app row arrive with
their own slices rather than as inert rows.

The appearance is Системная / Светлая / Тёмная, stored in `ThemeStore`
(`myata_appearance`), applied through **`MainActivity`'s own delegate**
(`localNightMode`). `AppCompatDelegate.setDefaultNightMode` is never called: it is
process-wide and would reach `TvMainActivity`. An absent key means Системная, so
existing installs need no migration.

Two limitations are accepted and documented rather than solved: Системная
resolves to Light on API 24-28, and the platform starting window follows the
system rather than the choice. Full record:
[SETTINGS-APPEARANCE-3.6.6.md](SETTINGS-APPEARANCE-3.6.6.md).

## Phase 2 / 3.6.6 scope (agreed)

New design, Light / Dark / System, new screens, auth / profile / settings, cloud favorites, Supabase. The playback fixes already in `main` ship as part of the same 3.6.6 release. Each step needs explicit owner approval.

This heading used to end "not started", which stopped being true some time ago and is now contradicted two sections above: A-F, G-A2..G-A8, G1, G2 (Sleep Timer), G3 (Report a problem) and G4a (mobile Figma fidelity) have landed, and G4b (Найти трек / История эфира) is in review. What remains of the list is Last.fm, stream quality, the avatar picker (G5, blocked on artwork) and Android Auto.

**G4a · Figma fidelity (mobile)** measured the shipped screens against the decoded
`Дизайн Приложения ФИНАЛ.fig` in rendered pixels and corrected them: the single person
control now opens Settings; the Mini Player hides on every pushed destination
(the screen key is derived from the NavController, `NavScreen`); drawn shadows
for the stream banners and PLAYER artwork (`SoftShadowFrame`), none on playlist
cards; the streaming, theme and menu glyphs decoded from the file; the Collection
overflow as the frozen menu card; history leading fixed (a `setLineHeight` no-op
that had never run); three-dot loading faces instead of spinners that froze into a
refresh glyph with animations off, and HOME playlist skeletons. Owner overrides of
the frozen file: a compact overflow row (10 / 10 padding, icon at 16, label at
56), and the Settings → Тема split disc. Найти трек / История эфира on the PLAYER
remain G4b.

**G4b · Найти трек / История эфира** completes `Menu / Плеер` with its frozen four
rows under G4a's compact geometry. Найти трек opens one shared find-track sheet
(the Collection sheet's rows, without its divider and delete row) for the current
track; История эфира pushes a full-screen history with the file's loading /
content / empty / error frames, whose rows open the same sheet. One history
backend still - `HistoryRepository` now reports a failure instead of an empty list,
so empty and error can differ. Full record:
[FIND-TRACK-HISTORY-3.6.6.md](FIND-TRACK-HISTORY-3.6.6.md).

**G3 · Сообщить о проблеме** ships the five frozen report frames behind both frozen
entry points, and restores the Player overflow to its frozen 260×160 geometry — the
padding debt G2 recorded is discharged. It is **gated on an endpoint that does not
exist yet**: `report.properties` → `BuildConfig.REPORT_ENDPOINT`, and a build
without it draws neither entry point. Not mergeable until the endpoint is deployed
and live-validated in **both** directions - a real send arriving, and a deliberately
broken one producing the error state rather than a false "Спасибо!". Full record:
[REPORT-PROBLEM-3.6.6.md](REPORT-PROBLEM-3.6.6.md); endpoint proposal:
[tools/report-endpoint/](../tools/report-endpoint/).

It is also the intended way to collect evidence for **issue #15**: `LastPlaybackError`
keeps the most recent Media3 error code in memory so the diagnostics card can carry
it off the device, which is the thing that has been missing.
