package com.example.catminiprint

import android.os.Bundle
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/** Mostra o total já impresso, em metros, com duas casas decimais. */
class OdometerActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_odometer)
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        val meters = CatPrinter.getTotalMeters(this)
        val formatted = String.format(Locale("pt", "BR"), "%,.2f", meters)
        findViewById<TextView>(R.id.odometerValue).text = "${formatted}m"
    }
}
