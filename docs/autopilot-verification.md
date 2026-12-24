# Autopilot verification

## December 21 update

The [lint follow-up](#december-21-fixes) resolved all 144 errors. The x64 debug report now contains 0 errors, 128 warnings and 5 hints. All 209 JVM tests passed.

The [v1.16.3 release](https://github.com/visiuun/ark-browser/releases/tag/v1.16.3) contains one commit after v1.16.2, 4877faf69a3d6b7a59556195d7c5e1cf817b4bbf. Both runtime scripts match the upstream Git blobs. The fork keeps its own Gecko helper ID and app version 2.0.4 (38). The helper advances from 1.22 to 1.23 to ensure existing installations pick up the new script registration.

The transient card identifies the assistant as Ark AI. Provider selection and disclosures still show the actual service. The card reserves the first row for progress. Counters wrap as separate items and never split individual digits onto different lines. Drag down from the top to cancel the run and dismiss the card. Scrollable results get the first opportunity to consume a drag. A short pull returns to rest. A dismiss accessibility action is available.

~~~powershell
git diff --stat v1.16.2 v1.16.3
git ls-tree v1.16.3 app/src/main/assets/ark/rest.js app/src/main/assets/ark/restyle-page.js
git hash-object app/src/main/assets/ark/rest.js app/src/main/assets/ark/restyle-page.js
node --check app/src/main/assets/ark/rest.js
node --check app/src/main/assets/ark/restyle-page.js
node tools/bench/ark-background-video.cjs
.\gradlew.bat :app:assembleX64DebugAndroidTest --offline --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx3300m -Dfile.encoding=UTF-8" "-Pkotlin.compiler.execution.strategy=in-process" --console=plain
adb -s emulator-5554 install --no-streaming -r -t app/build/outputs/apk/x64/debug/app-x64-debug.apk
adb -s emulator-5554 install --no-streaming -r -t app/build/outputs/apk/androidTest/x64/debug/app-x64-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -r -e class 'dev.vis.ark.BrowserSmokeTest#agentDockShowsInlineCountAndSwipesAway' jm.ark.browser.test/androidx.test.runner.AndroidJUnitRunner
~~~

The new Android 17 test passed on a disposable 1080 × 2400 emulator at 420 dpi. It used a pending scripted request. The accessibility tree showed the requested Ark AI label and the 0/3 text in a 65 × 42 pixel rectangle. The screenshot confirmed a single line with the cross removed. A 22 dp drag kept the task running and a 115 dp drag dismissed the dock, cancelled the request and returned the runner to Idle. The first cold launch hit a system startup timeout. A text-only test search then missed the virtual Compose nodes, so the test now walks their accessibility descendants. Elapsed time for the passing test was 97.766 seconds including emulator startup work and teardown. It did not measure provider response time.

The JavaScript simulation checks that muted, zero-volume and audio-less clips pause, including newly playing clips on a hidden page. It also checks that audible media and calls continue, a previously paused video stays paused and removed videos are skipped on resume. Actual power consumption was not measured. The packaged scripts, fork content helper and 1.23 manifest were checked in all three app APKs.

## Scope

Autopilot operates on foreground, non-private Ark tabs and built-in browser tools. The model proposes the next step. Ark checks that step against its policy, the current tab, and the page observation. A browser operation can still fail because of site behavior, missing permissions, login walls, or a provider that cannot follow instructions.

The original screenshots showed failures at Home, after a Google search, and after a music search. No original model replies were available. The tests reproduce specific failure modes and exercise the recovery path using controlled model replies. They do not measure live provider latency or success rates on Google or YouTube Music.

## Integrated changes

The agent branch includes the 15 commits from main through cbd1c9f. The single-tab and bulk close paths fail pending page requests before closing the session and clearing its saved state. Customization and the agent share the content-script connection. An automated key comparison found every pre-merge key from main and the agent branch in each of the 18 locale files. New strings can fall back to English.

The read-only tab picker accepts up to five loaded HTTP or HTTPS tabs. The runner rechecks tab identity, exact address, private state and page connection, reads the selected documents concurrently and requires a complete answer citing each selection. It regenerates once on bad output. No actions from that answer reach the executor. Source buttons use the locally stored addresses. Number validation does not establish that a model interpreted the evidence correctly.

During normal research each distinct extracted page gets a numbered excerpt independent of the rolling tool history. A new run clears these excerpts. The prompt tests cover source retention with a small context, page markup escaping, invented references and rejection of tool calls in read-only mode. The content-script test also checks a readable document and six protected controls. Sensitive page detection is heuristic.

## Kilo and NVIDIA

Kilo is the free default from main. A saved Pollinations selection resolves to Kilo. A request-body test checks the Kilo model, JSON format and absence of credentials or provider-specific thinking flags for either selection. No live Kilo requests were made. The tab picker repeats the free service disclosure. A saved NVIDIA selection continues to use NVIDIA.

### Network behavior

The old code could wait through several 45-second reads and enable extended reasoning for a single action. A 35-second planning deadline now covers transport fallbacks and one regeneration. A cancellation handler releases the planner while the I/O worker disconnects. No partial stream, private reasoning field, or truncated answer authorizes an action. The dock shows Ark AI status and elapsed time.

NVIDIA documents separate template controls for [Nemotron Ultra](https://docs.nvidia.com/dynamo/v1.7.0/recipes/nemotron-3-ultra) and [Kimi](https://docs.nvidia.com/dynamo/reference/api/python/frontend). Ark first requests direct action JSON. A 400 or 422 drops JSON mode while preserving the template switch. A second rejection allows a plain request. The selected provider and model remain fixed. The settings check uses a synthetic wait action and never executes it.

AgentTransportTest sends real HTTP requests to an in-process loopback server with no credentials. It checks a 422 response followed by split SSE events, an interrupted stream followed by a JSON envelope, empty and unexpected answers during the connection check, and a silent socket during repair. The stall test uses an 800 ms budget and requires control to return within 3 seconds while the server can wait 5 seconds. No authenticated NVIDIA request was made.

## Reproduce on Windows

Run these commands in the project root using the configured JDK and Android SDK. The offline build assumes a populated Gradle cache.

```powershell
.\gradlew.bat :app:testX64DebugUnitTest :app:assembleX64Debug :app:assembleX64DebugAndroidTest :app:assembleArm64Debug --offline --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx3300m -Dfile.encoding=UTF-8" "-Pkotlin.compiler.execution.strategy=in-process" --console=plain
node --check app/src/main/assets/ark/content.js
node tools/bench/agent-snapshot.cjs
git diff --check
& "$env:LOCALAPPDATA/Android/Sdk/build-tools/37.0.0/apksigner.bat" verify app/build/outputs/apk/arm64/debug/app-arm64-debug.apk
```

The earlier run passed all 208 JVM tests, including 47 agent tests and 71 app security and settings tests. The ARM64 debug APK signature verified. Both APKs contained the current helper script and extension manifest.

The synthetic page check uses 5,000 elements and 100 snapshots. It counts full root-document traversals for shadow-root discovery, not total rendering work. The previous helper performed 400 traversals and clicked a changed link. The updated helper performed 100 and rejected the changed link. This is not a fourfold end-to-end speed claim.

## Separate ARM64 test install

The existing release and debug signing certificates differ. The additional debug variant has package ID `jm.ark.browser.autopilot` and separate app storage. It does not read your original install's key or tabs. The ordinary debug build was copied first because both commands write to the same variant directory.

```powershell
$out = "app/build/outputs/ark-autopilot"
New-Item -ItemType Directory -Force -Path $out | Out-Null
Copy-Item -LiteralPath "app/build/outputs/apk/arm64/debug/app-arm64-debug.apk" -Destination "$out/Ark-arm64-debug.apk"
.\gradlew.bat :app:assembleArm64Debug "-ParkIdSuffix=.autopilot" --offline --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx3300m -Dfile.encoding=UTF-8" "-Pkotlin.compiler.execution.strategy=in-process" --console=plain
Copy-Item -LiteralPath "app/build/outputs/apk/arm64/debug/app-arm64-debug.apk" -Destination "$out/Ark-Autopilot-arm64.apk"
& "$env:LOCALAPPDATA/Android/Sdk/build-tools/37.0.0/apksigner.bat" verify "$out/Ark-Autopilot-arm64.apk"
& "$env:LOCALAPPDATA/Android/Sdk/build-tools/37.0.0/aapt2.exe" dump badging "$out/Ark-Autopilot-arm64.apk"
```

Both signatures verified. The SHA-256 of Ark-Autopilot-arm64.apk was 996C8549C6B13C76E24A962C485D138FA5ADA96E355F274280C81A9D8CF58434. The packaged helper and all 18 language files matched the workspace in the two ARM64 builds and the x64 app. The separate build reports arm64-v8a, version 2.0.4, version code 38. The instrumentation test uses the regular debug ID on x86_64.

## Android integration test

Run on a disposable x86_64 emulator. Replace the serial if needed. The fixture serves a local page on loopback and supplies scripted model responses. The browser, page helper, task runner, approval policy, action execution and page extraction are real.

```powershell
.\gradlew.bat :app:assembleX64DebugAndroidTest --offline --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx3300m -Dfile.encoding=UTF-8" "-Pkotlin.compiler.execution.strategy=in-process" --console=plain
adb -s emulator-5554 install --no-streaming -r -t app/build/outputs/apk/x64/debug/app-x64-debug.apk
adb -s emulator-5554 install --no-streaming -r -t app/build/outputs/apk/androidTest/x64/debug/app-x64-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -r -e class 'dev.vis.ark.BrowserSmokeTest#autopilotTimesOutAndResumesFromHome,dev.vis.ark.BrowserSmokeTest#autopilotRecoversWithoutRepeatingARealPageAction' jm.ark.browser.test/androidx.test.runner.AndroidJUnitRunner
```

### December 20 Android 17 testing before the swipe update

The first cold start timed out in Android process initialization before instrumentation started. ActivityManager also logged startup failures in other applications. On a warm emulator the browser completed the scripted task, then an old test assertion expected the earlier text extraction label. The updated test checks the numbered evidence block for both the title and the revealed observation. It then opens a second real page, rejects a scripted tab closure and checks both numbered links. The Home test separately exercises a silent provider and recovery.

On the December 20 debug build the page test passed in 23.904 seconds. The Home test passed in 40.360 seconds and passed again in 40.399 seconds during the accessibility check. The provider was scripted. Android's UI hierarchy showed the Kilo label and elapsed time along with Speak, Pause and Stop. Their clickable parents each measured 126 by 126 pixels at 420 dpi, equivalent to 48 by 48 dp. The screenshot showed a readable two-line status at the emulator’s default text scale. The initial accessibility capture saw an Android System UI timeout dialog. Choosing Wait allowed a clean rerun. TalkBack navigation, the full picker interaction, large fonts, real NVIDIA and Kilo responses and live media playback remain unverified.

~~~powershell
adb -s emulator-5554 shell am instrument -w -r -e class 'dev.vis.ark.BrowserSmokeTest#autopilotRecoversWithoutRepeatingARealPageAction' jm.ark.browser.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 shell am instrument -w -r -e class 'dev.vis.ark.BrowserSmokeTest#autopilotTimesOutAndResumesFromHome' jm.ark.browser.test/androidx.test.runner.AndroidJUnitRunner
~~~

### Earlier 2.0.2 baseline\n\nThe original combined test passed in 133.32 seconds on API 37 after an initial emulator startup failure. Later cold starts hit the 45-second local page setup limit before the planner was called. The loopback server responded to a separate local request while Gecko was loading. The split tests isolate provider recovery from browser startup. They launch with auto-search suppressed so that the floating dock is visible. Page setup has its own 120-second limit. The planning deadline remains 35 seconds.

The split page test passed. ArkPerf logged page start at 32,428 ms after process start and page stop at 83,358 ms, a load time of 50.93 seconds on this emulator. That exceeds the earlier 45-second setup limit. On the same run the Home test completed its assertions, then ActivityScenario.close timed out waiting for the activity to transition from STOPPED to DESTROYED. The standalone Home rerun passed in 78.836 seconds including startup, the simulated stall, resume, and teardown.

The Home test simulates a provider that never finishes and verifies that the agent pauses at step zero and can resume to a final answer. The page test verifies response repair, a single click, a recoverable pause with checklist retained, clarification, source extraction, a linked answer, and finding text without a model. Both invoke the runner directly. Voice input, live music playback and authenticated cloud models were not tested.

The emulator used its default provider label with scripted responses. A screenshot showed the 31-second timer and Android's UI hierarchy exposed the elapsed processing label, Speak, Pause, and Stop. This checks accessible names only. The earlier compact icon buttons were 36 dp. The 2.0.4 branch uses 48 dp for the three agent action buttons. Touch target size, contrast, and TalkBack navigation need further assessment.

~~~powershell
adb -s emulator-5554 shell am instrument -w -r -e class 'dev.vis.ark.BrowserSmokeTest#autopilotTimesOutAndResumesFromHome' jm.ark.browser.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 shell uiautomator dump /data/local/tmp/ark-acc.xml
adb -s emulator-5554 shell cat /data/local/tmp/ark-acc.xml
~~~

## Branch and artifact checks

~~~powershell
git fetch origin main --no-tags
git merge-base --is-ancestor origin/main HEAD
git diff --check
git ls-files -u
Get-FileHash app/build/outputs/ark-autopilot/Ark-Autopilot-arm64.apk
~~~

The last fetch returned cbd1c9f. The ancestor and whitespace checks succeeded. No merge conflicts remained.

## Lint

### December 21 fixes

The previous report counted 144 errors. Of the 129 Android string resources it flagged, 123 were used only by Ark's in-app translation system and six had no callers. The active labels now use Ark's keyed translations directly, so choosing a language inside Ark still works independently of the phone language. Widgets and Android system labels keep their XML translations. Hindi and Odia now include both lock-paused messages. All 18 languages also include the 14 previously missing agent messages.

The remaining fixes guard wallpaper colors at the Android 12 API calls, scope GeckoView and CameraX opt-ins to three functions, move launcher shortcut work to the I/O dispatcher and spell the leading CSV byte-order mark as a Unicode escape. No lint check was disabled or added to a baseline.

The new lock-message test reproduced the four missing values before the fix. The language checker verified 1,661 active messages per language, with no missing translations or placeholder mismatches. The checker also lists old unused keys, which are retained.

The x64 debug lint task passed. Comparing the report XML with the original run showed seven fewer warnings and no new warnings or hints. All 209 JVM tests passed with no failures or skips, including 47 agent and 71 security tests. The agent snapshot and background playback simulations also passed. These checks do not measure live provider latency or exercise a real launcher.

~~~powershell
python tools/lang/lang.py check
.\gradlew.bat :app:testX64DebugUnitTest --tests dev.vis.ark.LockTranslationTest --offline --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx3300m -Dfile.encoding=UTF-8" "-Pkotlin.compiler.execution.strategy=in-process" --console=plain
.\gradlew.bat :app:testX64DebugUnitTest :app:lintX64Debug --offline --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx3300m -Dfile.encoding=UTF-8" "-Pkotlin.compiler.execution.strategy=in-process" --console=plain
.\gradlew.bat :app:assembleArm64Debug :app:assembleX64Debug :app:assembleX64DebugAndroidTest --offline --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx3300m -Dfile.encoding=UTF-8" "-Pkotlin.compiler.execution.strategy=in-process" --console=plain
node tools/bench/agent-snapshot.cjs
node tools/bench/ark-background-video.cjs
git diff --check
~~~

### Previous reports

The December 20 run failed with 144 errors, 135 warnings and 5 hints. The two additional errors compared with the earlier report were NewApi findings at Theme.kt line 118 in the main-branch wallpaper color code. The colorSource helper maps wallpaper to the default below API 31, but lint still flags both dynamic color calls. The other 142 errors had the same issue IDs, messages and filenames as before. No new lint finding was in the agent changes. No errors were suppressed. The report is at app/build/reports/lint-results-x64Debug.html.

~~~powershell
.\gradlew.bat :app:lintX64Debug --offline --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx3300m -Dfile.encoding=UTF-8" "-Pkotlin.compiler.execution.strategy=in-process" --console=plain
~~~

### Earlier lint run

```powershell
.\gradlew.bat :app:lintX64Debug --offline --max-workers=2
```

The initial lint run identified four calls to ArrayList.removeFirst in the agent that require API 35 despite Ark's API 26 minimum. These now use removeAt(0). The repo-wide lint report is generated at app/build/reports/lint-results-x64Debug.html.


The earlier 2.0.2 repository lint run reported 142 errors, 132 warnings and 5 hints. The errors were in unchanged files. There were 129 missing translations, 11 opt-in errors, one thread constraint violation and one byte-order mark. No lint baseline was added.
