package com.needledrop.library

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.needledrop.AppGraph

/** Background analysis in two passes (fast, then beats/key/chords), batches of 20. Resumable. */
class AnalysisWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repo = AppGraph.get(applicationContext).library
        drain(repo::pendingAnalysis) { repo.analyzeNow(it) }       // pass 1: loudness + intro/outro, whole library
        drain(repo::pendingFullAnalysis) { repo.analyzeFullNow(it) } // pass 2: beats, key, chords, waveform
        return Result.success()
    }

    private suspend fun drain(pending: suspend (Int) -> List<Long>, analyze: suspend (Long) -> Any?) {
        var last: List<Long>? = null
        while (!isStopped) {
            val batch = pending(BATCH)
            if (batch.isEmpty() || batch == last) break  // no progress (files unreadable right now): stop, don't spin
            last = batch
            batch.forEach { if (!isStopped) analyze(it) }
        }
    }

    companion object {
        private const val BATCH = 20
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
