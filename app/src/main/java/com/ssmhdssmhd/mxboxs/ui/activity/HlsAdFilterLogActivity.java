package com.ssmhdssmhd.mxboxs.ui.activity;

import android.os.Bundle;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.button.MaterialButton;
import com.ssmhdssmhd.mxboxs.R;
import com.ssmhdssmhd.mxboxs.player.exo.HlsAdFilterLogger;

public class HlsAdFilterLogActivity extends AppCompatActivity {

    private TextView logText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_hls_ad_filter_log);
        Toolbar toolbar = findViewById(R.id.toolbar);
        logText = findViewById(R.id.logText);
        MaterialButton refreshButton = findViewById(R.id.refreshButton);
        MaterialButton clearButton = findViewById(R.id.clearButton);
        toolbar.setNavigationOnClickListener(v -> finish());
        refreshButton.setOnClickListener(v -> refreshLogs());
        clearButton.setOnClickListener(v -> {
            HlsAdFilterLogger.clear();
            refreshLogs();
        });
        refreshLogs();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshLogs();
    }

    private void refreshLogs() {
        logText.setText(HlsAdFilterLogger.readAll());
    }
}
