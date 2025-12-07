package com.sluh.hearingaid

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.sluh.hearingaid.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private var audioService: AudioService? = null
    private var serviceBound = false
    private var wavRecorder: WavRecorder? = null
    private var isRecording = false
    private lateinit var prefs: SharedPreferences

    companion object {
        private const val PREFS_NAME = "sluh_settings"
        private const val KEY_VOLUME = "volume"
        private const val KEY_FILTER_ENABLED = "filter_enabled"
        private const val KEY_FILTER_STRENGTH = "filter_strength"
        private const val KEY_PLAYBACK_ENABLED = "playback_enabled"
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as AudioService.LocalBinder
            audioService = binder.getService()
            serviceBound = true
            updateUI()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            audioService = null
            serviceBound = false
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val audioGranted = permissions[Manifest.permission.RECORD_AUDIO] == true
        if (audioGranted) {
            toggleAudio()
        } else {
            Toast.makeText(
                this,
                getString(R.string.permission_required),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        wavRecorder = WavRecorder(this)
        loadSettings()
        setupUI()
        bindAudioService()
    }

    override fun onDestroy() {
        // Останавливаем запись если активна
        if (isRecording) {
            stopRecording()
        }

        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
        }
        super.onDestroy()
    }

    private fun setupUI() {
        // Кнопка включения/выключения
        binding.toggleButton.setOnClickListener {
            if (checkPermissions()) {
                toggleAudio()
            } else {
                requestPermissions()
            }
        }

        // Слайдер громкости
        binding.volumeSlider.addOnChangeListener { _, value, fromUser ->
            binding.volumeValue.text = "${value.toInt()}x"
            audioService?.setGain(value)
            if (fromUser) saveSettings()
        }

        // Переключатель фильтра речи
        binding.filterSwitch.setOnCheckedChangeListener { _, isChecked ->
            audioService?.setSpeechFilter(isChecked)
            binding.filterStrengthLayout.visibility = if (isChecked) View.VISIBLE else View.GONE
            binding.filterStrengthSlider.visibility = if (isChecked) View.VISIBLE else View.GONE
            saveSettings()
        }

        // Слайдер жёсткости фильтра
        binding.filterStrengthSlider.addOnChangeListener { _, value, fromUser ->
            binding.filterStrengthValue.text = "${value.toInt()}%"
            audioService?.setFilterStrength(value / 100f)
            if (fromUser) saveSettings()
        }
        binding.filterStrengthValue.text = "${binding.filterStrengthSlider.value.toInt()}%"

        // Переключатель воспроизведения (динамик)
        binding.playbackSwitch.setOnCheckedChangeListener { _, isChecked ->
            audioService?.setPlaybackEnabled(isChecked)
            saveSettings()
        }

        // Кнопка записи
        binding.recordButton.setOnClickListener {
            if (audioService?.isRunning() == true) {
                toggleRecording()
            } else {
                Toast.makeText(this, getString(R.string.enable_amplification_first), Toast.LENGTH_SHORT).show()
            }
        }

        // Начальные значения
        binding.volumeValue.text = "${binding.volumeSlider.value.toInt()}x"
    }

    private fun bindAudioService() {
        val intent = Intent(this, AudioService::class.java)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun checkPermissions(): Boolean {
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermissions() {
        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)

        // Android 13+ требует разрешение на уведомления
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        permissionLauncher.launch(permissions.toTypedArray())
    }

    private fun toggleAudio() {
        val service = audioService ?: return

        if (service.isRunning()) {
            // Останавливаем запись перед выключением
            if (isRecording) {
                stopRecording()
            }
            service.stopAudio()
            stopForegroundService()
        } else {
            startForegroundService()
            service.setGain(binding.volumeSlider.value)
            service.setSpeechFilter(binding.filterSwitch.isChecked)
            service.setFilterStrength(binding.filterStrengthSlider.value / 100f)
            service.setPlaybackEnabled(binding.playbackSwitch.isChecked)

            if (!service.startAudio()) {
                Toast.makeText(this, getString(R.string.error_audio_start), Toast.LENGTH_SHORT).show()
                stopForegroundService()
            }
        }

        updateUI()
    }

    private fun toggleRecording() {
        if (isRecording) {
            stopRecording()
        } else {
            startRecording()
        }
    }

    private fun startRecording() {
        val recorder = wavRecorder ?: return
        val service = audioService ?: return

        if (recorder.startRecording()) {
            isRecording = true
            service.audioProcessor.wavRecorder = recorder
            service.audioProcessor.isRecordingToFile = true

            binding.recordButton.text = getString(R.string.record_stop)
            binding.recordStatus.text = getString(R.string.recording)
            binding.recordStatus.visibility = View.VISIBLE
        } else {
            Toast.makeText(this, getString(R.string.record_error), Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopRecording() {
        val recorder = wavRecorder ?: return
        val service = audioService

        service?.audioProcessor?.isRecordingToFile = false
        service?.audioProcessor?.wavRecorder = null

        val savedPath = recorder.stopRecording()
        isRecording = false

        binding.recordButton.text = getString(R.string.record_start)
        binding.recordStatus.visibility = View.GONE

        if (savedPath != null) {
            Toast.makeText(
                this,
                getString(R.string.record_saved, savedPath),
                Toast.LENGTH_LONG
            ).show()
        } else {
            Toast.makeText(this, getString(R.string.record_error), Toast.LENGTH_SHORT).show()
        }
    }

    private fun startForegroundService() {
        val intent = Intent(this, AudioService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun stopForegroundService() {
        stopService(Intent(this, AudioService::class.java))
    }

    private fun updateUI() {
        val isRunning = audioService?.isRunning() == true

        if (isRunning) {
            binding.toggleButton.text = getString(R.string.stop)
            binding.toggleButton.setBackgroundColor(getColor(R.color.accent))
            binding.statusText.text = getString(R.string.status_on)
            binding.statusText.setTextColor(getColor(R.color.on_color))
        } else {
            binding.toggleButton.text = getString(R.string.start)
            binding.toggleButton.setBackgroundColor(getColor(R.color.primary))
            binding.statusText.text = getString(R.string.status_off)
            binding.statusText.setTextColor(getColor(R.color.off_color))

            // Сбрасываем состояние записи
            binding.recordButton.text = getString(R.string.record_start)
            binding.recordStatus.visibility = View.GONE
        }
    }

    private fun loadSettings() {
        binding.volumeSlider.value = prefs.getFloat(KEY_VOLUME, 5f)
        binding.filterSwitch.isChecked = prefs.getBoolean(KEY_FILTER_ENABLED, true)
        binding.filterStrengthSlider.value = prefs.getFloat(KEY_FILTER_STRENGTH, 50f)
        binding.playbackSwitch.isChecked = prefs.getBoolean(KEY_PLAYBACK_ENABLED, true)

        // Обновляем видимость слайдера жёсткости фильтра
        val filterEnabled = binding.filterSwitch.isChecked
        binding.filterStrengthLayout.visibility = if (filterEnabled) View.VISIBLE else View.GONE
        binding.filterStrengthSlider.visibility = if (filterEnabled) View.VISIBLE else View.GONE
    }

    private fun saveSettings() {
        prefs.edit().apply {
            putFloat(KEY_VOLUME, binding.volumeSlider.value)
            putBoolean(KEY_FILTER_ENABLED, binding.filterSwitch.isChecked)
            putFloat(KEY_FILTER_STRENGTH, binding.filterStrengthSlider.value)
            putBoolean(KEY_PLAYBACK_ENABLED, binding.playbackSwitch.isChecked)
            apply()
        }
    }
}
