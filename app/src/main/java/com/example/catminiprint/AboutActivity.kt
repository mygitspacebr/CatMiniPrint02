package com.example.catminiprint

import android.os.Bundle
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Calendar

/** Tela Sobre: logo, nome, versão, créditos e direitos autorais. */
class AboutActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            "?"
        }
        findViewById<TextView>(R.id.aboutVersion).text =
            getString(R.string.about_version, version)
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val copyright = if (year == 2026) "© 2026" else "© 2026–$year"
        findViewById<TextView>(R.id.aboutCopyright).text = copyright
    }
}
