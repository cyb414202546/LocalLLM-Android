package com.cyb.localllm.llm

import android.content.Context
import java.io.File

data class LocalModelFile(
    val file: File,
    val name: String,
    val sizeBytes: Long,
) {
    val sizeGb: Double
        get() = sizeBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)

    val displayName: String
        get() {
            val base = name.removeSuffix(".litertlm")
            return when {
                base.startsWith("Qwen3.5-4B", ignoreCase = true) -> {
                    val quant = if (base.contains("int4", ignoreCase = true)) "INT4" else "INT8"
                    "Qwen3.5-4B ($quant)"
                }
                base.startsWith("Qwen3.5-2B", ignoreCase = true) -> "Qwen3.5-2B"
                base.startsWith("Qwen3.5-0.8B", ignoreCase = true) -> "Qwen3.5-0.8B"
                base.startsWith("gemma-4-E2B", ignoreCase = true) -> "Gemma 4 E2B"
                base.startsWith("gemma-4-E4B", ignoreCase = true) -> "Gemma 4 E4B"
                else -> base.replace('_', ' ')
            }
        }
}

object ModelLocator {
    const val PREFERRED_MODEL_FILENAME = "Qwen3.5-4B_mixed_int4_gpu_composite_v0200.litertlm"

    fun modelsDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "models").apply { mkdirs() }
    }

    fun cacheDir(context: Context): File {
        return File(context.cacheDir, "litertlm_gpu_cache").apply { mkdirs() }
    }

    fun discoverModels(context: Context): List<LocalModelFile> {
        val dir = modelsDir(context)
        val candidates = dir.listFiles { f ->
            f.isFile && f.name.endsWith(".litertlm", ignoreCase = true)
        }?.map { f ->
            LocalModelFile(file = f, name = f.name, sizeBytes = f.length())
        } ?: emptyList()

        return candidates.sortedWith(
            compareByDescending<LocalModelFile> { it.name == PREFERRED_MODEL_FILENAME }
                .thenBy { it.name }
        )
    }

    fun expectedPushPath(context: Context): String {
        return File(modelsDir(context), PREFERRED_MODEL_FILENAME).absolutePath
    }
}
