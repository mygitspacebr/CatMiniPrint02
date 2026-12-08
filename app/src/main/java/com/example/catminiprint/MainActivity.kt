package com.example.catminiprint

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Layout
import android.util.Log
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var printer: CatPrinter
    private val batch = mutableListOf<PrintItem>()
    private var pickedImageUri: Uri? = null
    private var foundDevices: List<BluetoothDevice> = emptyList()
    private var selectedDevice: BluetoothDevice? = null

    private lateinit var statusText: TextView
    private lateinit var batteryText: TextView
    private lateinit var logText: TextView
    private lateinit var scrollLog: ScrollView
    private lateinit var batchText: TextView
    private lateinit var editText: EditText
    private lateinit var editQr: EditText
    private lateinit var spinnerModel: Spinner
    private lateinit var spinnerRotation: Spinner
    private lateinit var spinnerTextSize: Spinner
    private lateinit var spinnerTextAlign: Spinner
    private lateinit var spinnerFont: Spinner
    private lateinit var spinnerDevice: Spinner
    private lateinit var checkNewKind: CheckBox
    private lateinit var imagePreview: ImageView

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (results.values.all { it }) {
                appendLog("Permissões concedidas.")
            } else {
                appendLog("Permissões negadas. O app precisa de Bluetooth para funcionar.")
            }
        }

    private val enableBtLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { }

    private val pickImageLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                pickedImageUri = uri
                imagePreview.setImageURI(uri)
                appendLog("Imagem escolhida.")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        printer = CatPrinter(this)
        printer.onLog = { msg -> runOnUiThread { appendLog(msg) } }
        printer.onConnected = { name ->
            runOnUiThread {
                statusText.text = getString(R.string.app_name) + " — conectado: " + name
                appendLog("Conectado: $name")
            }
        }
        printer.onDisconnected = {
            runOnUiThread {
                statusText.text = getString(R.string.status_disconnected)
                batteryText.text = getString(R.string.battery_unknown)
                appendLog("Desconectado.")
            }
        }
        printer.onBattery = { pct ->
            runOnUiThread {
                batteryText.text = getString(R.string.battery_format, pct)
            }
        }

        statusText = findViewById(R.id.statusText)
        batteryText = findViewById(R.id.batteryText)
        logText = findViewById(R.id.logText)
        scrollLog = findViewById(R.id.scrollLog)
        batchText = findViewById(R.id.batchText)
        editText = findViewById(R.id.editText)
        editQr = findViewById(R.id.editQr)
        spinnerModel = findViewById(R.id.spinnerModel)
        spinnerRotation = findViewById(R.id.spinnerRotation)
        spinnerTextSize = findViewById(R.id.spinnerTextSize)
        spinnerTextAlign = findViewById(R.id.spinnerTextAlign)
        spinnerFont = findViewById(R.id.spinnerFont)
        spinnerDevice = findViewById(R.id.spinnerDevice)
        // Tamanho padrão continua 5 mm (agora é o índice 3, com 2 / 2,5 / 3 mm antes).
        spinnerTextSize.setSelection(3)
        checkNewKind = findViewById(R.id.checkNewKind)
        imagePreview = findViewById(R.id.imagePreview)

        // Modelos MX são os mais novos e usam o prefixo 0x12; GB/GT antigos não.
        // A opção só vale para o protocolo antigo: a MXW01 usa outro
        // protocolo e não tem essa opção.
        spinnerModel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                val model = spinnerModel.selectedItem.toString()
                checkNewKind.isChecked = model.startsWith("MX")
                checkNewKind.visibility = if (model.startsWith("MXW")) View.GONE else View.VISIBLE
            }

            override fun onNothingSelected(parent: AdapterView<*>) {}
        }

        spinnerDevice.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                selectedDevice = foundDevices.getOrNull(position)
            }

            override fun onNothingSelected(parent: AdapterView<*>) {
                selectedDevice = null
            }
        }

        findViewById<Button>(R.id.btnScan).setOnClickListener { onScanClicked() }
        findViewById<Button>(R.id.btnConnect).setOnClickListener { onConnectClicked() }
        findViewById<Button>(R.id.btnDisconnect).setOnClickListener {
            printer.disconnect()
            statusText.text = getString(R.string.status_disconnected)
        }
        findViewById<Button>(R.id.btnTestFeed).setOnClickListener {
            Thread { printer.testFeed() }.start()
        }
        findViewById<Button>(R.id.btnAdvancePaper).setOnClickListener {
            Thread { printer.advancePaperMm(3.0) }.start()
        }
        findViewById<ImageButton>(R.id.btnMenu).setOnClickListener { view ->
            val menu = PopupMenu(this, view)
            menu.menu.add(0, 1, 0, getString(R.string.menu_odometer))
            menu.menu.add(0, 2, 0, getString(R.string.menu_backup))
            menu.menu.add(0, 3, 0, getString(R.string.menu_help))
            menu.menu.add(0, 4, 0, getString(R.string.menu_about))
            menu.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> startActivity(Intent(this, OdometerActivity::class.java))
                    2 -> startActivity(Intent(this, BackupActivity::class.java))
                    3 -> startActivity(Intent(this, HelpActivity::class.java))
                    4 -> startActivity(Intent(this, AboutActivity::class.java))
                }
                true
            }
            menu.show()
        }
        findViewById<Button>(R.id.btnPrintText).setOnClickListener { onPrintTextClicked() }
        findViewById<Button>(R.id.btnPickImage).setOnClickListener {
            pickImageLauncher.launch("image/*")
        }
        findViewById<Button>(R.id.btnPrintImage).setOnClickListener { onPrintImageClicked() }
        findViewById<Button>(R.id.btnPrintQr).setOnClickListener { onPrintQrClicked() }
        findViewById<Button>(R.id.btnAddTextBatch).setOnClickListener { onAddTextBatchClicked() }
        findViewById<Button>(R.id.btnAddQrBatch).setOnClickListener { onAddQrBatchClicked() }
        findViewById<Button>(R.id.btnAddImageBatch).setOnClickListener { onAddImageBatchClicked() }
        findViewById<Button>(R.id.btnPrintBatch).setOnClickListener { onPrintBatchClicked() }
        findViewById<Button>(R.id.btnClearBatch).setOnClickListener {
            batch.clear()
            updateBatchText()
            appendLog("Lote limpo.")
        }

        appendLog("Cat Mini Print pronto. Toque em Buscar impressora.")
        updateBatchText()
    }

    override fun onDestroy() {
        printer.disconnect()
        super.onDestroy()
    }

    // ---------------- Permissões e Bluetooth ----------------

    private fun ensurePermissions(): Boolean {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            needed.add(Manifest.permission.BLUETOOTH_SCAN)
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
            return false
        }
        return true
    }

    private fun bluetoothEnabled(): Boolean {
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null) {
            appendLog("Bluetooth não disponível neste aparelho.")
            return false
        }
        if (!adapter.isEnabled) {
            enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            appendLog("Ative o Bluetooth e toque em Buscar novamente.")
            return false
        }
        return true
    }

    // ---------------- Ações da tela ----------------

    private fun onScanClicked() {
        if (!ensurePermissions()) return
        if (!bluetoothEnabled()) return
        appendLog("Procurando impressoras por 10 segundos…")
        printer.startScan { devices ->
            runOnUiThread {
                foundDevices = devices
                val names = devices.map { it.name ?: it.address }
                val adapter = ArrayAdapter(
                    this,
                    android.R.layout.simple_spinner_item,
                    names.ifEmpty { listOf("Nenhuma impressora encontrada") }
                )
                adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                spinnerDevice.adapter = adapter
                if (devices.isEmpty()) {
                    appendLog("Nenhuma impressora encontrada. Confira se a MXW01 está ligada.")
                } else {
                    appendLog("Encontradas: ${names.joinToString(", ")}")
                }
            }
        }
    }

    private fun onConnectClicked() {
        val device = selectedDevice
        if (device == null) {
            Toast.makeText(this, "Toque em Buscar impressora primeiro.", Toast.LENGTH_SHORT).show()
            return
        }
        printer.model = spinnerModel.selectedItem.toString()
        printer.newKind = checkNewKind.isChecked
        appendLog("Modelo selecionado: ${printer.model} (novo: ${printer.newKind})")
        if (printer.model.startsWith("MXW")) {
            appendLog("Lembre-se: pressione o botão da impressora para acordá-la antes de imprimir.")
        }
        printer.connect(device)
    }

    private fun selectedRotation(): Int = when (spinnerRotation.selectedItemPosition) {
        1 -> 90
        2 -> 180
        3 -> 270
        else -> 0
    }

    /** Altura da letra escolhida, em milímetros (padrão 5 mm, como antes). */
    private fun selectedTextSizeMm(): Double = when (spinnerTextSize.selectedItemPosition) {
        0 -> 2.0
        1 -> 2.5
        2 -> 3.0
        4 -> 8.0
        5 -> 12.0
        6 -> 18.0
        7 -> 25.0
        8 -> 35.0
        9 -> 45.0
        else -> 5.0
    }

    private fun selectedTextAlign(): Layout.Alignment = when (spinnerTextAlign.selectedItemPosition) {
        1 -> Layout.Alignment.ALIGN_CENTER
        2 -> Layout.Alignment.ALIGN_OPPOSITE
        else -> Layout.Alignment.ALIGN_NORMAL
    }

    // Fontes embutidas (assets/fonts/, baixadas pelo workflow): carregadas
    // uma vez e guardadas aqui. Se alguma falhar, usa a fonte padrão.
    private val bundledFonts = mutableMapOf<String, Typeface>()

    private fun loadBundledFont(assetPath: String, variation: String?): Typeface {
        return bundledFonts.getOrPut(assetPath) {
            try {
                val builder = Typeface.Builder(assets, assetPath)
                if (variation != null) builder.setFontVariationSettings(variation)
                builder.build()
            } catch (e: Exception) {
                Log.e("CatMiniPrint", "Não foi possível carregar a fonte $assetPath", e)
                Typeface.DEFAULT
            }
        }
    }

    private fun selectedFontTypeface(): Typeface = when (spinnerFont.selectedItemPosition) {
        1 -> Typeface.create("sans-serif", Typeface.NORMAL) // Roboto
        2 -> Typeface.MONOSPACE // Roboto Mono
        // Doto: pontos redondos (ROND 100), peso 900 (o mais forte).
        3 -> loadBundledFont("fonts/doto.ttf", "'ROND' 100, 'wght' 900")
        4 -> loadBundledFont("fonts/dotgothic16.ttf", null)
        5 -> loadBundledFont("fonts/courierprime.ttf", null)
        // DotMatrix Mono: matricial de pontos redondos, a mais forte e
        // legível das matriciais (licença OFL, do projeto DotMatrix).
        6 -> loadBundledFont("fonts/dotmatrixmono.ttf", null)
        else -> Typeface.DEFAULT // Padrão
    }

    private fun applyTextSettings() {
        printer.textSizeMm = selectedTextSizeMm()
        printer.textAlignment = selectedTextAlign()
        printer.textTypeface = selectedFontTypeface()
    }

    private fun onPrintTextClicked() {
        val text = editText.text.toString()
        if (text.isBlank()) {
            Toast.makeText(this, "Digite um texto primeiro.", Toast.LENGTH_SHORT).show()
            return
        }
        val rotation = selectedRotation()
        applyTextSettings()
        Thread { printer.printText(text, rotation) }.start()
    }

    private fun onPrintImageClicked() {
        val uri = pickedImageUri
        if (uri == null) {
            Toast.makeText(this, "Escolha uma imagem primeiro.", Toast.LENGTH_SHORT).show()
            return
        }
        val rotation = selectedRotation()
        Thread {
            val bitmap = try {
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            } catch (e: Exception) {
                null
            }
            if (bitmap == null) {
                runOnUiThread { appendLog("Não consegui ler a imagem escolhida.") }
            } else {
                printer.printBitmap(bitmap, rotation)
            }
        }.start()
    }

    private fun onPrintQrClicked() {
        val content = editQr.text.toString()
        if (content.isBlank()) {
            Toast.makeText(this, "Digite o conteúdo do QR Code.", Toast.LENGTH_SHORT).show()
            return
        }
        val rotation = selectedRotation()
        Thread { printer.printQr(content, rotation) }.start()
    }

    private fun onAddTextBatchClicked() {
        val text = editText.text.toString()
        if (text.isBlank()) {
            Toast.makeText(this, "Digite um texto primeiro.", Toast.LENGTH_SHORT).show()
            return
        }
        batch.add(PrintItem.Text(text))
        updateBatchText()
        appendLog("Texto adicionado ao lote (${batch.size} itens).")
    }

    private fun onAddQrBatchClicked() {
        val content = editQr.text.toString()
        if (content.isBlank()) {
            Toast.makeText(this, "Digite o conteúdo do QR Code.", Toast.LENGTH_SHORT).show()
            return
        }
        batch.add(PrintItem.Qr(content))
        updateBatchText()
        appendLog("QR Code adicionado ao lote (${batch.size} itens).")
    }

    private fun onAddImageBatchClicked() {
        val uri = pickedImageUri
        if (uri == null) {
            Toast.makeText(this, "Escolha uma imagem primeiro.", Toast.LENGTH_SHORT).show()
            return
        }
        Thread {
            val bitmap = try {
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (bitmap == null) {
                    appendLog("Não consegui ler a imagem escolhida.")
                } else {
                    batch.add(PrintItem.Image(bitmap))
                    updateBatchText()
                    appendLog("Imagem adicionada ao lote (${batch.size} itens).")
                }
            }
        }.start()
    }

    private fun onPrintBatchClicked() {
        val items = batch.toList()
        if (items.isEmpty()) {
            Toast.makeText(this, "O lote está vazio.", Toast.LENGTH_SHORT).show()
            return
        }
        val rotation = selectedRotation()
        applyTextSettings()
        Thread { printer.printBatch(items, rotation) }.start()
    }

    // ---------------- Utilidades de tela ----------------

    private fun updateBatchText() {
        if (batch.isEmpty()) {
            batchText.text = getString(R.string.batch_empty)
            return
        }
        val sb = StringBuilder()
        for ((index, item) in batch.withIndex()) {
            val label = when (item) {
                is PrintItem.Text -> "Texto: " + item.text.take(30)
                is PrintItem.Image -> "Imagem"
                is PrintItem.Qr -> "QR: " + item.content.take(30)
            }
            sb.append("${index + 1}. $label\n")
        }
        batchText.text = sb.toString()
    }

    private fun appendLog(msg: String) {
        logText.append(msg + "\n")
        scrollLog.post { scrollLog.fullScroll(View.FOCUS_DOWN) }
    }
}
