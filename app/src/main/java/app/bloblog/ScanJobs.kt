package app.bloblog

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/** Retries the scan, backing off from 30 s, after a boot that couldn't start it (e.g. Bluetooth off). */
class ScanRetryJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val state = Scanner.start(this)
        if (state != Scanner.State.BLUETOOTH_OFF && state != Scanner.State.FAILED) return false
        jobFinished(params, true)
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        private const val JOB_ID = 1

        fun schedule(context: Context) {
            context.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(JOB_ID, ComponentName(context, ScanRetryJob::class.java))
                    .setMinimumLatency(30_000)
                    .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .build()
            )
        }
    }
}

/** A closed app isn't told that Bluetooth came back, so the scan is started again about every 15 minutes. */
class ScanKeepJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Scanner.start(this)
        return false
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val JOB_ID = 2

        /** Scheduling a pending job again would reset its clock, so only when it's missing. */
        fun ensure(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(JOB_ID) != null) return
            jobs.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(context, ScanKeepJob::class.java))
                    .setPeriodic(15 * 60_000L)
                    .setPersisted(true)
                    .build()
            )
        }
    }
}
