package com.voicetranscript.viewmodel

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.voicetranscript.AudioLanguage
import com.voicetranscript.Engine
import com.voicetranscript.WhisperModel
import com.voicetranscript.data.audio.AudioConverter
import com.voicetranscript.data.filesystem.AudioFileManager
import com.voicetranscript.data.filesystem.WhisperModelManager
import com.voicetranscript.data.remote.ModelDownloader
import com.voicetranscript.data.repository.SettingsRepository
import com.voicetranscript.ndk.WhisperLib
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.WaveReader
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val PARAKEET_MAX_DURATION_MS = 10 * 60 * 1000L

@HiltViewModel
class MainViewModel @Inject constructor(
    private val modelDownloader: ModelDownloader,
    private val whisperModelManager: WhisperModelManager,
    private val audioConverter: AudioConverter,
    private val audioFileManager: AudioFileManager,
    private val whisperLib: WhisperLib,
    private val settingsRepository: SettingsRepository,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _selectedLanguage = mutableStateOf(AudioLanguage.AUTO)
    val selectedLanguage: State<AudioLanguage> = _selectedLanguage

    private val _selectedFileUri = mutableStateOf<Uri?>(null)
    val selectedFileUri: State<Uri?> = _selectedFileUri

    /** Latest file shared during a transcription; the user switches to it once that has finished. */
    private val _pendingFileUri = mutableStateOf<Uri?>(null)
    val pendingFileUri: State<Uri?> = _pendingFileUri

    val models = whisperModelManager.models

    private val _selectedModel = mutableStateOf(models.first())
    val selectedModel: State<WhisperModel> = _selectedModel

    private val _isSettingsOpen = mutableStateOf(false)
    val isSettingsOpen: State<Boolean> = _isSettingsOpen

    private val _downloadState = mutableStateOf<ModelDownloader.DownloadState?>(null)
    val downloadState: State<ModelDownloader.DownloadState?> = _downloadState

    private val _isProcessing = mutableStateOf(false)
    val isProcessing: State<Boolean> = _isProcessing

    /** Ids of all models with data on disk, including partial downloads. */
    private val _storedModels = mutableStateOf<Set<String>>(emptySet())
    val storedModels: State<Set<String>> = _storedModels

    private val _transcriptionText = mutableStateOf("")
    val transcriptionText: State<String> = _transcriptionText

    /** True only while [transcriptionText] is a finished transcript, not a status message or an error. */
    private val _hasTranscript = mutableStateOf(false)
    val hasTranscript: State<Boolean> = _hasTranscript

    /** Updated while running; null if the model was already loaded or nothing has run for this file. */
    private val _modelLoadMs = mutableStateOf<Long?>(null)
    val modelLoadMs: State<Long?> = _modelLoadMs

    /** Audio conversion and recognition, without loading the model. */
    private val _transcriptionMs = mutableStateOf<Long?>(null)
    val transcriptionMs: State<Long?> = _transcriptionMs

    private val _audioDurationMs = mutableStateOf<Long?>(null)

    /** Parakeet verarbeitet das Audio am Stück; lange Aufnahmen können den RAM sprengen. */
    val isLongAudioForParakeet: Boolean
        get() = _selectedModel.value.engine == Engine.PARAKEET &&
            (_audioDurationMs.value ?: 0L) > PARAKEET_MAX_DURATION_MS

    private var currentContextHandle: Long = 0L
    private var parakeet: OfflineRecognizer? = null
    private var downloadJob: Job? = null
    private var lastModelPath: String? = null

    init {
        // Bereinige den Audio-Cache beim Start
        audioFileManager.clearCache()
        refreshStoredModels()
        loadSettings()
    }

    private fun loadSettings() {
        viewModelScope.launch {
            val savedModel = settingsRepository.selectedModel.first()
            val savedLanguage = settingsRepository.selectedLanguage.first()
            
            _selectedModel.value = savedModel
            _selectedLanguage.value = savedLanguage
            
            // Download-Status für das geladene Modell aktualisieren
            if (whisperModelManager.isModelDownloaded(savedModel)) {
                _downloadState.value = ModelDownloader.DownloadState.Success(
                    whisperModelManager.getModelFile(savedModel).absolutePath
                )
            }
        }
    }

    private fun refreshStoredModels() {
        _storedModels.value = models
            .filter { whisperModelManager.hasModelData(it) }
            .map { it.id }
            .toSet()
    }

    fun selectLanguage(language: AudioLanguage) {
        _selectedLanguage.value = language
        viewModelScope.launch {
            settingsRepository.saveSelectedLanguage(language)
        }
    }

    fun selectFile(uri: Uri) {
        // The running transcription still owns the selected file, the result and the audio cache.
        if (_isProcessing.value) {
            _pendingFileUri.value = uri
            return
        }
        if (_pendingFileUri.value == uri) _pendingFileUri.value = null
        _selectedFileUri.value = uri
        updateAudioDuration(uri)
        // Optional: Cache leeren, wenn eine neue Datei gewählt wird
        audioFileManager.clearCache()
        _transcriptionText.value = ""
        _hasTranscript.value = false
        _modelLoadMs.value = null
        _transcriptionMs.value = null
    }

    fun selectModel(model: WhisperModel) {
        if (model == _selectedModel.value) return
        // downloadState gehört zum gewählten Modell; der Teil-Download bleibt zum Fortsetzen liegen.
        downloadJob?.cancel()
        _selectedModel.value = model
        _downloadState.value = if (whisperModelManager.isModelDownloaded(model)) {
            ModelDownloader.DownloadState.Success(whisperModelManager.getModelFile(model).absolutePath)
        } else {
            null
        }
        viewModelScope.launch {
            settingsRepository.saveSelectedModel(model)
        }
    }

    fun setSettingsOpen(isOpen: Boolean) {
        refreshStoredModels() // a running download may have created its .part data by now
        _isSettingsOpen.value = isOpen
    }

    fun downloadSelectedModel() {
        val model = _selectedModel.value
        downloadJob?.cancel()
        // Shown right away: a cancelled download may still hold the write lock for a moment.
        _downloadState.value = ModelDownloader.DownloadState.Downloading(0f)
        downloadJob = viewModelScope.launch {
            try {
                modelDownloader.downloadModel(model).collect { _downloadState.value = it }
            } finally {
                refreshStoredModels()
            }
        }
    }

    /** The partial file stays, so the next download resumes it. */
    fun cancelDownload() {
        downloadJob?.cancel()
        _downloadState.value = null
    }

    fun deleteModel(model: WhisperModel) {
        // Die native Engine benutzt das Modell evtl. gerade; Freigeben würde abstürzen.
        if (_isProcessing.value) return
        // downloadJob always belongs to the selected model.
        if (_selectedModel.value == model) downloadJob?.cancel()
        viewModelScope.launch {
            // Falls das Modell gerade geladen ist, Context freigeben
            val modelFile = whisperModelManager.getModelFile(model)
            if (lastModelPath == modelFile.absolutePath) releaseModel()

            whisperModelManager.deleteModel(model)
            refreshStoredModels()
            if (_selectedModel.value == model && !whisperModelManager.isModelDownloaded(model)) {
                _downloadState.value = null
            }
        }
    }

    fun transcribe() {
        if (_isProcessing.value) return
        val uri = _selectedFileUri.value ?: return
        _hasTranscript.value = false
        val modelState = _downloadState.value
        if (modelState !is ModelDownloader.DownloadState.Success) {
            _transcriptionText.value = "Bitte Modell zuerst herunterladen."
            return
        }

        viewModelScope.launch {
            _isProcessing.value = true
            _modelLoadMs.value = null
            _transcriptionMs.value = null

            try {
                val isParakeet = _selectedModel.value.engine == Engine.PARAKEET

                // 0. Sicherstellen, dass die native Bibliothek geladen ist. Sonst würde
                // whisperLib.init() eine UnsatisfiedLinkError (Error, keine Exception) werfen.
                if (!isParakeet && !WhisperLib.isAvailable) {
                    _transcriptionText.value = "Fehler: Native Bibliothek nicht verfügbar."
                    return@launch
                }

                // 1. Modell laden oder wechseln, falls nötig (immer nur eines im RAM)
                if (lastModelPath != modelState.path) {
                    _transcriptionText.value = "Lade Modell in den RAM..."
                    releaseModel()
                    timed(_modelLoadMs) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            if (isParakeet) {
                                parakeet = createParakeet(modelState.path)
                            } else {
                                currentContextHandle =
                                    whisperLib.init(modelState.path, context.applicationInfo.nativeLibraryDir)
                            }
                        }
                    }

                    if (!isParakeet && currentContextHandle == 0L) {
                        _transcriptionText.value = "Fehler: Modell konnte nicht initialisiert werden."
                        return@launch
                    }
                    lastModelPath = modelState.path
                }

                timed(_transcriptionMs) {
                    // 2. Audio konvertieren
                    _transcriptionText.value = "Konvertiere Audio..."
                    val wavFile = audioConverter.convertToWhisperFormat(uri)

                    if (wavFile != null) {
                        _transcriptionText.value = "Transkribiere..."
                        val langCode = _selectedLanguage.value.code
                        // 3. JNI-Inferenz mit dem Handle und Sprache ausführen
                        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            val recognizer = parakeet
                            if (recognizer != null) {
                                transcribeParakeet(recognizer, wavFile.absolutePath)
                            } else {
                                whisperLib.transcribeFile(
                                    contextHandle = currentContextHandle,
                                    audioPath = wavFile.absolutePath,
                                    language = langCode
                                )
                            }
                        }
                        _transcriptionText.value = result.ifBlank { "Keine Sprache erkannt." }
                        _hasTranscript.value = result.isNotBlank()
                    } else {
                        _transcriptionText.value = "Fehler bei der Audio-Konvertierung."
                    }
                }
            } catch (e: Throwable) {
                // Throwable statt Exception: native Aufrufe können auch Errors werfen
                // (z.B. UnsatisfiedLinkError), die sonst den Coroutine-Scope crashen würden.
                _transcriptionText.value = "Fehler: ${e.message}"
            } finally {
                _isProcessing.value = false
                // ViewModel wurde währenddessen beendet: onCleared() hat das Freigeben hierher verschoben.
                if (!isActive) releaseModel()
            }
        }
    }

    /** Runs [block] and writes the elapsed time to [target] every second and once at the end. */
    private suspend fun timed(target: MutableState<Long?>, block: suspend () -> Unit) = coroutineScope {
        val start = SystemClock.elapsedRealtime()
        val ticker = launch {
            while (true) {
                target.value = SystemClock.elapsedRealtime() - start
                delay(1000)
            }
        }
        try {
            block()
        } finally {
            ticker.cancel()
            target.value = SystemClock.elapsedRealtime() - start
        }
    }

    private fun releaseModel() {
        if (currentContextHandle != 0L) {
            whisperLib.freeContext(currentContextHandle)
            currentContextHandle = 0L
        }
        parakeet?.release()
        parakeet = null
        lastModelPath = null
    }

    private fun createParakeet(modelDir: String) = OfflineRecognizer(
        config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = "$modelDir/encoder.int8.onnx",
                    decoder = "$modelDir/decoder.int8.onnx",
                    joiner = "$modelDir/joiner.int8.onnx",
                ),
                tokens = "$modelDir/tokens.txt",
                modelType = "nemo_transducer",
                numThreads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4),
            )
        )
    )

    // shortcut: das ganze Audio läuft in einem Stück durch den Encoder; bei sehr langen
    // Aufnahmen (>~10 min) droht OOM, dann per sherpa-onnx-VAD in Abschnitte teilen.
    private fun transcribeParakeet(recognizer: OfflineRecognizer, wavPath: String): String {
        val wave = WaveReader.readWave(wavPath)
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(wave.samples, wave.sampleRate)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    private fun updateAudioDuration(uri: Uri?) {
        _audioDurationMs.value = null
        if (uri == null) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // Unbekannte Dauer (Fehler/fehlende Metadaten) -> null, also keine Warnung.
            val retriever = MediaMetadataRetriever()
            val ms = try {
                retriever.setDataSource(context, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            } catch (e: Exception) {
                null
            } finally {
                retriever.release() // use{} erst ab API 29, minSdk ist 28
            }
            if (_selectedFileUri.value == uri) _audioDurationMs.value = ms
        }
    }

    override fun onCleared() {
        super.onCleared()
        if (!_isProcessing.value) releaseModel()
    }

    fun handleIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) {
            val uri = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            uri?.let {
                _isSettingsOpen.value = false
                selectFile(it)
            }
        }
    }
}