package com.voicetranscript

import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray

enum class Engine { WHISPER, PARAKEET }

data class ModelFile(val url: String, val sha256: String) {
    val name get() = url.substringAfterLast('/')
}

/**
 * One entry of assets/models.json. [id] is stored in the user's settings and [path] is the location on
 * disk (WHISPER: a file, PARAKEET: a directory), so neither may change for a released model.
 */
data class WhisperModel(
    val id: String,
    val displayName: String,
    val engine: Engine,
    val size: String,
    val path: String,
    val files: List<ModelFile>
) {
    /** Held while downloading or deleting: only one writer per .part file. */
    val writeLock = Mutex()
}

/** Throws on malformed input: the file ships with the app, so that is a programming error. */
fun parseModels(json: String): List<WhisperModel> = JSONArray(json).let { models ->
    List(models.length()) { i ->
        val model = models.getJSONObject(i)
        val files = model.getJSONArray("files")
        WhisperModel(
            id = model.getString("id"),
            displayName = model.getString("displayName"),
            engine = Engine.valueOf(model.getString("engine")),
            size = model.getString("size"),
            path = model.getString("path"),
            files = List(files.length()) { j ->
                files.getJSONObject(j).let { ModelFile(it.getString("url"), it.getString("sha256")) }
            }
        )
    }
}
