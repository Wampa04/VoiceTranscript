package com.voicetranscript

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.voicetranscript.data.remote.ModelDownloader
import com.voicetranscript.ui.components.FileSelector
import com.voicetranscript.ui.components.LanguageSelector
import com.voicetranscript.ui.screens.SettingsScreen
import com.voicetranscript.ui.theme.VoiceTranscriptTheme
import com.voicetranscript.viewmodel.MainViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Only on a fresh start: a recreated activity or a relaunch from Recents still carries the
        // old share intent, and after a relaunch the read permission for its file is gone.
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromRecents) viewModel.handleIntent(intent)
        enableEdgeToEdge()
        setContent {
            VoiceTranscriptTheme {
                App(viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        viewModel.handleIntent(intent)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(viewModel: MainViewModel) {
    val selectedLanguage by viewModel.selectedLanguage
    val selectedFileUri by viewModel.selectedFileUri
    val pendingFileUri by viewModel.pendingFileUri
    val selectedModel by viewModel.selectedModel
    val isSettingsOpen by viewModel.isSettingsOpen
    val isProcessing by viewModel.isProcessing
    val transcriptionText by viewModel.transcriptionText
    val hasTranscript by viewModel.hasTranscript
    val modelLoadMs by viewModel.modelLoadMs
    val transcriptionMs by viewModel.transcriptionMs
    val downloadState by viewModel.downloadState

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    if (isSettingsOpen) {
        val storedModels by viewModel.storedModels
        SettingsScreen(
            models = viewModel.models,
            selectedModel = selectedModel,
            storedModels = storedModels,
            canDelete = !isProcessing,
            onModelSelected = { viewModel.selectModel(it) },
            onDeleteModel = { viewModel.deleteModel(it) },
            onBackClick = { viewModel.setSettingsOpen(false) }
        )
    } else {
        Scaffold(
            modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            topBar = {
                LargeTopAppBar(
                    title = {
                        Text(
                            "Voice Transcript",
                            fontWeight = FontWeight.Bold
                        )
                    },
                    actions = {
                        IconButton(onClick = { viewModel.setSettingsOpen(true) }) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "Settings"
                            )
                        }
                    },
                    scrollBehavior = scrollBehavior
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 20.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(modifier = Modifier.height(16.dp))

                FileSelector(
                    selectedFileUri = selectedFileUri,
                    pendingFileUri = pendingFileUri,
                    enabled = !isProcessing,
                    onFileSelected = { viewModel.selectFile(it) }
                )

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = "Transkriptions-Einstellungen",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth(),
                    fontWeight = FontWeight.SemiBold
                )

                LanguageSelector(
                    selectedLanguage = selectedLanguage,
                    onLanguageSelected = { viewModel.selectLanguage(it) }
                )

                if (selectedModel.engine == Engine.PARAKEET && selectedLanguage != AudioLanguage.AUTO) {
                    InfoRow(
                        icon = Icons.Default.Info,
                        text = "Parakeet erkennt die Sprache selbst, die Auswahl wird ignoriert.",
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }

                InfoRow(
                    icon = Icons.Default.Info,
                    text = "Aktives Modell: ${selectedModel.displayName} (${selectedModel.size})",
                    color = MaterialTheme.colorScheme.outline
                )

                if (viewModel.isLongAudioForParakeet) {
                    InfoRow(
                        icon = Icons.Default.Warning,
                        text = "Aufnahme länger als 10 Minuten: Parakeet kann dabei abstürzen " +
                            "(zu wenig Speicher). Für lange Aufnahmen besser ein Whisper-Modell wählen.",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))
                
                when (val state = downloadState) {
                    is ModelDownloader.DownloadState.Downloading -> {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            LinearProgressIndicator(
                                progress = { state.progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Lade Modell herunter... ${(state.progress * 100).toInt()}%",
                                style = MaterialTheme.typography.labelSmall
                            )
                            TextButton(onClick = { viewModel.cancelDownload() }) {
                                Text("Abbrechen")
                            }
                        }
                    }
                    is ModelDownloader.DownloadState.Error -> {
                        Text(
                            text = "Fehler: ${state.message}",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                        Button(onClick = { viewModel.downloadSelectedModel() }) {
                            Text("Erneut versuchen")
                        }
                    }
                    is ModelDownloader.DownloadState.Success -> {
                        Button(
                            onClick = { viewModel.transcribe() },
                            enabled = !isProcessing && selectedFileUri != null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                        ) {
                            if (isProcessing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text("Verarbeite...")
                            } else {
                                Text("Transkribieren")
                            }
                        }
                    }
                    null -> {
                        Button(
                            onClick = { viewModel.downloadSelectedModel() },
                            modifier = Modifier.fillMaxWidth().height(56.dp)
                        ) {
                            Text("Modell herunterladen")
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = "Ergebnis",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth(),
                    fontWeight = FontWeight.SemiBold
                )

                val durations = listOfNotNull(
                    modelLoadMs?.let { "Modell laden: ${formatDuration(it)}" },
                    transcriptionMs?.let { "Transkription: ${formatDuration(it)}" }
                )
                if (durations.isNotEmpty()) {
                    Text(
                        text = durations.joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (hasTranscript) {
                    val context = LocalContext.current
                    Row(modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = { copyText(context, transcriptionText) }) {
                            Text("Kopieren")
                        }
                        TextButton(onClick = { shareText(context, transcriptionText) }) {
                            Text("Teilen")
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 32.dp),
                    colors = CardDefaults.outlinedCardColors(
                        containerColor = if (transcriptionText.isEmpty()) 
                            MaterialTheme.colorScheme.surface 
                        else 
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f)
                    )
                ) {
                    Box(
                        modifier = Modifier
                            .padding(16.dp)
                            .fillMaxWidth()
                    ) {
                        Text(
                            text = transcriptionText.ifEmpty { "Wähle eine Datei und klicke auf Transkribieren, um das Ergebnis hier zu sehen." },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (transcriptionText.isEmpty()) 
                                MaterialTheme.colorScheme.outline 
                            else 
                                MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

private fun copyText(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(ClipData.newPlainText("Transkript", text))
    // Android 13 and newer show their own confirmation.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, "Text kopiert", Toast.LENGTH_SHORT).show()
    }
}

private fun shareText(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null))
}

/** Tenths below a minute, because Parakeet often needs less than a second; then mm:ss. */
private fun formatDuration(ms: Long): String =
    if (ms < 60_000) "%.1f s".format(ms / 1000.0) else DateUtils.formatElapsedTime(ms / 1000)

@Composable
private fun InfoRow(icon: ImageVector, text: String, color: Color, modifier: Modifier = Modifier) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = color)
        Text(text = " $text", style = MaterialTheme.typography.labelMedium, color = color)
    }
}
