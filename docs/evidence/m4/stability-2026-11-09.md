# Indoor scanner stability check — 2026-11-09

This checks runtime behavior on the designated TECNO KJ8, not route accuracy. It uses the existing app controls in an isolated test package. No new app buttons, normal-app data changes, training, or dependencies are involved. Camera images, crop pixels, recognized words, and route predictions are not saved by this test.

## Protocol fixed before the run

1. Load the checked packaged v10 model and verify that the back-camera analysis path produces frames.
2. Run detection continuously for **600,000ms**, leaving the detector target unselected. Every ten seconds, record accepted analysis-frame counts, processed FPS, preview/binding state, process PSS, Java/native heap allocations, thread/file-descriptor counts, Android thermal status, and battery temperature/charging state. Fail if analysis stops progressing or reports a recognition error.
3. After that continuous phase, perform five mode-switch/recovery cycles. Each includes four actual aligned camera captures with OCR completion, explicit reselection/clearing checks, an Activity pause/resume, and a return to detector mode with new frames. This adds twenty aligned reads, five pause/resume recoveries, and ten mode switches.
4. Record completion or retain partial evidence if an assertion fails. Do not force garbage collection or hide warm-up samples. Report memory trends and early/late throughput rather than choosing thresholds after seeing results.

The continuous phase exercises the detector and camera conversion/preprocessing/decoding/UI callbacks. It does **not** continuously run selected-sign OCR, because there is no independently labeled sign target in the indoor scene. The subsequent aligned reads exercise OCR and cleanup separately. They establish completion, not correct reading. The user is not asked to stage a sign or go outside.

The test keeps its Activity's screen on while running and saves telemetry only inside the isolated package. Battery temperature is not a CPU temperature measurement. Android thermal status does not prove that no throttling occurred. Local charging/lighting conditions and the absence of a moving target limit generalization.

## How to reproduce

`ScannerStabilityTest` is opt-in, requires the isolated package, and skips during an ordinary short test run unless a numeric `stabilityRunId` is supplied. The run duration is fixed; the ID only chooses an exclusive output file. Existing `MainActivityTest` controls and state checks supply the pattern; production UI and scanner behavior are unchanged.

```powershell
.\gradlew.bat -PparapoIsolatedUiTest assembleDebug assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r -e class com.parapo.prototype.ui.ScannerStabilityTest -e stabilityRunId <unique-numeric-id> -e sourceRevision <production-commit> com.parapo.prototype.uitest.test/androidx.test.runner.AndroidJUnitRunner
```

Pull `files/scanner-stability-<id>.jsonl` from `com.parapo.prototype.uitest` before uninstalling it or running Gradle's connected-test cleanup. Use a byte-preserving transfer for the JSONL. The normal APK must be built without the isolated property before updating the actual demo app with `adb install -r`.

Processed FPS measures accepted `onDetections` callbacks per elapsed interval, including the live analysis path; it is not preview FPS or detector-only inference throughput. Aligned-read timing uses 100ms polling and excludes presentation timing. In the initial run below, that timer also included the subsequent Resume/reselect clearing operation. It is reported as read-plus-clear observation time. The harness now latches the future OCR observation duration before clearing. Neither timing boundary is capture-to-display latency. Memory samples describe the entire instrumented app process, including the test runner.

## Results

Run `1794162031343` used production revision `c4a5226`, the checked v10 ONNX artifact `e4aa74020c03cb4dbeef80cf54eb261eae95d3860235a84897dd9c47d574bdb2`, ONNX Runtime Android 1.31.1, bundled ML Kit Latin 16.0.1, and input policy `minimum-32-gray-padding-v1`. The TECNO KJ8 ran Android 14/API 34, charging at a reported battery level of 100%. The upright analysis region was 480×480. Indoor lighting and the scene were not controlled or labeled.

