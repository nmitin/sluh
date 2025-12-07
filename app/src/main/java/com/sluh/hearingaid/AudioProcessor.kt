package com.sluh.hearingaid

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlin.math.max
import kotlin.math.min

/**
 * Класс для обработки аудио в реальном времени.
 * Захватывает звук с микрофона, усиливает и воспроизводит в наушники.
 */
class AudioProcessor {

    companion object {
        // Частота дискретизации (44.1 кГц — стандарт)
        private const val SAMPLE_RATE = 44100

        // Моно-канал
        private const val CHANNEL_IN = AudioFormat.CHANNEL_IN_MONO
        private const val CHANNEL_OUT = AudioFormat.CHANNEL_OUT_MONO

        // 16-битный звук
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT

        // Частоты человеческой речи: 300 Hz - 3400 Hz
        private const val SPEECH_LOW_FREQ = 300f
        private const val SPEECH_HIGH_FREQ = 3400f
    }

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null

    private var isRunning = false
    private var processingThread: Thread? = null

    // Настройки
    var gain: Float = 2.0f
    var speechFilterEnabled: Boolean = true
    var filterStrength: Float = 0.5f  // 0.0 - мягкий, 1.0 - жёсткий
    var playbackEnabled: Boolean = true  // false = только запись, без воспроизведения

    // Запись в файл
    var wavRecorder: WavRecorder? = null
    var isRecordingToFile: Boolean = false

    // Буферы для фильтрации (Biquad фильтр 2-го порядка)
    // High-pass фильтр (убирает низкие частоты)
    private var hpX1: Float = 0f
    private var hpX2: Float = 0f
    private var hpY1: Float = 0f
    private var hpY2: Float = 0f

    // Low-pass фильтр (убирает высокие частоты)
    private var lpX1: Float = 0f
    private var lpX2: Float = 0f
    private var lpY1: Float = 0f
    private var lpY2: Float = 0f

