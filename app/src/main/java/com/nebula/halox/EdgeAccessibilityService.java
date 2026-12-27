package com.nebula.halox;

import android.accessibilityservice.AccessibilityService;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.List;

/**
 * 小艺唤醒跑马灯服务（4.0 强退出保证版）：
 * 1. 无障碍事件本身不再刷新“静默计时器”，杜绝小艺声纹/光标动画每 80ms 续命导致永不退出
 * 2. 文本快照先去掉数字、标点、空白，再对“本会话已见过的归一化文本”去重：
 *    只有真正出现了新文字才续期；计时器跳字、声纹来回切、光标闪动都不会续命
 * 3. 一旦 beginExit() 开始淡出，不再接受任何“恢复/复活”事件，650ms 淡出 + 硬移除必定完成
 * 4. 退出后 2.5 秒冷却期内拒绝一切重亮，防止小艺关闭窗口的收尾动画把灯重新点亮
 * 5. 小艺窗口关闭或切回桌面/其它应用：窗口核查确认后立即退出
 */
public class EdgeAccessibilityService extends AccessibilityService {

    private static final String OWN_PKG = "com.nebula.halox";

    // 最短展示时长（保证从电源键扩散的入场波完整播完）
    private static final long MIN_SHOW_MS = 1200L;
    private static final long START_GRACE_FOREGROUND_MS = 2000L;
    // 没有任何“新文字出现”满 2.2 秒即退出（流式打字每几百毫秒有新字，绝不会误触发；
    // 而声纹循环、计时器数字跳变、光标闪烁、动画帧切换都不会算作新文字）
    private static final long QUIET_NO_NEW_TEXT_MS = 2200L;
    // 处于“思考中/生成中”等明确思考态：给 6 秒思考宽限，超过仍无新文字也退出
    private static final long QUIET_THINKING_MS = 6000L;
    // 从未读到过任何文字（小艺窗口还没加载出内容）时，最长 5 秒必退
    private static final long QUIET_NO_TEXT_MS = 5000L;
    // 会话绝对硬上限
    private static final long MAX_SESSION_MS = 90000L;
    // 退出后冷却期：0.5 秒内拒绝重亮（防止关闭收尾动画误触发，同时允许上滑打断后立刻重新唤醒）
    private static final long RESTART_COOLDOWN_MS = 500L;
    private static final long POLL_INTERVAL_MS = 300L;

    // 明确处于“正在思考/生成”的关键词（答完播报时这些词通常已消失）
    private static final String[] THINKING_KEYWORDS = new String[]{
            "思考中", "正在思考", "深度思考", "生成中", "正在生成", "正在理解", "理解中"
    };

    private WindowManager windowManager;
    private EdgeGlowView glowView;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean sessionActive = false;
    private boolean stopping = false;
    private long sessionStartMs = 0L;
    private long lastNewTextMs = 0L;      // 最近一次出现“新归一化文本”的时间
    private long lastRawChangeMs = 0L;    // 最近一次原始文本有任何变化的时间（含数字跳动）
    private long lastSessionEndMs = 0L;
    private boolean sawXiaoyiWindow = false;
    private int noXyPolls = 0;

    private boolean hasEverNewText = false;
    private String lastRawText = "";
    private final HashSet<String> seenTexts = new HashSet<>();

    // 记录本次唤醒前后的类名特征，用于区分「电源键唤醒」与「语音唤醒」
    private String recentXyClasses = "";
    private long lastXyClassTimeMs = 0L;
    private long lastSystemUiWinEventMs = 0L;

    // 6.3：声纹能量驱动——小艺面板事件越密、文字越新，能量越高：光带变宽变大并脉动；安静时变窄变慢
    private long evWindowStartMs = 0L;
    private int evWindowCount = 0;
    // 6.4：真麦克风音量驱动（权限被拒或小艺独占麦克风读到静音时，自动退回面板声纹节奏）
    private volatile float micLevel = 0f;
    private volatile boolean micRunning = false;

