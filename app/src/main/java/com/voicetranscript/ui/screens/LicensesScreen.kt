package com.voicetranscript.ui.screens

import androidx.activity.compose.BackHandler
import androidx.annotation.RawRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.arthenica.ffmpegkit.R as FfmpegR
import com.voicetranscript.R

/** [note] is HTML; [texts] are the bundled licence texts and notices, shown one after the other. */
private class LicenseEntry(val name: String, val license: String, val note: String, @RawRes vararg val texts: Int)

private fun link(url: String) = "<a href=\"$url\">$url</a>"

// Maintained by hand: the POMs do not cover the native code inside the AARs, and the one of
// ffmpeg-kit names MIT although its binaries are LGPL. Update when dependencies change.
private val licenseEntries = listOf(
    LicenseEntry(
        "whisper.cpp / ggml", "MIT",
        link("https://github.com/ggml-org/whisper.cpp"),
        R.raw.license_whisper_cpp
    ),
    LicenseEntry(
        "sherpa-onnx", "Apache 2.0; enthaltene Bibliotheken: Apache 2.0, BSD, MIT, MPL 2.0",
        link("https://github.com/k2-fsa/sherpa-onnx"),
        R.raw.license_apache_2_0, R.raw.notices_sherpa_onnx, R.raw.license_mpl_2_0
    ),
    LicenseEntry(
        "ONNX Runtime", "MIT; enthaltene Bibliotheken: siehe Hinweise",
        link("https://github.com/microsoft/onnxruntime"),
        R.raw.license_onnxruntime, R.raw.notices_onnxruntime
    ),
    LicenseEntry(
        "FFmpeg", "LGPL 3.0 oder neuer",
        "Diese App verwendet FFmpeg n6.0 als dynamisch geladene Bibliotheken, gebaut vom Projekt ffmpeg-kit " +
            "ohne GPL-Bestandteile. Quellcode von FFmpeg: ${link("https://github.com/FFmpeg/FFmpeg/tree/n6.0")}<br>" +
            "Die Build-Skripte von ffmpeg-kit ändern diesen Quellcode vor dem Bauen. Skripte und Änderungen: " +
            "siehe Eintrag ffmpeg-kit.",
        FfmpegR.raw.license, R.raw.license_gpl_3_0
    ),
    // 6.0.1 has no tag in the fork; this commit set the Maven coordinates to ffmpeg-kit-https:6.0.1.
    LicenseEntry(
        "ffmpeg-kit", "LGPL 3.0",
        "Version 6.0.1 (Variante https). Das Projekt hat dafür keinen Tag veröffentlicht; der verlinkte Stand " +
            "ist über die Versionsangabe im Build-Skript zugeordnet. Quellcode und Build-Skripte: " +
            link("https://github.com/maitrungduc1410/ffmpeg-kit/tree/362e71f5123c1296691f41ab740e648343591386"),
        FfmpegR.raw.license, R.raw.license_gpl_3_0
    ),
    LicenseEntry(
        "OpenSSL", "Apache 2.0",
        "In den FFmpeg-Bibliotheken enthalten. ${link("https://github.com/openssl/openssl/tree/openssl-3.1.1")}",
        FfmpegR.raw.license_openssl
    ),
    LicenseEntry(
        "cpu_features", "Apache 2.0, ndk_compat: BSD",
        "In ffmpeg-kit enthalten. ${link("https://github.com/google/cpu_features/tree/v0.8.0")}",
        FfmpegR.raw.license_cpu_features
    ),
    LicenseEntry(
        "smart-exception", "BSD (3 Klauseln)",
        link("https://github.com/tanersener/smart-exception"),
        R.raw.license_smart_exception
    ),
    LicenseEntry(
        "LLVM (libc++, OpenMP)", "Apache 2.0 mit LLVM-Ausnahmen",
        "Laufzeitbibliotheken des Android NDK. ${link("https://github.com/llvm/llvm-project")}",
        R.raw.license_llvm
    ),
    LicenseEntry(
        "AndroidX, Jetpack Compose, Material Icons", "Apache 2.0",
        link("https://github.com/androidx/androidx"),
        R.raw.license_apache_2_0
    ),
    LicenseEntry(
        "Protocol Buffers (in AndroidX DataStore)", "BSD (3 Klauseln)",
        link("https://github.com/protocolbuffers/protobuf"),
        R.raw.license_protobuf
    ),
    LicenseEntry(
        "Kotlin, kotlinx.coroutines, kotlinx.serialization, JetBrains Annotations", "Apache 2.0",
        link("https://github.com/JetBrains/kotlin"),
        R.raw.license_apache_2_0
    ),
    LicenseEntry(
        "OkHttp, Okio", "Apache 2.0",
        link("https://github.com/square/okhttp"),
        R.raw.license_apache_2_0
    ),
    LicenseEntry(
        "Public Suffix List (in OkHttp)", "MPL 2.0",
        "Quelle: ${link("https://publicsuffix.org/list/public_suffix_list.dat")}",
        R.raw.license_mpl_2_0
    ),
    LicenseEntry(
        "Dagger, Hilt", "Apache 2.0",
        link("https://github.com/google/dagger"),
        R.raw.license_apache_2_0
    ),
    LicenseEntry(
        "Jakarta Inject, javax.inject", "Apache 2.0",
        link("https://github.com/eclipse-ee4j/injection-api"),
        R.raw.notices_jakarta_inject, R.raw.license_apache_2_0
    ),
    LicenseEntry(
        "Timber", "Apache 2.0",
        link("https://github.com/JakeWharton/timber"),
        R.raw.license_apache_2_0
    ),
    LicenseEntry(
        "Guava ListenableFuture, JSR-305, JSpecify", "Apache 2.0",
        link("https://github.com/google/guava"),
        R.raw.license_apache_2_0
    ),
    LicenseEntry(
        "Whisper-Modelle (OpenAI)", "MIT",
        "Werden nachgeladen. Vom whisper.cpp-Projekt ins ggml-Format konvertiert und quantisiert: " +
            link("https://huggingface.co/ggerganov/whisper.cpp"),
        R.raw.license_whisper_models
    ),
    LicenseEntry(
        "Parakeet TDT 0.6B v3 (NVIDIA)", "CC BY 4.0",
        "Wird nachgeladen. Original: ${link("https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3")}<br>" +
            "Lizenz: ${link("https://creativecommons.org/licenses/by/4.0/")}<br>" +
            "Vom sherpa-onnx-Projekt nach ONNX konvertiert und auf int8 quantisiert."
    )
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onBackClick: () -> Unit) {
    var openName by rememberSaveable { mutableStateOf<String?>(null) }
    val openEntry = licenseEntries.find { it.name == openName }
    val listState = rememberLazyListState()
    val goBack = { if (openEntry != null) openName = null else onBackClick() }
    BackHandler(onBack = goBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(openEntry?.name ?: "Open-Source-Lizenzen", maxLines = 2) },
                navigationIcon = {
                    IconButton(onClick = goBack) {
                        Icon(imageVector = Icons.Default.ArrowBack, contentDescription = "Zurück")
                    }
                }
            )
        }
    ) { innerPadding ->
        if (openEntry != null) {
            LicenseText(openEntry, Modifier.padding(innerPadding))
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(innerPadding), state = listState) {
                items(licenseEntries) { entry ->
                    ListItem(
                        headlineContent = { Text(entry.name) },
                        supportingContent = { Text(entry.license) },
                        modifier = Modifier.clickable { openName = entry.name }
                    )
                }
            }
        }
    }
}

@Composable
private fun LicenseText(entry: LicenseEntry, modifier: Modifier) {
    val resources = LocalContext.current.resources
    // One list item per paragraph: the ONNX Runtime notices (325 kB) are too long for a single Text.
    val texts = remember(entry) {
        entry.texts.map { id ->
            resources.openRawResource(id).bufferedReader().use { it.readText() }.trim('\n').split("\n\n")
        }
    }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        item {
            Text(entry.license, style = MaterialTheme.typography.titleMedium)
            Text(
                text = AnnotatedString.fromHtml(
                    entry.note,
                    linkStyles = TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
        texts.forEach { paragraphs ->
            item { HorizontalDivider(Modifier.padding(vertical = 16.dp)) }
            items(paragraphs) { Text(it + "\n", style = MaterialTheme.typography.bodySmall) }
        }
    }
}
