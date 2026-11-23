package com.parapo.prototype.ui

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import androidx.camera.view.PreviewView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.parapo.prototype.BuildConfig
import com.parapo.prototype.R
import com.parapo.prototype.scanner.DecisionKind
import com.parapo.prototype.scanner.ScannerDecision
import com.parapo.prototype.scanner.ScannerPipeline
import com.parapo.prototype.scanner.SignTextReader
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Opt-in device workload; saves counters only, never camera images or recognized words. */
class ScannerStabilityTest {
    @get:Rule val cameraPermission = GrantPermissionRule.grant(android.Manifest.permission.CAMERA)

    @Test fun tenMinuteDetectorThenRepeatedReadsAndLifecycleRecovery() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val run = InstrumentationRegistry.getArguments().getString("stabilityRunId")
        assumeTrue("Explicit stabilityRunId is required for the long device check", run != null)
        require(context.packageName.endsWith(".uitest") && run!!.matches(Regex("[0-9]{1,20}")))
        val output = File(context.filesDir, "scanner-stability-$run.jsonl")
        require(output.createNewFile()) { "Stability evidence already exists" }
        val started = SystemClock.elapsedRealtime()
        var stage = "startup"
        fun write(kind: String, values: JSONObject = JSONObject()) {
            values.put("event", kind).put("stage", stage).put("elapsed_ms", SystemClock.elapsedRealtime() - started)
            output.appendText("$values\n")
        }
        fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
        fun descendants(view: View): List<View> = if (view is ViewGroup) {
            listOf(view) + (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
        } else listOf(view)
        fun click(activity: MainActivity, label: String) {
            val button = descendants(activity.findViewById(R.id.app_root)).filterIsInstance<Button>()
                .firstOrNull { it.text.toString() == label } ?: error("Required scanner control is missing")
            check(button.isEnabled) { "Required scanner control is disabled" }
            button.performClick()
        }
        fun cleared(activity: MainActivity) {
            for (name in listOf("snapshotText", "snapshotBitmap", "lastScannerDecision", "scannerTargetId", "userConfirmedPatternId", "userConfirmedRouteId")) {
                assertTrue("Evidence must clear on reselection or pause: $name", field(name).get(activity) == null)
            }
        }
        val memory = Debug.MemoryInfo()
        val power = context.getSystemService(PowerManager::class.java)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun awaitState(description: String, condition: (MainActivity) -> Boolean) {
                    val deadline = SystemClock.elapsedRealtime() + 20_000
                    var ready = false
                    while (!ready && SystemClock.elapsedRealtime() < deadline) {
                        scenario.onActivity { ready = condition(it) }
                        if (!ready) SystemClock.sleep(100)
                    }
                    assertTrue(description, ready)
                }
                fun frameCount(): Int {
                    var frames = 0
                    scenario.onActivity { frames = field("analyzedFrameCount").getInt(it) }
                    return frames
                }
                fun sample(extra: JSONObject = JSONObject()): Int {
                    var frames = 0
                    scenario.onActivity { activity ->
                        frames = field("analyzedFrameCount").getInt(activity)
                        val preview = field("scannerPreview").get(activity) as? PreviewView
                        extra.put("analyzed_frames", frames)
                            .put("recognized_crops", field("recognizedCropCount").getInt(activity))
                            .put("preview_streaming", preview?.previewStreamState?.value == PreviewView.StreamState.STREAMING)
                            .put("detector_mode", field("scannerUsesDetector").getBoolean(activity))
                            .put("camera_bound", field("scannerBound").getBoolean(activity))
                            .put("recognition_unavailable", field("scannerUnavailableReason").get(activity) != null)
                            .put("frame_width", field("scannerFrameWidth").getInt(activity))
                            .put("frame_height", field("scannerFrameHeight").getInt(activity))
                    }
                    Debug.getMemoryInfo(memory)
                    val runtime = Runtime.getRuntime()
                    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    extra.put("pss_bytes", memory.totalPss.toLong() * 1024)
                        .put("java_heap_used_bytes", runtime.totalMemory() - runtime.freeMemory())
                        .put("native_heap_allocated_bytes", Debug.getNativeHeapAllocatedSize())
                        .put("threads", File("/proc/self/task").list()?.size ?: JSONObject.NULL)
                        .put("file_descriptors", File("/proc/self/fd").list()?.size ?: JSONObject.NULL)
                        .put("thermal_status", power.currentThermalStatus)
                        .put("battery_temperature_tenths_c", battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1)
                        .put("battery_level", battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1)
                        .put("plugged", battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1)
                    write("sample", extra)
                    return frames
                }
                scenario.onActivity { activity ->
                    activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    click(activity, "Explore")
                    click(activity, "Scan")
                }
                awaitState("Aligned camera must bind") { field("scannerBound").getBoolean(it) }
                scenario.onActivity { click(it, "Try checked sign detector") }
                awaitState("Checked detector must process real camera frames") {
                    field("scannerBound").getBoolean(it) && field("analyzedFrameCount").getInt(it) > 0 &&
                        field("scannerModelHash").get(it) == "e4aa74020c03cb4dbeef80cf54eb261eae95d3860235a84897dd9c47d574bdb2"
                }
                write("configuration", JSONObject().put("device", Build.FINGERPRINT).put("android_api", Build.VERSION.SDK_INT)
                    .put("app_version", BuildConfig.VERSION_NAME).put("model_version", ScannerPipeline.MODEL_VERSION)
                    .put("model_sha256", "e4aa74020c03cb4dbeef80cf54eb261eae95d3860235a84897dd9c47d574bdb2")
                    .put("ocr", SignTextReader.VERSION).put("ocr_input_policy", SignTextReader.INPUT_POLICY)
                    .put("source_revision", InstrumentationRegistry.getArguments().getString("sourceRevision", "unknown"))
                    .put("continuous_detector_ms", 600_000).put("capture_cycles", 5).put("captures_per_cycle", 4)
                    .put("privacy", "No frames, crops, OCR text, or route predictions saved. No selected detector target."))

                stage = "continuous_detector"
                val continuousStarted = SystemClock.elapsedRealtime()
                var lastSample = continuousStarted
                var previousFrames = sample()
                while (SystemClock.elapsedRealtime() - continuousStarted < 600_000) {
                    SystemClock.sleep(250)
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastSample >= 10_000) {
                        val currentFrames = frameCount()
                        val fps = (currentFrames - previousFrames) * 1000.0 / (now - lastSample)
                        sample(JSONObject().put("continuous_elapsed_ms", now - continuousStarted).put("processed_fps", fps))
                        assertTrue("Detector stopped delivering current frames", currentFrames > previousFrames)
                        scenario.onActivity {
                            assertTrue(field("scannerBound").getBoolean(it))
                            assertNull("Detector reported an error", field("scannerUnavailableReason").get(it))
                        }
                        previousFrames = currentFrames
                        lastSample = now
                    }
                }
                write("continuous_complete", JSONObject().put("duration_ms", SystemClock.elapsedRealtime() - continuousStarted))

