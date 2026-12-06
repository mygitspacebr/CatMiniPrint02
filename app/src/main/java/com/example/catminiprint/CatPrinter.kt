package com.example.catminiprint

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Um item da fila de impressão em lote. */
sealed class PrintItem {
    data class Text(val text: String) : PrintItem()
    data class Image(val bitmap: Bitmap) : PrintItem()
    data class Qr(val content: String) : PrintItem()
}

/**
 * Gerencia a conexão Bluetooth LE com a impressora e o envio dos dados.
 * Todas as operações de impressão devem rodar fora da thread principal
 * (elas fazem pausas entre linhas e aguardam respostas da impressora).
 *
 * Dois protocolos, conforme o modelo:
 * - MXW01 (família MXW01: MXW01, JK01...): protocolo V5X, pacotes
 *   `22 21`, comandos na AE01 e dados de imagem na AE03. Ver
 *   Mxw01Protocol. A impressora precisa estar acordada (pressione o
 *   botão dela) antes de imprimir.
 * - GB01, GB02, GB03, GT01, YT01, MX05, MX06, MX10: protocolo antigo
 *   das "Cat Printer", pacotes `51 78`, tudo na AE01. Ver CatProtocol.
 */
class CatPrinter(private val context: Context) {

    var onLog: ((String) -> Unit)? = null
    var onConnected: ((String) -> Unit)? = null
    var onDisconnected: (() -> Unit)? = null

    /** Chamado quando a impressora envia o status com a carga da bateria (%). */
    var onBattery: ((Int) -> Unit)? = null

    /** Última carga da bateria informada pela impressora, em %, ou null. */
    var lastBattery: Int? = null
        private set

    companion object {
        private const val PREFS_NAME = "catminiprint"
        private const val KEY_TOTAL_ROWS = "total_rows"

        /** Altura de uma linha de impressão a 200 DPI, em milímetros. */
        const val MM_PER_ROW = 25.4 / 200.0 // 0,127 mm

        /** Total de linhas impressas e avançadas, guardado no aparelho. */
        fun getTotalRows(context: Context): Long =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_TOTAL_ROWS, 0L)

