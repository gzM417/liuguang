package com.nebula.halox;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.RoundedCorner;
import android.view.View;
import android.view.WindowInsets;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/**
 * 苹果 Siri 风霓虹极光贴边光（多层高斯钟形光晕版）：
 * 1. 圆角路径细源光带 + 多级联盒式模糊（中心极限定理逼近高斯钟形）：
 *    截面呈圆润山峰状向屏幕内无限平滑消散，没有内侧“相框墙”线、没有圆角切角暗影、没有突兀细线。
 * 2. 梦幻极光色板（冰青、电光蓝、紫罗兰、品红粉、桃粉），不含土味正绿/大黄/正红，相邻过渡纯正不发灰。
 * 3. 色彩持续流动 + 柔和流光波绕屏奔跑，一直变化；保留从右侧电源键位置上下两路扩散入场与会合闭合。
 * 4. 1.2 电源键按压入场：光带先向内压缩，阻尼回弹向外撑开，彩虹白芯在按键附近化开。
 * 5. 退出平滑淡出并 post 回调移除悬浮窗。公开方法签名保持不变。
 */
public class EdgeGlowView extends View {

    public interface OnExitListener {
        void onExitFinished();
    }

    private static final float POWER_BUTTON_Y_RATIO = 0.33f;
    private static final long WAVE_DURATION_MS = 400L;
    private static final long EXIT_DURATION_MS = 620L;
    // 1.2：90ms 压入 + 阻尼回弹，约 780ms 完全稳定；只变形光带，不触碰系统界面
    private static final long SQUEEZE_DURATION_MS = 780L;
    private static final float SQUEEZE_DEPTH_DP = 26f;

    // 一圈 2 组极光色云（整数周期首尾闭合），约 4 秒流转一圈
    private static final float COLOR_LOOPS_PER_RING = 2.0f;
    private static final float COLOR_FLOW_SPEED = 0.27f;
    // 主光浪奔跑速度：约 2 秒绕屏一圈，肉眼清晰可见光在沿边框奔涌
    private static final float RUNNER_SPEED = 0.56f;
    private static final int RUNNER_COUNT = 1;

    // 苹果级 6 色梦幻色板：一圈一次大跨度顺滑渐变，色域相邻不撞色、不发灰不土气
    private static final int[] PAL_HEX = new int[]{
            0x3D9BFF, // 明亮天青蓝
            0x7B61FF, // 电光紫
            0xFF4FC8, // 霓虹品粉
            0xFF6F8E, // 珊瑚桃粉
            0xFF9A7B, // 蜜桃暖杏（带蓝底不黄）
            0x2EE6D6  // 极光湖青（偏蓝不草绿）
    };
    private static final int PAL_SIZE = 1024;
    private static final int[] PAL_R = new int[PAL_SIZE];
    private static final int[] PAL_G = new int[PAL_SIZE];
    private static final int[] PAL_B = new int[PAL_SIZE];

    // 预乘 alpha 查找表：x ∈ [0, 8]，alpha = 250*(1-exp(-x))，平滑渐近无硬拐点
    private static final int[] ALPHA_LUT = new int[2048];

    static {
        int n = PAL_HEX.length;
        for (int i = 0; i < PAL_SIZE; i++) {
            float pos = (i / (float) PAL_SIZE) * n;
            int i0 = ((int) pos) % n;
            int i1 = (i0 + 1) % n;
            float f = pos - (float) Math.floor(pos);
            float s = 0.5f - 0.5f * (float) Math.cos((float) Math.PI * f);
            int c0 = PAL_HEX[i0], c1 = PAL_HEX[i1];
            int r0 = (c0 >> 16) & 255, g0 = (c0 >> 8) & 255, b0 = c0 & 255;
            int r1 = (c1 >> 16) & 255, g1 = (c1 >> 8) & 255, b1 = c1 & 255;
            PAL_R[i] = Math.round(r0 + (r1 - r0) * s);
            PAL_G[i] = Math.round(g0 + (g1 - g0) * s);
            PAL_B[i] = Math.round(b0 + (b1 - b0) * s);
        }
        for (int i = 0; i < ALPHA_LUT.length; i++) {
            double x = (i / (double) (ALPHA_LUT.length - 1)) * 8.0;
            ALPHA_LUT[i] = (int) Math.round(250.0 * (1.0 - Math.exp(-x)));
        }
    }