                for (cycle in 1..5) {
                    stage = "aligned_cycle_$cycle"
                    scenario.onActivity { click(it, "Use aligned snapshot") }
                    awaitState("Aligned camera must recover after mode switch") { field("scannerBound").getBoolean(it) && !field("scannerUsesDetector").getBoolean(it) }
                    repeat(4) { index ->
                        val requestStarted = SystemClock.elapsedRealtime()
                        scenario.onActivity { cleared(it); click(it, "Read aligned sign") }
                        awaitState("Current camera crop must reach OCR") { field("snapshotBitmap").get(it) != null && field("snapshotText").get(it) != null }
                        val observedOcrDuration = SystemClock.elapsedRealtime() - requestStarted
                        var kind: DecisionKind? = null
                        scenario.onActivity { activity ->
                            kind = (field("lastScannerDecision").get(activity) as? ScannerDecision)?.kind
                            assertTrue("Neutral scanning must not show compatibility", kind != DecisionKind.MATCH && kind != DecisionKind.NO_MATCH)
                            click(activity, "Resume camera / reselect")
                            cleared(activity)
                        }
                        write("aligned_read", JSONObject().put("cycle", cycle).put("read", index + 1)
                            .put("request_to_observed_ocr_completion_ms", observedOcrDuration)
                            .put("poll_interval_ms", 100).put("decision_kind", kind?.name ?: JSONObject.NULL))
                    }
                    stage = "pause_resume_$cycle"
                    scenario.moveToState(Lifecycle.State.CREATED)
                    scenario.onActivity { activity ->
                        cleared(activity)
                        assertNull(field("scannerPipeline").get(activity))
                        assertEquals(false, field("scannerBound").getBoolean(activity))
                    }
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    awaitState("Camera must rebind after pause/resume") { field("scannerBound").getBoolean(it) }
                    scenario.onActivity { cleared(it) }
                    write("pause_resume_complete", JSONObject().put("cycle", cycle))
                    val before = frameCount()
                    scenario.onActivity { click(it, "Try checked sign detector") }
                    awaitState("Detector must produce new frames after recovery") { field("analyzedFrameCount").getInt(it) > before }
                    sample(JSONObject().put("cycle", cycle))
                }
                stage = "complete"
                write("completed", JSONObject().put("aligned_reads", 20).put("pause_resume_cycles", 5).put("mode_switches", 10))
            }
        } catch (failure: Throwable) {
            write("failed", JSONObject().put("exception_type", failure.javaClass.simpleName))
            throw failure
        }
    }
}
