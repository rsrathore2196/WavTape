package com.example.assistant

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.YearMonth
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/** The last day ends at the first local midnight of the next month. */
internal fun nextReplayRollover(now: ZonedDateTime): ZonedDateTime =
    YearMonth.from(now).plusMonths(1).atDay(1).atStartOfDay(now.zone)

private val replayScheduleLock = Mutex()
private var registeredReplay: Pair<WorkManager, YearMonth>? = null

internal suspend fun schedulePulseReplay(context: Context, now: ZonedDateTime = ZonedDateTime.now()) =
    withContext(AppDispatchers.Io) {
        val month = YearMonth.from(now)
        val manager = WorkManager.getInstance(context)
        replayScheduleLock.withLock {
            val registered = registeredReplay
            if (registered != null && registered.first === manager && registered.second == month) return@withLock
            val delay = Duration.between(now, nextReplayRollover(now)).toMillis().coerceAtLeast(0)
            val request = OneTimeWorkRequestBuilder<PulseReplayWorker>()
                .setInputData(workDataOf("month" to month.toString()))
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .build()
            manager.enqueueUniqueWork("wavtape-pulse-replay-$month", ExistingWorkPolicy.KEEP, request).await()
            registeredReplay = manager to month
        }
    }

class PulseReplayWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val month = inputData.getString("month")?.let(YearMonth::parse) ?: return Result.failure()
        val now = ZonedDateTime.now()
        // The wall clock or zone can move after this request was scheduled.
        if (month >= YearMonth.from(now)) return Result.retry()
        return try {
            PulseReplayStore.load(applicationContext, now.toLocalDate())
            schedulePulseReplay(applicationContext, now)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("PulseReplay", "Monthly Replay finalization will retry", error)
            Result.retry()
        }
    }
}