| Observation | Result |
| --- | --- |
| Continuous detector duration | 600,032ms (10 minutes) |
| Entire workload through final recovery sample | 626,455ms |
| Continuous process samples / timed intervals | 60 / 59 |
| Accepted analysis frames between first and last continuous samples | 1,289; this sample range ends just before the full phase ends |
| Early median processed FPS (minutes 2–4) | 2.32 |
| Late median processed FPS (minutes 8–10) | 1.88; about 19% lower |
| Lowest / highest ten-second interval rate | 0.60 / 3.37 processed FPS |
| Early / late median process PSS | 247.1 / 233.6 MiB |
| Peak sampled PSS during continuous detection | 281.2 MiB |
| PSS slope after minute 2 | −1.72 MiB/min in this run |
| Early / late median native allocated heap | 62.26 / 61.62 MiB |
| Process PSS after the fifth recovery cycle | 232.0 MiB |
| Threads: initial / final continuous / final recovery | 56 / 61 / 71 |
| File descriptors: initial / final continuous / final recovery | 290 / 307 / 284 |
| Reported battery temperature | 34°C initially, 42°C maximum |
| Reported Android thermal status | 0 throughout sampled observations |
| Aligned camera reads / pause-resume cycles / mode switches | 20 / 5 / 10, all reached completion |
| Read-plus-clear observation duration | Median 347ms; range 303–1,560ms; the first read was slowest |

All continuous samples reported a bound, streaming preview and no recognition-unavailable condition. Each timed interval made analysis progress. Saved telemetry contains a final `completed` event and no `failed` event, and independent checks verified the required durations/counts, preview state, and monotonic frame counts. This does not exclude shorter stalls within an interval or establish a worst-frame latency.

There is no rising PSS/native-heap trend in this observed interval. That is narrower than proving an absence of leaks. The increased thread count after repeated rebinding should be checked for idle settling before claiming fixed resource use. The throughput loss is a measured limitation; neither charging/temperature observations nor thermal status isolate its cause. No CPU profiling was performed, so this report does not attribute the slowdown to throttling, preprocessing, or inference.

## Evidence, verification, and next action

Local telemetry, `summary.json`, the clarified `summary-v2.json`, and a two-panel `stability.png` plot are in `datasets/m3-samples/runs/scanner-stability-2026-11-09/1794162031343/`. They contain counters/status only. The source hash of the original harness is recorded in the summaries. Its later timer-placement clarification and assertion-message privacy improvement were compiled after the run; workload and success-path checks were unchanged.

| Check | Status |
| --- | --- |
| Saved long-workload completion, no failure marker, and independent telemetry assertions | **PASSED** |
| Original host runner exit/status output | **COULD-NOT-RETRIEVE** after chat continuation; do not substitute a claimed JUnit exit code for the saved evidence |
| Isolated debug/test builds and later test-source compilation | **PASSED** |
| Python regression suite | **PASSED** — 32 tests |

The normal-build and isolated-package cleanup checks are recorded in the completion note below. No additional camera frames, crop images, or OCR words were saved or uploaded, and the normal app's route data was not changed. Existing untracked screenshots were preserved.

NF-04 is **partially covered**, not closed for all end-to-end scanning. Continuous selected-target OCR, crowded/moving targets, complete capture-to-display latency, and roadside correctness remain unmeasured. The next useful indoor task is to profile camera conversion, resizing, inference, decoding, and UI delivery on the phone to explain the sustained-throughput drop, then check whether extra rebinding threads settle after idle time.


### Completion checks

**PASSED:** normal `assembleDebug testDebugUnitTest` (23 JVM tests; final test task reused the unchanged successful results), test/diagnostic compilation, and normal APK packaging. The normal APK is byte-for-byte unchanged at SHA-256 `c52ace1b62f4b34411b597ef4f64ad7dbbf3ade1363a277db8571a2e45376962`; neither the stability test nor OCR diagnostic class is included. There was no production behavior change to install.

After exporting and checking telemetry, the two isolated test packages were removed and the normal app was opened. Its route-database SHA-256 is still `96669fae7ae5bbfbae87d99aabbe4d673fc9cedce4c950d2e3e793c6800ba7cb`. The existing screenshots and ignored research samples/models were preserved. This test harness and its documentation are left uncommitted; no new push or upload was performed.
