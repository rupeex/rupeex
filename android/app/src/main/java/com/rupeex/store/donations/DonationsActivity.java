package com.rupeex.store.donations;

import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;
import com.rupeex.R;

import androidx.appcompat.app.AppCompatActivity;

import com.rupeex.R;

/**
 * Pantalla de donaciones de RupeeX.
 * RupeeX es totalmente gratuito. Las donaciones son opcionales y se hacen vÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â­a PayPal.
 */
public class DonationsActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_donations);

        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle("Apoya a RupeeX");
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }

        TextView tvMessage = findViewById(R.id.tv_donate_message);
        tvMessage.setText(getString(R.string.donate_message));

        Button btnPayPal = findViewById(R.id.btn_paypal);
        btnPayPal.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openPayPal();
            }
        });
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    private void openPayPal() {
        String paypalUrl = "https://paypal.me/rupeex";
        android.content.Intent intent = new android.content.Intent(
                android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse(paypalUrl)
        );
        startActivity(intent);
    }
}






