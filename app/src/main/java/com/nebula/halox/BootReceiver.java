package com.nebula.halox;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 开机自启动接收器：手机开机（含华为快速开机）后自动拉起流光后台保活服务。
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            // 覆盖安装后无需重新手动开启也能恢复保活
            startKeepAlive(context);
        }
    }

    public static void startKeepAlive(Context context) {
        // 只启动独立的普通前台服务，绝不显式 startService 无障碍服务本身（否则系统可能解绑或关闭无障碍）
        KeepAliveService.start(context);
        try {
            KeepAliveJobService.schedule(context);
        } catch (Exception ignored) {
        }
    }
}