    /**
     * Запуск обработки аудио
     */
    fun start(): Boolean {
        if (isRunning) return true

        val bufferSize = max(
            AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_IN, AUDIO_FORMAT),
            AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_OUT, AUDIO_FORMAT)
        )

        if (bufferSize == AudioRecord.ERROR || bufferSize == AudioRecord.ERROR_BAD_VALUE) {
            return false
        }

        try {
            // Создаём запись с микрофона
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_IN,
                AUDIO_FORMAT,
                bufferSize * 2
            )

            // Создаём воспроизведение в наушники
            audioTrack = AudioTrack(
                AudioManager.STREAM_MUSIC,
                SAMPLE_RATE,
                CHANNEL_OUT,
                AUDIO_FORMAT,
                bufferSize * 2,
                AudioTrack.MODE_STREAM
            )

            // Включаем системное шумоподавление если доступно
            audioRecord?.audioSessionId?.let { sessionId ->
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(sessionId)
                    noiseSuppressor?.enabled = true
                }
                if (AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = AcousticEchoCanceler.create(sessionId)
                    echoCanceler?.enabled = true
                }
            }

            audioRecord?.startRecording()
            audioTrack?.play()

            isRunning = true

            // Запускаем поток обработки
            processingThread = Thread {
                processAudio(bufferSize)
            }.apply {
                priority = Thread.MAX_PRIORITY
                start()
            }

            return true

        } catch (e: SecurityException) {
            stop()
            return false
        } catch (e: Exception) {
            stop()
            return false
        }
    }

    /**
     * Остановка обработки
     */
    fun stop() {
        isRunning = false

        processingThread?.interrupt()
        processingThread = null

        noiseSuppressor?.release()
        noiseSuppressor = null

        echoCanceler?.release()
        echoCanceler = null

        audioRecord?.stop()
        audioRecord?.release()
        audioRecord = null

        audioTrack?.stop()
        audioTrack?.release()
        audioTrack = null
    }

    /**
     * Основной цикл обработки аудио
     */
    private fun processAudio(bufferSize: Int) {
        val buffer = ShortArray(bufferSize)

        while (isRunning && !Thread.currentThread().isInterrupted) {
            val record = audioRecord ?: break
            val track = audioTrack ?: break

            // Читаем данные с микрофона
            val read = record.read(buffer, 0, bufferSize)

            if (read > 0) {
                // Обрабатываем каждый сэмпл
                for (i in 0 until read) {
                    var sample = buffer[i].toFloat()

                    // Фильтр речевых частот (простой band-pass)
                    if (speechFilterEnabled) {
                        sample = applyBandPassFilter(sample)
                    }

                    // Усиление
                    sample *= gain

                    // Ограничение (clipping prevention)
                    sample = max(-32768f, min(32767f, sample))

                    buffer[i] = sample.toInt().toShort()
                }

                // Воспроизводим (если включено)
                if (playbackEnabled) {
                    track.write(buffer, 0, read)
                }

                // Записываем в файл если включена запись
                if (isRecordingToFile) {
                    wavRecorder?.writeData(buffer, read)
                }
            }
        }
    }

    /**
     * Полосовой фильтр для выделения речевых частот (300-3400 Hz).
     * Использует Biquad фильтры 2-го порядка.
     * filterStrength: 0.0 = мягкий (почти без фильтрации), 1.0 = жёсткий (только речь)
     */
    private fun applyBandPassFilter(sample: Float): Float {
        // Частоты среза зависят от жёсткости фильтра
        // Мягкий: 100-6000 Hz, Жёсткий: 400-2500 Hz
        val lowCutoff = 100f + filterStrength * 300f    // 100-400 Hz
        val highCutoff = 6000f - filterStrength * 3500f // 6000-2500 Hz

        // Коэффициенты High-pass фильтра (убирает низкие частоты)
        val hpOmega = (2.0 * Math.PI * lowCutoff / SAMPLE_RATE).toFloat()
        val hpAlpha = 0.5f + filterStrength * 0.4f  // Q-фактор: больше = острее
        val hpCos = kotlin.math.cos(hpOmega)
        val hpA0 = 1f + hpAlpha
        val hpB0 = ((1f + hpCos) / 2f) / hpA0
        val hpB1 = (-(1f + hpCos)) / hpA0
        val hpB2 = hpB0
        val hpA1 = (-2f * hpCos) / hpA0
        val hpA2 = (1f - hpAlpha) / hpA0

        // Применяем High-pass
        val hpOut = hpB0 * sample + hpB1 * hpX1 + hpB2 * hpX2 - hpA1 * hpY1 - hpA2 * hpY2
        hpX2 = hpX1
        hpX1 = sample
        hpY2 = hpY1
        hpY1 = hpOut

        // Коэффициенты Low-pass фильтра (убирает высокие частоты)
        val lpOmega = (2.0 * Math.PI * highCutoff / SAMPLE_RATE).toFloat()
        val lpAlpha = 0.5f + filterStrength * 0.4f
        val lpCos = kotlin.math.cos(lpOmega)
        val lpA0 = 1f + lpAlpha
        val lpB0 = ((1f - lpCos) / 2f) / lpA0
        val lpB1 = (1f - lpCos) / lpA0
        val lpB2 = lpB0
        val lpA1 = (-2f * lpCos) / lpA0
        val lpA2 = (1f - lpAlpha) / lpA0

        // Применяем Low-pass к результату High-pass
        val lpOut = lpB0 * hpOut + lpB1 * lpX1 + lpB2 * lpX2 - lpA1 * lpY1 - lpA2 * lpY2
        lpX2 = lpX1
        lpX1 = hpOut
        lpY2 = lpY1
        lpY1 = lpOut

        // Смешиваем отфильтрованный и оригинальный сигнал
        // При filterStrength=0 почти оригинал, при 1.0 полностью фильтрованный
        val mix = 0.3f + filterStrength * 0.7f
        return sample * (1f - mix) + lpOut * mix
    }

    fun isRunning() = isRunning
}
