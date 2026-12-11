package com.rupeex.store.donations;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.Toast;

import com.rupeex.R;
import com.rupeex.ui.BaseActivity;
import com.rupeex.core.ui.WiiSound;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Pantalla de donaciones de RupeeX.
 * RupeeX es totalmente gratuito. Las donaciones son opcionales:
 * por Binance Pay al ID del proyecto, o por PayPal enviando dinero al
 * correo del proyecto (sin paypal.me: no esta disponible en Venezuela,
 * y el enlace clasico de donacion de PayPal fue bloqueado; por eso se
 * copia el correo y el donante lo usa en "Enviar dinero" de PayPal).
 *
 * Binance no ofrece un enlace publico de pago estable para un Pay ID
 * personal (a diferencia de un boton de comercio): lo fiable es copiar
 * el ID, abrir la app de Binance y pegarlo en Pay &gt; Enviar (ahi el
 * donante elige el monto), o escanear el QR de esta pantalla con otro
 * telefono. El enlace de pago personal (pay.binance.com/...) lo genera
 * el titular dentro de su Binance (Pay &gt; enlace de pago/QR) y se pega
 * en BINANCE_PAY_LINK: el boton aparece solo cuando ese enlace exista.
 * OJO: nunca abrir URLs adivinadas de Binance (daban 404).
 */
public class DonationsActivity extends BaseActivity {

    /** Correo de PayPal que recibe el dinero (pedido expreso del titular). */
    public static final String PAYPAL_EMAIL = "oswaldotorrees@gmail.com";

