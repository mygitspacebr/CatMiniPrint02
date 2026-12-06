package com.example.catminiprint

import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exporta e importa o backup do odômetro (total impresso) em arquivo
 * JSON, para troca de celular. O arquivo guarda o total de linhas
 * impressas, de onde o total em metros é recalculado.
 */
class BackupActivity : AppCompatActivity() {

    private lateinit var statusText: TextView

    private val exportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) exportBackup(uri)
        }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importBackup(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_backup)
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        statusText = findViewById(R.id.backupStatus)
        findViewById<Button>(R.id.btnExportBackup).setOnClickListener {
            // Nome com data e hora da exportação, para não sobrescrever
            // backups anteriores: CatMiniPrint-BKP-20261206-193045.json
            val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            exportLauncher.launch("CatMiniPrint-BKP-$timestamp.json")
        }
        findViewById<Button>(R.id.btnImportBackup).setOnClickListener {
            importLauncher.launch(arrayOf("application/json"))
        }
        updateStatus()
    }

    private fun updateStatus() {
        val meters = CatPrinter.getTotalMeters(this)
        val formatted = String.format(Locale("pt", "BR"), "%,.2f", meters)
        statusText.text = getString(R.string.backup_current, formatted)
    }

    private fun exportBackup(uri: Uri) {
        try {
            val rows = CatPrinter.getTotalRows(this)
            val json = JSONObject().apply {
                put("app", "Cat Mini Print")
                put("version", 1)
                put("totalRows", rows)
                put("totalMeters", CatPrinter.getTotalMeters(this@BackupActivity))
                put(
                    "exportedAt",
                    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())
                )
            }
            contentResolver.openOutputStream(uri)?.use {
                it.write(json.toString(2).toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this, getString(R.string.backup_exported), Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(
                this,
                getString(R.string.backup_export_failed, e.message ?: ""),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun importBackup(uri: Uri) {
        try {
            val text = contentResolver.openInputStream(uri)?.use {
                it.readBytes().toString(Charsets.UTF_8)
            } ?: throw IllegalStateException("Arquivo vazio.")
            val json = JSONObject(text)
            val rows = json.getLong("totalRows")
            CatPrinter.setTotalRows(this, rows)
            updateStatus()
            Toast.makeText(this, getString(R.string.backup_imported), Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(
                this,
                getString(R.string.backup_import_failed, e.message ?: ""),
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
