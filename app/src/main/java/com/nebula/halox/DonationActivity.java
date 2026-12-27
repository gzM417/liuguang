package com.nebula.halox;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

public class DonationActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_donation);

        TextView tvThanks = findViewById(R.id.tvThanks);
        TextView qrHint = findViewById(R.id.qrHint);
        ImageView qrImage = findViewById(R.id.qrImage);
        Button btnOpen = findViewById(R.id.btnOpenDonate);
        Button btnCopy = findViewById(R.id.btnCopyLink);
        Button btnStar = findViewById(R.id.btnStar);
        Button btnBack = findViewById(R.id.btnBack);

        // 收款码：放 res/drawable/donate_qr.png 即自动显示（不入库，自行配置）
        int qrId = getResources().getIdentifier("donate_qr", "drawable", getPackageName());
        if (qrId != 0) {
            qrImage.setImageResource(qrId);
            qrImage.setVisibility(View.VISIBLE);
            qrHint.setVisibility(View.VISIBLE);
            qrHint.setText("微信扫一扫，请作者喝瓶汽水");
            tvThanks.setText("如果流光让你眼前一亮，欢迎扫码赞赏～");
        } else {
            qrHint.setText("未配置收款码：把收款码图片放为 res/drawable/donate_qr.png 即自动显示");
            qrHint.setVisibility(View.VISIBLE);
        }

        final String url = getString(R.string.donate_url);
        final boolean hasUrl = url != null && url.startsWith("http");
        btnOpen.setVisibility(hasUrl ? View.VISIBLE : View.GONE);
        btnCopy.setVisibility(hasUrl ? View.VISIBLE : View.GONE);
        btnOpen.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception e) {
                    Toast.makeText(DonationActivity.this, "无法打开链接", Toast.LENGTH_SHORT).show();
                }
            }
        });
        btnCopy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("donate", url));
                    Toast.makeText(DonationActivity.this, "捐赠链接已复制", Toast.LENGTH_SHORT).show();
                }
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
}
