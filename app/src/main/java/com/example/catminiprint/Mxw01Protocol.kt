package com.example.catminiprint

import android.graphics.Bitmap

/**
 * Protocolo V5X das impressoras da família MXW01 (MXW01, JK01 e similares).
 *
 * ATENÇÃO: a MXW01 NÃO fala o protocolo antigo das "Cat Printer" GB01/GB02/
 * GT01/MX05 (pacotes `51 78`, dados na característica AE01). Ela usa outro
 * protocolo, com pacotes `22 21`, comandos diferentes e os dados de imagem
 * na característica AE03. É por isso que o app conectava mas nada
 * acontecia: a impressora ignorava todos os pacotes `51 78`.
 *
 * Referência: projeto inkless-pocket-cat (dreistudio) — protocolo verificado
 * no aparelho JK01 em 2026-10-15, e a ferramenta de referência
 * tools/mxwprint.py do mesmo projeto. O protocolo foi aprendido com
 * TiMini-Print, CatPrinterBLE e Moblin.
 *
 * Transporte: Bluetooth Low Energy, serviço 0xae30.
 * - AE01: comandos (escrita sem resposta)
 * - AE02: notificações (respostas e status)
 * - AE03: dados de imagem — linhas de 48 bytes (escrita sem resposta)
 * - AE04: segundo canal de notificações (assinar também)
 *
 * Pacote de comando: 22 21 CMD 00 LEN_LO LEN_HI PAYLOAD... CRC8 FF
 * - LEN é little-endian (2 bytes).
 * - CRC-8 (poli 0x07, init 0x00) é calculado SOMENTE sobre o PAYLOAD.
 * - Alguns comandos (A7, A9, AD, A3) usam uma cauda literal `00 00`
 *   em vez de CRC+FF — os bytes exatos estão nas constantes abaixo.
 *
 * Sequência de impressão (igual à ferramenta de referência):
 *   B1 (versão) -> A7 (serial) -> A2 (densidade) -> A9 (iniciar, com o
 *   número de linhas; aguardar a resposta: status 0 = pode imprimir)
 *   -> linhas de 48 bytes em LSB-first para AE03, em blocos de até
 *   180 bytes, respeitando pausa/retomada -> AD (finalizar) ->
 *   aguardar AA (concluído) -> esperar 2 s antes de desconectar.
 *
 * Observações:
 * - A impressora precisa estar acordada: pressione o botão dela antes.
 * - Não pergunte o status com A3 por conta própria: no JK01 o A3 move
 *   papel. O A3 só é enviado como resposta a um B2 da impressora.
 * - Não existe comando de avanço de papel: para avançar, imprime-se
 *   linhas em branco (o teste de avanço faz isso).
 */
object Mxw01Protocol {

    const val SERVICE_UUID_STR = "0000ae30-0000-1000-8000-00805f9b34fb"
    const val CHAR_CONTROL_UUID_STR = "0000ae01-0000-1000-8000-00805f9b34fb"
    const val CHAR_NOTIFY_UUID_STR = "0000ae02-0000-1000-8000-00805f9b34fb"
    const val CHAR_DATA_UUID_STR = "0000ae03-0000-1000-8000-00805f9b34fb"
    const val CHAR_NOTIFY2_UUID_STR = "0000ae04-0000-1000-8000-00805f9b34fb"

    const val PRINTER_WIDTH = 384
    const val BYTES_PER_ROW = 48
    const val CHUNK_SIZE = 180

    /** Escuridão 1..5 (padrão 5, igual à ferramenta de referência). */
    val DENSITY_TABLE = byteArrayOf(0x58, 0x5A, 0x5D, 0x5F, 0x62)

    /** Consulta de versão (B1, payload [0x00]). */
    val CONNECT_INIT = byteArrayOf(
        0x22, 0x21, 0xB1.toByte(), 0x00, 0x01, 0x00, 0x00, 0x00, 0xFF.toByte()
    )

