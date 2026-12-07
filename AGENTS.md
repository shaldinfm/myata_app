# AGENTS.md — hard rules for AI agents in myata_app

These rules are absolute. "Explicit GO" means the repository owner explicitly approves the specific action in the current conversation. When in doubt — there is no GO.

## Hard GO rules — never do without explicit GO

1. **No deploy.** No publishing, uploading, or releasing anything anywhere.
2. **No store actions.** No Google Play or RuStore operations of any kind (uploads, listings, tracks, rollouts).
3. **No signing / key / keystore actions.** No creating, editing, copying, printing, or referencing-by-value of keystores, `keystore.properties`, passwords, aliases, or certificates. No `assembleRelease` / `bundleRelease`.
4. **No environment / Firebase / repo-visibility changes.** No edits to Firebase config or console, `google-services.json`, CI secrets, environment variables, or repository public/private settings.
5. **No release builds.** Debug builds (`assembleDebug`) only, and only when the task requires verification.
6. **No database or migration actions**, if any appear in the project in the future.
7. **No branch or history rewrite.** No force-push, rebase of shared branches, `filter-repo`/BFG, branch deletion, or tag manipulation. Git history cleanup is part of issue #2 and is owner-driven.
8. **No cleanup deletion.** Old artifacts (`app/release/`), backup folders (`app/src_backup_best_version/`), archive copies D/A/B — nothing gets deleted, moved, or renamed without explicit GO.

## Working discipline

- **Plan-only / review-only / docs-only by default.** Produce plans, reviews, and documentation. Touch app code only when the owner explicitly asks for a code change, and keep it minimal and scoped.
- **Draft PR by default.** Every change lands via a pull request, opened as draft.
- **Completing a PR.** An agent may mark a PR ready and merge it once the task has passed the required review and validation gates **and** the owner has authorized completion of that slice. Before merging, confirm all four: the reviewed HEAD is unchanged, CI is green, the PR is mergeable and `CLEAN`, and the diff holds no unexpected files or scope expansion. Merge with the repository's normal squash convention unless told otherwise, and **never enable auto-merge** unless it was explicitly requested. After merging: fast-forward local `main` only, verify the merged tree is identical to the reviewed PR head's tree, then delete the remote and local feature branches. If validation fails, the HEAD moves, a conflict appears or the scope changes — stop and report instead of merging.
- **Never print secrets.** No keystore names, aliases, passwords, tokens, API keys, or `google-services.json` contents — not in output, commits, PR bodies, logs, or docs. If a secret is encountered, reference it only by role ("the release keystore password"), never by value.
- **Source of truth is GitHub `main` only** ([docs/SOURCE_OF_TRUTH.md](docs/SOURCE_OF_TRUTH.md)). Local folders D/A/B are read-only archives — never edit them or import from them without GO.
- **Blocker rule: stop and report.** On any unexpected state (dirty tree, diverged branches, missing access, ambiguous instruction, suspected secret exposure) — stop immediately, describe what was found, and wait for the owner. Do not work around it.
- **No extra scope.** Do not create issues, labels, workflows, or refactors that were not asked for.

## Local Android Development Environment

The owner's Windows machine, verified 2026-12-07 (PR #129). It is for local verification only; CI uses its own runner.

**Toolchain (use as is, read-only):**
- **Android SDK for Gradle:** `C:\Program Files\Unity\Hub\Editor\6000.3.25f1\Editor\Data\PlaybackEngines\AndroidPlayer\SDK`.
  - It has platforms `android-34`, `android-35`, `android-36` and `android-37.0`, build-tools `36.0.0`, `platform-tools`, `cmdline-tools` and `cmake`.
  - Unity Hub owns it, so never install, update or remove anything in it.
- **JDK 17:** `C:\Program Files\Unity\Hub\Editor\6000.3.25f1\Editor\Data\PlaybackEngines\AndroidPlayer\OpenJDK` (Temurin 17.0.18).
  - The system `JAVA_HOME` points to another project's JDK 21. Do not build with it, and do not change it.

