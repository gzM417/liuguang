package com.nebula.halox;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.net.Uri;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private TextView statusText;
    private TextView batteryStatusText;
    private View statusDot;

    private final Handler handler = new Handler(Looper.getMainLooper());
    // -1 空闲；1 从无障碍页返回后跳电池；2 从电池返回后跳自启动；3 从自启动返回后结束
    private int wizardStep = -1;
    private boolean promptedOnEntry = false;
    private boolean returningFromDemo = false;

    private final Runnable advanceWizardRunnable = new Runnable() {
        @Override
        public void run() {
            if (wizardStep == 1) {
                wizardStep = 2;
                Toast.makeText(MainActivity.this, "第 2 步：加入电池白名单（点允许）", Toast.LENGTH_LONG).show();
                openBatteryWhitelist();
            } else if (wizardStep == 2) {
                wizardStep = 3;
                Toast.makeText(MainActivity.this, "第 3 步：开启自启动和后台活动", Toast.LENGTH_LONG).show();
                openAutoStartSettings();
            } else if (wizardStep == 3) {
                wizardStep = -1;
                showWizardDoneDialog();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        statusText = findViewById(R.id.statusText);
        batteryStatusText = findViewById(R.id.batteryStatusText);
        statusDot = findViewById(R.id.statusDot);
        Button btnEnable = findViewById(R.id.btnEnable);
        Button btnWizard = findViewById(R.id.btnWizard);
        Button btnDemo = findViewById(R.id.btnDemo);
        Button btnBattery = findViewById(R.id.btnBattery);
        Button btnAutoStart = findViewById(R.id.btnAutoStart);
        Button btnProtect = findViewById(R.id.btnProtect);

        // 打开应用即启动独立普通前台保活服务与周期保活任务（绝不显式启动无障碍服务本身）
        BootReceiver.startKeepAlive(this);

        btnEnable.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAccessibilitySettings();
            }
        });

        btnWizard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startWizard();
            }
        });

        btnBattery.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openBatteryWhitelist();
            }
        });

        btnAutoStart.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAutoStartSettings();
            }
        });

        btnProtect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openProtectSettings();
            }
        });

        btnDemo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                returningFromDemo = true;
                startActivity(new Intent(MainActivity.this, DemoActivity.class));
            }
        });

        Button btnDonate = findViewById(R.id.btnDonate);
        btnDonate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, DonationActivity.class));
            }
        });

        requestNotificationPermissionIfNeeded();
    }

    private void requestNotificationPermissionIfNeeded() {
        // 6.4：麦克风权限——实时读音量驱动光带脉动（小艺占用麦克风读到静音时自动退回面板声纹节奏）
        try {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 101);
            }
        } catch (Exception ignored) {
        }
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 100);
                }
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStatus();
        handler.removeCallbacks(advanceWizardRunnable);

        if (wizardStep > 0) {
            handler.postDelayed(advanceWizardRunnable, 600L);
            return;
        }
        if (returningFromDemo) {
            returningFromDemo = false;
            return;
        }
        // 进入软件直接弹防掉线设置面板（6.2 起无需任何检查）
        if (!promptedOnEntry) {
            promptedOnEntry = true;
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!isFinishing()) showEntrySetupDialog();
                }
            }, 500L);
        }
    }

    private void showEntrySetupDialog() {
        String statusLine = (isServiceEnabled() ? "✓ 无障碍已开启" : "✗ 无障碍未开启（或被系统关闭）")
                + "\n" + (isIgnoringBatteryOpt() ? "✓ 已加入电池白名单" : "✗ 未加入电池白名单");
        final String[] items = new String[]{
                "① 开启 / 重开无障碍服务（直达设置）",
                "② 加入电池优化白名单（防后台被杀）",
                "③ 开启自启动与后台活动",
                "④ 后台保护 / 电池详情设置"
        };
        new AlertDialog.Builder(this)
                .setTitle("进入软件先完成防掉线设置")
                .setMessage(statusLine + "\n\n点下面任意一项可直接跳转对应设置页：")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        dialog.dismiss();
                        if (which == 0) openAccessibilitySettings();
                        else if (which == 1) openBatteryWhitelist();
                        else if (which == 2) openAutoStartSettings();
                        else openProtectSettings();
                    }
                })
                .setPositiveButton("按顺序自动跳转", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        startWizard();
                    }
                })
                .setNegativeButton("进入主页", null)
                .show();
    }

    private void showWizardDoneDialog() {
        new AlertDialog.Builder(this)
                .setTitle("基础三项已跳转完成")
                .setMessage("最后建议再检查两处：\n1. 在「应用启动管理 → 流光」里手动打开：允许自启动、允许关联启动、允许后台活动\n2. 回桌面进多任务界面，下拉流光卡片加锁，防止后台清理关掉无障碍。")
                .setPositiveButton("去后台保护设置", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        openProtectSettings();
                    }
                })
                .setNegativeButton("完成", null)
                .show();
    }

    private void startWizard() {
        wizardStep = 1;
        openAccessibilitySettings();
    }

    private void openAccessibilitySettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }

    private void openBatteryWhitelist() {
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }

    private void openAutoStartSettings() {
        // 直接尝试启动目标页面（捕获 ActivityNotFoundException），比 resolveActivity 更不容易被包可见性拦截
        ComponentName[] candidates = new ComponentName[]{
                new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                new ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
                new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
                // 小米
                new ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                // OPPO / 一加 / realme
                new ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                new ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
                new ComponentName("com.heytap.safecenter", "com.heytap.safecenter.permission.startup.StartupAppListActivity"),
                // vivo / iQOO
                new ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                new ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                // 魅族
                new ComponentName("com.meizu.safe", "com.meizu.safe.permission.SmartPermissionActivity")
        };
        for (ComponentName cn : candidates) {
            try {
                Intent intent = new Intent();
                intent.setComponent(cn);
                intent.putExtra("packageName", getPackageName());
                intent.putExtra("pkg", getPackageName());
                startActivity(intent);
                return;
            } catch (Exception ignored) {
            }
        }
        try {
            Intent intent = new Intent("huawei.intent.action.HSM_BOOTAPP_MANAGER");
            startActivity(intent);
            return;
        } catch (Exception ignored) {
        }
        openAppDetailSettings();
    }

    private void openProtectSettings() {
        ComponentName[] candidates = new ComponentName[]{
                new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
                new ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.optimize.process.ProtectActivity")
        };
        for (ComponentName cn : candidates) {
            try {
                Intent intent = new Intent();
                intent.setComponent(cn);
                startActivity(intent);
                return;
            } catch (Exception ignored) {
            }
        }
        openAppDetailSettings();
    }

    private void openAppDetailSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception ignored) {
        }
    }

    private boolean isServiceEnabled() {
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) return false;
            String me = getPackageName() + "/" + EdgeAccessibilityService.class.getName();
            String shortMe = getPackageName() + "/.EdgeAccessibilityService";
            return enabled.contains(me) || enabled.contains(shortMe);
        } catch (Exception e) {
            return false;
        }
    }

    private void updateStatus() {
        boolean on = isServiceEnabled();
        statusDot.setBackgroundResource(on ? R.drawable.dot_on : R.drawable.dot_off);
        statusText.setText(on ? "无障碍服务：已开启" : "无障碍服务：未开启（点此按钮去开启）");
        if (batteryStatusText != null) {
            batteryStatusText.setText(isIgnoringBatteryOpt()
                    ? "电池白名单：已加入（后台不易被杀）"
                    : "电池白名单：未加入（建议加入，防止后台被杀）");
        }
    }

    private boolean isIgnoringBatteryOpt() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }
}