    /** Consulta de serial (A7, sem payload, cauda literal 00 00). */
    val GET_SERIAL = byteArrayOf(
        0x22, 0x21, 0xA7.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00
    )

    /** Finalizar/limpar buffer (AD, payload [0x00], cauda literal 00 00). */
    val FINALIZE = byteArrayOf(
        0x22, 0x21, 0xAD.toByte(), 0x00, 0x01, 0x00, 0x00, 0x00, 0x00
    )

    /** Resposta a um B2 da impressora (A3, payload [0x00, 0x00], cauda 00 00). */
    val STATUS_POLL = byteArrayOf(
        0x22, 0x21, 0xA3.toByte(), 0x00, 0x02, 0x00, 0x00, 0x00, 0x00, 0x00
    )

    /** Marcadores de pausa enviados pela impressora (controle de fluxo). */
    val PAUSE_MARKERS = listOf(
        byteArrayOf(0xAA.toByte(), 0x01),
        byteArrayOf(0x51, 0x78, 0xAE.toByte(), 0x01, 0x01, 0x00, 0x10, 0x70, 0xFF.toByte()),
        byteArrayOf(0x22, 0x21, 0xA8.toByte(), 0x00, 0x01, 0x00, 0x20, 0xE0.toByte(), 0xFF.toByte()),
        byteArrayOf(0x22, 0x21, 0xAE.toByte(), 0x01, 0x01, 0x00, 0x10, 0x70, 0xFF.toByte()),
        byteArrayOf(0x22, 0x21, 0xAE.toByte(), 0x00, 0x01, 0x00, 0x00, 0x00)
    )

    /** Marcadores de retomada enviados pela impressora (controle de fluxo). */
    val RESUME_MARKERS = listOf(
        byteArrayOf(0xAA.toByte(), 0x00),
        byteArrayOf(0x51, 0x78, 0xAE.toByte(), 0x01, 0x01, 0x00, 0x00, 0x00, 0xFF.toByte()),
        byteArrayOf(0x22, 0x21, 0xA8.toByte(), 0x00, 0x01, 0x00, 0x30, 0x90.toByte(), 0xFF.toByte()),
        byteArrayOf(0x22, 0x21, 0xAE.toByte(), 0x01, 0x01, 0x00, 0x00, 0x00, 0xFF.toByte()),
        byteArrayOf(0x22, 0x21, 0xAE.toByte(), 0x00, 0x01, 0x00, 0x10, 0x00)
    )

    /** Monta um pacote de comando: 22 21 CMD 00 LEN_LO LEN_HI PAYLOAD CRC FF. */
    fun packet(op: Byte, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        out[0] = 0x22
        out[1] = 0x21
        out[2] = op
        out[3] = 0
        out[4] = (payload.size and 0xFF).toByte()
        out[5] = ((payload.size shr 8) and 0xFF).toByte()
        payload.copyInto(out, 6)
        out[6 + payload.size] = CatProtocol.crc8(payload)
        out[7 + payload.size] = 0xFF.toByte()
        return out
    }

    /** Densidade/escuridão (comando 0xA2, escuridão 1..5). */
    fun densityPacket(darkness: Int): ByteArray {
        val d = darkness.coerceIn(1, 5)
        return packet(0xA2.toByte(), byteArrayOf(DENSITY_TABLE[d - 1]))
    }

    /**
     * Início de impressão (comando 0xA9): número de linhas, 0x30 e uma
     * cauda literal `00 00` em vez de CRC+FF.
     */
    fun startPrintPacket(rows: Int): ByteArray = byteArrayOf(
        0x22, 0x21, 0xA9.toByte(), 0x00, 0x04, 0x00,
        (rows and 0xFF).toByte(), ((rows shr 8) and 0xFF).toByte(),
        0x30, 0x00, 0x00, 0x00
    )

