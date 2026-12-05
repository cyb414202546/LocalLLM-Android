#include <jni.h>

#include <android/log.h>
#include <dlfcn.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

#define LLM_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "LocalLlmNpu", __VA_ARGS__)

#include "ggml-backend.h"
#include "llama.h"

extern "C" ggml_backend_reg_t ggml_backend_hexagon_reg(void);
extern "C" ggml_backend_reg_t ggml_backend_opencl_reg(void);

namespace {

struct Session {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    llama_sampler * sampler = nullptr;
    llama_batch_ext * batch = nullptr;
    std::vector<std::pair<std::string, std::string>> messages;
    std::vector<llama_token> cached;
    int32_t n_past = 0;
    bool thinking = false;
    std::atomic<bool> cancel{false};
    std::string device;
    int chunk = 128;
    int prefill_tokens = 0;
    double prefill_tps = 0;
    int decode_tokens = 0;
    double decode_tps = 0;
};

void throw_runtime(JNIEnv * env, const std::string & message) {
    jclass clazz = env->FindClass("java/lang/IllegalStateException");
    if (clazz != nullptr) {
        env->ThrowNew(clazz, message.c_str());
    }
}

Session * session_of(jlong handle) {
    return reinterpret_cast<Session *>(handle);
}

bool valid_utf8(const std::string & text) {
    const auto * bytes = reinterpret_cast<const unsigned char *>(text.data());
    size_t i = 0;
    while (i < text.size()) {
        unsigned char c = bytes[i];
        size_t need = 0;
        if ((c & 0x80) == 0) {
            need = 1;
        } else if ((c & 0xE0) == 0xC0) {
            need = 2;
        } else if ((c & 0xF0) == 0xE0) {
            need = 3;
        } else if ((c & 0xF8) == 0xF0) {
            need = 4;
        } else {
            return false;
        }
        if (i + need > text.size()) {
            return false;
        }
        for (size_t j = 1; j < need; ++j) {
            if ((bytes[i + j] & 0xC0) != 0x80) {
                return false;
            }
        }
        i += need;
    }
    return true;
}

std::string token_text(const llama_vocab * vocab, llama_token token) {
    char buf[256];
    const int32_t n = llama_token_to_piece(vocab, token, buf, sizeof(buf), 0, true);
    if (n <= 0) {
        return {};
    }
    return std::string(buf, static_cast<size_t>(n));
}

std::string render_prompt(const Session & session, bool add_assistant) {
    std::ostringstream out;
    for (const auto & message : session.messages) {
        out << "<|im_start|>" << message.first << "\n" << message.second << "<|im_end|>\n";
    }
    if (add_assistant) {
        out << "<|im_start|>assistant\n";
        if (session.thinking) {
            out << "<think>\n";
        } else {
            out << "<think>\n\n</think>\n\n";
        }
    }
    return out.str();
}

std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & text) {
    int32_t count = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), nullptr, 0, true, true);
    if (count == INT32_MIN) {
        throw std::runtime_error("tokenize overflow");
    }
    if (count < 0) {
        count = -count;
    }
    std::vector<llama_token> tokens(static_cast<size_t>(count));
    const int32_t written = llama_tokenize(
        vocab,
        text.c_str(),
        static_cast<int32_t>(text.size()),
        tokens.data(),
        count,
        true,
        true);
    if (written < 0) {
        throw std::runtime_error("tokenize failed");
    }
    tokens.resize(static_cast<size_t>(written));
    return tokens;
}

int htp_chunk() {
    const char * value = std::getenv("LLAMA_HTP_CHUNK");
    if (value == nullptr || value[0] == '\0') {
        return 128;
    }
    char * end = nullptr;
    const long parsed = std::strtol(value, &end, 10);
    if (end == value || parsed < 128 || parsed > 512) {
        return 128;
    }
    return static_cast<int>(parsed);
}

