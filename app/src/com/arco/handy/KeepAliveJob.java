package com.arco.handy;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** JobScheduler 周期任务，15 分钟检查一次（保活第 4 层，进程被杀也会跑） */
public class KeepAliveJob extends JobService {
    @Override
    public boolean onStartJob(JobParameters p) {
        PrintService.startFromPrefs(this);
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters p) {
        return false;
    }
}