**Environment variables, set per process only.** Set them in the PowerShell session that runs Gradle:

```powershell
$u = 'C:\Program Files\Unity\Hub\Editor\6000.3.25f1\Editor\Data\PlaybackEngines\AndroidPlayer'
$env:ANDROID_HOME = "$u\SDK"; $env:ANDROID_SDK_ROOT = "$u\SDK"; $env:JAVA_HOME = "$u\OpenJDK"
```

They end with that shell, so hard rule 4 still holds. Never make them global: no `setx`, System Properties, registry or `PATH` edits.

**build-tools 36.0.0.** AGP expects build-tools 35.0.0, which is not installed. Override it with a Gradle init script:
- keep the script outside the repo, in the session scratchpad or a task folder on `D:`;
- pass it with `-I`, for example `.\gradlew -I <path>\bt36.init.gradle testDebugUnitTest lintDebug assembleDebug`;
- never commit the script, and never commit a `buildToolsVersion` change to `build.gradle`.

```groovy
allprojects {
    pluginManager.withPlugin('com.android.application') {
        extensions.getByName('android').buildToolsVersion = '36.0.0'
    }
}
```

**`local.properties`** is untracked.
- Its `sdk.dir` (`D:\Program Files\Android\Sdk`) points to a folder that no longer exists.
- Gradle then uses `ANDROID_HOME` and prints a harmless warning.
- Leave the file as it is: do not edit it, do not commit it.

**Emulators.**
- They have their own SDK in `D:\MyataAndroidSdk`. The AVDs are in `D:\MyataAndroidSdk\avd`.
- `adb`: `D:\MyataAndroidSdk\platform-tools\adb.exe`.
- Start them from a separate shell with `ANDROID_SDK_ROOT=D:\MyataAndroidSdk` and `ANDROID_AVD_HOME=D:\MyataAndroidSdk\avd`. Do not reuse the Gradle shell: its `ANDROID_SDK_ROOT` points to the Unity SDK.
- Command: `D:\MyataAndroidSdk\emulator\emulator.exe -avd <name> -no-snapshot-save -no-boot-anim -gpu swiftshader_indirect`.

| AVD | Use |
|---|---|
| **`myata31` (API 31)** | For debug installs and instrumentation tests. The app is not installed on it. Uninstall your own packages (`dlinemedia.radioplayer.myata` and `dlinemedia.radioplayer.myata.test`) when you finish. |
| **`myata35` (API 35)** | Holds the owner's installed release 3.6.7 (versionCode 202616), signed with the release key, and its data. A debug APK cannot be installed over it (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Never uninstall it, clear its data, wipe the AVD or replace the app without explicit GO. |

**Instrumentation tests.**
- Run them through adb, not `connectedDebugAndroidTest`: `adb shell am instrument -w -r -e class <TestClass> dlinemedia.radioplayer.myata.test/com.example.musicplayerapp.MyataTestRunner`.
- `LastfmAuthFlowTest#the_Settings_row_says_each_state` fails on API 31, on `main` as well. It is a known harness issue, not a regression. Do not fix it unless asked.

**When memory is low**, never run Gradle and the emulator at the same time. Use this order:
1. Build and run the JVM checks: `assembleDebug`, `assembleDebugAndroidTest`, `testDebugUnitTest`, `lintDebug`.
2. Stop the Gradle and Kotlin daemons this session started, by their PIDs. `gradlew --stop` also stops daemons that other projects use with the same Gradle version.
3. Boot the emulator, install the APKs with `adb install`, and run the instrumentation tests.
4. Shut down the emulator you started.

**Never without explicit GO:**
- Download SDK components, system images, emulators or JDKs. If something seems missing, check the paths above first, then report.
- Change global system variables or `PATH`.
- Stop processes that belong to other projects: their Gradle daemons, `java`, emulators, Unity. Stop only what this session started.
