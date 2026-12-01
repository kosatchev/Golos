#include "transcribe-session.h"

#include <android/log.h>
#include <jni.h>
#include <transcribe.h>

#include <atomic>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

#ifdef RECORDER_VULKAN_ONLY
#    define JNI_METHOD(name) Java_com_dimowner_audiorecorder_v2_transcription_VulkanSpeechNative_##name
#else
#    define JNI_METHOD(name) Java_com_dimowner_audiorecorder_v2_transcription_CpuSpeechNative_##name
#endif

namespace {
struct Handle {
    transcribe_model *   model   = nullptr;
    transcribe_session * session = nullptr;
    std::atomic<bool>    aborted{ false };
    std::mutex           compute;
    bool                 has_result = false;

    ~Handle() {
        transcribe_session_free(session);
        transcribe_model_free(model);
    }
};

std::mutex                                         handles_mutex;
std::unordered_map<jlong, std::shared_ptr<Handle>> handles;
jlong                                              next_id = 1;
std::once_flag                                     initialized;

std::shared_ptr<Handle> lookup(jlong id) {
    std::lock_guard<std::mutex> guard(handles_mutex);
    auto                        found = handles.find(id);
    return found == handles.end() ? nullptr : found->second;
}

void fail(JNIEnv * env, const char * message) {
    if (!env->ExceptionCheck()) {
        auto type = env->FindClass("java/io/IOException");
        if (type) {
            env->ThrowNew(type, message);
            env->DeleteLocalRef(type);
        }
    }
}

jbyteArray bytes(JNIEnv * env, const char * value) {
    const size_t length = std::strlen(value);
    auto         result = env->NewByteArray(static_cast<jsize>(length));
    if (result && length) {
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(length), reinterpret_cast<const jbyte *>(value));
    }
    return result;
}

struct Progress {
    JNIEnv *  env;
    jobject   callback;
    jmethodID method;
    Handle *  handle;
    int64_t   reported = 0;

