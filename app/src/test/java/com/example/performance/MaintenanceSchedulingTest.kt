package com.example.performance

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.removeRetiredRecognitionData
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class)
class MaintenanceSchedulingTest {
    @Test fun retiringAudioRecognitionRemovesOnlyItsPrivateDataAndScheduledWork() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val manager = WorkManager.getInstance(context)
        val names = listOf("wavtape-echo-reference-index-v2", "echo-melody-publisher")
        val storage = context.noBackupFilesDir
        val retired = listOf("echo-index/entry", "echo-speech/model", "echo-melodies/library.part",
            "echo-history.json", "echo-consent.new", "echo-handoff.bak", "echo-references.db-wal")
        retired.forEach { name -> storage.resolve(name).apply { parentFile?.mkdirs(); writeText("old") } }
        val unrelatedFile = storage.resolve("echo-independent.json").apply { writeText("saved") }
        try {
            for (name in names) {
                manager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, MaintenanceScheduler.cacheRequest()).result.get()
                manager.enqueueUniquePeriodicWork("$name-periodic", ExistingPeriodicWorkPolicy.KEEP,
                    MaintenanceScheduler.backupRequest()).result.get()
            }
            val retainedWork = MaintenanceScheduler.CACHE_WORK
            manager.enqueueUniqueWork(retainedWork, ExistingWorkPolicy.KEEP, MaintenanceScheduler.cacheRequest()).result.get()

            removeRetiredRecognitionData(context)
            removeRetiredRecognitionData(context)

            assertTrue(retired.none { storage.resolve(it).exists() })
            assertEquals("saved", unrelatedFile.readText())
            for (name in names.flatMap { listOf(it, "$it-periodic") }) {
                assertEquals(WorkInfo.State.CANCELLED, manager.getWorkInfosForUniqueWork(name).get().single().state)
            }
            assertEquals(WorkInfo.State.ENQUEUED, manager.getWorkInfosForUniqueWork(retainedWork).get().single().state)
        } finally {
            manager.cancelAllWork().result.get()
        }
    }

    @Test fun automaticBackupUsesSavedPreferenceOneDailyJobAndStartupSafeConstraints() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val request = MaintenanceScheduler.backupRequest()
        assertEquals(TimeUnit.HOURS.toMillis(24), request.workSpec.intervalDuration)
        assertEquals(TimeUnit.MINUTES.toMillis(15), request.workSpec.initialDelay)
        assertTrue(request.workSpec.constraints.requiresBatteryNotLow())
        val manager = WorkManager.getInstance(context)
        com.example.data.local.BackupRestoreManager.setAutoBackupEnabled(context, true)
        try {
            val initial = kotlinx.coroutines.withTimeout(5000) {
                while (manager.getWorkInfosForUniqueWork(MaintenanceScheduler.AUTO_BACKUP).get().isEmpty()) kotlinx.coroutines.delay(10)
                manager.getWorkInfosForUniqueWork(MaintenanceScheduler.AUTO_BACKUP).get().single()
            }
            MaintenanceScheduler.updateAutoBackup(context)
            kotlinx.coroutines.delay(100)
            assertEquals(initial.id, manager.getWorkInfosForUniqueWork(MaintenanceScheduler.AUTO_BACKUP).get().single().id)
            com.example.data.local.BackupRestoreManager.setAutoBackupEnabled(context, false)
            kotlinx.coroutines.withTimeout(5000) {
                while (manager.getWorkInfosForUniqueWork(MaintenanceScheduler.AUTO_BACKUP).get().any { !it.state.isFinished }) kotlinx.coroutines.delay(10)
            }
        } finally {
            com.example.data.local.BackupRestoreManager.setAutoBackupEnabled(context, false)
            manager.cancelAllWork().result.get()
        }
    }
    @Test fun aHeadlessWorkerDoesNotDependOnHomeOrFirstFrameMilestones() = kotlinx.coroutines.test.runTest {
        BackgroundWorkCoordinator.foreground(false)
        val pausedNavigation = BackgroundWorkCoordinator.navigationBusy()
        try { kotlinx.coroutines.withTimeout(1_000L) { BackgroundWorkCoordinator.awaitMaintenanceIdle() } }
        finally { pausedNavigation.close() }
    }
    @Test fun maintenanceCannotRunDuringTheStartupWindow() {
        val request = MaintenanceScheduler.cacheRequest()
        assertEquals(TimeUnit.MINUTES.toMillis(15), request.workSpec.initialDelay)
        assertTrue(request.workSpec.constraints.requiresBatteryNotLow())
        assertFalse(request.workSpec.constraints.requiresDeviceIdle())
    }

    @Test fun urgentCachePressureHasOneShortDeferredJobIndependentOfRoutineMaintenance() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val request = MaintenanceScheduler.cachePressureRequest()
        assertEquals(TimeUnit.SECONDS.toMillis(30), request.workSpec.initialDelay)
        assertTrue(request.workSpec.constraints.requiresBatteryNotLow())
        assertTrue(request.workSpec.input.getBoolean(MaintenanceScheduler.PRESSURE_ONLY, false))
        val manager = WorkManager.getInstance(context)
        try {
            MaintenanceScheduler.requestCacheMaintenance(context)
            MaintenanceScheduler.requestCachePressureMaintenance(context)
            MaintenanceScheduler.requestCachePressureMaintenance(context)
            assertEquals(1, manager.getWorkInfosForUniqueWork(MaintenanceScheduler.CACHE_WORK).get().size)
            assertEquals(1, manager.getWorkInfosForUniqueWork(MaintenanceScheduler.CACHE_PRESSURE_WORK).get().size)
        } finally {
            manager.cancelAllWork().result.get()
        }
    }

    @Test fun repeatedForegroundsKeepOnePeriodicCacheJobAndOneIdleLogJob() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        MaintenanceScheduler.schedule(context)
        MaintenanceScheduler.schedule(context)
        val manager = WorkManager.getInstance(context)
        val caches = manager.getWorkInfosForUniqueWork(MaintenanceScheduler.PERIODIC_CACHE).get()
        val logs = manager.getWorkInfosForUniqueWork(MaintenanceScheduler.LOG_WORK).get()
        assertEquals(1, caches.size)
        assertEquals(1, logs.size)
        assertEquals(WorkInfo.State.ENQUEUED, caches.single().state)
        assertEquals(WorkInfo.State.ENQUEUED, logs.single().state)
        assertTrue(logs.single().constraints.requiresDeviceIdle())
        manager.cancelAllWork().result.get()
    }
}
