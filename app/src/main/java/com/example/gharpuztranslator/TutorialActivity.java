package com.example.gharpuztranslator;

import android.os.Bundle;
import android.widget.ImageButton;

import androidx.appcompat.app.AppCompatActivity;

/**
 * Tutorial (v1.1): every section of the app explained in simple language.
 * Text only, no images. Reachable from Home, from Settings, and from the
 * first-run screen.
 */
public class TutorialActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeHelper.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_tutorial);
        ImageButton btnBack = findViewById(R.id.btnTutorialBack);
        btnBack.setOnClickListener(v -> finish());
    }
}