void decode_tokens(Session & session, const std::vector<llama_token> & tokens, bool logits_on_last) {
    if (tokens.empty()) {
        return;
    }
    const llama_vocab * vocab = llama_model_get_vocab(session.model);
    (void) vocab;
    size_t offset = 0;
    while (offset < tokens.size()) {
        llama_batch_ext_clear(session.batch);
        const size_t end = std::min(tokens.size(), offset + static_cast<size_t>(session.chunk));
        for (size_t i = offset; i < end; ++i) {
            const int32_t idx = llama_batch_ext_add_token(session.batch, 0, tokens[i]);
            if (idx < 0) {
                throw std::runtime_error("HTP batch rejected a token");
            }
            const llama_pos pos = session.n_past + static_cast<llama_pos>(i - offset);
            if (!llama_batch_ext_set_pos(session.batch, idx, &pos)) {
                throw std::runtime_error("failed to set HTP token position");
            }
            const bool want_logits = logits_on_last && i + 1 == tokens.size();
            llama_batch_ext_set_output_logits(session.batch, idx, want_logits);
        }
        const int32_t rc = llama_process(session.ctx, LLAMA_PROCESS_TYPE_DECODE, session.batch);
        if (rc != 0) {
            throw std::runtime_error("llama_process on Hexagon failed, code " + std::to_string(rc));
        }
        session.n_past += static_cast<int32_t>(end - offset);
        offset = end;
    }
}

std::string g_lib_dir;

std::string cdsprpc_diag() {
    dlerror();
    void * handle = dlopen("libcdsprpc.so", RTLD_NOW | RTLD_GLOBAL);
    if (handle != nullptr) {
        return "dlopen(libcdsprpc.so) succeeded, but ggml_backend_hexagon_reg still returned null";
    }
    const char * soname_error = dlerror();
    std::string message = soname_error != nullptr ? soname_error : "dlopen returned null";
    dlerror();
    void * absolute = dlopen("/vendor/lib64/libcdsprpc.so", RTLD_NOW | RTLD_GLOBAL);
    if (absolute == nullptr) {
        const char * absolute_error = dlerror();
        return "soname: " + message + " | /vendor/lib64/libcdsprpc.so: " +
            (absolute_error != nullptr ? absolute_error : "dlopen returned null");
    }
    return "soname failed (" + message + ") but /vendor/lib64/libcdsprpc.so loaded";
}

std::string g_hexagon_error;
std::string g_opencl_error;

void register_backend(ggml_backend_reg_t (*factory)(), std::string & error) {
    try {
        ggml_backend_reg_t reg = factory();
        if (reg == nullptr) {
            error = "backend registry returned null";
            return;
        }
        const char * name = ggml_backend_reg_name(reg);
        if (name != nullptr && ggml_backend_reg_by_name(name) != nullptr) {
            return;
        }
        ggml_backend_register(reg);
    } catch (const std::exception & failure) {
        error = failure.what();
    }
}

void ensure_backends() {
    static bool ready = false;
    if (ready) {
        return;
    }
    if (!g_lib_dir.empty()) {
        ggml_backend_load_all_from_path(g_lib_dir.c_str());
    } else {
        ggml_backend_load_all();
    }
    llama_backend_init();
    if (ggml_backend_reg_by_name("HTP") == nullptr) {
        register_backend(ggml_backend_hexagon_reg, g_hexagon_error);
        if (!g_hexagon_error.empty()) {
            g_hexagon_error += ". " + cdsprpc_diag();
        }
    }
    if (ggml_backend_reg_by_name("OpenCL") == nullptr) {
        register_backend(ggml_backend_opencl_reg, g_opencl_error);
    }
    ready = true;
}

std::string device_label(ggml_backend_dev_t device) {
    const char * name = ggml_backend_dev_name(device);
    const char * description = ggml_backend_dev_description(device);
    std::string label = std::string(name != nullptr ? name : "") + " " +
        (description != nullptr ? description : "");
    return label;
}

bool label_has(const std::string & label, const char * token) {
    return label.find(token) != std::string::npos;
}

