package com.needledrop.library

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.needledrop.AppGraph

/** Background fast analysis of every not-yet-analyzed track, in batches of 20. Resumable. */
class AnalysisWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repo = AppGraph.get(applicationContext).library
        var last: List<Long>? = null
        while (!isStopped) {
            val batch = repo.pendingAnalysis(BATCH)
            if (batch.isEmpty() || batch == last) break  // no progress (files unreadable right now): stop, don't spin
            last = batch
            batch.forEach { if (!isStopped) repo.analyzeNow(it) }
        }
        return Result.success()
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
