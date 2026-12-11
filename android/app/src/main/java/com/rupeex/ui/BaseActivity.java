package com.rupeex.ui;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.rupeex.core.ui.AppLang;

/** Base con el idioma elegido en Ajustes aplicado a los recursos de la pantalla. */
public class BaseActivity extends AppCompatActivity {

    @Override
    protected void attachBaseContext(@NonNull Context newBase) {
        super.attachBaseContext(AppLang.wrap(newBase));
    }
}