bool is_htp_label(const std::string & label) {
    return label_has(label, "HTP") || label_has(label, "Hexagon");
}

bool is_gpu_label(const std::string & label) {
    return (label_has(label, "OpenCL") || label_has(label, "GPU")) && !is_htp_label(label) && !label_has(label, "CPU");
}

std::vector<ggml_backend_dev_t> accelerator_devices(bool opencl) {
    std::vector<ggml_backend_dev_t> found;
    const size_t count = ggml_backend_dev_count();
    for (size_t i = 0; i < count; ++i) {
        ggml_backend_dev_t device = ggml_backend_dev_get(i);
        const std::string label = device_label(device);
        if (opencl) {
            if (is_gpu_label(label)) {
                found.push_back(device);
            }
        } else if (is_htp_label(label)) {
            found.push_back(device);
        }
    }
    return found;
}

std::string join_devices(const std::vector<ggml_backend_dev_t> & devices) {
    std::ostringstream out;
    for (size_t i = 0; i < devices.size(); ++i) {
        if (i > 0) {
            out << ", ";
        }
        out << ggml_backend_dev_name(devices[i]);
        const char * description = ggml_backend_dev_description(devices[i]);
        if (description != nullptr && description[0] != '\0') {
            out << " (" << description << ")";
        }
    }
    return out.str();
}

std::string probe_report() {
    std::ostringstream out;
    out << "htp=" << join_devices(accelerator_devices(false));
    out << "\ngpu=" << join_devices(accelerator_devices(true));
    if (!g_hexagon_error.empty()) {
        out << "\nhtp_error=" << g_hexagon_error;
    }
    if (!g_opencl_error.empty()) {
        out << "\nopencl_error=" << g_opencl_error;
    }
    out << "\ndevs=";
    const size_t count = ggml_backend_dev_count();
    for (size_t i = 0; i < count; ++i) {
        if (i > 0) {
            out << ", ";
        }
        ggml_backend_dev_t device = ggml_backend_dev_get(i);
        out << ggml_backend_dev_name(device);
    }
    return out.str();
}

