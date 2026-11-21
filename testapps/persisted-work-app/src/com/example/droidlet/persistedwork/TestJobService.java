package com.example.droidlet.persistedwork;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.util.Log;

public class TestJobService extends JobService {
    @Override
    public boolean onStartJob(JobParameters params) {
        Log.i(MainActivity.TAG, "job started id=" + params.getJobId());
        jobFinished(params, false);
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
