package com.lightcella.app.work

import android.Manifest
import android.content.ContentValues
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.lightcella.app.LightcellaApp
import com.lightcella.app.data.FakeMediaStore
import com.lightcella.app.data.mountVolume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
class WorkersTest {
    private val app = ApplicationProvider.getApplicationContext<LightcellaApp>()
    private val index = Robolectric.setupContentProvider(FakeMediaStore::class.java, MediaStore.AUTHORITY)

    @Test
    fun aScanThatFailsStillWaitsForTheNextChange() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
        )
        mountVolume(app, primary = true, uuid = null)
        index.add(MediaStore.VOLUME_EXTERNAL_PRIMARY, ContentValues().apply { put("_id", 1) })
        app.status.setupDone = true
        index.failure = IllegalArgumentException("volume went away")

        val worker = TestWorkerBuilder<TriggerWorker>(app, Executors.newSingleThreadExecutor()).build()
        assertThrows(IllegalArgumentException::class.java) { worker.doWork() }

        val pending = { name: String ->
            WorkManager
                .getInstance(app)
                .getWorkInfosForUniqueWork(name)
                .get()
                .count { !it.state.isFinished }
        }
        assertEquals(1, pending("media-trigger"))
    }
}
