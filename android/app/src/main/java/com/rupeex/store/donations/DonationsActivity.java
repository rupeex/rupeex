package com.rupeex.store.donations;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.rupeex.R;
import com.rupeex.core.ui.WiiSound;

/**
 * Pantalla de donaciones de RupeeX.
 * RupeeX es totalmente gratuito. Las donaciones son opcionales:
 * PayPal al correo del proyecto o Binance Pay al ID del proyecto.
 */
public class DonationsActivity extends AppCompatActivity {

    /** Correo PayPal que recibe las donaciones (cuenta PayPal a este correo). */
    public static final String PAYPAL_EMAIL = "oswaldotorrees@gmail.com";
    /** ID de Binance Pay que recibe las donaciones (usuario ShadowNs). */
    public static final String BINANCE_PAY_ID = "205791545";
    public static final String BINANCE_PAY_NAME = "ShadowNs";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_donations);

        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle("Apoya a RupeeX");
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }

        Button btnPayPal = findViewById(R.id.btn_paypal);
        btnPayPal.setOnClickListener(v -> {
            WiiSound.click(this);
            openPayPal();
        });

        Button btnBinance = findViewById(R.id.btn_binance);
        btnBinance.setOnClickListener(v -> {
            WiiSound.click(this);
            copyBinanceId();
        });
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    /** Enlace clasico de donacion de PayPal dirigido al correo del proyecto. */
    private void openPayPal() {
        String url = "https://www.paypal.com/cgi-bin/webscr?cmd=_donations"
                + "&business=" + Uri.encode(PAYPAL_EMAIL)
                + "&item_name=" + Uri.encode("RupeeX - donacion")
                + "&currency_code=USD&no_note=1";
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(this,
                    "Abre paypal.com y dona a " + PAYPAL_EMAIL,
                    Toast.LENGTH_LONG).show();
        }
    }

    /** Copia el ID de Binance Pay: en Binance se busca ese ID para enviar. */
    private void copyBinanceId() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Binance Pay ID", BINANCE_PAY_ID));
        }
        Toast.makeText(this,
                "ID de Binance Pay copiado (" + BINANCE_PAY_ID + " - " + BINANCE_PAY_NAME
                        + "). Pegalo en Binance Pay para enviar tu donacion.",
                Toast.LENGTH_LONG).show();
    }
}