    void commit(int64_t completed, const char * text) noexcept {
        if (completed <= reported || env->ExceptionCheck() || handle->aborted.load()) {
            return;
        }
        auto value = bytes(env, text);
        if (value) {
            env->CallVoidMethod(callback, method, static_cast<jint>(completed), value);
            if (env->ExceptionCheck()) {
                handle->aborted.store(true);
            }
            env->DeleteLocalRef(value);
        }
        if (env->ExceptionCheck()) {
            handle->aborted.store(true);
        } else {
            reported = completed;
        }
    }
};
std::string json_string(const char * value) {
    std::string out = "\"";
    const char hex[] = "0123456789abcdef";
    for (const unsigned char * p = reinterpret_cast<const unsigned char *>(value ? value : ""); *p; ++p) {
        if (*p == '\\' || *p == '"') { out += '\\'; out += static_cast<char>(*p); }
        else if (*p < 32) { out += "\\u00"; out += hex[*p >> 4]; out += hex[*p & 15]; }
        else out += static_cast<char>(*p);
    }
    return out + "\"";
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL JNI_METHOD(open)(JNIEnv * env, jobject, jstring file, jint threads) {
    try {
        std::call_once(initialized, [] {
            transcribe_log_set(
                [](transcribe_log_level level, const char * msg, void *) {
                    if (level >= TRANSCRIBE_LOG_LEVEL_WARN) {
                        __android_log_write(ANDROID_LOG_WARN, "Parakeet", msg);
                    }
                },
                nullptr);
            transcribe_backend_init_params init;
            transcribe_backend_init_params_init(&init);
            init.allowed_backends = TRANSCRIBE_BACKEND_MASK_CPU;
#ifdef RECORDER_VULKAN_ONLY
            init.allowed_backends |= TRANSCRIBE_BACKEND_MASK_VULKAN;
#endif
            transcribe_init_backends_ex(&init);
        });
        auto                         handle = std::make_shared<Handle>();
        transcribe_model_load_params params;
        transcribe_model_load_params_init(&params);
        params.backend = TRANSCRIBE_BACKEND_CPU;
#ifdef RECORDER_VULKAN_ONLY
        params.backend = TRANSCRIBE_BACKEND_VULKAN;
#endif
        const char * path = env->GetStringUTFChars(file, nullptr);
        if (!path) {
            return 0;
        }
        const auto status = transcribe_model_load_file(path, &params, &handle->model);
        env->ReleaseStringUTFChars(file, path);
        if (status != TRANSCRIBE_OK) {
            fail(env, transcribe_status_string(status));
            return 0;
        }
        transcribe_session_params session;
        transcribe_session_params_init(&session);
        session.n_threads = threads;
        const auto ready  = transcribe_session_init(handle->model, &session, &handle->session);
        if (ready != TRANSCRIBE_OK) {
            fail(env, transcribe_status_string(ready));
            return 0;
        }
        transcribe_set_abort_callback(
            handle->session, [](void * opaque) { return static_cast<Handle *>(opaque)->aborted.load(); }, handle.get());
        std::lock_guard<std::mutex> guard(handles_mutex);
        const jlong                 id = next_id++;
        handles.emplace(id, std::move(handle));
        return id;
    } catch (const std::exception & error) {
        fail(env, error.what());
    } catch (...) {
        fail(env, "Cannot initialize Parakeet");
    }
    return 0;
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(reset)(JNIEnv *, jobject, jlong id) {
    if (auto handle = lookup(id)) {
        handle->aborted.store(false);
    }
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(abort)(JNIEnv *, jobject, jlong id) {
    if (auto handle = lookup(id)) {
        handle->aborted.store(true);
    }
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(close)(JNIEnv *, jobject, jlong id) {
    std::shared_ptr<Handle> handle;
    {
        std::lock_guard<std::mutex> guard(handles_mutex);
        auto                        found = handles.find(id);
        if (found != handles.end()) {
            handle = std::move(found->second);
            handles.erase(found);
        }
    }
    // An in-flight run owns another shared_ptr. Destruction waits for its final use.
    if (handle) {
        handle->aborted.store(true);
    }
}

extern "C" JNIEXPORT jstring JNICALL JNI_METHOD(backend)(JNIEnv * env, jobject, jlong id) {
    auto handle = lookup(id);
    return env->NewStringUTF(handle ? transcribe_model_backend(handle->model) : "closed");
}

extern "C" JNIEXPORT jint JNICALL
JNI_METHOD(transcribe)(JNIEnv * env, jobject, jlong id, jfloatArray input, jboolean final, jobject callback) {
    auto handle = lookup(id);
    if (!handle) {
        fail(env, "Parakeet session is closed");
        return -1;
    }
    try {
        std::lock_guard<std::mutex> guard(handle->compute);
        // A skipped/failed window must not expose the preceding window's tokens.
        handle->has_result = false;
        const jsize                 count = env->GetArrayLength(input);
        std::vector<float>          pcm(static_cast<size_t>(count));
        env->GetFloatArrayRegion(input, 0, count, pcm.data());
        if (env->ExceptionCheck()) {
            return -1;
        }
        auto klass  = env->GetObjectClass(callback);
        auto method = env->GetMethodID(klass, "onSegment", "(I[B)V");
        env->DeleteLocalRef(klass);
        if (!method) {
            return -1;
        }
        Progress progress{ env, callback, method, handle.get() };
        handle->session->recorder_segment_cb = [](void * opaque, int64_t completed, const char * text) {
            static_cast<Progress *>(opaque)->commit(completed, text);
        };
        handle->session->recorder_segment_userdata = &progress;
        handle->session->recorder_defer_tail       = !final;
        handle->session->recorder_consumed_samples = 0;

        struct ClearObserver {
            transcribe_session * session;

            ~ClearObserver() {
                session->recorder_segment_cb       = nullptr;
                session->recorder_segment_userdata = nullptr;
                session->recorder_defer_tail       = false;
            }
        } observer{ handle->session };

        transcribe_run_params params;
        transcribe_run_params_init(&params);
        params.timestamps = TRANSCRIBE_TIMESTAMPS_TOKEN;
        params.language   = nullptr;
        if (count < 320) {
            if (final) {
                progress.commit(count, "");
            }
            return final ? count : 0;
        }
        const auto status = transcribe_run(handle->session, pcm.data(), count, &params);
        if (status == TRANSCRIBE_ERR_ABORTED || handle->aborted.load() || env->ExceptionCheck()) {
            return -1;
        }
        if (status != TRANSCRIBE_OK) {
            fail(env, transcribe_status_string(status));
            return -1;
        }
        const char * text     = transcribe_full_text(handle->session);
        const auto   consumed = final ? count : static_cast<int>(handle->session->recorder_consumed_samples);
        if (consumed > 0) {
            progress.commit(consumed, text);
        }
        if (env->ExceptionCheck()) {
            return -1;
        }
        handle->has_result = true;
        return consumed;
    } catch (const std::exception & error) {
        fail(env, error.what());
    } catch (...) {
        fail(env, "Parakeet inference failed");
    }
    return -1;
}

extern "C" JNIEXPORT jbyteArray JNICALL JNI_METHOD(tokenData)(JNIEnv * env, jobject, jlong id) {
    try {
        auto handle = lookup(id);
        if (!handle) { fail(env, "Speech model is not open"); return nullptr; }
        std::lock_guard<std::mutex> guard(handle->compute);
        if (!handle->has_result) return bytes(env, "{\"text\":\"\",\"tokens\":[]}");
        std::string json = "{\"text\":" + json_string(transcribe_full_text(handle->session)) + ",\"tokens\":[";
        const int count = transcribe_n_tokens(handle->session);
        for (int i = 0; i < count; ++i) {
            transcribe_token token;
            transcribe_token_init(&token);
            if (transcribe_get_token(handle->session, i, &token) != TRANSCRIBE_OK) {
                fail(env, "Cannot read speech token"); return nullptr;
            }
            if (i) json += ',';
            json += "{\"id\":" + std::to_string(token.id) + ",\"text\":" + json_string(token.text) +
                ",\"startMs\":" + std::to_string(token.t0_ms) + ",\"endMs\":" + std::to_string(token.t1_ms) + "}";
        }
        json += "]}";
        return bytes(env, json.c_str());
    } catch (const std::exception & error) { fail(env, error.what()); }
    catch (...) { fail(env, "Speech token snapshot failed"); }
    return nullptr;
}