    private boolean screenReceiverRegistered = false;
    private final BroadcastReceiver screenOffReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                removeOverlayNow();
            }
        }
    };

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!sessionActive) return;
            tickSession();
            if (sessionActive) {
                handler.postDelayed(this, POLL_INTERVAL_MS);
            }
        }
    };

    private final Runnable verifyForegroundRunnable = new Runnable() {
        @Override
        public void run() {
            if (!sessionActive || stopping) return;
            long now = SystemClock.uptimeMillis();
            WindowCheck wc = checkXiaoyiWindows();
            recycleRoot(wc.textRoot);
            wc.textRoot = null;
            if (wc.rootIsXiaoyi || wc.xiaoyiWindowCount > 0) {
                sawXiaoyiWindow = true;
                noXyPolls = 0;
                return;
            }
            if (now - sessionStartMs > START_GRACE_FOREGROUND_MS) {
                beginExit();
            }
        }
    };

    private final Runnable tryStartSessionRunnable = new Runnable() {
        @Override
        public void run() {
            if (sessionActive || stopping) return;
            long now = SystemClock.uptimeMillis();
            if (now - lastSessionEndMs < RESTART_COOLDOWN_MS) return;
            WindowCheck wc = checkXiaoyiWindows();
            recycleRoot(wc.textRoot);
            wc.textRoot = null;
            // 核实屏幕上确实存在小艺窗口才点亮，避免后台残留事件误开灯
            if (wc.xiaoyiWindowCount > 0 || wc.rootIsXiaoyi) {
                startSession();
            }
        }
    };

    private final Runnable forceRemoveRunnable = new Runnable() {
        @Override
        public void run() {
            removeOverlayNow();
        }
    };

    // 上滑打断/关闭小艺后的快速熄灭检查：第一阶段 70ms 检查，若疑似消失 120ms 后复查确认即硬移除
    private final Runnable quickCheckStage2Runnable = new Runnable() {
        @Override
        public void run() {
            if (!sessionActive || stopping) return;
            WindowCheck wc = checkXiaoyiWindows();
            recycleRoot(wc.textRoot);
            if (wc.xiaoyiWindowCount == 0 && !wc.rootIsXiaoyi) {
                // 小艺窗口已经消失：直接移除光效，不再走淡出和文字超时
                removeOverlayNow();
            }
        }
    };

    private final Runnable quickCheckStage1Runnable = new Runnable() {
        @Override
        public void run() {
            if (!sessionActive || stopping) return;
            WindowCheck wc = checkXiaoyiWindows();
            recycleRoot(wc.textRoot);
            if (wc.xiaoyiWindowCount == 0 && !wc.rootIsXiaoyi) {
                handler.removeCallbacks(quickCheckStage2Runnable);
                handler.postDelayed(quickCheckStage2Runnable, 120L);
            }
        }
    };

    private void scheduleQuickGoneCheck() {
        if (!sessionActive || stopping) return;
        handler.removeCallbacks(quickCheckStage1Runnable);
        handler.removeCallbacks(quickCheckStage2Runnable);
        handler.postDelayed(quickCheckStage1Runnable, 70L);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            KeepAliveJobService.schedule(this);
            KeepAliveService.start(this);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        buildAssistantPackages();
        try {
            KeepAliveService.start(this);
        } catch (Exception ignored) {
        }
        try {
            KeepAliveJobService.schedule(this);
        } catch (Exception ignored) {
        }
        try {
            if (!screenReceiverRegistered) {
                IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
                if (Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(screenOffReceiver, f, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    registerReceiver(screenOffReceiver, f);
                }
                screenReceiverRegistered = true;
            }
        } catch (Exception ignored) {
        }
    }

    private boolean isXiaoyiPackage(String pkg) {
        if (pkg == null || pkg.equals(OWN_PKG)) return false;
        // 三星（侧屏闪光）/ vivo、iQOO（跑马灯氛围光效）自带跑马灯，按需求跳过不适配
        if (isNativeGlowBrand(pkg)) return false;
        if (assistantPkgs.contains(pkg)) return true;
        if (pkg.equals("com.huawei.vassistant")
                || pkg.equals("com.huawei.hmos.vassistant")
                || pkg.equals("com.huawei.hiassistant")
                || pkg.equals("com.huawei.hiassistant.ui")
                || pkg.equals("com.huawei.android.assistant")) {
            return true;
        }
        if (pkg.contains("vassistant") || pkg.contains("hiassistant")) return true;
        return (pkg.startsWith("com.huawei.") || pkg.startsWith("com.hihonor."))
                && pkg.contains("assistant")
                && !pkg.contains("settings");
    }

    // 多品牌适配：已知助手包 + 通用 VoiceInteractionService 查询兜底
    private final Set<String> assistantPkgs = new HashSet<>();

    private static boolean isNativeGlowBrand(String pkg) {
        return pkg.startsWith("com.samsung.") || pkg.startsWith("com.vivo.") || pkg.startsWith("com.iqoo.");
    }

    private void buildAssistantPackages() {
        assistantPkgs.clear();
        String[] known = new String[]{
                "com.miui.voiceassist",        // 小米 小爱同学
                "com.heytap.speechassist",     // OPPO/一加/realme Breeno
                "com.coloros.speechassist",
                "com.oppo.speechassist",
                "com.meizu.voiceassist",       // 魅族 Aicy
                "com.meizu.aicy.voice",
                "com.huawei.vassistant",
                "com.huawei.hmos.vassistant",
                "com.hihonor.vassistant"
        };
        for (String p : known) assistantPkgs.add(p);
        try {
            java.util.List<android.content.pm.ResolveInfo> list = getPackageManager()
                    .queryIntentServices(new Intent("android.service.voice.VoiceInteractionService"), 0);
            if (list != null) {
                for (android.content.pm.ResolveInfo ri : list) {
                    if (ri.serviceInfo != null && ri.serviceInfo.packageName != null) {
                        String p = ri.serviceInfo.packageName;
                        if (!isNativeGlowBrand(p)) assistantPkgs.add(p);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private boolean isSystemNoisePackage(String pkg) {
        if (pkg == null) return true;
        return pkg.equals("com.android.systemui")
                || pkg.equals("com.huawei.systemmanager")
                || pkg.equals(OWN_PKG);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        long now = SystemClock.uptimeMillis();

        if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            if (sessionActive && !stopping) {
                // 上滑关闭小艺时窗口列表变化：快速检查小艺是否已消失
                scheduleQuickGoneCheck();
                handler.removeCallbacks(pollRunnable);
                handler.postDelayed(pollRunnable, 200L);
            } else if (!sessionActive && now - lastSessionEndMs >= RESTART_COOLDOWN_MS) {
                // 窗口列表变化（含小艺悬浮窗弹出）：核实真有小艺窗口再亮
                handler.removeCallbacks(tryStartSessionRunnable);
                handler.postDelayed(tryStartSessionRunnable, 120L);
            }
            return;
        }

        CharSequence pkgCs = event.getPackageName();
        String pkg = pkgCs == null ? "" : pkgCs.toString();
        if (OWN_PKG.equals(pkg)) return;

        if ("com.android.systemui".equals(pkg) && type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastSystemUiWinEventMs = now;
        }

        if (isXiaoyiPackage(pkg)) {
            // 正在淡出：一律忽略，绝不恢复灯光
            if (stopping) return;
            if (sessionActive) evWindowCount++;
            // 只收集「窗口状态变化」事件的窗口类名（Activity 窗口类名含 Activity，悬浮窗类名是 View/FrameLayout），
            // 避免子 View 文本刷新事件污染唤醒来源判断。
            CharSequence clsCs = event.getClassName();
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && clsCs != null) {
                String clsFull = clsCs.toString();
                if (!clsFull.contains("EdgeGlowView")) {
                    String simple = clsFull.contains(".") ? clsFull.substring(clsFull.lastIndexOf('.') + 1) : clsFull;
                    if (now - lastXyClassTimeMs > 1500L) recentXyClasses = "";
                    lastXyClassTimeMs = now;
                    if (recentXyClasses.length() < 200 && !recentXyClasses.contains(simple + ";")) {
                        recentXyClasses += simple + ";";
                    }
                }
            }
            if (sessionActive && type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                scheduleQuickGoneCheck();
            }
            if (!sessionActive) {
                if (now - lastSessionEndMs < RESTART_COOLDOWN_MS) return;
                // 冷启动接受所有小艺相关事件类型（含内容变化和文本变化），
                // 因为后台唤醒时系统可能只发内容事件而非窗口状态事件。
                // tryStartSessionRunnable 会核实屏幕确实存在小艺窗口才点亮，不会误触发。
                handler.removeCallbacks(tryStartSessionRunnable);
                handler.postDelayed(tryStartSessionRunnable, 120L);
            }
            // 会话进行中不在这里刷新任何计时器，统一交给 tickSession 的文本去重判断
            return;
        }

        // 其它应用窗口切到前台（桌面、微信等）：确认小艺是否已关闭/退到后台
        if (sessionActive && !stopping && type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (pkg.equals("com.android.systemui") && isKeyguardEvent(event)) {
                removeOverlayNow();
                return;
            }
            if (!isSystemNoisePackage(pkg)) {
                scheduleQuickGoneCheck();
                handler.removeCallbacks(verifyForegroundRunnable);
                handler.postDelayed(verifyForegroundRunnable, 150L);
            } else if (pkg.equals("com.android.systemui")) {
                // 桌面手势上滑返回桌面/关闭悬浮窗会经过 SystemUI
                scheduleQuickGoneCheck();
            }
        }
    }

    private boolean isKeyguardEvent(AccessibilityEvent event) {
        CharSequence cls = event.getClassName();
        if (cls == null) return false;
        String s = cls.toString().toLowerCase();
        return s.contains("keyguard") || s.contains("lockscreen");
    }



    private void startSession() {
        long now = SystemClock.uptimeMillis();
        sessionActive = true;
        stopping = false;
        sessionStartMs = now;
        lastNewTextMs = now;
        lastRawChangeMs = now;
        sawXiaoyiWindow = false;
        noXyPolls = 0;
        hasEverNewText = false;
        lastRawText = readXiaoyiTextNow();
        seenTexts.clear();
        String initNorm = normalizeForCompare(lastRawText);
        if (initNorm.length() >= 2) {
            seenTexts.add(initNorm);
        }

        ensureOverlay();
        WindowCheck statWc = checkXiaoyiWindows();
        recycleRoot(statWc.textRoot);
        statWc.textRoot = null;
        // 6.3：一律从右侧电源键位置扩散，不做任何来源检测
        if (glowView != null) {
            glowView.setActivityLevel(0.55f);
            glowView.startWave(false);
        }

        handler.removeCallbacks(pollRunnable);
        handler.removeCallbacks(forceRemoveRunnable);
        handler.removeCallbacks(verifyForegroundRunnable);
        handler.removeCallbacks(tryStartSessionRunnable);
        handler.removeCallbacks(quickCheckStage1Runnable);
        handler.removeCallbacks(quickCheckStage2Runnable);
        handler.postDelayed(pollRunnable, POLL_INTERVAL_MS);
        // 6.4：能量驱动（麦克风音量 + 面板声纹节奏）与麦克风采集
        evWindowStartMs = SystemClock.uptimeMillis();
        evWindowCount = 0;
        handler.removeCallbacks(energyRunnable);
        handler.postDelayed(energyRunnable, 90L);
        startMic();
    }

    /** 6.3/6.4：每 90ms 综合麦克风音量与面板声纹节奏，驱动光带宽度/亮度/流速 */
    private final Runnable energyRunnable = new Runnable() {
        @Override
        public void run() {
            if (!sessionActive || stopping || glowView == null) return;
            long now = SystemClock.uptimeMillis();
            long winMs = now - evWindowStartMs;
            float rate = winMs > 0 ? evWindowCount * 1000f / winMs : 0f;
            evWindowStartMs = now;
            evWindowCount = 0;
            float target = 0.30f + Math.min(0.45f, rate * 0.045f);
            if (now - lastNewTextMs < 800L) target = Math.max(target, 0.95f);
            // 真麦克风：声音越大光带越宽越大，随说话自然一大一小
            target = Math.max(target, 0.30f + 0.70f * micLevel);
            glowView.setActivityLevel(target);
            handler.postDelayed(this, 90L);
        }
    };

    private void startMic() {
        if (micRunning) return;
        try {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        } catch (Exception e) {
            return;
        }
        micRunning = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                micLoop();
            }
        }, "halox-mic");
        t.start();
    }

    private void micLoop() {
        AudioRecord rec = null;
        try {
            int rate = 16000;
            int min = AudioRecord.getMinBufferSize(rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) min = 4096;
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 3200));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                rec.release();
                micRunning = false;
                return;
            }
            rec.startRecording();
            short[] buf = new short[800]; // 50ms 一帧
            while (micRunning) {
                int n = rec.read(buf, 0, buf.length);
                if (n <= 0) continue;
                double sum = 0;
                for (int i = 0; i < n; i++) {
                    double s = buf[i];
                    sum += s * s;
                }
                float rms = (float) Math.sqrt(sum / n);
                // 小艺独占麦克风时系统只发静音数据（rms≈0）→ 置 0，自动由面板节奏兜底
                micLevel = rms < 30f ? 0f : Math.min(1f, rms / 2200f);
            }
        } catch (Exception ignored) {
        } finally {
            try {
                if (rec != null) {
                    rec.stop();
                    rec.release();
                }
            } catch (Exception ignored) {
            }
            micRunning = false;
            micLevel = 0f;
        }
    }

    private void stopMic() {
        micRunning = false;
        micLevel = 0f;
    }

    private static String simpleName(String full) {
        if (full == null || full.length() == 0) return "";
        return full.contains(".") ? full.substring(full.lastIndexOf('.') + 1) : full;
    }

    private void ensureOverlay() {
        if (windowManager == null) {
            windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        }
        if (glowView != null) return;
        try {
            EdgeGlowView view = new EdgeGlowView(this);
            view.setOnExitListener(new EdgeGlowView.OnExitListener() {
                @Override
                public void onExitFinished() {
                    if (stopping) {
                        removeOverlayNow();
                    }
                }
            });
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1
                            ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.START;
            params.alpha = 1.0f;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                params.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                params.setFitInsetsTypes(0);
            }
            windowManager.addView(view, params);
            glowView = view;
        } catch (Exception e) {
            glowView = null;
            sessionActive = false;
        }
    }

    /** 把文本里的数字、空白、标点、符号全部剥离，只保留中英文汉字/字母，消除计时器与光标闪烁干扰 */
    static String normalizeForCompare(String raw) {
        if (raw == null || raw.length() == 0) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FA5) {
                sb.append(c);
            } else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                sb.append(Character.toLowerCase(c));
            }
            if (sb.length() >= 1600) break;
        }
        return sb.toString();
    }

    private void tickSession() {
        long now = SystemClock.uptimeMillis();
        WindowCheck wc = checkXiaoyiWindows();

        String raw = null;
        if (wc.textRoot != null) {
            raw = readWindowText(wc.textRoot); // 内部回收 root
            wc.textRoot = null;
        }

        boolean newContentArrived = false;
        boolean rawChangedOnly = false;
        if (raw != null) {
            if (!raw.equals(lastRawText)) {
                lastRawText = raw;
                lastRawChangeMs = now;
                rawChangedOnly = true;
            }
            String norm = normalizeForCompare(raw);
            if (norm.length() >= 2 && !seenTexts.contains(norm)) {
                if (seenTexts.size() > 2500) seenTexts.clear();
                seenTexts.add(norm);
                lastNewTextMs = now;
                hasEverNewText = true;
                newContentArrived = true;
            }
        }

        if (glowView != null && !stopping) {
            if (newContentArrived) glowView.pulse();
        }

        // 1) 窗口存在性统计与退出
        if (wc.xiaoyiWindowCount > 0 || wc.rootIsXiaoyi) {
            sawXiaoyiWindow = true;
            noXyPolls = 0;
        } else {
            noXyPolls++;
        }

        long aliveFor = now - sessionStartMs;
        // 会话期间明确见过小艺窗口，现在连续 4 次轮询（约 1.2 秒）彻底消失 → 立即退出
        if (aliveFor > START_GRACE_FOREGROUND_MS && sawXiaoyiWindow && noXyPolls >= 4) {
            beginExit();
            return;
        }

        // 2) 文本静默退出（只受“真正的新文字”影响，动画循环最多拖慢几秒，绝不无限续命）
        if (!stopping && aliveFor >= MIN_SHOW_MS) {
            long threshold = containsThinkingKeyword(lastRawText) ? QUIET_THINKING_MS : QUIET_NO_NEW_TEXT_MS;
            boolean timedOut;
            if (!hasEverNewText) {
                // 一直没出现过新文字：如果完全没读到字，给 5 秒加载宽限；读到字但没新内容，按 threshold 退出
                timedOut = (now - lastNewTextMs) >= (lastRawText.length() == 0 ? QUIET_NO_TEXT_MS : threshold);
            } else {
                timedOut = (now - lastNewTextMs) >= threshold;
            }
            if (timedOut) {
                beginExit();
                return;
            }
        }

        // 3) 绝对上限兜底
        if (aliveFor >= MAX_SESSION_MS) {
            beginExit();
        }
    }

    private boolean containsThinkingKeyword(String text) {
        if (text == null) return false;
        for (String k : THINKING_KEYWORDS) {
            if (text.contains(k)) return true;
        }
        return false;
    }

    private static class WindowCheck {
        boolean rootIsXiaoyi = false;
        int xiaoyiWindowCount = 0;
        int activityWindowCount = 0;
        float maxHeightFrac = 0f;
        String titles = "";
        String rootClasses = "";
        String winTypes = "";
        AccessibilityNodeInfo textRoot = null;
    }

    private WindowCheck checkXiaoyiWindows() {
        WindowCheck wc = new WindowCheck();
        AccessibilityNodeInfo activeRoot = null;
        AccessibilityNodeInfo bestWindowRoot = null;

        try {
            activeRoot = getRootInActiveWindow();
        } catch (Exception ignored) {
        }
        if (activeRoot != null) {
            CharSequence p = activeRoot.getPackageName();
            String rootPkg = p != null ? p.toString() : null;
            wc.rootIsXiaoyi = isXiaoyiPackage(rootPkg);
        }

        try {
            List<AccessibilityWindowInfo> wins = getWindows();
            if (wins != null) {
                for (AccessibilityWindowInfo w : wins) {
                    if (w == null) continue;
                    try {
                        Rect bounds = new Rect();
                        w.getBoundsInScreen(bounds);
                        if (bounds.isEmpty()) continue;
                        AccessibilityNodeInfo wRoot = w.getRoot();
                        String wPkg = null;
                        if (wRoot != null && wRoot.getPackageName() != null) {
                            wPkg = wRoot.getPackageName().toString();
                        }
                        CharSequence title = w.getTitle();
                        boolean titleXy = title != null
                                && (title.toString().contains("小艺") || title.toString().contains("智慧助手"));

                        if (isXiaoyiPackage(wPkg) || titleXy) {
                            wc.xiaoyiWindowCount++;
                            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                                wc.activityWindowCount++;
                            }
                            if (!wc.winTypes.contains(w.getType() + ";")) {
                                wc.winTypes += w.getType() + ";";
                            }
                            if (wRoot != null && wRoot.getClassName() != null) {
                                String rc = simpleName(wRoot.getClassName().toString());
                                if (rc.length() > 0 && !wc.rootClasses.contains(rc + ";")) {
                                    wc.rootClasses += rc + ";";
                                }
                            }
                            if (title != null && title.length() > 0) {
                                String ts = title.toString();
                                if (!wc.titles.contains(ts + ";")) wc.titles += ts + ";";
                            }
                            float screenH = getResources().getDisplayMetrics().heightPixels;
                            if (screenH > 0) {
                                float hf = bounds.height() / screenH;
                                if (hf > wc.maxHeightFrac) wc.maxHeightFrac = hf;
                            }
                            if (wRoot != null) {
                                if (bestWindowRoot == null || w.isActive() || w.isFocused()) {
                                    recycleNode(bestWindowRoot);
                                    bestWindowRoot = wRoot;
                                    wRoot = null;
                                }
                            }
                        }
                        recycleNode(wRoot);
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }

        if (wc.rootIsXiaoyi && activeRoot != null) {
            wc.textRoot = activeRoot;
            recycleNode(bestWindowRoot);
        } else {
            recycleNode(activeRoot);
            wc.textRoot = bestWindowRoot;
        }
        return wc;
    }

    private String readXiaoyiTextNow() {
        WindowCheck wc = checkXiaoyiWindows();
        String s = wc.textRoot != null ? readWindowText(wc.textRoot) : null;
        wc.textRoot = null;
        recycleNode(wc.textRoot);
        return s != null ? s : "";
    }

    private String readWindowText(AccessibilityNodeInfo root) {
        if (root == null) return null;
        StringBuilder sb = new StringBuilder(512);
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.addLast(root);
        int visited = 0;

        try {
            while (!queue.isEmpty() && visited < 180 && sb.length() < 6000) {
                AccessibilityNodeInfo cur = queue.pollFirst();
                if (cur == null) continue;
                visited++;
                try {
                    CharSequence t = cur.getText();
                    if (t != null && t.length() > 0) {
                        sb.append(t).append('|');
                    }
                    CharSequence d = cur.getContentDescription();
                    if (d != null && d.length() > 0) {
                        sb.append(d).append('|');
                    }
                    int cc = cur.getChildCount();
                    for (int i = 0; i < cc && queue.size() < 260; i++) {
                        AccessibilityNodeInfo child = cur.getChild(i);
                        if (child != null) queue.addLast(child);
                    }
                } catch (Exception ignored) {
                } finally {
                    if (cur != root) recycleNode(cur);
                }
            }
        } finally {
            while (!queue.isEmpty()) {
                recycleNode(queue.pollFirst());
            }
            recycleNode(root);
        }
        return sb.toString();
    }

    private void recycleRoot(AccessibilityNodeInfo node) {
        recycleNode(node);
    }

    private void recycleNode(AccessibilityNodeInfo node) {
        if (node != null && Build.VERSION.SDK_INT < 33) {
            try {
                node.recycle();
            } catch (Exception ignored) {
            }
        }
    }

    private void beginExit() {
        if (!sessionActive || stopping) return;
        stopping = true;
        lastSessionEndMs = SystemClock.uptimeMillis();
        handler.removeCallbacks(pollRunnable);
        handler.removeCallbacks(verifyForegroundRunnable);
        handler.removeCallbacks(tryStartSessionRunnable);
        handler.removeCallbacks(quickCheckStage1Runnable);
        handler.removeCallbacks(quickCheckStage2Runnable);

        if (glowView == null) {
            removeOverlayNow();
            return;
        }
        glowView.startExit();
        // 兜底硬移除：确保即便动画帧未跑，也最多 1 秒后彻底从 WindowManager 移除
        handler.removeCallbacks(forceRemoveRunnable);
        handler.postDelayed(forceRemoveRunnable, 850L);
    }

    private void removeOverlayNow() {
        handler.removeCallbacks(pollRunnable);
        handler.removeCallbacks(forceRemoveRunnable);
        handler.removeCallbacks(verifyForegroundRunnable);
        handler.removeCallbacks(tryStartSessionRunnable);
        handler.removeCallbacks(quickCheckStage1Runnable);
        handler.removeCallbacks(quickCheckStage2Runnable);

        sessionActive = false;
        stopping = false;
        handler.removeCallbacks(energyRunnable);
        stopMic();
        lastSessionEndMs = SystemClock.uptimeMillis();

        if (glowView != null) {
            EdgeGlowView v = glowView;
            glowView = null;
            v.setOnExitListener(null);
            try {
                if (windowManager != null) windowManager.removeView(v);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void onInterrupt() {
        removeOverlayNow();
    }

    @Override
    public void onDestroy() {
        removeOverlayNow();
        if (screenReceiverRegistered) {
            try {
                unregisterReceiver(screenOffReceiver);
            } catch (Exception ignored) {
            }
            screenReceiverRegistered = false;
        }
        super.onDestroy();
    }
}
