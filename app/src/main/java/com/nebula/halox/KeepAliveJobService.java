package com.nebula.halox;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 周期性保活任务：即使进程被系统清理，也会定期唤醒并重新拉起前台保活服务。
 * setPersisted(true) 让该任务在手机重启后依然保留。
 */
public class KeepAliveJobService extends JobService {

    private static final int JOB_ID = 77001;
    private static final long INTERVAL_MS = 15L * 60L * 1000L; // 系统允许的最短周期 15 分钟

    public static void schedule(Context context) {
        if (Build.VERSION.SDK_INT < 21) return;
        try {
            JobScheduler js = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            JobInfo existing = js.getPendingJob(JOB_ID);
            if (existing != null) return; // 已存在不重复注册
            ComponentName cn = new ComponentName(context, KeepAliveJobService.class);
            JobInfo.Builder b = new JobInfo.Builder(JOB_ID, cn)
                    .setPeriodic(INTERVAL_MS)
                    .setPersisted(true);
            js.schedule(b.build());
        } catch (Exception ignored) {
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        try {
            BootReceiver.startKeepAlive(getApplicationContext());
        } catch (Exception ignored) {
        }
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
