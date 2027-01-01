package com.lightcella.app.ui.setup

import android.content.ContentValues
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.lightcella.app.BackupRepository
import com.lightcella.app.LightcellaApp
import com.lightcella.app.MainDispatcherRule
import com.lightcella.app.data.FakeMediaStore
import com.lightcella.app.data.MediaScanner
import com.lightcella.app.data.mountVolume
import com.lightcella.core.Pick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** When the folders screen after connecting offers a reset, for what it cannot show in its rows: the picks. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SetupViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()
    private val repository = BackupRepository(app, CoroutineScope(SupervisorJob() + main.dispatcher), main.dispatcher)

    private val index = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        mountVolume(app, primary = true, uuid = null)
        index.add(
            MediaStore.VOLUME_EXTERNAL_PRIMARY,
            ContentValues().apply {
                put("_id", 1)
                put("_display_name", "IMG_1.jpg")
                put("_size", 100)
                put("date_modified", 1_700_000_000)
                put("bucket_id", 2)
                put("bucket_display_name", "Other")
                put("media_type", MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE)
                put("generation_modified", 1)
                put("relative_path", "Pictures/Other/")
                put("is_trashed", 0)
            },
        )
        MediaScanner(app).sync(app.store, 1_700_000_000)
    }

    private fun model() =
        SetupViewModel(app, repository, main.dispatcher).also { main.dispatcher.scheduler.runCurrent() }

    @Test
    fun aNewInstallIsOfferedNoReset() = runTest(main.dispatcher) { assertFalse(model().canReset.first()) }

    @Test
    fun aPickIsOfferedAResetWhichClearsIt() =
        runTest(main.dispatcher) {
            app.store.setPick(listOf(1L), Pick.ALWAYS)
            val model = model()
            assertTrue(app.store.hasPicks())
            assertTrue(model.canReset.first())
            model.reset()
            assertTrue(model.busy.value)
            main.dispatcher.scheduler.runCurrent()
            assertFalse(model.busy.value)
            assertFalse(model.canReset.first())
            assertFalse(app.store.hasPicks())
        }
}
