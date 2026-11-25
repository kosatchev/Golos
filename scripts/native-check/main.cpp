#include "transcribe-session.h"

#include <transcribe.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <chrono>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

using Clock = std::chrono::steady_clock;

static void require(bool value, const char * message) {
    if (!value) {
        throw std::runtime_error(message);
    }
}

static double elapsed(Clock::time_point start) {
    return std::chrono::duration<double>(Clock::now() - start).count();
}

static std::vector<float> wav(const char * path) {
    std::ifstream file(path, std::ios::binary);
    auto          u16 = [&]() {
        uint8_t b[2]{};
        file.read(reinterpret_cast<char *>(b), 2);
        require(bool(file), "Truncated WAV");
        return unsigned(b[0]) | unsigned(b[1]) << 8;
    };
    auto u32 = [&]() {
        const auto a = u16();
        return uint32_t(a) | uint32_t(u16()) << 16;
    };
    char tag[4];
    file.read(tag, 4);
    require(std::string(tag, 4) == "RIFF", "Not RIFF");
    u32();
    file.read(tag, 4);
    require(std::string(tag, 4) == "WAVE", "Not WAVE");
    bool format = false;
    while (file.read(tag, 4)) {
        const auto size  = u32();
        const auto start = file.tellg();
        if (std::string(tag, 4) == "fmt ") {
            require(u16() == 1 && u16() == 1 && u32() == 16000, "Fixture must be 16 kHz mono PCM");
            u32();
            u16();
            require(u16() == 16, "Fixture must be PCM16");
            format = true;
        } else if (std::string(tag, 4) == "data") {
            require(format && size > 0, "Invalid WAV data");
            std::vector<float> samples(size / 2);
            for (auto & sample : samples) {
                sample = static_cast<int16_t>(u16()) / 32768.0f;
            }
            require(bool(file), "Truncated WAV");
            return samples;
        }
        file.seekg(start + std::streamoff(size + (size & 1)));
    }
    throw std::runtime_error("Missing WAV data");
}

struct Resources {
    transcribe_model *   model   = nullptr;
    transcribe_session * session = nullptr;

    ~Resources() {
        transcribe_session_free(session);
        transcribe_model_free(model);
    }

    void sessionFor(int threads) {
        transcribe_session_free(session);
        session = nullptr;
        transcribe_session_params params;
        transcribe_session_params_init(&params);
        params.n_threads = threads;
        require(transcribe_session_init(model, &params, &session) == TRANSCRIBE_OK, "Cannot initialize session");
    }
};

static std::string run(Resources & r, const std::vector<float> & input) {
    transcribe_run_params params;
    transcribe_run_params_init(&params);
    params.timestamps = TRANSCRIBE_TIMESTAMPS_NONE;
    const auto status = transcribe_run(r.session, input.data(), static_cast<int>(input.size()), &params);
    require(status == TRANSCRIBE_OK, transcribe_status_string(status));
    return transcribe_full_text(r.session);
}

static std::vector<float> repeat(const std::vector<float> & input, size_t count) {
    std::vector<float> out(count);
    for (size_t i = 0; i < count; ++i) {
        out[i] = input[i % input.size()];
    }
    return out;
}

struct Observer {
    int64_t           last  = 0;
    int64_t           limit = 0;
    int               calls = 0;
    std::string       text;
    bool              cancel = false;
    std::atomic<bool> aborted{ false };

    static void segment(void * data, int64_t completed, const char * words) {
        auto & o = *static_cast<Observer *>(data);
        require(completed >= o.last && completed <= o.limit, "Non-monotonic native boundary");
        require(std::string(words).compare(0, o.text.size(), o.text) == 0, "Non-cumulative native text");
        o.last = completed;
        o.text = words;
        o.calls++;
        if (o.cancel) {
            o.aborted.store(true);
        }
    }
};

static std::vector<std::string> words(const std::string & text) {
    std::string normalized;
    for (unsigned char c : text) {
        normalized += std::isalnum(c) ? std::tolower(c) : ' ';
    }
    std::istringstream       stream(normalized);
    std::vector<std::string> result;
    std::string              word;
    while (stream >> word) {
        result.push_back(word);
    }
    return result;
}

static double difference(const std::string & a, const std::string & b) {
    const auto          x = words(a), y = words(b);
    std::vector<size_t> previous(y.size() + 1), next(y.size() + 1);
    for (size_t j = 0; j <= y.size(); ++j) {
        previous[j] = j;
    }
    for (size_t i = 1; i <= x.size(); ++i) {
        next[0] = i;
        for (size_t j = 1; j <= y.size(); ++j) {
            next[j] = std::min({ previous[j] + 1, next[j - 1] + 1, previous[j - 1] + (x[i - 1] != y[j - 1]) });
        }
        previous.swap(next);
    }
    return double(previous.back()) / std::max<size_t>(1, x.size());
}