    private float dp;
    private float insetPx;
    private float cornerRadiusPx;
    private float perimeterPx;
    private float startS;
    private float startSPower;     // 电源键起点路径弧长
    private float startSCharge;    // 充电口起点路径弧长
    private boolean fromChargingPort = true;
    private float screenRadiusHint = 0f;

    private float[] srcX, srcY, srcD, srcSN;
    private int nSrc = 460;

    // 光源画布（带外扩 padding，屏幕边缘外侧的光不被裁切）
    private Bitmap smallBitmap;
    private Canvas smallCanvas;
    private int sw, sh, padX, padY;
    private float scaleX, scaleY;
    private Paint srcPaint;
    private final Path workPath = new Path();

    // 1/4 近层模糊缓冲
    private int[] srcPixels;
    private float[] ar, ag, ab;
    private float[] hr, hg, hb;
    private float[] t1r, t1g, t1b;
    private float[] t2r, t2g, t2b;
    private float[] nearR, nearG, nearB; // 近层高斯色带

    // 1/8 中图缓冲（做宽层高斯柔雾，大幅省算力）
    private int mw, mh, midPad;
    private float[] mr, mg, mb;
    private float[] mhr, mhg, mhb;
    private float[] midAR, midAG, midAB;
    private float[] midBR, midBG, midBB;

    // 输出 Bitmap（与屏幕同比例，尺寸 outW×outH）
    private Bitmap outBitmap;
    private int outW, outH;
    private ByteBuffer outByteBuffer;
    private IntBuffer outIntBuffer;

    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF dstRect = new RectF();

    // 预复用数组，零 GC
    private float[] segR, segG, segB;
    private boolean[] segDraw;

    // 动画状态
    private long waveStartMs = 0L;
    private boolean running = false;
    private boolean exiting = false;
    private long exitStartMs = 0L;
    private float exitProgress = 0f;
    private long lastFrameMs = 0L;
    private long animStartMs = 0L;

    private float lvl = 0.85f;
    private float activityTarget = 0.85f;
    private float pulseBoost = 0f;
    // 6.3：流动相位累加器——说话时流得快、安静时流得慢，变速不跳变
    private float flowTime = 0f;
    private OnExitListener exitListener;
    private boolean exitNotified = false;

    public EdgeGlowView(Context context) {
        super(context);
        init();
    }