        fun setTotalRows(context: Context, rows: Long) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putLong(KEY_TOTAL_ROWS, rows).apply()
        }

        /** Total impresso em metros, a partir das linhas guardadas. */
        fun getTotalMeters(context: Context): Double =
            getTotalRows(context) * MM_PER_ROW / 1000.0
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Soma linhas ao odômetro (papel impresso ou avançado). */
    private fun addRows(n: Int) {
        if (n <= 0) return
        prefs.edit().putLong(KEY_TOTAL_ROWS, prefs.getLong(KEY_TOTAL_ROWS, 0L) + n).apply()
    }

    /** Modelo selecionado na tela (MXW01, GB01, GB02, GB03, MX05, MX06, MX10). */
    var model: String = "MXW01"

    /**
     * Modelos novos do protocolo antigo usam um prefixo 0x12 no comando
     * de início de impressão (só GB03, segundo o projeto Cat-Printer).
     * Não se aplica à MXW01, que usa outro protocolo.
     */
    var newKind: Boolean = true

    /** Escuridão da impressão MXW01, 1..5 (padrão 5). */
    var darkness: Int = 5

    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    }

    private var gatt: BluetoothGatt? = null
    private var dataChar: BluetoothGattCharacteristic? = null
    private var rasterChar: BluetoothGattCharacteristic? = null
    private var notify2Char: BluetoothGattCharacteristic? = null
    private var scanning = false
    private val foundDevices = LinkedHashMap<String, BluetoothDevice>()

    @Volatile
    private var servicesDiscovered = false

    @Volatile
    private var paused = false

    @Volatile
    private var negotiatedMtu: Int = 23

    @Volatile
    private var a9Status: Int? = null
    @Volatile
    private var a9Latch = CountDownLatch(1)
    @Volatile
    private var aaLatch = CountDownLatch(1)

    /** A MXW01 usa o protocolo V5X; os demais modelos usam o antigo. */
    fun useMxw01(): Boolean = model.startsWith("MXW")

    val isConnected: Boolean get() = gatt != null && dataChar != null

    private fun log(msg: String) {
        onLog?.invoke(msg)
    }

    // ---------------- Busca BLE ----------------

    @SuppressLint("MissingPermission")
    fun startScan(onDone: (List<BluetoothDevice>) -> Unit) {
        val scanner = bluetoothAdapter?.bluetoothLeScanner
        if (scanner == null) {
            log("Scanner BLE indisponível neste aparelho.")
            onDone(emptyList())
            return
        }
        foundDevices.clear()
        scanning = true
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        try {
            scanner.startScan(null, settings, scanCallback)
        } catch (e: Exception) {
            log("Erro ao iniciar a busca: ${e.message}")
            scanning = false
            onDone(emptyList())
            return
        }
        Handler(Looper.getMainLooper()).postDelayed({
            stopScan()
            onDone(foundDevices.values.toList())
        }, 10_000)
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        if (!scanning) return
        scanning = false
        try {
            bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            // Ignora: o scanner pode já estar parado.
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val name = device.name ?: return
            val services = result.scanRecord?.serviceUuids?.map { it.uuid.toString() } ?: emptyList()
            val isCat = services.any { it.startsWith("0000ae30") } ||
                name.startsWith("MX") || name.startsWith("GB") ||
                name.startsWith("GT") || name.startsWith("YT")
            if (isCat && !foundDevices.containsKey(device.address)) {
                foundDevices[device.address] = device
                log("Encontrada: $name (${device.address})")
            }
        }

        override fun onScanFailed(errorCode: Int) {
            log("Falha na busca BLE: $errorCode")
        }
    }

    // ---------------- Conexão ----------------

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice) {
        if (gatt != null) disconnect()
        servicesDiscovered = false
        log("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}).")
        log("Conectando em ${device.name} (${device.address})…")
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (e: Exception) {
            // Ignora.
        }
        gatt = null
        dataChar = null
        rasterChar = null
        notify2Char = null
        servicesDiscovered = false
        paused = false
    }

    @SuppressLint("MissingPermission")
    private fun enableNotifications(gatt: BluetoothGatt, char: BluetoothGattCharacteristic?) {
        if (char == null) return
        try {
            gatt.setCharacteristicNotification(char, true)
            val desc = char.getDescriptor(
                UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
            )
            if (desc != null) {
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT >= 33) {
                    gatt.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    gatt.writeDescriptor(desc)
                }
            }
        } catch (e: Exception) {
            log("Não consegui ativar notificações: ${e.message}")
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                log("Conectado. Pedindo MTU…")
                // O MTU é pedido primeiro e a descoberta de serviços só
                // começa quando ele responde: o Android descarta a segunda
                // operação se as duas forem pedidas ao mesmo tempo, e sem
                // a descoberta o app nunca encontra o serviço da impressora.
                gatt.requestMtu(256)
                Handler(Looper.getMainLooper()).postDelayed({
                    if (!servicesDiscovered) {
                        log("MTU não respondeu; descobrindo serviços mesmo assim…")
                        try {
                            gatt.discoverServices()
                        } catch (e: Exception) {
                            // Ignora.
                        }
                    }
                }, 2000)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                dataChar = null
                rasterChar = null
                notify2Char = null
                servicesDiscovered = false
                this@CatPrinter.gatt = null
                paused = false
                log("Desconectado.")
                onDisconnected?.invoke()
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            negotiatedMtu = mtu
            log("MTU negociado: $mtu")
            if (!servicesDiscovered) {
                gatt.discoverServices()
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            // Quando a ativação das notificações da AE02 termina, ativa
            // as da AE04 (segundo canal da MXW01). Uma de cada vez, pois
            // o Android também descarta escritas simultâneas.
            if (status == BluetoothGatt.GATT_SUCCESS && useMxw01()) {
                val n2 = notify2Char
                if (n2 != null) {
                    notify2Char = null
                    enableNotifications(gatt, n2)
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            servicesDiscovered = true
            val service = gatt.getService(UUID.fromString(Mxw01Protocol.SERVICE_UUID_STR))
            if (service == null) {
                log("Serviço ae30 não encontrado nesta impressora.")
                return
            }
            dataChar = service.getCharacteristic(UUID.fromString(Mxw01Protocol.CHAR_CONTROL_UUID_STR))
            val notifyChar = service.getCharacteristic(UUID.fromString(Mxw01Protocol.CHAR_NOTIFY_UUID_STR))
            rasterChar = service.getCharacteristic(UUID.fromString(Mxw01Protocol.CHAR_DATA_UUID_STR))
            notify2Char = service.getCharacteristic(UUID.fromString(Mxw01Protocol.CHAR_NOTIFY2_UUID_STR))
            enableNotifications(gatt, notifyChar)
            if (dataChar == null) {
                log("Característica ae01 não encontrada nesta impressora.")
                return
            }
            if (useMxw01() && rasterChar == null) {
                log("Característica ae03 não encontrada nesta impressora.")
                return
            }
            log("Pronta para imprimir.")
            if (!useMxw01()) {
                try {
                    writeRaw(CatProtocol.getStatePacket())
                } catch (e: Exception) {
                    // Ignora: a consulta de estado é opcional.
                }
            }
            onConnected?.invoke(gatt.device?.name ?: "impressora")
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleNotification(value)
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            // Android 12 e anteriores chamam esta versão (sem o valor);
            // a versão com o valor só existe a partir do Android 13.
            // Sem ela, o app nunca recebe as respostas da impressora.
            val value = characteristic.value ?: return
            handleNotification(value)
        }

        private fun handleNotification(value: ByteArray) {
            if (useMxw01()) {
                when (val n = Mxw01Protocol.parseNotification(value)) {
                    is Mxw01Protocol.Mxw01Notification.Pause -> {
                        paused = true
                        log("Impressora pediu pausa (buffer cheio).")
                    }
                    is Mxw01Protocol.Mxw01Notification.Resume -> {
                        paused = false
                        log("Impressora liberou o envio.")
                    }
                    is Mxw01Protocol.Mxw01Notification.StartAck -> {
                        a9Status = n.status
                        a9Latch.countDown()
                        log("Resposta de início da impressão: status ${n.status} (0 = pronta).")
                    }
                    is Mxw01Protocol.Mxw01Notification.Done -> {
                        aaLatch.countDown()
                        log("Impressora confirmou a impressão (AA).")
                    }
                    is Mxw01Protocol.Mxw01Notification.Firmware -> {
                        log("Firmware: ${n.text}")
                    }
                    is Mxw01Protocol.Mxw01Notification.Serial -> {
                        log("Serial: ${n.text}")
                    }
                    is Mxw01Protocol.Mxw01Notification.Status -> {
                        lastBattery = n.battery
                        onBattery?.invoke(n.battery)
                        log("Status: estado=${n.state} bateria=${n.battery}% temp=${n.temperature}")
                    }
                    is Mxw01Protocol.Mxw01Notification.WantsStatusPoll -> {
                        log("Impressora pediu status (B2).")
                        Thread {
                            Thread.sleep(700)
                            writeRaw(Mxw01Protocol.STATUS_POLL)
                        }.start()
                    }
                    is Mxw01Protocol.Mxw01Notification.Other -> {
                        log("Resposta da impressora: " + value.joinToString(" ") { "%02X".format(it) })
                    }
                }
            } else {
                // Controle de fluxo do protocolo antigo: pausa/retomada.
                if (value.contentEquals(CatProtocol.FLOW_PAUSE)) {
                    paused = true
                    log("Impressora pediu pausa (buffer cheio).")
                } else if (value.contentEquals(CatProtocol.FLOW_RESUME)) {
                    paused = false
                    log("Impressora liberou o envio.")
                } else {
                    log("Resposta da impressora: " + value.joinToString(" ") { "%02X".format(it) })
                }
            }
        }
    }

    // ---------------- Escrita ----------------

    /** Escreve na AE01 (comandos; no protocolo antigo, também os dados). */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    @Synchronized
    private fun writeRaw(bytes: ByteArray): Boolean {
        val g = gatt ?: return false
        val c = dataChar ?: return false
        return try {
            c.value = bytes
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            val ok = g.writeCharacteristic(c)
            if (!ok) log("Escrita BLE recusada pelo Android.")
            ok
        } catch (e: Exception) {
            log("Erro de escrita BLE: ${e.message}")
            false
        }
    }

    /** Escreve na AE03 (dados de imagem da MXW01). */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    @Synchronized
    private fun writeRaster(bytes: ByteArray): Boolean {
        val g = gatt ?: return false
        val c = rasterChar ?: return false
        return try {
            c.value = bytes
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            val ok = g.writeCharacteristic(c)
            if (!ok) log("Escrita BLE recusada pelo Android.")
            ok
        } catch (e: Exception) {
            log("Erro de escrita BLE: ${e.message}")
            false
        }
    }

    /** Espera a impressora liberar o envio (controle de fluxo). */
    private fun waitIfPaused(timeoutMs: Int) {
        var waited = 0
        while (paused && waited < timeoutMs) {
            Thread.sleep(200)
            waited += 200
        }
        if (paused) {
            log("A impressora continua pausada após ${timeoutMs / 1000} s; seguindo mesmo assim.")
            paused = false
        }
    }

    private fun sendCommand(bytes: ByteArray, label: String) {
        waitIfPaused(10_000)
        val ok = writeRaw(bytes)
        if (!ok) log("Falha ao enviar: $label")
        Thread.sleep(20)
    }

    private fun sendControl(bytes: ByteArray, label: String) {
        val ok = writeRaw(bytes)
        if (!ok) log("Falha ao enviar: $label")
    }

    // ---------------- Sequência de impressão (protocolo antigo) ----------------

    /** Comandos iniciais de uma impressão (igual ao projeto Cat-Printer). */
    private fun preparePrint() {
        sendCommand(CatProtocol.getStatePacket(), "estado")
        sendCommand(CatProtocol.startPrintingPacket(newKind), "iniciar impressão")
        sendCommand(CatProtocol.setDpiPacket(), "DPI 200")
        sendCommand(CatProtocol.setSpeedPacket(32), "velocidade 32")
        sendCommand(CatProtocol.setEnergyPacket(0x3000), "energia")
        sendCommand(CatProtocol.applyEnergyPacket(), "aplicar energia")
        sendCommand(CatProtocol.updateDevicePacket(), "atualizar")
        sendCommand(CatProtocol.LATTICE_START, "início do lattice")
    }

    /** Comandos finais de uma impressão (protocolo antigo). */
    private fun finishPrint() {
        sendCommand(CatProtocol.LATTICE_END, "fim do lattice")
        sendCommand(CatProtocol.setSpeedPacket(8), "velocidade 8")
        sendCommand(CatProtocol.feedPacket(128), "avanço de papel")
        sendCommand(CatProtocol.getStatePacket(), "estado")
    }

    private fun printOldBitmap(bitmap: Bitmap, rotationDegrees: Int) {
        val rotated = CatProtocol.rotateBitmap(bitmap, rotationDegrees)
        val scaled = CatProtocol.scaleToWidth(rotated)
        val lines = CatProtocol.bitmapToScanlines(scaled)
        log("Imprimindo ${lines.size} linhas…")
        preparePrint()
        for (line in lines) {
            waitIfPaused(10_000)
            val ok = writeRaw(CatProtocol.buildPacket(CatProtocol.CMD_DATA_LINE, line))
            if (!ok) {
                log("Falha ao enviar uma linha da imagem.")
                return
            }
            Thread.sleep(15)
        }
        finishPrint()
        // Linhas da imagem + avanço de 128 linhas no final.
        addRows(lines.size + 128)
        log("Impressão concluída.")
    }

    // ---------------- Impressão MXW01 (protocolo V5X) ----------------

    /**
     * Imprime um bitmap na MXW01, seguindo a ferramenta de referência:
     * B1 -> A7 -> A2 (densidade) -> A9 (aguarda resposta) -> linhas
     * para AE03 em blocos de até 180 bytes -> AD -> aguarda AA -> 2 s.
     * Deve rodar fora da thread principal.
     *
     * `finalize = false` pula o AD final: o AD dispara o avanço extra
     * de fim de impressão da impressora (medido: ~13 mm a mais), então
     * só o avanço de papel usa sem finalizar — o papel anda só as
     * linhas enviadas. Impressões normais sempre finalizam.
     */
    private fun printMxw01(bitmap: Bitmap, rotationDegrees: Int, finalize: Boolean = true) {
        val rotated = CatProtocol.rotateBitmap(bitmap, rotationDegrees)
        val scaled = CatProtocol.scaleToWidth(rotated)
        val raster = Mxw01Protocol.bitmapToRaster(scaled)
        val rows = scaled.height
        log("Imprimindo $rows linhas (protocolo MXW01)…")
        a9Latch = CountDownLatch(1)
        aaLatch = CountDownLatch(1)
        a9Status = null
        sendControl(Mxw01Protocol.CONNECT_INIT, "versão (B1)")
        Thread.sleep(500)
        sendControl(Mxw01Protocol.GET_SERIAL, "serial (A7)")
        Thread.sleep(300)
        sendControl(Mxw01Protocol.densityPacket(darkness), "densidade")
        Thread.sleep(100)
        sendControl(Mxw01Protocol.startPrintPacket(rows), "iniciar impressão (A9)")
        val acked = a9Latch.await(5, TimeUnit.SECONDS)
        if (!acked) {
            log("A impressora não respondeu ao início da impressão. Confira se ela está ligada e acordada (pressione o botão dela).")
            return
        }
        if (a9Status != 0) {
            log("Impressora não está pronta (status $a9Status). Confira papel e tampa.")
            return
        }
        val chunkSize = minOf(Mxw01Protocol.CHUNK_SIZE, (negotiatedMtu - 5).coerceAtLeast(18))
        var offset = 0
        while (offset < raster.size) {
            waitIfPaused(30_000)
            val end = minOf(offset + chunkSize, raster.size)
            val ok = writeRaster(raster.copyOfRange(offset, end))
            if (!ok) {
                log("Falha ao enviar dados da imagem.")
                return
            }
            offset = end
            Thread.sleep(30)
        }
        // Todas as linhas foram enviadas: contam no odômetro mesmo que
        // a confirmação AA não chegue (o papel já foi impresso).
        addRows(rows)
        if (!finalize) {
            // Avanço de papel: sem o AD a impressora não faz o avanço
            // extra de fim de impressão; o papel anda só as linhas
            // enviadas. Espera 1 s para o último bloco chegar.
            log("Avanço concluído.")
            Thread.sleep(1000)
            return
        }
        sendControl(Mxw01Protocol.FINALIZE, "finalizar (AD)")
        val done = aaLatch.await(60, TimeUnit.SECONDS)
        if (done) {
            log("Impressão concluída.")
        } else {
            log("Dados enviados, mas a impressora não confirmou em 60 s. Confira o papel.")
        }
        Thread.sleep(2000)
    }

    /** Avanço de papel na MXW01: imprime linhas em branco (não há comando de avanço). */
    private fun testFeedMxw01() {
        log("Testando avanço de papel (linhas em branco)…")
        val blank = Bitmap.createBitmap(
            Mxw01Protocol.PRINTER_WIDTH, 64, Bitmap.Config.ARGB_8888
        )
        blank.eraseColor(Color.WHITE)
        printMxw01(blank, 0)
    }

    /** Teste isolado: só avança o papel, sem imprimir nada. */
    fun testFeed() {
        if (!isConnected) {
            log("Não conectado a nenhuma impressora.")
            return
        }
        if (useMxw01()) {
            testFeedMxw01()
            return
        }
        log("Testando avanço de papel…")
        val ok = writeRaw(CatProtocol.feedPacket(128))
        if (ok) addRows(128)
        log(if (ok) "Comando de avanço enviado." else "Falha ao enviar o avanço.")
    }

    /**
     * Avança o papel em milímetros (3 mm = 24 linhas a 200 DPI).
     * Só avança: a impressora não tem comando nem mecanismo para
     * recuar o papel.
     *
     * Na MXW01 o avanço vai sem o AD final: o AD dispara o avanço
     * extra de fim de impressão (~13 mm medidos), maior que os 3 mm
     * pedidos — por isso antes o botão andava 16 mm no total.
     */
    fun advancePaperMm(mm: Double) {
        if (!isConnected) {
            log("Não conectado a nenhuma impressora.")
            return
        }
        val rows = (mm / MM_PER_ROW).roundToInt().coerceAtLeast(1)
        log("Avançando o papel $mm mm ($rows linhas)…")
        if (useMxw01()) {
            val blank = Bitmap.createBitmap(
                Mxw01Protocol.PRINTER_WIDTH, rows, Bitmap.Config.ARGB_8888
            )
            blank.eraseColor(Color.WHITE)
            printMxw01(blank, 0, finalize = false)
        } else {
            val ok = writeRaw(CatProtocol.feedPacket(rows))
            if (ok) {
                addRows(rows)
                log("Papel avançado.")
            } else {
                log("Falha ao avançar o papel.")
            }
        }
    }

    // ---------------- Impressão (geral) ----------------

    /**
     * Imprime um bitmap (qualquer tamanho). Aplica rotação e ajuste para
     * 384 px de largura. Deve rodar fora da thread principal.
     */
    fun printBitmap(bitmap: Bitmap, rotationDegrees: Int) {
        if (!isConnected) {
            log("Não conectado a nenhuma impressora.")
            return
        }
        try {
            if (useMxw01()) {
                printMxw01(bitmap, rotationDegrees)
            } else {
                printOldBitmap(bitmap, rotationDegrees)
            }
        } catch (e: Exception) {
            log("Falha ao imprimir: ${e.message}")
        }
    }

    fun printText(text: String, rotationDegrees: Int, density: Float) {
        val bitmap = CatProtocol.renderTextToBitmap(text, 36f, density)
        printBitmap(bitmap, rotationDegrees)
    }

    fun printQr(content: String, rotationDegrees: Int) {
        val bitmap = CatProtocol.qrToBitmap(content)
        if (bitmap == null) {
            log("Não consegui gerar o QR Code.")
            return
        }
        printBitmap(bitmap, rotationDegrees)
    }

    /** Imprime todos os itens da fila em sequência, com avanço entre eles. */
    fun printBatch(items: List<PrintItem>, rotationDegrees: Int, density: Float) {
        if (!isConnected) {
            log("Não conectado a nenhuma impressora.")
            return
        }
        if (items.isEmpty()) {
            log("O lote está vazio.")
            return
        }
        log("Imprimindo lote com ${items.size} itens…")
        for ((index, item) in items.withIndex()) {
            log("Item ${index + 1} de ${items.size}…")
            when (item) {
                is PrintItem.Text -> printText(item.text, rotationDegrees, density)
                is PrintItem.Image -> printBitmap(item.bitmap, rotationDegrees)
                is PrintItem.Qr -> printQr(item.content, rotationDegrees)
            }
            if (index < items.size - 1) {
                if (useMxw01()) {
                    testFeedMxw01()
                } else {
                    val ok = writeRaw(CatProtocol.feedPacket(16))
                    if (ok) addRows(16)
                }
                Thread.sleep(300)
            }
        }
        log("Lote concluído.")
    }
}
