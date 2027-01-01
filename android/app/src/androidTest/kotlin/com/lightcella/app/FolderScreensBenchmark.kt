package com.lightcella.app

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.lightcella.app.ui.common.LightcellaTheme
import com.lightcella.app.ui.folders.FolderContent
import com.lightcella.app.ui.folders.FolderViewModel
import com.lightcella.app.ui.folders.FoldersContent
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupState
import com.lightcella.core.FolderRule
import com.lightcella.core.Pick
import com.lightcella.core.ScanPosition
import com.lightcella.core.ScannedMedia
import kotlinx.coroutines.Dispatchers
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * How long the folders list and the largest folder take from reading the database to their first frame, and how much
 * Java heap that takes, with a library of `items` records (#6). Run on a phone, not in CI (docs/testing.md); the
 * figures go to logcat, tag `FolderScreensBenchmark`.
 *
 * The records go straight into the database, with no files in MediaStore: the screens read only the database, and
 * the thumbnails, which Coil loads after the first frame, then fail to load.
 */
class FolderScreensBenchmark {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as LightcellaApp

    /** What the grid last had, for the message of a run that shows nothing. */
    private val seen = AtomicReference("")
    private val items = InstrumentationRegistry.getArguments().getString("items")?.toInt() ?: 200_000

    @Before
    fun fill() {
        // The benchmark build type is installed beside the app: never the user's own database.
        check(app.packageName.endsWith(".benchmark")) { "Run with the benchmark build type" }
        val store = app.store
        listOf("records", "rules", "settings").forEach { store.writableDatabase.delete(it, null, null) }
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
        // Read when the screen is drawn, so that the draw runs again when it changes.
        val shown = mutableStateOf(false)
        seen.set("never composed")
        measure("Largest folder, ${folders.first { it.id == LARGEST }.items} items", ready = { shown.value }) {
            // Each run starts again from a screen with no photos.
            shown.value = false
            return@measure {
                // The folder's own model and pager, which read the first pages once the screen is up.
                val model = remember { FolderViewModel(app.repository, app.store, LARGEST, Dispatchers.IO) }
                val entries = model.entries.collectAsLazyPagingItems()
                val counts by model.counts.collectAsStateWithLifecycle()
                // The first frame with photos in it, not the one before the first page is read.
                // Read here, in the composition, so that it runs again when the items arrive.
                val loaded = entries.itemCount > 0
                val refresh = entries.loadState.refresh
                SideEffect {
                    seen.set("${entries.itemCount} items, $refresh")
                    if (loaded) shown.value = true
                }
                FolderContent(
                    state = state,
                    folderId = LARGEST,
                    entries = entries,
                    counts = counts,
                    canUndo = false,
                    asking = null,
                    onBack = {},
                    onRule = { _, _ -> },
                    onPick = {},
                    onAnswer = {},
                    between = model::between,
                    selected = model.selection,
                )
            }
        }
    }

    /** The queries of a folder's page one by one, with the plan SQLite picks for each: where its time goes. */
    @Test
    fun folderQueries() {
        val db = app.store.readableDatabase
        val id = LARGEST.toString()
        val count = "SELECT COUNT(*) FROM records WHERE folder_id = ?"
        val window =
            """SELECT media_id, volume, video, generation, taken, state, pick FROM records
               WHERE folder_id = ? ORDER BY taken DESC, media_id LIMIT 200 OFFSET %d"""
        val queries =
            listOf(
                "count" to count,
                "window at 0" to window.format(0),
                "window at ${items / 8}" to window.format(items / 8),
            )
        val counted =
            List(11) {
                val start = System.nanoTime()
                app.store.folderCounts(LARGEST)
                (System.nanoTime() - start) / 1e6
            }.drop(1).sorted()
        Log.i(TAG, "folderCounts: median %.1f ms, max %.1f ms".format(counted[counted.size / 2], counted.last()))
        for ((name, sql) in queries) {
            val plan =
                db.rawQuery("EXPLAIN QUERY PLAN $sql", arrayOf(id)).use { c ->
                    buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("detail"))) }
                }
            val times =
                List(21) {
                    val start = System.nanoTime()
                    db.rawQuery(sql, arrayOf(id)).use { c -> while (c.moveToNext()) c.getLong(0) }
                    (System.nanoTime() - start) / 1e6
                }.drop(1).sorted()
            Log.i(
                TAG,
                "%s: median %.1f ms, max %.1f ms; plan %s".format(name, times[times.size / 2], times.last(), plan),
            )
        }
    }

    /**
     * Shows the screen that [read] returns, in a new activity with nothing on it, [RUNS] times, and logs for each run:
     * the time to read and work out what it shows (on this thread, as the ViewModels do on theirs; a screen that
     * pages reads nothing here), the time from then to its first frame once [ready], the peak of the heap in use and what is still held once the screen shows.
     *
     * A plain activity, not Compose's test rule: the rule runs Compose on its own clock, which moves only when the
     * test says so, so a wait for a real frame never ended.
     */
    private fun measure(
        name: String,
        /** Whether a frame is the one to time; the screen of a paged folder shows nothing in the first. */
        ready: () -> Boolean = { true },
        read: () -> @Composable () -> Unit,
    ) {
        Log.i(TAG, "$name, library of $items items")
        warmUp()
        val totals = ArrayList<Double>()
        repeat(RUNS) { run ->
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                val before = heldBytes()
                val sampler = HeapSampler().apply { start() }
                try {
                    val start = System.nanoTime()
                    val screen = read()
                    val readEnd = System.nanoTime()
                    val drawn = CountDownLatch(1)
                    scenario.onActivity { activity ->
                        activity.setContent {
                            LightcellaTheme {
                                // Drawn once the screen and all it holds is, in the frame that composes and lays it
                                // out: the first draw of this screen, not any draw of the window.
                                Box(
                                    Modifier.drawWithContent {
                                        drawContent()
                                        if (ready()) drawn.countDown()
                                    },
                                ) { screen() }
                            }
                        }
                    }
                    check(drawn.await(1, TimeUnit.MINUTES)) { "No frame drawn; the grid had ${seen.get()}" }
                    val frameEnd = System.nanoTime()
                    val peak = sampler.finish()
                    // The activity still shows the screen: what it holds is part of what is held.
                    val held = heldBytes() - before
                    val total = (frameEnd - start) / 1e6
                    totals += total
                    Log.i(
                        TAG,
                        RUN_LINE.format(
                            run + 1,
                            (readEnd - start) / 1e6,
                            (frameEnd - readEnd) / 1e6,
                            total,
                            (peak - before) / MB,
                            held / MB,
                        ),
                    )
                } finally {
                    sampler.finish()
                }
            }
        }
        Log.i(TAG, "$name: median total %.0f ms".format(totals.sorted()[RUNS / 2]))
    }

    /**
     * An empty activity first, until it draws. The first window after the phone wakes can take tens of seconds to
     * get a frame, whatever it shows; that is the phone's, not the screen's, and not a run's to time.
     */
    private fun warmUp() {
        val start = System.nanoTime()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            val drawn = CountDownLatch(1)
            scenario.onActivity { activity ->
                activity.setContent {
                    Box(
                        Modifier.fillMaxSize().drawWithContent { drawContent().also { drawn.countDown() } },
                    )
                }
            }
            check(
                drawn.await(2, TimeUnit.MINUTES),
            ) { "No frame drawn by an empty activity: is the screen on and unlocked?" }
        }
        Log.i(TAG, "warm-up: %.0f ms".format((System.nanoTime() - start) / 1e6))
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

        /** Stops it, and gives the peak; safe to call again. */
        fun finish(): Long {
            running = false
            join()
            return peak
        }
    }

    private companion object {
        const val TAG = "FolderScreensBenchmark"
        const val RUN_LINE =
            "run %d: read %.0f ms, to first frame %.0f ms, total %.0f ms; heap peak +%.1f MB, held +%.1f MB"
        const val LARGEST = 1L
        const val RUNS = 5
        const val FILL_BATCH = 5_000
        const val MB = 1024.0 * 1024.0
    }
}
