package com.example.gharpuztranslator;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * First-run mode choice (v1.1). Shown once, before Home, until the user
 * picks a mode. Two big cards:
 *   A «من زیاد سر در نمی‌آورم» — Auto: scan the phone and apply the
 *     recommendation (engine + best downloaded GGUF model).
 *   B «خودم تا حدی بلدم» — Manual: everything exactly as today.
 *
 * Auto is a recommendation, not a lock: the user can still open Models
 * and Settings and change anything. The choice is stored in AppPrefs
 * (KEY_USER_MODE / KEY_MODE_CHOSEN) and can be changed later from
 * Settings. When opened from Settings (EXTRA_FROM_SETTINGS) the screen
 * shows a back button and just finishes after applying.
 */
public class FirstRunActivity extends AppCompatActivity {

    public static final String EXTRA_FROM_SETTINGS = "from_settings";

    private MaterialCardView cardAuto;
    private MaterialCardView cardManual;
    private View ivCheckAuto;
    private View ivCheckManual;
    private TextView tvScanResult;
    private ProgressBar progressScan;
    private MaterialButton btnContinue;

    private ExecutorService executor;
    private String selectedMode;
    private DeviceScan.Result scanResult;
    private boolean fromSettings;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_firstrun);
        fromSettings = getIntent().getBooleanExtra(EXTRA_FROM_SETTINGS, false);

        ImageButton btnBack = findViewById(R.id.btnFirstRunBack);
        btnBack.setVisibility(fromSettings ? View.VISIBLE : View.GONE);
        btnBack.setOnClickListener(v -> finish());

        cardAuto = findViewById(R.id.cardModeAuto);
        cardManual = findViewById(R.id.cardModeManual);
        ivCheckAuto = findViewById(R.id.ivCheckModeAuto);
        ivCheckManual = findViewById(R.id.ivCheckModeManual);
        tvScanResult = findViewById(R.id.tvFirstRunScan);
        progressScan = findViewById(R.id.progressFirstRunScan);
        btnContinue = findViewById(R.id.btnFirstRunContinue);
        MaterialButton btnTutorial = findViewById(R.id.btnFirstRunTutorial);

        cardAuto.setOnClickListener(v -> selectMode(AppPrefs.MODE_AUTO));
        cardManual.setOnClickListener(v -> selectMode(AppPrefs.MODE_MANUAL));
        btnContinue.setOnClickListener(v -> applyAndLeave());
        btnTutorial.setOnClickListener(v -> startActivity(
                new Intent(this, TutorialActivity.class)));
        btnContinue.setEnabled(false);
        executor = Executors.newSingleThreadExecutor();
    }

    private void selectMode(String mode) {
        selectedMode = mode;
        boolean auto = AppPrefs.MODE_AUTO.equals(mode);
        SelectedState.applyCard(cardAuto, this, auto);
        SelectedState.applyCard(cardManual, this, !auto);
        SelectedState.setCheckVisible(ivCheckAuto, auto);
        SelectedState.setCheckVisible(ivCheckManual, !auto);
        btnContinue.setEnabled(true);
        if (auto) {
            runScan();
        } else {
            tvScanResult.setVisibility(View.GONE);
        }
    }

    /** Scans the phone in the background and shows the recommendation. */
    private void runScan() {
        tvScanResult.setVisibility(View.GONE);
        progressScan.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            DeviceScan.Result result = DeviceScan.scan(FirstRunActivity.this);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                progressScan.setVisibility(View.GONE);
                scanResult = result;
                tvScanResult.setText(getString(
                        R.string.firstrun_recommend_format,
                        DeviceScan.recommendationText(
                                FirstRunActivity.this, result)));
                tvScanResult.setVisibility(View.VISIBLE);
            });
        });
    }

    private void applyAndLeave() {
        if (selectedMode == null) {
            return;
        }
        AppPrefs.setUserMode(this, selectedMode);
        if (AppPrefs.MODE_AUTO.equals(selectedMode) && scanResult != null) {
            DeviceScan.applyRecommendation(this, scanResult);
        }
        AppPrefs.setModeChosen(this, true);
        if (fromSettings) {
            finish();
            return;
        }
        startActivity(new Intent(this, HomeActivity.class));
        finish();
    }

    @Override
    protected void onDestroy() {
        if (executor != null) {
            executor.shutdownNow();
        }
        super.onDestroy();
    }
}