void emit_piece(JNIEnv * env, jobject callback, jmethodID method, std::string & pending, const std::string & piece) {
    if (piece.empty() || callback == nullptr) {
        return;
    }
    pending += piece;
    if (!valid_utf8(pending)) {
        return;
    }
    jstring text = env->NewStringUTF(pending.c_str());
    env->CallVoidMethod(callback, method, text);
    env->DeleteLocalRef(text);
    pending.clear();
    if (env->ExceptionCheck()) {
        throw std::runtime_error("token callback failed");
    }
}

}  // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_cyb_localllm_llm_LlamaNative_nativeSetLibDir(JNIEnv * env, jobject, jstring dir) {
    const char * value = env->GetStringUTFChars(dir, nullptr);
    g_lib_dir = value ? value : "";
    env->ReleaseStringUTFChars(dir, value);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_cyb_localllm_llm_LlamaNative_nativeProbe(JNIEnv * env, jobject) {
    try {
        ensure_backends();
        const std::string summary = probe_report();
        return env->NewStringUTF(summary.c_str());
    } catch (const std::exception & error) {
        throw_runtime(env, error.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_cyb_localllm_llm_LlamaNative_nativeLoad(JNIEnv * env, jobject, jstring path, jint n_ctx, jint accelerator) {
    const char * model_path = env->GetStringUTFChars(path, nullptr);
    const bool opencl = accelerator != 0;
    try {
        ensure_backends();
        auto devices = accelerator_devices(opencl);
        if (devices.empty()) {
            throw std::runtime_error(
                opencl
                    ? "OpenCL GPU device not found. Refusing CPU fallback. " + probe_report()
                    : "Hexagon HTP device not found. Refusing CPU fallback. " + probe_report());
        }
        const std::string selected_devices = join_devices(devices);
        devices.push_back(nullptr);

        llama_model_params model_params = llama_model_default_params();
        model_params.devices = devices.data();
        model_params.n_gpu_layers = -1;
        model_params.use_extra_bufts = true;

        llama_model * model = llama_model_load_from_file(model_path, model_params);
        env->ReleaseStringUTFChars(path, model_path);
        model_path = nullptr;
        if (model == nullptr) {
            throw std::runtime_error(opencl ? "failed to load GGUF onto OpenCL GPU" : "failed to load GGUF onto Hexagon HTP");
        }

        const int chunk = opencl ? 512 : htp_chunk();
        llama_context_params context_params = llama_context_default_params();
        context_params.n_ctx = static_cast<uint32_t>(n_ctx > 0 ? n_ctx : 4096);
        context_params.n_batch = static_cast<uint32_t>(chunk);
        context_params.n_ubatch = static_cast<uint32_t>(chunk);
        context_params.n_threads = 4;
        context_params.n_threads_batch = 4;
        context_params.type_k = GGML_TYPE_Q8_0;
        context_params.type_v = GGML_TYPE_Q8_0;
        context_params.offload_kqv = true;
        context_params.op_offload = true;

        llama_context * ctx = llama_init_from_model(model, context_params);
        if (ctx == nullptr) {
            llama_model_free(model);
            throw std::runtime_error(opencl ? "failed to create OpenCL context" : "failed to create Hexagon context");
        }

        llama_sampler_chain_params sampler_params = llama_sampler_chain_default_params();
        llama_sampler * sampler = llama_sampler_chain_init(sampler_params);
        llama_sampler_chain_add(sampler, llama_sampler_init_top_k(20));
        llama_sampler_chain_add(sampler, llama_sampler_init_top_p(0.8f, 1));
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(0.7f));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

        auto * session = new Session();
        session->model = model;
        session->ctx = ctx;
        session->sampler = sampler;
        session->batch = llama_batch_ext_init(ctx);
        session->chunk = chunk;
        session->device = selected_devices;
        session->messages.emplace_back(
            "system",
            opencl
                ? "你是一个运行在手机 OpenCL GPU 上的中文助手。回答应清晰、自然、简洁友好。"
                : "你是一个运行在骁龙 Hexagon NPU 上的中文助手。回答应清晰、自然、简洁友好。");
        return reinterpret_cast<jlong>(session);
    } catch (const std::exception & error) {
        if (model_path != nullptr) {
            env->ReleaseStringUTFChars(path, model_path);
        }
        throw_runtime(env, error.what());
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_cyb_localllm_llm_LlamaNative_nativeFree(JNIEnv *, jobject, jlong handle) {
    auto * session = session_of(handle);
    if (session == nullptr) {
        return;
    }
    if (session->batch != nullptr) {
        llama_batch_ext_free(session->batch);
    }
    if (session->sampler != nullptr) {
        llama_sampler_free(session->sampler);
    }
    if (session->ctx != nullptr) {
        llama_free(session->ctx);
    }
    if (session->model != nullptr) {
        llama_model_free(session->model);
    }
    delete session;
}

extern "C" JNIEXPORT void JNICALL
Java_com_cyb_localllm_llm_LlamaNative_nativeReset(JNIEnv * env, jobject, jlong handle, jboolean thinking) {
    auto * session = session_of(handle);
    if (session == nullptr) {
        throw_runtime(env, "Hexagon session is closed");
        return;
    }
    session->cancel.store(false);
    session->thinking = thinking == JNI_TRUE;
    session->messages.resize(1);
    session->cached.clear();
    session->n_past = 0;
    llama_memory_clear(llama_get_memory(session->ctx), true);
}

extern "C" JNIEXPORT void JNICALL
Java_com_cyb_localllm_llm_LlamaNative_nativeCancel(JNIEnv *, jobject, jlong handle) {
    auto * session = session_of(handle);
    if (session != nullptr) {
        session->cancel.store(true);
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_cyb_localllm_llm_LlamaNative_nativeKvTokens(JNIEnv *, jobject, jlong handle) {
    auto * session = session_of(handle);
    return session == nullptr ? 0 : session->n_past;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_cyb_localllm_llm_LlamaNative_nativeLastMetrics(JNIEnv * env, jobject, jlong handle) {
    auto * session = session_of(handle);
    jfloatArray result = env->NewFloatArray(4);
    jfloat values[4] = {0, 0, 0, 0};
    if (session != nullptr) {
        values[0] = static_cast<jfloat>(session->prefill_tokens);
        values[1] = static_cast<jfloat>(session->prefill_tps);
        values[2] = static_cast<jfloat>(session->decode_tokens);
        values[3] = static_cast<jfloat>(session->decode_tps);
    }
    env->SetFloatArrayRegion(result, 0, 4, values);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_cyb_localllm_llm_LlamaNative_nativeGenerate(
    JNIEnv * env,
    jobject,
    jlong handle,
    jstring user_text,
    jint max_tokens,
    jboolean thinking,
    jobject callback) {
    auto * session = session_of(handle);
    if (session == nullptr) {
        throw_runtime(env, "Hexagon session is not loaded");
        return;
    }
    const char * user = env->GetStringUTFChars(user_text, nullptr);
    try {
        session->cancel.store(false);
        session->thinking = thinking == JNI_TRUE;
        session->messages.emplace_back("user", user);
        env->ReleaseStringUTFChars(user_text, user);
        user = nullptr;

        const llama_vocab * vocab = llama_model_get_vocab(session->model);
        const std::string prompt = render_prompt(*session, true);
        std::vector<llama_token> tokens = tokenize(vocab, prompt);
        size_t shared = 0;
        while (shared < session->cached.size() && shared < tokens.size() && session->cached[shared] == tokens[shared]) {
            ++shared;
        }
        if (shared != session->cached.size()) {
            llama_memory_clear(llama_get_memory(session->ctx), true);
            session->n_past = 0;
            session->cached.clear();
            shared = 0;
        }
        std::vector<llama_token> fresh(tokens.begin() + static_cast<std::ptrdiff_t>(shared), tokens.end());

        const auto prefill_start = std::chrono::steady_clock::now();
        decode_tokens(*session, fresh, true);
        const auto prefill_end = std::chrono::steady_clock::now();
        session->cached = tokens;
        session->prefill_tokens = static_cast<int>(fresh.size());
        const double prefill_sec = std::chrono::duration<double>(prefill_end - prefill_start).count();
        session->prefill_tps = prefill_sec > 0 ? fresh.size() / prefill_sec : 0;

        jclass callback_class = env->GetObjectClass(callback);
        jmethodID on_piece = env->GetMethodID(callback_class, "onPiece", "(Ljava/lang/String;)V");
        std::string pending;
        std::string answer;
        int generated = 0;
        const auto decode_start = std::chrono::steady_clock::now();
        const int32_t ctx_tokens = static_cast<int32_t>(llama_n_ctx(session->ctx));
        const int32_t room = std::max(1, ctx_tokens - session->n_past);
        const int32_t requested = max_tokens > 0 ? max_tokens : room;
        const int limit = std::min(requested, room);
        std::vector<llama_token> eog_ids;
        const int32_t n_vocab = llama_vocab_n_tokens(vocab);
        eog_ids.reserve(8);
        for (int32_t token = 0; token < n_vocab; ++token) {
            if (llama_vocab_is_eog(vocab, token)) {
                eog_ids.push_back(token);
            }
        }
        LLM_LOGI("decode start n_ctx=%d n_past=%d limit=%d", ctx_tokens, session->n_past, limit);
        while (generated < limit && !session->cancel.load()) {
            const bool think_open = session->thinking && answer.find("</think>") == std::string::npos;
            if (think_open) {
                float * logits = llama_get_logits_ith(session->ctx, -1);
                if (logits != nullptr) {
                    for (const llama_token eog : eog_ids) {
                        logits[eog] = -1.0e30f;
                    }
                }
            }
            const llama_token id = llama_sampler_sample(session->sampler, session->ctx, -1);
            if (llama_vocab_is_eog(vocab, id)) {
                break;
            }
            const std::string piece = token_text(vocab, id);
            if (piece.find("<|im_end|>") != std::string::npos || piece.find("<|im_start|>") != std::string::npos) {
                break;
            }
            answer += piece;
            emit_piece(env, callback, on_piece, pending, piece);
            std::vector<llama_token> one{id};
            decode_tokens(*session, one, true);
            session->cached.push_back(id);
            ++generated;
        }
        if (!pending.empty() && valid_utf8(pending)) {
            jstring text = env->NewStringUTF(pending.c_str());
            env->CallVoidMethod(callback, on_piece, text);
            env->DeleteLocalRef(text);
            pending.clear();
        }
        const auto decode_end = std::chrono::steady_clock::now();
        session->decode_tokens = generated;
        const double decode_sec = std::chrono::duration<double>(decode_end - decode_start).count();
        session->decode_tps = decode_sec > 0 ? generated / decode_sec : 0;
        LLM_LOGI(
            "decode stop tokens=%d limit=%d think_closed=%d",
            generated,
            limit,
            answer.find("</think>") != std::string::npos ? 1 : 0);
        std::string stored = answer;
        if (session->thinking && answer.find("<think>") == std::string::npos) {
            stored = "<think>\n" + answer;
        }
        session->messages.emplace_back("assistant", stored);
    } catch (const std::exception & error) {
        if (user != nullptr) {
            env->ReleaseStringUTFChars(user_text, user);
        }
        throw_runtime(env, error.what());
    }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_cyb_localllm_llm_LlamaNative_nativeBenchmark(JNIEnv * env, jobject, jlong handle, jint prefill, jint decode) {
    auto * session = session_of(handle);
    jfloatArray result = env->NewFloatArray(4);
    if (session == nullptr) {
        throw_runtime(env, "Hexagon session is not loaded");
        return result;
    }
    try {
        llama_memory_clear(llama_get_memory(session->ctx), true);
        session->n_past = 0;
        session->cached.clear();
        const llama_vocab * vocab = llama_model_get_vocab(session->model);
        std::string text;
        while (static_cast<int>(text.size()) < prefill * 4) {
            text += "骁龙 Hexagon NPU 本地推理性能测试。";
        }
        std::vector<llama_token> tokens = tokenize(vocab, text);
        if (static_cast<int>(tokens.size()) > prefill) {
            tokens.resize(static_cast<size_t>(prefill));
        }
        const auto prefill_start = std::chrono::steady_clock::now();
        decode_tokens(*session, tokens, true);
        const double prefill_sec = std::chrono::duration<double>(std::chrono::steady_clock::now() - prefill_start).count();
        int generated = 0;
        const auto decode_start = std::chrono::steady_clock::now();
        while (generated < decode) {
            const llama_token id = llama_sampler_sample(session->sampler, session->ctx, -1);
            if (llama_vocab_is_eog(vocab, id)) {
                break;
            }
            decode_tokens(*session, std::vector<llama_token>{id}, true);
            ++generated;
        }
        const double decode_sec = std::chrono::duration<double>(std::chrono::steady_clock::now() - decode_start).count();
        llama_memory_clear(llama_get_memory(session->ctx), true);
        session->n_past = 0;
        session->messages.resize(1);
        jfloat values[4] = {
            static_cast<jfloat>(tokens.size()),
            static_cast<jfloat>(prefill_sec > 0 ? tokens.size() / prefill_sec : 0),
            static_cast<jfloat>(generated),
            static_cast<jfloat>(decode_sec > 0 ? generated / decode_sec : 0),
        };
        env->SetFloatArrayRegion(result, 0, 4, values);
        return result;
    } catch (const std::exception & error) {
        throw_runtime(env, error.what());
        return result;
    }
}
