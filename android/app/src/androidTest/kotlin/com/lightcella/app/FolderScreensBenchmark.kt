package com.lightcella.app

import android.util.Log
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.lightcella.app.data.Folder
import com.lightcella.app.ui.common.LightcellaTheme
import com.lightcella.app.ui.folders.FolderContent
import com.lightcella.app.ui.folders.FoldersContent
import com.lightcella.app.ui.folders.folderView
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.Pick
import com.lightcella.core.ScanPosition
import com.lightcella.core.ScannedMedia
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * How long the folders list and the largest folder take from reading the database to their first frame, and how much
 * Java heap that takes, with a library of `items` records (#6). Run on a phone, not in CI (docs/testing.md); the
 * figures go to logcat, tag `FolderScreensBenchmark`.
 *
 * The records go straight into the database, with no files in MediaStore: the screens read only the database, and
 * the thumbnails, which Coil loads after the first frame, then fail to load.
 */
class FolderScreensBenchmark {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as LightcellaApp
    private val items = InstrumentationRegistry.getArguments().getString("items")?.toInt() ?: 200_000

    /** What the activity shows; changed to measure a screen from nothing. */
    private var shown: (@Composable () -> Unit)? by mutableStateOf(null)

    @Before
    fun fill() {
        // The benchmark build type is installed beside the app: never the user's own database.
        check(app.packageName.endsWith(".benchmark")) { "Run with the benchmark build type" }
        val store = app.store
        store.reset()
        store.setRule(null, FolderRule.Everything)
        val now = System.currentTimeMillis()
        // As in #6's sync benchmark: 50 folders, one item in ten a video. Half the library is in one folder, as a
        // camera's is, so that the largest folder grows with it.
        (0 until items).chunked(FILL_BATCH).forEach { ids ->
            val records =
                ids.map { i ->
                    val folder = if (i % 2 == 0) LARGEST else 2L + i % 49
                    BackupRecord(
                        ScannedMedia(
                            mediaId = i + 1L,
                            volume = "external_primary",
                            folderId = folder,
                            folderName = "Folder $folder",
                            video = i % 10 == 0,
                            name = "IMG_$i.jpg",
                            mtimeSeconds = now / 1000,
                            // One every 30 minutes, back from now: 200,000 items span eleven years.
                            takenMillis = now - i * 1_800_000L,
                            generation = i.toLong(),
                            scannedSize = 3_000_000,
                            folderPath = "DCIM/Folder $folder",
                        ),
                        firstSeenAt = now / 1000,
                        state =
                            when (i % 100) {
                                0, 1, 2 -> BackupState.PENDING
                                3 -> BackupState.FAILED
                                4 -> BackupState.BLOCKED
                                else -> BackupState.UPLOADED
                            },
                        pick = if (i % 50 == 7) Pick.ALWAYS else null,
                    )
                }
            store.saveScan(records, emptyList(), ScanPosition("benchmark", 0, now), emptyMap())
        }
        compose.setContent { LightcellaTheme { shown?.invoke() } }
        compose.waitForIdle()
    }

    @Test
    fun foldersList() =
        measure("Folders list") {
            val state = AppState(folders = app.store.folders())
            return@measure { FoldersContent(state, {}, {}, {}, {}) }
        }

    @Test
    fun largestFolder() {
        // As the folders list would show it.
        val folders = app.store.folders()
        val state = AppState(folders = folders)
        measure("Largest folder, ${folders.first { it.id == LARGEST }.items} items") {
            val view = folderView(LARGEST, app.store.folderItems(LARGEST), FolderRule.Everything)
            return@measure { FolderContent(state, LARGEST, view, {}, { _, _ -> }, { _, _ -> }) }
        }
    }

    /**
     * Shows the screen that [read] returns, from nothing, [RUNS] times, and logs for each run: the time to read and
     * work out what it shows (on this thread, as the ViewModels do on theirs), the time from then to its first frame,
     * the peak of the heap in use and what is still held once the screen shows.
     */
    private fun measure(
        name: String,
        read: () -> @Composable () -> Unit,
    ) {
        Log.i(TAG, "$name, library of $items items")
        val totals = ArrayList<Double>()
        repeat(RUNS) { run ->
            compose.runOnUiThread { shown = null }
            compose.waitForIdle()
            val before = heldBytes()
            val sampler = HeapSampler().apply { start() }
            val start = System.nanoTime()
            val screen = read()
            val readEnd = System.nanoTime()
            val drawn = CountDownLatch(1)
            val onDraw = ViewTreeObserver.OnDrawListener { drawn.countDown() }
            val decor = compose.activity.window.decorView
            compose.runOnUiThread {
                decor.viewTreeObserver.addOnDrawListener(onDraw)
                shown = screen
            }
            // The first draw after the change: Compose composes and lays out in the frame that draws it.
            check(drawn.await(1, TimeUnit.MINUTES)) { "No frame drawn" }
            val frameEnd = System.nanoTime()
            val peak = sampler.finish()
            compose.runOnUiThread { decor.viewTreeObserver.removeOnDrawListener(onDraw) }
            compose.waitForIdle()
            val held = heldBytes() - before
            val total = (frameEnd - start) / 1e6
            totals += total
            Log.i(
                TAG,
                "run ${run + 1}: read %.0f ms, to first frame %.0f ms, total %.0f ms; heap peak +%.1f MB, held +%.1f MB"
                    .format(
                        (readEnd - start) / 1e6,
                        (frameEnd - readEnd) / 1e6,
                        total,
                        (peak - before) / MB,
                        held / MB,
                    ),
            )
        }
        Log.i(TAG, "$name: median total %.0f ms".format(totals.sorted()[RUNS / 2]))
    }

    /** The heap in use once what can be collected is: what is still held. */
    private fun heldBytes(): Long {
        val runtime = Runtime.getRuntime()
        // Twice: objects with finalizers go in the second.
        repeat(2) {
            runtime.gc()
            System.runFinalization()
        }
        return runtime.totalMemory() - runtime.freeMemory()
    }

    /**
     * The most heap in use while a screen loads, sampled every 10 ms as in #6's sync benchmark. It counts garbage not
     * yet collected, so it is an upper bound; [heldBytes] is the lower one.
     */
    private class HeapSampler : Thread("HeapSampler") {
        @Volatile private var running = true
        private var peak = 0L

        override fun run() {
            val runtime = Runtime.getRuntime()
            while (running) {
                peak = maxOf(peak, runtime.totalMemory() - runtime.freeMemory())
                sleep(10)
            }
        }

        fun finish(): Long {
            running = false
            join()
            return peak
        }
    }

    private companion object {
        const val TAG = "FolderScreensBenchmark"
        const val LARGEST = 1L
        const val RUNS = 5
        const val FILL_BATCH = 5_000
        const val MB = 1024.0 * 1024.0
    }
}
