package com.abhi.ganasuno.data

import android.app.job.JobParameters
import android.app.job.JobService
import kotlinx.coroutines.Job

/** Android holds network-constrained work for a durable account journal. */
class CloudLibraryJob : JobService() {
    private var active: Job? = null
    private var params: JobParameters? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val owner = params.extras.getString("owner").orEmpty()
        this.params = params
        active = CloudLibrarySync.runScheduled(owner) {
            if (this.params === params) {
                this.params = null
                active = null
                jobFinished(params, false)
            }
        }
        return active != null
    }

    override fun onStopJob(params: JobParameters): Boolean {
        this.params = null
        active?.cancel()
        active = null
        return true
    }
}
