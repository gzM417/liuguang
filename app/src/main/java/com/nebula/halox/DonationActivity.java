package com.nebula.halox;

import android.app.Activity;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 捐赠支持页（白色现代风）。
 * 收款码：把图片放为 res/drawable/donate_qr.png 即自动显示；
 * 捐赠链接：在 strings.xml 的 donate_url 填入 http 链接即自动显示「打开捐赠页 / 复制链接」。
 * 两者都没配置时显示「通道筹备中」，并提供去 GitHub 点 Star 的入口。
 */
public class DonationActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_donation);

        ImageView qr = findViewById(R.id.donateQr);
        TextView qrHint = findViewById(R.id.donateQrHint);
        Button btnOpen = findViewById(R.id.btnDonateOpen);
        Button btnCopy = findViewById(R.id.btnDonateCopy);
        Button btnStar = findViewById(R.id.btnDonateStar);
        Button btnBack = findViewById(R.id.btnDonateBack);

        final String url = getString(R.string.donate_url);
        final boolean hasUrl = url != null && url.startsWith("http");
        int qrId = getResources().getIdentifier("donate_qr", "drawable", getPackageName());
        if (qrId != 0) {
            qr.setImageResource(qrId);
            qr.setVisibility(View.VISIBLE);
            qrHint.setText("微信扫一扫，请作者喝瓶汽水");
            qrHint.setVisibility(View.VISIBLE);
        }
        btnOpen.setVisibility(hasUrl ? View.VISIBLE : View.GONE);
        btnCopy.setVisibility(hasUrl ? View.VISIBLE : View.GONE);
        if (qrId == 0 && !hasUrl) qrHint.setVisibility(View.VISIBLE);

        btnOpen.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception e) {
                    Toast.makeText(DonationActivity.this, "打不开链接，已尝试复制", Toast.LENGTH_SHORT).show();
                    copy(url);
                }
            }
        });
        btnCopy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copy(url);
                Toast.makeText(DonationActivity.this, "捐赠链接已复制", Toast.LENGTH_SHORT).show();
            }
        });
        btnStar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.github_url))));
                } catch (Exception ignored) {
                }
            }
        });
        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
    }

    private void copy(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setText(text);
        } catch (Exception ignored) {
        }
    }
}