package com.needledrop.library

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.needledrop.AppGraph

/** Background analysis in two passes (fast, then beats/key/chords). Resumable. */
class AnalysisWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repo = AppGraph.get(applicationContext).library
        drainPending({ isStopped }, repo::pendingAnalysis) { repo.analyzeNow(it) }       // pass 1: loudness + intro/outro
        drainPending({ isStopped }, repo::pendingFullAnalysis) { repo.analyzeFullNow(it) } // pass 2: beats, key, chords, waveform
        return Result.success()
    }

    companion object {
        /** Tries each pending song once; one unreadable right now stays pending for the next run. */
        internal suspend fun drainPending(stopped: () -> Boolean, pending: suspend (Int) -> List<Long>, analyze: suspend (Long) -> Any?) {
            for (id in pending(Int.MAX_VALUE)) if (!stopped()) analyze(id) else break
        }

        private const val NAME = "needledrop-analysis"

        /** whenCharging = true: only while the phone is charging (overnight); false: start now. */
        fun enqueue(context: Context, whenCharging: Boolean) {
            val req = OneTimeWorkRequestBuilder<AnalysisWorker>()
                .setConstraints(Constraints.Builder().setRequiresCharging(whenCharging).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, req)
        }
    }
}
