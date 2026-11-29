package com.cyb.localllm.llm

import android.content.Context
import android.system.Os

internal interface PieceCallback {
    fun onPiece(text: String)
}

internal object LlamaNative {
    @Volatile
    private var loaded = false

    fun prepare(context: Context) {
        if (loaded) {
            return
        }
        val dir = context.applicationInfo.nativeLibraryDir
        val htpDir = copyHtpSkels(context)
        Os.setenv("ADSP_LIBRARY_PATH", htpDir.absolutePath, true)
        Os.setenv("GGML_HEXAGON_LIBHTP_DIR", htpDir.absolutePath, true)
        Os.setenv("GGML_HEXAGON_VERBOSE", "1", true)
        // v73 rounds every FastRPC mapping up to the next power of two.
        // The Q6_K embedding is ~497 MB and fits a 512 MB slot; tiled repack
        // pushes it over 512 MB, which then needs a 1 GB slot this DSP does not have.
        Os.setenv("GGML_HEXAGON_MBUF", "32M,32M", true)
        Os.setenv("GGML_HEXAGON_RT_REPACK", "0", true)
        Os.setenv("GGML_HEXAGON_DMA64", "0", true)
        Os.setenv("LD_LIBRARY_PATH", "$dir:/vendor/lib64:/system/lib64", true)
        try {
            System.loadLibrary("cdsprpc")
        } catch (error: UnsatisfiedLinkError) {
            android.util.Log.e("LocalLlmNpu", "load libcdsprpc.so failed", error)
        }
        listOf(
            "ggml-base",
            "ggml-cpu",
            "ggml-opencl",
            "ggml-rpc",
            "ggml-hexagon",
            "ggml",
            "llama",
            "llama_jni",
        ).forEach { System.loadLibrary(it) }
        nativeSetLibDir(dir)
        loaded = true
    }

    private fun copyHtpSkels(context: Context): java.io.File {
        val dir = context.filesDir.resolve("htp").apply { mkdirs() }
        for (name in context.assets.list("htp").orEmpty()) {
            val out = dir.resolve(name)
            if (!out.exists() || out.length() < 1024) {
                context.assets.open("htp/$name").use { input ->
                    out.outputStream().use { input.copyTo(it) }
                }
            }
        }
        return dir
    }

    external fun nativeSetLibDir(dir: String)

    external fun nativeProbe(): String

    external fun nativeLoad(path: String, nCtx: Int, accelerator: Int): Long

    external fun nativeFree(handle: Long)

    external fun nativeReset(handle: Long, thinking: Boolean)

    external fun nativeCancel(handle: Long)

    external fun nativeKvTokens(handle: Long): Int

    external fun nativeLastMetrics(handle: Long): FloatArray

    external fun nativeGenerate(
        handle: Long,
        userText: String,
        maxTokens: Int,
        thinking: Boolean,
        callback: PieceCallback,
    )

    external fun nativeBenchmark(handle: Long, prefill: Int, decode: Int): FloatArray
}