    public EdgeGlowView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public EdgeGlowView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs);
        init();
    }

    private void init() {
        dp = getResources().getDisplayMetrics().density;
        setBackgroundColor(Color.TRANSPARENT);
    }

    public void setOnExitListener(OnExitListener listener) {
        this.exitListener = listener;
    }

    public void setActivityLevel(float level) {
        activityTarget = Math.max(0.2f, Math.min(1.0f, level));
    }

    public void pulse() {
        pulseBoost = Math.min(0.35f, pulseBoost + 0.15f);
    }

    public void startWave() {
        startWaveInternal();
    }

    /** 指定本次扩散起点：true=底部充电口，false=右侧电源键 */
    public void startWave(boolean fromCharge) {
        this.fromChargingPort = fromCharge;
        if (dArcField != null && sField != null && perimeterPx > 0f) {
            float ss = fromCharge ? startSCharge : startSPower;
            float p = perimeterPx;
            float half = p * 0.5f;
            for (int i = 0; i < dArcField.length; i++) {
                float ds = (sField[i] - ss) % p;
                if (ds > half) ds -= p;
                if (ds < -half) ds += p;
                dArcField[i] = ds;
            }
        }
        startWaveInternal();
    }

    private void startWaveInternal() {
        long now = System.currentTimeMillis();
        waveStartMs = now;
        animStartMs = now;
        lastFrameMs = now;
        exitStartMs = 0L;
        exitProgress = 0f;
        exiting = false;
        running = true;
        exitNotified = false;
        setVisibility(VISIBLE);
        postInvalidateOnAnimation();
    }

    public void startExit() {
        if (!running || exiting) return;
        exiting = true;
        exitStartMs = System.currentTimeMillis();
        postInvalidateOnAnimation();
    }

    public void cancelExit() {
        if (!exiting) return;
        exiting = false;
        exitNotified = false;
        exitStartMs = 0L;
        postInvalidateOnAnimation();
    }

    public boolean isExiting() {
        return exiting;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        readScreenCornerRadius();
    }

    private void readScreenCornerRadius() {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            try {
                WindowInsets insets = getRootWindowInsets();
                if (insets != null) {
                    RoundedCorner rc = insets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT);
                    if (rc != null && rc.getRadius() > 0) {
                        screenRadiusHint = rc.getRadius();
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        initBuffers(w, h);
    }

    private static float clamp01(float v) { return v < 0f ? 0f : (v > 1f ? 1f : v); }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = clamp01((x - edge0) / (edge1 - edge0));
        return t * t * (3f - 2f * t);
    }

    private static float ringDist(float a, float b) {
        float d = Math.abs(a - b);
        return d > 0.5f ? 1f - d : d;
    }

    /** 电源键按压力度：正数向屏内压入，负数回弹到屏外；阻尼振荡后自然归零。 */
    private float squeezeAt(float sec) {
        float depth = dp * SQUEEZE_DEPTH_DP;
        if (sec < 0f || sec >= SQUEEZE_DURATION_MS / 1000f) return 0f;
        if (sec < 0.09f) return depth * smoothstep(0f, 0.09f, sec);
        float t = sec - 0.09f;
        return depth * (float) (Math.exp(-t * 7.5) * Math.cos(t * 25.0));
    }

    private float runnerAt(float sn, float tSec) {
        float pos = tSec * RUNNER_SPEED;
        pos -= (float) Math.floor(pos);
        float d = ringDist(sn, pos);
        float r1 = (float) Math.exp(-(d * d) / (2f * 0.14f * 0.14f));

        float pos2 = -tSec * 0.26f + 0.42f;
        pos2 -= (float) Math.floor(pos2);
        float d2 = ringDist(sn, pos2);
        float r2 = (float) Math.exp(-(d2 * d2) / (2f * 0.16f * 0.16f));
        return r1 + 0.42f * r2;
    }

    private float toSmallX(float x) { return x * scaleX + padX; }
    private float toSmallY(float y) { return y * scaleY + padY; }

    // ==================== 1D 环形色带 + 2D 解析距离场光晕内核 ====================
    private static final int BAND_N = 1024;
    private final float[] bandR = new float[BAND_N];
    private final float[] bandG = new float[BAND_N];
    private final float[] bandB = new float[BAND_N];
    private final float[] bandTmpR = new float[BAND_N];
    private final float[] bandTmpG = new float[BAND_N];
    private final float[] bandTmpB = new float[BAND_N];

    private float[] dInField;      // 每个输出像素到屏幕物理外沿的向内深度（px），边缘外为负
    private float[] snField;       // 该像素法线投影回边缘路径的弧长比例 [0,1)
    private float[] dArcField;     // 相对 startS 的有向路径距离（用于起点扩散判定）
    private float[] sField;        // 每个输出像素在路径上的原始弧长 s，用于动态切换扩散起点
    private float leftBound, rightBound, topBound, bottomBound;
    private float inL, inR, inT, inB;
    private float c1, c2, c3, c4, c5, c6, c7;

    private void initBuffers(int w, int h) {
        // 1/3 分辨率输出（360×800），只绘制边缘约 130px 环带，色彩与柔光极其细腻，CPU 仅数毫秒
        outW = Math.max(96, Math.round(w / 3f));
        outH = Math.max(96, Math.round(h / 3f));
        scaleX = outW / (float) w;
        scaleY = outH / (float) h;
        padX = 0; padY = 0; sw = outW; sh = outH;

        outBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        outByteBuffer = ByteBuffer.allocateDirect(outW * outH * 4).order(ByteOrder.nativeOrder());
        outIntBuffer = outByteBuffer.asIntBuffer();
        for (int i = 0; i < outW * outH; i++) outIntBuffer.put(i, 0);
        outByteBuffer.rewind();
        outBitmap.copyPixelsFromBuffer(outByteBuffer);

        srcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        srcPaint.setStyle(Paint.Style.STROKE);
        srcPaint.setStrokeCap(Paint.Cap.ROUND);
        srcPaint.setStrokeJoin(Paint.Join.ROUND);

        int n = outW * outH;
        dInField = new float[n];
        snField = new float[n];
        dArcField = new float[n];
        sField = new float[n];

        // 路径紧贴屏幕物理圆角（略微外扩 2.2dp 用于法线投影几何）
        insetPx = -dp * 2.2f;
        leftBound = insetPx; topBound = insetPx;
        rightBound = w - insetPx; bottomBound = h - insetPx;
        float rw = rightBound - leftBound, rh = bottomBound - topBound;

        if (screenRadiusHint <= 0f) readScreenCornerRadius();
        float sr = screenRadiusHint > 0f ? screenRadiusHint : Math.min(w, h) * 0.11f;
        cornerRadiusPx = Math.max(dp * 14f, sr - insetPx);
        cornerRadiusPx = Math.min(cornerRadiusPx, Math.min(rw, rh) / 2f);
        float r = cornerRadiusPx;

        float L1 = rw - 2f * r, A = (float) (Math.PI * r / 2.0), L3 = rh - 2f * r;
        perimeterPx = 2f * L1 + 2f * L3 + 4f * A;
        float P = perimeterPx;
        c1 = L1; c2 = c1 + A; c3 = c2 + L3; c4 = c3 + A;
        c5 = c4 + L1; c6 = c5 + A; c7 = c6 + L3;

        inL = leftBound + r; inR = rightBound - r;
        inT = topBound + r;  inB = bottomBound - r;

        // 双起点：右侧电源键（默认 33% 高度）与底部充电口（正中间）
        float y0 = Math.max(inT, Math.min(inB, h * POWER_BUTTON_Y_RATIO));
        startSPower = L1 + A + (y0 - inT);
        float x0 = w * 0.5f;
        startSCharge = c4 + (inR - x0);

        // 逐像素精确预计算：到屏幕物理边界的距离（而非偏移路径的距离）+ 法线投影弧长
        for (int oy = 0; oy < outH; oy++) {
            float py = (oy + 0.5f) / scaleY;
            for (int ox = 0; ox < outW; ox++) {
                float px = (ox + 0.5f) / scaleX;
                int idx = oy * outW + ox;

                // 精确圆角矩形有符号距离（外正内负），翻转为向内深度 dIn（屏幕外沿为 0，往里为正）
                float cx = (leftBound + rightBound) * 0.5f;
                float cy = (topBound + bottomBound) * 0.5f;
                float qx = Math.abs(px - cx) - ((rightBound - leftBound) * 0.5f - r);
                float qy = Math.abs(py - cy) - ((bottomBound - topBound) * 0.5f - r);
                float oxP = Math.max(qx, 0f), oyP = Math.max(qy, 0f);
                float sdf = (float) Math.sqrt(oxP * oxP + oyP * oyP) + Math.min(Math.max(qx, qy), 0f) - r;
                // sdf 相对偏移路径计算，还原到屏幕物理边界（inset 为负时偏移路径在屏幕外 |inset| 处）：
                float dInPath = -sdf; // 相对偏移路径的向内深度
                float dInScreen = dInPath + insetPx; // 还原为相对屏幕物理边界（x=0）的深度
                dInField[idx] = dInScreen;

                // 求法线投影路径弧长 s（与 pointAt 方向顺序完全一致，保证颜色连续）
                float s;
                if (px >= inL && px <= inR) {
                    if (py < h * 0.5f) {
                        s = px - inL; // 顶边直段
                    } else {
                        s = c4 + (inR - px); // 底边直段
                    }
                } else if (py >= inT && py <= inB) {
                    if (px > w * 0.5f) {
                        s = c2 + (py - inT); // 右边直段（向下）
                    } else {
                        s = c6 + (inB - py); // 左边直段（向上）
                    }
                } else {
                    float ang = (float) Math.atan2(py - (py < inT ? inT : inB), px - (px < inL ? inL : inR));
                    if (px < inL && py < inT) {
                        if (ang > 0f) ang -= (float) (2 * Math.PI);
                        s = c7 + (ang + (float) Math.PI) * r; // 左上
                    } else if (px > inR && py < inT) {
                        s = c1 + (ang + (float) (Math.PI * 0.5)) * r; // 右上
                    } else if (px > inR && py > inB) {
                        s = c3 + ang * r; // 右下
                    } else {
                        s = c5 + (ang - (float) (Math.PI * 0.5)) * r; // 左下
                    }
                }

                float sn = s / P;
                sn = sn - (float) Math.floor(sn);
                snField[idx] = sn;

                sField[idx] = s;
                float ss = fromChargingPort ? startSCharge : startSPower;
                float ds = (s - ss) % P;
                if (ds > P * 0.5f) ds -= P;
                if (ds < -P * 0.5f) ds += P;
                dArcField[idx] = ds;
            }
        }
        dstRect.set(0f, 0f, w, h);
    }

    /** 沿周长一维模糊色带（严格循环闭合，消除一切色块硬边与折角） */
    private void blurBand1D(int rad) {
        int div = 2 * rad + 1;
        float inv = 1f / div;
        for (int pass = 0; pass < 3; pass++) {
            float sr = 0f, sg = 0f, sb = 0f;
            for (int k = -rad; k <= rad; k++) {
                int j = (k < 0 ? BAND_N + k : k) & (BAND_N - 1);
                sr += bandR[j]; sg += bandG[j]; sb += bandB[j];
            }
            for (int i = 0; i < BAND_N; i++) {
                bandTmpR[i] = sr * inv; bandTmpG[i] = sg * inv; bandTmpB[i] = sb * inv;
                int outJ = (i - rad + BAND_N) & (BAND_N - 1);
                int inJ = (i + rad + 1) & (BAND_N - 1);
                sr += bandR[inJ] - bandR[outJ];
                sg += bandG[inJ] - bandG[outJ];
                sb += bandB[inJ] - bandB[outJ];
            }
            System.arraycopy(bandTmpR, 0, bandR, 0, BAND_N);
            System.arraycopy(bandTmpG, 0, bandG, 0, BAND_N);
            System.arraycopy(bandTmpB, 0, bandB, 0, BAND_N);
        }
    }

    private float bandEnergyScale() { return 1.0f; }

    private void drawBand1D(float R, boolean waveActive, float fadeLen, float tSec) {
        float colorOffset = tSec * COLOR_FLOW_SPEED;
        for (int i = 0; i < BAND_N; i++) {
            float sn = i / (float) BAND_N;
            float colorPos = sn * COLOR_LOOPS_PER_RING - colorOffset;
            colorPos = colorPos - (float) Math.floor(colorPos);
            int ci = (int) (colorPos * PAL_SIZE) & (PAL_SIZE - 1);

            float runner = runnerAt(sn, tSec);
            float rMain = Math.min(1f, runner);
            // 浪涌浓度：浪头浓郁饱满、浪尾清淡透亮，RGB 明度始终鲜亮不压暗
            float conc = 0.30f + 0.70f * rMain + 0.10f * Math.max(0f, runner - 1f);
            conc *= (0.86f + 0.18f * lvl);

            bandR[i] = PAL_R[ci] * conc;
            bandG[i] = PAL_G[ci] * conc;
            bandB[i] = PAL_B[ci] * conc;
        }
        blurBand1D(12);
        blurBand1D(10);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (getWidth() <= 0 || outBitmap == null || dInField == null) return;

        long now = System.currentTimeMillis();
        float dt = lastFrameMs > 0 ? Math.min(0.05f, Math.max(0.001f, (now - lastFrameMs) / 1000f)) : 0.016f;
        lastFrameMs = now;
        if (animStartMs == 0L) animStartMs = now;
        float tSec = (now - animStartMs) / 1000f;
        float waveSec = (now - waveStartMs) / 1000f;

        float u = Math.min(1f, Math.max(0f, waveSec * 1000f / WAVE_DURATION_MS));
        // 近乎匀速的快速扩散，去掉后段拖沓感
        float ease = u < 1f ? (float) Math.pow(u, 0.85) : 1f;
        float R = (perimeterPx * 0.5f + 60f) * ease;
        boolean waveActive = waveSec < (WAVE_DURATION_MS / 1000f) * 1.15f;
        float fadeLen = Math.max(dp * 20f, perimeterPx * 0.035f);

        if (exiting) {
            exitProgress = clamp01((now - exitStartMs) / (float) EXIT_DURATION_MS);
        }

        float globalA = 1f;
        if (exiting) {
            float exitEase = 1f - (float) Math.pow(1f - exitProgress, 2.0);
            globalA = (float) Math.pow(1f - exitEase, 1.15);
            if (exitProgress >= 1f) {
                running = false;
                exiting = false;
                if (!exitNotified) {
                    exitNotified = true;
                    post(new Runnable() {
                        @Override
                        public void run() {
                            if (exitListener != null) exitListener.onExitFinished();
                        }
                    });
                }
                return;
            }
        }

        pulseBoost *= (float) Math.exp(-dt * 4f);
        float target = (exiting ? 0.3f : activityTarget) + pulseBoost;
        lvl += (target - lvl) * (target > lvl ? 0.2f : 0.07f);
        if (lvl < 0.05f) lvl = 0.05f;

        // 声纹能量 0..1：安静≈0（窄+慢），说话≈1（宽+大+快+脉动）
        float energy = clamp01((lvl - 0.30f) / 0.80f);
        flowTime += dt * (0.45f + 0.95f * energy);

        drawBand1D(R, waveActive, fadeLen, flowTime);
        writeFieldComposite(globalA, R, waveActive, fadeLen, now, energy, waveSec);

        dstRect.set(0f, 0f, getWidth(), getHeight());
        canvas.drawBitmap(outBitmap, null, dstRect, bitmapPaint);

        if (running || exiting) {
            postInvalidateOnAnimation();
        }
    }

    private void writeFieldComposite(float globalA, float R, boolean waveActive, float fadeLen, long nowMs, float energy, float waveSec) {
        // 6.3：截面随声纹能量动态变宽变亮——说话时光往外冒得更夸张，并一大一小呼吸脉动；
        // 安静时收窄变暗（但保持流动）。每帧重算 601 项查表，开销可忽略。
        // 1.2：入场时电源键附近的光带被压入再回弹，彩虹白芯同步晕染。
        float squeeze = squeezeAt(waveSec);
        boolean pressing = waveSec >= 0f && waveSec < SQUEEZE_DURATION_MS / 1000f;
        float pressSpread = dp * (88f + 120f * clamp01(waveSec / 0.65f));
        float bloomSpread = dp * (105f + 360f * clamp01(waveSec / 0.75f));
        float bloomEnv = pressing ? (float) Math.exp(-waveSec * 3.4) : 0f;
        float breathe = 1f + 0.16f * energy * (float) Math.sin(nowMs * 0.001f * 2.0 * Math.PI * 2.8);
        float wScale = (0.78f + 0.95f * energy) * breathe;
        float amp = 0.86f + 0.30f * energy;
        float w0 = 55f * wScale, w1 = 125f * wScale;
        float invNear = 1f / (13f * wScale), invFar = 1f / (29f * wScale);
        if (ALPHA_D == null) ALPHA_D = new int[D_LUT_MAX + 1];
        for (int i = 0; i <= D_LUT_MAX; i++) {
            float d = i * 0.5f;
            double e = 0.76 * Math.exp(-d * invNear) + 0.32 * Math.exp(-d * invFar);
            float win = 1f - smoothstep(w0, w1, d);
            int pa = (int) Math.round(248.0 * (e / 1.08) * win * amp);
            ALPHA_D[i] = Math.min(248, pa);
        }

        // 环带覆盖范围按最大能量预留，避免变宽时外侧像素残留旧值
        int bandPx = Math.min(outW / 2, Math.max(28, Math.round(outW * 0.36f)));
        int innerRight = outW - bandPx;
        int innerBottom = outH - bandPx;

        for (int y = 0; y < outH; y++) {
            boolean nearRow = (y < bandPx || y >= innerBottom);
            int rowOff = y * outW;
            for (int x = 0; x < outW; x++) {
                if (!nearRow && x >= bandPx && x < innerRight) continue; // 中央区初始化即全 0 永不改动
                int dstIdx = rowOff + x;
                int i = dstIdx;
                float dIn = dInField[i];
                float ds = dArcField[i];
                float absD = ds < 0f ? -ds : ds;
                float bloom = 0f;
                float sampleD = dIn;
                if (pressing) {
                    float z = ds / pressSpread;
                    float local = (float) Math.exp(-z * z);
                    sampleD -= squeeze * local;
                    float zb = ds / bloomSpread;
                    bloom = bloomEnv * (float) Math.exp(-zb * zb);
                    // 白芯化开瞬间截面短暂变宽，随后回到正常声纹宽度
                    sampleD /= (1f + 0.42f * bloom);
                }
                float dClamp = sampleD < 0f ? 0f : sampleD;
                int dIdx = (int) (dClamp * 2f);
                if (dIdx > D_LUT_MAX) dIdx = D_LUT_MAX;
                float baseA = ALPHA_D[dIdx];
                if (baseA < 1f || globalA < 0.003f) {
                    outIntBuffer.put(dstIdx, 0);
                    continue;
                }

                float sn = snField[i];
                float bf = sn * BAND_N;
                int k0 = ((int) bf) & (BAND_N - 1);
                int k1 = (k0 + 1) & (BAND_N - 1);
                float frac = bf - (float) Math.floor(bf);
                float rE = bandR[k0] + (bandR[k1] - bandR[k0]) * frac;
                float gE = bandG[k0] + (bandG[k1] - bandG[k0]) * frac;
                float bE = bandB[k0] + (bandB[k1] - bandB[k0]) * frac;

                float lit = 1f;
                if (waveActive) {
                    if (absD < R - fadeLen * 0.5f) {
                        lit = 1f;
                    } else if (absD <= R + fadeLen * 0.5f) {
                        lit = smoothstep(R + fadeLen * 0.5f, R - fadeLen * 0.5f, absD);
                    } else {
                        lit = 0f;
                    }
                    if (absD <= R) {
                        float fb = (float) Math.exp(-Math.max(0f, R - absD) / (fadeLen * 0.55f));
                        lit = lit * (1f + 0.25f * fb);
                    }
                }

                float m = rE > gE ? rE : gE;
                if (bE > m) m = bE;
                if (m < 1f || lit < 0.003f) {
                    outIntBuffer.put(dstIdx, 0);
                    continue;
                }
                float conc = m / 180f;
                float alphaMul = (0.30f + 0.82f * Math.min(1.12f, conc)) * (0.88f + 0.28f * energy);

                int pa = (int) (baseA * alphaMul * globalA * lit * (1f + 0.38f * bloom));
                if (pa > 248) pa = 248;
                if (pa < 1) {
                    outIntBuffer.put(dstIdx, 0);
                    continue;
                }

                float invM = 1f / m;
                float hr = rE * invM, hg = gE * invM, hb = bE * invM;
                float core = (baseA - 205f) / 40f;
                float wh = Math.min(0.58f, bloom * 0.36f);
                if (core > 0f) {
                    wh = Math.max(wh, Math.min(1f, core) * 0.12f);
                }
                if (wh > 0f) {
                    hr += (1f - hr) * wh; hg += (1f - hg) * wh; hb += (1f - hb) * wh;
                }

                int pr = (int) (hr * pa); if (pr > pa) pr = pa;
                int pg = (int) (hg * pa); if (pg > pa) pg = pa;
                int pb = (int) (hb * pa); if (pb > pa) pb = pa;
                outIntBuffer.put(dstIdx, (pa << 24) | (pr << 16) | (pg << 8) | pb);
            }
        }
        outByteBuffer.rewind();
        outBitmap.copyPixelsFromBuffer(outByteBuffer);
    }

    private static final int D_LUT_MAX = 600; // 300px 距离查表上限
    private static int[] ALPHA_D;
}
