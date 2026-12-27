package com.nebula.halox;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

public class DemoActivity extends Activity {

    private static final long DEMO_HOLD_MS = 5200L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private EdgeGlowView glowView;
    private View hintView;

    private final Runnable startExitRunnable = new Runnable() {
        @Override
        public void run() {
            if (glowView != null) {
                glowView.setActivityLevel(0.25f);
                glowView.startExit();
            }
            if (hintView != null) hintView.setVisibility(View.GONE);
        }
    };

    private final Runnable finishAfterFadeRunnable = new Runnable() {
        @Override
        public void run() {
            finish();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window window = getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(lp);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.setFitInsetsTypes(0);
            window.setAttributes(lp);
        }
        window.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        setContentView(R.layout.activity_demo);
        glowView = findViewById(R.id.glowView);
        hintView = findViewById(R.id.demoHint);

        glowView.setOnExitListener(new EdgeGlowView.OnExitListener() {
            @Override
            public void onExitFinished() {
                finish();
            }
        });

        View.OnClickListener replay = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playDemo();
            }
        };
        glowView.setOnClickListener(replay);
        if (hintView != null) hintView.setOnClickListener(replay);

        playDemo();
    }

    private void playDemo() {
        handler.removeCallbacks(startExitRunnable);
        handler.removeCallbacks(finishAfterFadeRunnable);
        if (hintView != null) hintView.setVisibility(View.VISIBLE);
        if (glowView != null) {
            glowView.cancelExit();
            glowView.setActivityLevel(0.95f);
            glowView.startWave(false);
        }
        handler.postDelayed(startExitRunnable, DEMO_HOLD_MS);
        handler.postDelayed(finishAfterFadeRunnable, DEMO_HOLD_MS + 1500L);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(startExitRunnable);
        handler.removeCallbacks(finishAfterFadeRunnable);
        super.onDestroy();
    }
}