    /** ID de Binance Pay que recibe las donaciones (usuario ShadowNs). */
    public static final String BINANCE_PAY_ID = "205791545";
    public static final String BINANCE_PAY_NAME = "ShadowNs";
    /** Correo para Binance Pay (mismo que PayPal, pedido expreso del titular). */
    public static final String BINANCE_PAY_EMAIL = "oswaldotorrees@gmail.com";
    /**
     * Enlace personal de pago de Binance Pay (pay.binance.com/...), si el
     * titular lo genera en su app: Binance &gt; Pay &gt; crear enlace/QR de pago,
     * con monto libre para que el donante elija cuanto dar. Vacio = el boton
     * de enlace no se muestra (quedan copiar ID, abrir la app y el QR).
     */
    public static final String BINANCE_PAY_LINK = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_donations);

        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(getString(R.string.donate_title));
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }

        Button btnPayPalCopy = findViewById(R.id.btn_paypal_copy);
        btnPayPalCopy.setOnClickListener(v -> {
            WiiSound.click(this);
            copyPayPalEmail();
        });

        Button btnPayPalOpen = findViewById(R.id.btn_paypal_open);
        btnPayPalOpen.setOnClickListener(v -> {
            WiiSound.click(this);
            openPayPal();
        });

        Button btnBinance = findViewById(R.id.btn_binance);
        btnBinance.setOnClickListener(v -> {
            WiiSound.click(this);
            copyBinanceId();
        });

        Button btnBinanceCopyEmail = findViewById(R.id.btn_binance_copy_email);
        btnBinanceCopyEmail.setOnClickListener(v -> {
            WiiSound.click(this);
            copyBinanceEmail();
        });

        Button btnBinanceOpen = findViewById(R.id.btn_binance_open);
        btnBinanceOpen.setOnClickListener(v -> {
            WiiSound.click(this);
            openBinance();
        });

        Button btnBinanceQr = findViewById(R.id.btn_binance_qr);
        btnBinanceQr.setOnClickListener(v -> {
            WiiSound.click(this);
            showBinanceQr();
        });

        Button btnBinanceLink = findViewById(R.id.btn_binance_link);
        btnBinanceLink.setVisibility(BINANCE_PAY_LINK == null || BINANCE_PAY_LINK.isEmpty()
                ? android.view.View.GONE : android.view.View.VISIBLE);
        btnBinanceLink.setOnClickListener(v -> {
            WiiSound.click(this);
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(BINANCE_PAY_LINK)));
            } catch (Exception e) {
                Toast.makeText(this,
                        getString(R.string.donate_binance_open_failed),
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    /**
     * Abre PayPal (app si esta instalada; si no, www.paypal.com, que si existe).
     * Nunca el enlace webscr de donacion: PayPal lo bloqueo para esta cuenta.
     * El dinero va al correo, pegado por el donante en "Enviar dinero".
     */
    private void openPayPal() {
        String[] packages = {"com.paypal.android.p2pmobile", "com.paypal.android.mepaymobile"};
        for (String pkg : packages) {
            Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                try {
                    startActivity(launch);
                    return;
                } catch (Exception ignored) {
                    // seguir con el siguiente paquete
                }
            }
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.paypal.com/")));
        } catch (Exception e) {
            Toast.makeText(this,
                    getString(R.string.donate_paypal_open_failed),
                    Toast.LENGTH_LONG).show();
        }
    }

    /** Copia el correo de PayPal: el donante lo pega en "Enviar dinero". */
    private void copyPayPalEmail() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("PayPal", PAYPAL_EMAIL));
        }
        Toast.makeText(this,
                getString(R.string.donate_paypal_copied_fmt, PAYPAL_EMAIL),
                Toast.LENGTH_LONG).show();
    }

    /**
     * Abre la app de Binance instalada (nunca URLs adivinadas: /es/pay daba 404).
     * Prueba los paquetes conocidos; si no esta instalada, lleva a su ficha de
     * la tienda para instalarla en vez de abrir una pagina que no existe.
     */
    private void openBinance() {
        String[] packages = {"com.binance.dev", "com.binance.us", "com.binance.killbox"};
        for (String pkg : packages) {
            Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                try {
                    startActivity(launch);
                    return;
                } catch (Exception ignored) {
                    // seguir con el siguiente paquete
                }
            }
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("market://details?id=com.binance.dev")));
        } catch (Exception e) {
            Toast.makeText(this,
                    getString(R.string.donate_binance_app_missing),
                    Toast.LENGTH_LONG).show();
        }
    }

    /** QR embebido en la APK (binance_pay_qr_user.jpeg) como principal.
     * Dialogo con botones: Compartir por WhatsApp, Copiar y Cerrar. */
    private void showBinanceQr() {
        android.widget.ImageView qr = new android.widget.ImageView(this);
        // Usar el QR del usuario empaquetado en la APK
        qr.setImageResource(R.drawable.binance_pay_qr_user);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        qr.setPadding(pad, pad, pad, pad);

        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.donate_binance_qr_title))
                .setMessage(getString(R.string.donate_binance_qr_desc))
                .setView(qr)
                .setNegativeButton(android.R.string.cancel, null)
                .create();

        dlg.show();

        android.widget.Button btnOk = dlg.getButton(android.app.AlertDialog.BUTTON_NEGATIVE);
        if (btnOk != null) btnOk.setText(android.R.string.cancel);

        // Boton WhatsApp
        android.widget.Button btnShare = new android.widget.Button(this);
        btnShare.setText(getString(R.string.donate_binance_qr_share));
        btnShare.setBackgroundResource(R.drawable.wii_btn_blue);
        btnShare.setTextColor(getColor(R.color.rupeex_white));
        btnShare.setTextSize(16);
        btnShare.setPadding(24, 12, 24, 12);
        btnShare.setOnClickListener(v -> shareQrViaWhatsApp(null));
        dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
        android.view.ViewGroup btnContainer = (android.view.ViewGroup) btnOk.getParent();
        if (btnContainer != null) {
            btnContainer.addView(btnShare, 0);
        }
    }

    private void shareQrViaWhatsApp(File unused) {
        File tempQr = null;
        try {
            // Generar PNG del QR empaquetado del usuario (binance_pay_qr_user) en cache y compartirlo
            tempQr = new File(getCacheDir(), "binance_qr_user.png");
            android.graphics.drawable.Drawable dr = getDrawable(R.drawable.binance_pay_qr_user);
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                    dr.getIntrinsicWidth(), dr.getIntrinsicHeight(), android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas = new android.graphics.Canvas(bmp);
            dr.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
            dr.draw(canvas);
            try (FileOutputStream fos = new FileOutputStream(tempQr)) {
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos);
            }
            Uri uri = androidx.core.content.FileProvider.getUriForFile(
                    this, getPackageName() + ".fileprovider", tempQr);
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType("image/png");
            share.putExtra(Intent.EXTRA_STREAM, uri);
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            // Intentar abrir directo WhatsApp
            share.setPackage("com.whatsapp");
            try {
                startActivity(share);
            } catch (android.content.ActivityNotFoundException e) {
                // WhatsApp no instalado: chooser generico
                share.setPackage(null);
                startActivity(Intent.createChooser(share, getString(R.string.donate_binance_qr_share)));
            }
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.donate_paypal_open_failed), Toast.LENGTH_SHORT).show();
        }
    }

    /** Copia el correo de Binance Pay (el mismo que PayPal). */
    private void copyBinanceEmail() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Binance Pay", BINANCE_PAY_EMAIL));
        }
        Toast.makeText(this,
                getString(R.string.donate_paypal_copied_fmt, BINANCE_PAY_EMAIL),
                Toast.LENGTH_LONG).show();
    }

    /** Copia el ID de Binance Pay: en Binance se busca ese ID para enviar. */
    private void copyBinanceId() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Binance Pay ID", BINANCE_PAY_ID));
        }
        Toast.makeText(this,
                getString(R.string.donate_binance_copied_fmt, BINANCE_PAY_ID, BINANCE_PAY_NAME),
                Toast.LENGTH_LONG).show();
    }
}