    /**
     * Converte um bitmap em dados de imagem: dithering Floyd-Steinberg
     * para 1 bit e empacotamento LSB-first (o pixel x vai para o bit
     * x % 8 do byte x / 8, sem inversão de bits). O bitmap de entrada
     * deve ter 384 px de largura. Retorna altura * 48 bytes.
     */
    fun bitmapToRaster(src: Bitmap): ByteArray {
        val w = src.width
        val h = src.height
        val gray = FloatArray(w * h)
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            gray[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }
        val mono = BooleanArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                val old = gray[idx]
                val newVal = if (old < 128f) 0f else 255f
                mono[idx] = newVal == 0f
                val err = old - newVal
                if (x + 1 < w) gray[idx + 1] += err * 7f / 16f
                if (y + 1 < h) {
                    if (x > 0) gray[idx + w - 1] += err * 3f / 16f
                    gray[idx + w] += err * 5f / 16f
                    if (x + 1 < w) gray[idx + w + 1] += err * 1f / 16f
                }
            }
        }
        val out = ByteArray(h * BYTES_PER_ROW)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (mono[y * w + x]) {
                    val pos = y * BYTES_PER_ROW + x / 8
                    out[pos] = (out[pos].toInt() or (1 shl (x % 8))).toByte()
                }
            }
        }
        return out
    }

    /** Notificações que a impressora pode enviar. */
    sealed class Mxw01Notification {
        object Pause : Mxw01Notification()
        object Resume : Mxw01Notification()
        data class StartAck(val status: Int) : Mxw01Notification()
        object Done : Mxw01Notification()
        data class Firmware(val text: String) : Mxw01Notification()
        data class Serial(val text: String) : Mxw01Notification()
        data class Status(
            val state: Int,
            val battery: Int,
            val temperature: Int,
            val errorGroup: Int,
            val errorCode: Int
        ) : Mxw01Notification()

        object WantsStatusPoll : Mxw01Notification()
        data class Other(val data: ByteArray) : Mxw01Notification()
    }

    /** Classifica uma notificação recebida da impressora. */
    fun parseNotification(data: ByteArray): Mxw01Notification {
        if (PAUSE_MARKERS.any { it.contentEquals(data) }) return Mxw01Notification.Pause
        if (RESUME_MARKERS.any { it.contentEquals(data) }) return Mxw01Notification.Resume
        if (data.size == 1 && data[0] == 0xAA.toByte()) return Mxw01Notification.Done
        if (data.size < 6 || data[0] != 0x22.toByte() || data[1] != 0x21.toByte()) {
            return Mxw01Notification.Other(data)
        }
        val len = (data[4].toInt() and 0xFF) or ((data[5].toInt() and 0xFF) shl 8)
        val bodyEnd = minOf(data.size, 6 + len)
        val body = data.copyOfRange(6, bodyEnd)
        return when (data[2]) {
            0xB1.toByte() -> Mxw01Notification.Firmware(
                String(body, Charsets.UTF_8).substringBefore('\u0000')
            )
            0xA7.toByte() -> Mxw01Notification.Serial(
                body.joinToString("") { "%02x".format(it) }
            )
            0xA9.toByte() -> Mxw01Notification.StartAck(
                body.firstOrNull()?.toInt()?.and(0xFF) ?: 0xFF
            )
            0xAA.toByte() -> Mxw01Notification.Done
            0xA1.toByte() -> if (body.size >= 8) {
                Mxw01Notification.Status(
                    body[0].toInt() and 0xFF,
                    body[3].toInt() and 0xFF,
                    body[4].toInt() and 0xFF,
                    body[6].toInt() and 0xFF,
                    body[7].toInt() and 0xFF
                )
            } else {
                Mxw01Notification.Other(data)
            }
            0xB2.toByte() -> Mxw01Notification.WantsStatusPoll
            else -> Mxw01Notification.Other(data)
        }
    }
}