static void checkTimings(Resources & r, const std::vector<float> & input) {
    transcribe_run_params params;
    transcribe_run_params_init(&params);
    params.timestamps = TRANSCRIBE_TIMESTAMPS_TOKEN;
    const auto status = transcribe_run(r.session, input.data(), static_cast<int>(input.size()), &params);
    require(status == TRANSCRIBE_OK, transcribe_status_string(status));
    const int count = transcribe_n_tokens(r.session);
    require(count > 0, "No token timestamps returned for speech fixture");
    int64_t previous = 0;
    for (int i = 0; i < count; ++i) {
        transcribe_token token;
        transcribe_token_init(&token);
        require(transcribe_get_token(r.session, i, &token) == TRANSCRIBE_OK, "Cannot read token");
        require(token.text != nullptr && token.text[0] != 0, "Empty speech token");
        require(token.t0_ms >= previous && token.t1_ms >= token.t0_ms, "Invalid token time order");
        require(token.t1_ms <= static_cast<int64_t>(input.size()) / 16 + 1000, "Token time outside audio");
        previous = token.t0_ms;
    }
    require(previous > 0, "Token times never advanced");
    std::cout << "TIMESTAMPS tokens=" << count << " last_start_ms=" << previous << " OK" << std::endl;
}

int main(int argc, char ** argv) {
    try {
        require(argc == 4 || (argc == 5 && std::string(argv[4]) == "--timings-only"),
                "Usage: recorder-native-check model.gguf english.wav russian.wav [--timings-only]");
        const auto                   english = wav(argv[2]), russian = wav(argv[3]);
        Resources                    r;
        transcribe_model_load_params load;
        transcribe_model_load_params_init(&load);
        load.backend      = TRANSCRIBE_BACKEND_CPU;
        auto       start  = Clock::now();
        const auto status = transcribe_model_load_file(argv[1], &load, &r.model);
        require(status == TRANSCRIBE_OK, transcribe_status_string(status));
        std::cout << "LOAD seconds=" << elapsed(start) << " backend=" << transcribe_model_backend(r.model) << std::endl;
        r.sessionFor(4);
        if (argc == 5) { checkTimings(r, russian); return 0; }
        const auto englishText = run(r, english), russianText = run(r, russian);
        require(!englishText.empty(), "Empty English transcription");
        require(russianText.find("\xd0") != std::string::npos || russianText.find("\xd1") != std::string::npos,
                "Russian fixture did not produce Cyrillic");
        std::cout << "LANGUAGES English/Russian nonempty UTF-8 OK" << std::endl;

        const auto longAudio = repeat(english, 125 * 16000);
        const auto baseline  = run(r, longAudio);
        Observer   observer;
        observer.limit                       = longAudio.size();
        r.session->recorder_segment_cb       = Observer::segment;
        r.session->recorder_segment_userdata = &observer;
        r.session->recorder_defer_tail       = true;
        const auto prefix                    = run(r, longAudio);
        const auto consumed                  = r.session->recorder_consumed_samples;
        require(consumed > 0 && consumed < int64_t(longAudio.size()), "Window did not retain look-ahead");
        require(observer.last == consumed && observer.calls > 0, "Missing window commits");
        require(baseline.compare(0, prefix.size(), prefix) == 0, "Observer changed completed segment text");
        r.session->recorder_segment_cb = nullptr;
        r.session->recorder_defer_tail = false;
        std::vector<float> tail(longAudio.begin() + consumed, longAudio.end());
        const auto         suffix = run(r, tail);
        const double       drift  = difference(baseline, prefix + " " + suffix);
        require(drift <= 0.05, "Windowed transcript differs excessively at buffer boundary");
        std::cout << "WINDOW retained_samples=" << tail.size() << " commits=" << observer.calls
                  << " word_drift=" << drift << std::endl;

        Observer cancelled;
        cancelled.limit                      = longAudio.size();
        cancelled.cancel                     = true;
        r.session->recorder_segment_cb       = Observer::segment;
        r.session->recorder_segment_userdata = &cancelled;
        transcribe_set_abort_callback(
            r.session, [](void * data) { return static_cast<Observer *>(data)->aborted.load(); }, &cancelled);
        transcribe_run_params params;
        transcribe_run_params_init(&params);
        require(transcribe_run(r.session, longAudio.data(), longAudio.size(), &params) == TRANSCRIBE_ERR_ABORTED,
                "Cancellation did not interrupt long form");
        require(cancelled.last > 0 && cancelled.last < int64_t(longAudio.size()),
                "Cancellation lost committed boundary");
        r.session->recorder_segment_cb = nullptr;
        transcribe_set_abort_callback(r.session, nullptr, nullptr);
        std::cout << "CANCEL committed_samples=" << cancelled.last << " preserved OK" << std::endl;

        const auto medium = repeat(english, 35 * 16000);
        for (int threads : { 2, 4, 6 }) {
            r.sessionFor(threads);
            run(r, english);  // warmup
            start = Clock::now();
            run(r, english);
            const double shortTime = elapsed(start);
            start                  = Clock::now();
            run(r, medium);
            const double longTime = elapsed(start);
            const double duration = english.size() / 16000.0 + 35.0;
            std::cout << "BENCH threads=" << threads << " short_s=" << shortTime << " long_s=" << longTime
                      << " audio_s=" << duration << " speed=" << duration / (shortTime + longTime) << std::endl;
        }
        std::cout << "NATIVE CHECK PASSED" << std::endl;
        return 0;
    } catch (const std::exception & error) {
        std::cerr << "NATIVE CHECK FAILED: " << error.what() << std::endl;
        return 1;
    }
}
