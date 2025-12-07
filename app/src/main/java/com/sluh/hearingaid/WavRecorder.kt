package com.sluh.hearingaid

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Класс для записи аудио в WAV файл.
 * Сохраняет в папку "Музыка" с именем "Sluh_YYYYMMDD_HHmmss.wav"
 */
class WavRecorder(private val context: Context) {

    companion object {
        private const val SAMPLE_RATE = 44100
        private const val CHANNELS = 1
        private const val BITS_PER_SAMPLE = 16
    }

    private var outputStream: OutputStream? = null
    private var tempFile: File? = null
    private var isRecording = false
    private var bytesWritten = 0L

    /**
     * Начать запись
     */
    fun startRecording(): Boolean {
        if (isRecording) return false

        try {
            // Создаём временный файл для записи сырых данных
            tempFile = File(context.cacheDir, "temp_recording.raw")
            outputStream = FileOutputStream(tempFile)
            bytesWritten = 0L
            isRecording = true
            return true
        } catch (e: Exception) {
            e.printStackTrace()
            return false
        }
    }

    /**
     * Записать порцию аудио данных
     */
    fun writeData(buffer: ShortArray, size: Int) {
        if (!isRecording) return

        try {
            // Конвертируем Short в байты (little-endian)
            val byteBuffer = ByteArray(size * 2)
            for (i in 0 until size) {
                val sample = buffer[i].toInt()
                byteBuffer[i * 2] = (sample and 0xFF).toByte()
                byteBuffer[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
            }
            outputStream?.write(byteBuffer)
            bytesWritten += byteBuffer.size
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * Остановить запись и сохранить WAV файл
     * @return путь к сохранённому файлу или null при ошибке
     */
    fun stopRecording(): String? {
        if (!isRecording) return null

        isRecording = false

        try {
            outputStream?.close()
            outputStream = null

            val temp = tempFile ?: return null

            // Генерируем имя файла с датой и временем
            val dateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())
            val fileName = "Sluh_${dateFormat.format(Date())}.wav"

            // Сохраняем в папку Музыка
            val savedPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveToMediaStore(temp, fileName)
            } else {
                saveToExternalStorage(temp, fileName)
            }

            // Удаляем временный файл
            temp.delete()
            tempFile = null

            return savedPath

        } catch (e: Exception) {
            e.printStackTrace()
            return null
        }
    }

    /**
     * Сохранение через MediaStore (Android 10+)
     */
    private fun saveToMediaStore(tempFile: File, fileName: String): String? {
        val contentValues = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
            put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, contentValues)
            ?: return null

        resolver.openOutputStream(uri)?.use { output ->
            writeWavFile(tempFile, output)
        }

        contentValues.clear()
        contentValues.put(MediaStore.Audio.Media.IS_PENDING, 0)
        resolver.update(uri, contentValues, null, null)

        return "${Environment.DIRECTORY_MUSIC}/$fileName"
    }

    /**
     * Сохранение напрямую (Android 9 и ниже)
     */
    private fun saveToExternalStorage(tempFile: File, fileName: String): String? {
        val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        if (!musicDir.exists()) musicDir.mkdirs()

        val wavFile = File(musicDir, fileName)
        FileOutputStream(wavFile).use { output ->
            writeWavFile(tempFile, output)
        }

        return wavFile.absolutePath
    }

    /**
     * Записывает WAV файл с правильным заголовком
     */
    private fun writeWavFile(rawFile: File, output: OutputStream) {
        val rawData = rawFile.readBytes()
        val dataSize = rawData.size

        // WAV Header (44 bytes)
        output.write(createWavHeader(dataSize))
        output.write(rawData)
    }

    /**
     * Создаёт WAV заголовок
     */
    private fun createWavHeader(dataSize: Int): ByteArray {
        val totalSize = dataSize + 36
        val byteRate = SAMPLE_RATE * CHANNELS * BITS_PER_SAMPLE / 8
        val blockAlign = CHANNELS * BITS_PER_SAMPLE / 8

        return byteArrayOf(
            // RIFF header
            'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
            (totalSize and 0xFF).toByte(),
            ((totalSize shr 8) and 0xFF).toByte(),
            ((totalSize shr 16) and 0xFF).toByte(),
            ((totalSize shr 24) and 0xFF).toByte(),
            'W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte(),

            // fmt chunk
            'f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte(),
            16, 0, 0, 0,  // Chunk size (16 for PCM)
            1, 0,         // Audio format (1 = PCM)
            CHANNELS.toByte(), 0,
            (SAMPLE_RATE and 0xFF).toByte(),
            ((SAMPLE_RATE shr 8) and 0xFF).toByte(),
            ((SAMPLE_RATE shr 16) and 0xFF).toByte(),
            ((SAMPLE_RATE shr 24) and 0xFF).toByte(),
            (byteRate and 0xFF).toByte(),
            ((byteRate shr 8) and 0xFF).toByte(),
            ((byteRate shr 16) and 0xFF).toByte(),
            ((byteRate shr 24) and 0xFF).toByte(),
            blockAlign.toByte(), 0,
            BITS_PER_SAMPLE.toByte(), 0,

            // data chunk
            'd'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte(),
            (dataSize and 0xFF).toByte(),
            ((dataSize shr 8) and 0xFF).toByte(),
            ((dataSize shr 16) and 0xFF).toByte(),
            ((dataSize shr 24) and 0xFF).toByte()
        )
    }

    fun isRecording() = isRecording

    /**
     * Отменить запись без сохранения
     */
    fun cancelRecording() {
        isRecording = false
        try {
            outputStream?.close()
            tempFile?.delete()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        outputStream = null
        tempFile = null
    }
}
