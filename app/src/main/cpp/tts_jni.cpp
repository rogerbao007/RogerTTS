// JNI bridge to Zyphra's ZONOS3 runtime: load the backbone and the ZAC codec, speak one
// passage at a time as a stream of 16-bit PCM chunks, cancel from any thread.
//
// The path follows the runtime's own server: normalize the text (digits, dates, money
// into words, zyphra-textnorm), build the prompt with the speaker embedding, generate
// code rows under LACI, and decode them with the codec's streaming decoder as they become
// final, so sound starts long before the passage is finished.
//
// LACI (the server's `laci: true`, src/server/scheduler.cpp) watches the model's reading
// position while it speaks. A skipped phrase, a stall, a passage ended early, or speech
// running on past the text is rolled back to where it went wrong and spoken again with
// another seed; once the text is read, the take ends a second later. Left alone, the model
// does all four now and then, most of all with a speaker embedding, which is how we speak.
//
// Everything about scheduling, caching and retries lives in Kotlin; this file only
// translates between the two worlds.

#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <sched.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <deque>
#include <mutex>
#include <cstdarg>
#include <cstdlib>
#include <exception>
#include <map>
#include <memory>
#include <optional>
#include <string>
#include <utility>
#include <vector>

#include "ggml-cpu.h"
#include "laci-heads-en.h"
#include "laci-heads-zh.h"
#include "npy.h"
#include "npu.h"
#include "utf8.h"
#include "zac.h"
#include "zonos3-laci.h"
#include "zonos3-sampler.h"
#include "zonos3.h"
#include "zyphra_textnorm.h"

#define TAG "RogerTts"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
namespace {
std::mutex g_log_mutex;
std::deque<std::string> g_log_lines;
}  // namespace

// Warning lines go to logcat and to a small ring the app reads back after each passage
// (the advanced settings page cannot read logcat).
static void logw_record(const char * fmt, ...) {
    char buf[1024];
    va_list args;
    va_start(args, fmt);
    vsnprintf(buf, sizeof(buf), fmt, args);
    va_end(args);
    __android_log_print(ANDROID_LOG_WARN, TAG, "%s", buf);
    std::lock_guard<std::mutex> lock(g_log_mutex);
    g_log_lines.emplace_back(buf);
    while (g_log_lines.size() > 120) g_log_lines.pop_front();
}

#define LOGW(...) logw_record(__VA_ARGS__)

namespace {

constexpr jint STATUS_OK = 0;
constexpr jint STATUS_FAILED = -1;
constexpr jint STATUS_CANCELLED = -5;

// Frames decoded per codec call: a short first window so sound starts quickly, then
// doubling up to about a second (15 frames a second), where the codec is efficient.
constexpr int FIRST_WINDOW = 4;
constexpr int MAX_WINDOW = 16;

// The default loudness and brightness asked of a passage (a voice's tune page can override
// either). Left unknown, the model picks both afresh each time: a passage tends to start
// loud and fade, and the next starts loud again, as if a different reader had taken over
// (upstream issue #12, where the authors point to these condition rows). Values are
// bucketed by the checkpoint's own edges, so a retrained model with other edges still gets
// the nearest bucket. Speaking rate stays unknown: the model paces itself to the text,
// which reads more naturally than a fixed rate.
constexpr double LOUDNESS_LUFS = -19.0;
constexpr double FMAX_HZ = 18000.0;

// Width of the text window the decode graph is built for. ggml rounds the graph's ladder up
// to 256 rows anyway, so one width serves every passage shorter than it, and only a longer
// text (or switching LACI off) is a reason to rebuild the batch context (P4).
constexpr int PROBE_CAP = 256;

// Default frames of the pause kept after the speech really ends (15 frames a second, so
// 0.4 s): the frames between the last word and the model's stop used to be whatever silence
// it happened to leave, and a sentence wants a pause of its own before the next one starts.
// A voice's tune page may pass its own value; this is the fallback.
constexpr int TAIL_SILENCE = 6;

// Steps between two affinity checks (P9). sched_getaffinity is a syscall and every mask
// change now also rebuilds the resident thread pool, so it is read now and then, not at
// every frame: the mask only changes when Android moves the app between cores.
constexpr int FIT_CHECK_EVERY = 8;

std::vector<int32_t> condition_buckets(const zonos3_model & model, double loudness_lufs, double fmax_hz) {
    if (model.hp.n_cond == 0) return {};
    // Start all unknown (the bucket count is the unknown id), then fill what we set.
    std::vector<int32_t> buckets(model.hp.cond_bucket_counts.begin(), model.hp.cond_bucket_counts.end());
    const std::pair<const char *, double> wanted[] = {{"loudness", loudness_lufs}, {"fmax", fmax_hz}};
    for (const auto & [name, value] : wanted) {
        const int index = zonos3_condition_index(model, name);
        if (index < 0) continue;
        const int bucket = zonos3_condition_bucket(model, index, value);
        if (bucket >= 0) buckets[index] = bucket;
    }
    return buckets;
}

struct Engine {
    zonos3_model      model;
    zac_model         zac;
    bool              zac_loaded = false;
    zyphra_textnorm * textnorm = nullptr;
    // By the book's language; empty when the heads could not be read (then speech runs unguarded).
    std::optional<zonos3_laci::LaciHeads> heads_zh, heads_en;
    std::atomic<bool> cancelled{false};
    int               threads = 1;
    // A resident thread pool for the CPU backends (P3). Left to itself, ggml creates and
    // joins a disposable pool around every graph compute — a handful of pthread_create/join
    // per backbone frame, which at 15+ frames a second was the largest cost of all.
    ggml_threadpool_t threadpool = nullptr;
    int               pool_threads = 0;  // workers the pool was built for; 0 = none yet
    int               steps_since_fit = 0;
    // The one-slot batch context, held across passages (P4). zonos3_batch_init allocates the
    // KV rows, clears them and rebuilds the decode graphs, which cost as much as the first
    // rows of a passage when it ran for every clause; `zonos3_batch_slot_prefill` resets the
    // slot's own cache state, so a prefill is all that is needed to reuse it.
    zonos3_batch_ctx  bc;
    int               bc_cap = 0;    // prompt+frame rows the context is sized for; 0 = none
    int               bc_probe = 0;  // text width its decode graphs were built for
    int               bc_slots = 0;  // slots it was built with: 2 while a CFG twin is in use
    // Voice embeddings by file path (P10): every clause of a paragraph re-read the same .npy.
    // A map, not a vector: the pointers stay put while a passage is speaking.
    std::map<std::string, std::vector<float>> speakers;
    // Reference codes (.npy int32 [T,10]) by file path, kept the same way: a voice in
    // reference mode re-reads the same codes for every clause of a paragraph.
    std::map<std::string, std::vector<int32_t>> codes;
    // The condition rows depend only on the loudness/brightness asked for, so they are cached
    // with the values they were built for (P10) and rebuilt only when a voice overrides them.
    std::vector<int32_t> cond_buckets;
    bool              cond_ready = false;
    double            cond_loudness = LOUDNESS_LUFS;
    double            cond_fmax = FMAX_HZ;
    // Milliseconds the last passage spent in the backbone (CPU) and in the codec (NPU when
    // it runs there), for the settings dashboard.
    double            last_backbone_ms = 0;
    double            last_codec_ms = 0;
    // Cumulative time the codec spent on the NPU, for the live utilization chart.
    std::atomic<int64_t> npu_busy_ns{0};

    const zonos3_laci::LaciHeads * heads(const std::string & language) const {
        const auto & h = language == "zh" ? heads_zh : heads_en;
        return h ? &*h : nullptr;
    }
};

std::optional<zonos3_laci::LaciHeads> parse_heads(const unsigned char * json, size_t len, const char * name) {
    try {
        return zonos3_laci::LaciHeads::parse(std::string(reinterpret_cast<const char *>(json), len), name);
    } catch (const std::exception & e) {
        LOGW("LACI heads %s: %s", name, e.what());
        return std::nullopt;
    }
}

void destroy(Engine * engine) {
    if (engine->textnorm) zyphra_textnorm_delete(engine->textnorm);
    zonos3_batch_free(engine->bc);
    if (engine->zac_loaded) zac_free(engine->zac);
    zonos3_model_free(engine->model);
    // The pool last: its workers may still be referenced by whatever ran on the backends,
    // and ggml_backend_cpu_free does not touch it. Paused first, so no worker is still
    // looking at the graphs of the model that just went away.
    if (engine->threadpool != nullptr) {
        ggml_threadpool_pause(engine->threadpool);
        ggml_threadpool_free(engine->threadpool);
    }
    delete engine;
}

void set_threads(ggml_backend_t backend, int threads) {
    if (backend != nullptr && ggml_backend_is_cpu(backend)) ggml_backend_cpu_set_n_threads(backend, threads);
}

// Hands the pool to the CPU backends, or takes it away again (nullptr) before it is freed.
// The worker count is set to 1 first: ggml sizes its work chunks from n_threads, and while
// the pool is being swapped a step must not ask for more workers than the pool has (it
// would wait for threads that were never created).
void attach_threadpool(Engine & engine, ggml_threadpool_t pool) {
    set_threads(engine.model.backend, 1);
    set_threads(engine.zac.backend, 1);
    if (ggml_backend_is_cpu(engine.model.backend)) ggml_backend_cpu_set_threadpool(engine.model.backend, pool);
    if (ggml_backend_is_cpu(engine.zac.backend)) ggml_backend_cpu_set_threadpool(engine.zac.backend, pool);
}

// Builds the resident pool for `threads` workers, or does nothing when it already has
// exactly that many (P3): the pool itself does the work of n_threads, and ggml caps a
// request that asks for more to what the pool has.
void ensure_threadpool(Engine & engine, int threads) {
    if (threads < 1) threads = 1;
    if (engine.threadpool != nullptr && engine.pool_threads == threads) return;
    if (engine.threadpool != nullptr) {
        attach_threadpool(engine, nullptr);  // the backend must let go before it is freed
        ggml_threadpool_free(engine.threadpool);
        engine.threadpool = nullptr;
        engine.pool_threads = 0;
    }
    ggml_threadpool_params params = ggml_threadpool_params_default(threads);
    engine.threadpool = ggml_threadpool_new(&params);
    if (engine.threadpool == nullptr) {
        // Back to ggml's own disposable pools: slower, but nothing is lost.
        LOGW("threadpool: could not start %d threads", threads);
        set_threads(engine.model.backend, threads);
        set_threads(engine.zac.backend, threads);
        return;
    }
    engine.pool_threads = threads;
    attach_threadpool(engine, engine.threadpool);
    set_threads(engine.model.backend, threads);
    set_threads(engine.zac.backend, threads);
    LOGI("threadpool: %d workers", threads);
}

// Never more threads than the cores Android lets us use, which it can cut at any moment,
// for one when the screen goes off. ggml's threads wait for each other at every step, so
// one thread without a core holds up all the rest: six threads on four cores had not
// finished 36 s of speech after 100 s, four threads took 31 s.
//
// The mask is read every FIT_CHECK_EVERY steps (P9) and the pool is rebuilt only when the
// number actually changed: with a resident pool, rebuilding it on every step would be the
// very cost the pool exists to avoid.
int usable_threads(const Engine & engine) {
    cpu_set_t cores;
    if (sched_getaffinity(0, sizeof(cores), &cores) != 0) return engine.threads;
    return std::min(engine.threads, static_cast<int>(CPU_COUNT(&cores)));
}

void fit_threads(Engine & engine) {
    if (engine.steps_since_fit++ < FIT_CHECK_EVERY) return;
    engine.steps_since_fit = 0;
    const int threads = usable_threads(engine);
    if (threads == engine.pool_threads) return;
    ensure_threadpool(engine, threads);
}

// Makes the engine's batch context big enough for this passage, rebuilding it only when it
// is not (P4). It is grown, never shrunk: the KV rows are the expensive part, and the next
// long passage would only have to reclaim them. A text longer than the width the decode
// graphs were built for, or a passage without LACI (which needs no text window at all),
// is the only reason to rebuild.
//
// The capacity is compared in the runtime's own units (zonos3_batch_init rounds the KV
// window up to 256 rows), so two passages of 300 and 400 rows share one context instead of
// rebuilding it for a difference the allocator does not see.
bool ensure_batch(Engine & engine, int need_cap, int slots, int text_len) {
    const int cap = ((need_cap + 255) / 256) * 256;
    const int probe = text_len > 0 ? std::min(std::max(text_len, PROBE_CAP), cap) : 0;
    const bool fits = engine.bc_cap >= cap && engine.bc_probe >= probe && (engine.bc_probe > 0) == (probe > 0) &&
                      engine.bc_slots == slots;
    if (fits) return true;
    zonos3_batch_features features;
    features.probe_max_text = probe;
    if (!zonos3_batch_init(engine.bc, engine.model, slots, need_cap, {}, features)) {
        zonos3_batch_free(engine.bc);
        engine.bc_cap = 0;
        engine.bc_probe = 0;
        engine.bc_slots = 0;
        return false;
    }
    engine.bc_cap = cap;
    engine.bc_probe = probe;
    engine.bc_slots = slots;
    return true;
}

// The voice embedding for this path, parsed once and then kept (P10): a book (and the
// settings page) repeat the same voice for every clause, and each clause used to re-read
// and re-parse the same .npy.
const std::vector<float> * speaker_for(Engine & engine, const std::string & path, unsigned dim) {
    const auto found = engine.speakers.find(path);
    if (found != engine.speakers.end()) return &found->second;
    std::vector<float> speaker;
    std::vector<int64_t> shape;
    if (!npy::load_f32(path, speaker, shape) || speaker.size() != dim) {
        LOGW("voice %s: not a %u-value embedding", path.c_str(), dim);
        return nullptr;
    }
    // A handful of voices is all anyone uses; drop the lot rather than track how old each is.
    if (engine.speakers.size() >= 8) engine.speakers.clear();
    return &engine.speakers.emplace(path, std::move(speaker)).first->second;
}

// The reference clip's ZAC-1 codes (.npy int32 [T,10]) for this path, parsed once and kept
// like the speaker embeddings. Frames past the runtime's reference limit are dropped, as
// the server does (keep_reference_prefix); any code outside the codebook rejects the file.
const std::vector<int32_t> * codes_for(Engine & engine, const std::string & path) {
    const auto found = engine.codes.find(path);
    if (found != engine.codes.end()) return &found->second;
    FILE * f = fopen(path.c_str(), "rb");
    if (f == nullptr) {
        LOGW("codes %s: cannot open", path.c_str());
        return nullptr;
    }
    std::vector<uint8_t> bytes;
    uint8_t buf[1 << 16];
    for (size_t got; (got = fread(buf, 1, sizeof buf, f)) > 0;) bytes.insert(bytes.end(), buf, buf + got);
    fclose(f);
    npy::Array arr;
    std::string err;
    if (!npy::parse(bytes.data(), bytes.size(), arr, err)) {
        LOGW("codes %s: %s", path.c_str(), err.c_str());
        return nullptr;
    }
    const int ncb = static_cast<int>(engine.model.hp.n_codebooks);
    if (arr.shape.size() != 2 || arr.shape[1] != ncb || arr.shape[0] < 1) {
        LOGW("codes %s: expected [T,%d] codes", path.c_str(), ncb);
        return nullptr;
    }
    const int64_t frames = std::min<int64_t>(arr.shape[0], zonos3_generation().reference_max_frames);
    const double vocab = static_cast<double>(engine.model.hp.codebook_size);
    std::vector<int32_t> codes(static_cast<size_t>(frames) * ncb);
    for (size_t i = 0; i < codes.size(); ++i) {
        const double v = arr.data[i];
        if (!(v >= 0 && v < vocab)) {
            LOGW("codes %s: code %g out of range", path.c_str(), v);
            return nullptr;
        }
        codes[i] = static_cast<int32_t>(v);
    }
    if (engine.codes.size() >= 8) engine.codes.clear();
    return &engine.codes.emplace(path, std::move(codes)).first->second;
}

// The codec's big matrix products suit a Snapdragon's NPU: a third of the CPU's time, and a
// cooler phone. The backbone's many tiny steps stay on the CPU.
bool load_codec(Engine & engine, const std::string & path, bool npu) {
    if (!npu || npu_generation() == 0) return zac_load(engine.zac, path.c_str(), /*use_gpu=*/false);
    // The NPU's half of ggml, one small library per chip generation, is unpacked next to this one.
    Dl_info self;
    if (dladdr(reinterpret_cast<const void *>(&load_codec), &self) != 0) {
        const std::string lib = self.dli_fname;
        setenv("ADSP_LIBRARY_PATH", lib.substr(0, lib.rfind('/')).c_str(), /*overwrite=*/1);
    }
    try {
        if (zac_load(engine.zac, path.c_str(), /*use_gpu=*/true)) return true;
        LOGW("codec: could not load for the NPU");
    } catch (const std::exception & e) {
        LOGW("codec: no NPU here, %s", e.what());
    }
    engine.zac = zac_model();
    return zac_load(engine.zac, path.c_str(), /*use_gpu=*/false);
}

// The words the model should say: "2026年" -> "二零二六年", "$3.50" -> "three dollars
// fifty". Never fails; a sentence the grammar cannot handle comes back as typed.
std::string spoken(const Engine & engine, const std::string & text, const std::string & language) {
    if (engine.textnorm == nullptr) return text;
    char * out = zyphra_textnorm_normalize(engine.textnorm, text.data(), text.size(), language.data(), language.size());
    if (out == nullptr) return text;
    std::string result = out;
    zyphra_textnorm_free(out);
    return result;
}

// Hands decoded audio to Kotlin: drops the first `skip` samples, applies the codec's
// headroom gain and the runtime's soft limiter, as the server's output stage does.
// Loudness levelling, cheap on purpose: every emitted window is scaled toward the same
// speech RMS (about -20 dBFS, what sample takes measured) so one sentence does not come
// out louder than the next, or a voice louder than another. One multiply-add per sample,
// no buffering and no added latency; the gain only moves at window boundaries and is
// clamped to ±6 dB, so a pause or a shout cannot swing it.
constexpr float AGC_TARGET_RMS = 0.10f;
constexpr float AGC_GATE = 0.01f;      // samples quieter than this are pauses, not speech
constexpr float AGC_MIN_GAIN = 0.5f;
constexpr float AGC_MAX_GAIN = 2.0f;
constexpr float AGC_SMOOTH = 0.5f;     // how far the gain moves toward a window's wish

// The silence-prefill frames are dropped only for a passage that joins straight onto the
// one before; otherwise they are the pause the passage opens with (Lead in NativeTts.kt).
struct Output {
    JNIEnv *  env;
    jobject   sink;
    jmethodID on_pcm;
    int64_t   skip;
    float     gain;
    float     level = 0.0f;  // AGC gain for the next window; 0 = not set yet
    bool      stopped = false;  // the reader no longer wants it, or the call failed

    void emit(std::vector<float> & pcm) {
        if (stopped || pcm.empty()) return;
        if (skip > 0) {
            const size_t n = std::min(pcm.size(), static_cast<size_t>(skip));
            pcm.erase(pcm.begin(), pcm.begin() + static_cast<std::ptrdiff_t>(n));
            skip -= static_cast<int64_t>(n);
        }
        if (pcm.empty()) return;
        for (float & v : pcm) v *= gain;
        // Speech energy only (a window may open with the passage's silence prefill): the
        // first speech window of a passage is levelled outright — a new passage starts a
        // new Output — and later windows ease toward the target so the gain itself is
        // never heard.
        double sum = 0.0;
        int active = 0;
        for (float v : pcm) {
            if (std::fabs(v) > AGC_GATE) { sum += static_cast<double>(v) * v; ++active; }
        }
        if (active > 0) {
            const float rms = static_cast<float>(std::sqrt(sum / static_cast<double>(active)));
            const float want = std::clamp(AGC_TARGET_RMS / rms, AGC_MIN_GAIN, AGC_MAX_GAIN);
            level = level <= 0.0f ? want : level + (want - level) * AGC_SMOOTH;
        }
        if (level > 0.0f) for (float & v : pcm) v *= level;
        zonos3_soft_limit(pcm.data(), pcm.size());

        const auto n = static_cast<jsize>(pcm.size());
        jshortArray array = env->NewShortArray(n);
        if (array == nullptr) { stopped = true; return; }
        std::vector<jshort> out(pcm.size());
        for (size_t i = 0; i < pcm.size(); ++i) {
            out[i] = static_cast<jshort>(std::lrintf(std::clamp(pcm[i], -1.0f, 1.0f) * 32767.0f));
        }
        env->SetShortArrayRegion(array, 0, n, out.data());
        const jboolean go_on = env->CallBooleanMethod(sink, on_pcm, array, n);
        env->DeleteLocalRef(array);
        if (env->ExceptionCheck() || !go_on) stopped = true;
    }
};

// Code rows in, sound out: rows arrive once they are final, and every frame whose last
// (most delayed) codebook is in goes to the codec, a short window first so sound starts
// quickly, then doubling up to about a second, where the codec is efficient.
struct Speech {
    const zonos3_model & model;
    const zac_model &    zac;
    Output &             out;
    int                  ncb;
    int                  tail_silence;  // frames kept after a run-on cut (TAIL_SILENCE by default)
    std::vector<int32_t> rows;  // [n, ncb]; row r holds codebook c of frame r - c
    zac_stream           stream;
    std::vector<float>   pcm;
    int                  eos = -1;  // first frame past the speech, once any codebook says stop
    int                  window = FIRST_WINDOW;
    bool                 failed = false;

    void add(const int32_t * row) {
        const int r = static_cast<int>(rows.size()) / ncb;
        rows.insert(rows.end(), row, row + ncb);
        for (int c = 0; c < ncb; ++c)
            if (row[c] == static_cast<int32_t>(model.hp.eoa_id)) eos = eos < 0 ? r - c : std::min(eos, r - c);
    }

    // Decodes the complete frames below `limit` (-1: no limit) once a window's worth is in.
    void decode(int limit) {
        const int height = static_cast<int>(rows.size()) / ncb;
        int complete = height - (ncb - 1);
        if (eos >= 0) complete = std::min(complete, eos);
        if (limit >= 0) complete = std::min(complete, limit);
        if (failed || complete - stream.n_done < window) return;
        pcm.clear();
        if (!zac_stream_decode(zac, stream, rows.data(), height, complete, pcm)) {
            failed = true;
            return;
        }
        out.emit(pcm);
        window = std::min(window * 2, MAX_WINDOW);
    }

    // Where the speech really ends, on the audio's own energy: the model does not always stop
    // talking when the text is read, it echoes the last word or adds a syllable of its own
    // (short phrases: "英国人？" says 2 more). The runtime's codes-only silence classifier
    // (short_text.json) is trained for another codec than this MR-iSTFT decoder and calls real
    // pauses speech, so it cannot find the pause. Decode first, then: from where the reading
    // reached the end of the text (`done_row`, a stream row; -1 when unknown), the first pause
    // of two silent frames (0.13 s) followed by speech is a run-on: cut at the pause, keep the
    // run-on out. A take that goes quiet to the end is left as it was.
    void trim(std::vector<float> & audio, int f0, int limit, int done_row) const {
        if (done_row < 0 || limit <= done_row || audio.empty()) return;
        const int spf = zac_samples_per_frame(zac);
        const int n = static_cast<int>(audio.size()) / spf;
        if (n <= 0) return;
        std::vector<float> rms(n);
        float peak = 0;
        for (int i = 0; i < n; ++i) {
            double s = 0;
            const float * p = audio.data() + static_cast<size_t>(i) * spf;
            for (int j = 0; j < spf; ++j) s += static_cast<double>(p[j]) * p[j];
            rms[i] = static_cast<float>(std::sqrt(s / spf)) * out.gain;
            peak = std::max(peak, rms[i]);
        }
        const float thr = std::max(peak * 0.08f, 0.01f);
        const auto silent = [&](int f) { return f >= f0 && f < f0 + n && rms[f - f0] < thr; };
        int quiet = -1;
        for (int f = std::max(f0, done_row); f < limit - 1; ++f) {
            if (silent(f) && silent(f + 1)) { quiet = f; break; }
        }
        if (quiet < 0) return;
        int spoken = -1;
        for (int f = quiet + 2; f < limit; ++f) {
            if (!silent(f)) { spoken = f; break; }
        }
        if (spoken < 0) return;  // silence to the end: the take went quiet by itself
        // Keep the pause the model left before the run-on, but no longer than a sentence
        // pause, and never the run-on itself.
        const int cut = std::min(std::min(quiet + tail_silence, spoken), limit);
        if (cut < limit) audio.resize(static_cast<size_t>(cut - f0) * spf);
    }

    // The rest of the speech up to frame `end` (-1: wherever the rows stop), then the
    // codec's held-back tail. `end` is where LACI (or the model's own stop) says the passage
    // ends; it is only ever an upper bound, since the text being read is the true end.
    bool finish(int end, int done_row) {
        const int height = static_cast<int>(rows.size()) / ncb;
        if (end < 0) end = eos >= 0 ? eos : height;
        else if (eos >= 0) end = std::min(end, eos);  // the model's stop, whoever asked for more
        const int limit = std::min(end, height - ncb + 1);
        const int f0 = static_cast<int>(stream.n_done);
        pcm.clear();
        if (failed || (limit > f0 && !zac_stream_decode(zac, stream, rows.data(), height, limit, pcm)) ||
            !zac_stream_flush(zac, stream, pcm)) {
            return false;
        }
        trim(pcm, f0, limit, done_row);
        out.emit(pcm);
        return true;
    }
};

// One passage through one decode slot, as the server's scheduler runs a request with a
// batch of one: sample a row, show LACI the reading position, step. On a failure, LACI
// hands back where to resume; the slot is re-filled with the prompt plus the rows kept,
// and a fresh sampler (the retry's seed, the kept rows as its repetition history) goes on.
struct Take {
    Engine &                          engine;
    const zonos3_model &              model;
    const zonos3_prompt &             prompt;
    zonos3_sampling                   sampling;
    // The engine's context, not this take's (P4): it outlives every passage, and
    // zonos3_batch_slot_prefill wipes the slot's own cache state.
    zonos3_batch_ctx &                bc;
    zonos3_slot                       slot;
    // Speaker CFG: a twin slot runs beside the conditional one on the prompt without its
    // speaker rows; logits are mixed uncond + scale * (cond - uncond) before sampling, as
    // zonos3_generate does. The server refuses LACI together with CFG, and so do we.
    zonos3_prompt                     twin_prompt;
    zonos3_slot                       twin_slot;
    bool                              cfg = false;
    float                             cfg_scale = 1.0f;
    std::vector<float>                twin_logits;
    std::vector<float>                guided;
    std::unique_ptr<zonos3_sampler>   sampler;
    std::unique_ptr<zonos3_laci::LaciSession> laci;  // null: unguarded
    zonos3_laci::ProbeControl         probe;
    std::vector<float>                logits;
    int                               max_frames = 0;
    bool                              readout_ready = false;

    Take(Engine & e, const zonos3_prompt & p, const zonos3_sampling & sp)
        : engine(e), model(e.model), prompt(p), sampling(sp), bc(e.bc) {}

    void new_sampler(uint32_t seed) {
        zonos3_sampling sp = sampling;
        sp.seed = seed;
        sampler = std::make_unique<zonos3_sampler>(sp, model.hp);
    }

    void set_windows(const std::optional<zonos3_laci::Windows> & mask) {
        slot.probe.windows.clear();
        if (mask) for (const auto & w : *mask) slot.probe.windows.push_back({w.head.layer, w.head.head, w.lo, w.hi});
    }

    bool start(const zonos3_laci::LaciHeads * heads, int frames, float scale) {
        const int ncb = static_cast<int>(model.hp.n_codebooks), W = ncb + 1;
        const int n0 = prompt.n_rows, P = prompt.prefill_frames;
        const bool want_cfg = std::isfinite(scale) && scale > 0.0f && scale != 1.0f;
        if (want_cfg && !zonos3_build_cfg_twin(model, prompt, twin_prompt)) {
            LOGW("cfg twin: could not build the unconditional prompt");
            return false;
        }
        int text_start = -1, text_len = 0;
        if (heads && zonos3_locate_text_span(model, prompt.ids.data(), n0, text_start, text_len)) {
            for (const auto & h : heads->heads) slot.probe.heads.push_back({h.layer, h.head});
            slot.probe.text_start = text_start;
            slot.probe.text_len = text_len;
            probe.text_len = text_len;
            zonos3_laci::SessionParams p;
            p.heads = *heads;
            for (int r = n0 - P; r < n0; ++r)
                p.prefill_rows.emplace_back(prompt.ids.begin() + static_cast<size_t>(r) * W,
                                            prompt.ids.begin() + static_cast<size_t>(r + 1) * W);
            p.seed = static_cast<int64_t>(sampling.seed);
            p.max_tokens = frames;
            p.n_codebooks = ncb;
            laci = std::make_unique<zonos3_laci::LaciSession>(std::move(p));
        }
        // Room for the prompt and every frame a take may make: a rollback re-fills the
        // prompt plus the kept rows and has only the rest of the budget left.
        if (!ensure_batch(engine, n0 + frames, want_cfg ? 2 : 1, text_len)) return false;
        slot.index = 0;
        slot.active = true;
        slot.n_past = n0;
        slot.prefill = P;
        if (laci) set_windows(laci->probe_mask());
        max_frames = frames;
        new_sampler(sampling.seed);
        logits.assign(static_cast<size_t>(model.hp.audio_vocab) * ncb, 0.0f);
        const std::vector<float> ids(prompt.ids.begin(), prompt.ids.end());
        if (want_cfg) {
            cfg = true;
            cfg_scale = scale;
            twin_slot = zonos3_slot{};
            twin_slot.index = 1;
            twin_slot.active = true;
            twin_slot.n_past = twin_prompt.n_rows;
            twin_slot.prefill = twin_prompt.prefill_frames;
            twin_logits.assign(logits.size(), 0.0f);
            guided.assign(logits.size(), 0.0f);
            const std::vector<float> twin_ids(twin_prompt.ids.begin(), twin_prompt.ids.end());
            return zonos3_batch_pair_prefill(bc, 0, ids.data(), n0, prompt.cond, logits.data(),
                                             1, twin_ids.data(), twin_prompt.n_rows, twin_prompt.cond,
                                             twin_logits.data());
        }
        return zonos3_batch_slot_prefill(bc, 0, ids.data(), n0, prompt.cond, logits.data());
    }

    // scheduler.cpp laci_resume.
    bool resume(const zonos3_laci::Continuation & c) {
        const int ncb = static_cast<int>(model.hp.n_codebooks), W = ncb + 1;
        const int base = prompt.n_rows - prompt.prefill_frames;
        const auto & stream = laci->stream();
        std::vector<float> ids(static_cast<size_t>(base + c.n_rows) * W);
        std::copy_n(prompt.ids.begin(), static_cast<size_t>(base) * W, ids.begin());
        for (int r = 0; r < c.n_rows; ++r)
            for (int k = 0; k < W; ++k) ids[static_cast<size_t>(base + r) * W + k] = static_cast<float>(stream[r][k]);
        zonos3_conditioning cond = prompt.cond;
        if (c.condition_values) cond.buckets.assign(c.condition_values->begin(), c.condition_values->end());
        slot.done = false;
        slot.step = 0;
        slot.eos_frame = -1;
        slot.countdown = -1;
        slot.n_past = base + c.n_rows;
        slot.prefill = c.n_rows;
        slot.next_ids.clear();
        set_windows(laci->probe_mask());
        probe.mask.reset();
        probe.stop = false;
        readout_ready = false;
        max_frames = c.max_tokens;
        new_sampler(static_cast<uint32_t>(static_cast<uint64_t>(c.seed.value_or(sampling.seed)) & 0xFFFFFFFFu));
        for (int r = prompt.prefill_frames; r < c.n_rows; ++r)
            sampler->accept(std::vector<int>(stream[r].begin(), stream[r].begin() + ncb));
        sampler->generated = 0;
        return zonos3_batch_slot_prefill(bc, 0, ids.data(), slot.n_past, cond, logits.data());
    }
};

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_app_rogertts_speech_NativeTts_init(JNIEnv * env, jobject, jstring backbone, jstring codec, jint threads, jboolean npu) {
    auto * engine = new Engine();
    const std::string backbone_path = utf8(env, backbone);
    const std::string codec_path = utf8(env, codec);
    if (!zonos3_model_load(engine->model, backbone_path.c_str(), /*use_gpu=*/false)) {
        LOGW("load failed: %s", backbone_path.c_str());
        destroy(engine);
        return 0;
    }
    engine->zac_loaded = load_codec(*engine, codec_path, npu);
    if (!engine->zac_loaded) {
        LOGW("codec load failed: %s", codec_path.c_str());
        destroy(engine);
        return 0;
    }
    // Without it numbers are read as the model guesses; speech still works.
    engine->textnorm = zyphra_textnorm_new(nullptr, 0);
    if (engine->textnorm == nullptr) LOGW("text normalizer unavailable");
    engine->heads_zh = parse_heads(laci_heads_zh_json, laci_heads_zh_json_len, "zh");
    engine->heads_en = parse_heads(laci_heads_en_json, laci_heads_en_json_len, "en");
    engine->threads = threads;
    // Start the resident pool now (P3), so the first passage does not also pay for it. The
    // count is clamped to what Android currently lets us use, and fit_threads keeps it right.
    ensure_threadpool(*engine, usable_threads(*engine));
    LOGI("zonos3 ready, %d threads, codec on %s", threads, ggml_backend_name(engine->zac.backend));
    return reinterpret_cast<jlong>(engine);
}

extern "C" JNIEXPORT jint JNICALL
Java_app_rogertts_speech_NativeTts_synthesize(
    JNIEnv * env, jobject, jlong handle, jstring text, jstring voice, jstring codes, jstring language, jlong seed,
    jint max_frames, jint lead_frames, jfloat cfg_scale, jfloat temperature, jint top_k, jfloat top_p,
    jfloat min_p, jfloat rep_penalty, jint rep_window, jint rep_codebooks, jboolean greedy, jint tail_frames,
    jfloat loudness_lufs, jfloat fmax_hz, jobject sink) {
    auto * engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr) return STATUS_FAILED;
    engine->cancelled.store(false);
    engine->last_backbone_ms = 0;
    engine->last_codec_ms = 0;
    const auto clock_ms = [] {
        return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now().time_since_epoch()).count();
    };
    const zonos3_model & model = engine->model;
    const zac_model & zac = engine->zac;
    // Each of these was converted from a Java string more than once per passage (P10).
    const std::string language_code = utf8(env, language);
    const std::string text_in = utf8(env, text);

    const std::string voice_path = utf8(env, voice);
    const std::string codes_path = utf8(env, codes);
    zonos3_prompt_options options;
    // A voice in reference mode speaks from its clip's codes; everything else from the
    // 192-value speaker embedding. A codes file that does not load falls back to the row.
    if (!codes_path.empty()) {
        const std::vector<int32_t> * ref = codes_for(*engine, codes_path);
        if (ref != nullptr && !ref->empty()) {
            options.reference_codes = ref->data();
            options.reference_frames = static_cast<int>(ref->size() / model.hp.n_codebooks);
        }
    }
    if (options.reference_codes == nullptr) {
        const std::vector<float> * speaker = speaker_for(*engine, voice_path, model.hp.speaker_dim);
        if (speaker == nullptr) return STATUS_FAILED;
        options.speaker_embedding = speaker->data();
    }
    const bool cfg = std::isfinite(cfg_scale) && cfg_scale > 0.0f && cfg_scale != 1.0f;
    // Non-finite (or absurd) values from an old/garbled caller fall back to the defaults, so
    // an untuned call produces exactly the rows and sampling of the previous release.
    const double loudness = std::isfinite(loudness_lufs) ? static_cast<double>(loudness_lufs) : LOUDNESS_LUFS;
    const double fmax = std::isfinite(fmax_hz) && fmax_hz > 0.0f ? static_cast<double>(fmax_hz) : FMAX_HZ;
    // Bucketed per open model and per (loudness, fmax) pair: a voice may override either, and
    // the rows only change when the pair does, so the common case stays one check per clause.
    if (!engine->cond_ready || engine->cond_loudness != loudness || engine->cond_fmax != fmax) {
        engine->cond_buckets = condition_buckets(model, loudness, fmax);
        engine->cond_loudness = loudness;
        engine->cond_fmax = fmax;
        engine->cond_ready = true;
    }
    options.condition_buckets = engine->cond_buckets;
    // A lead is the model's own silence prefill, longer or shorter (at most the runtime's
    // limit) and kept in the sound; none is the default prefill, decoded only as context.
    const bool lead = lead_frames > 0;
    if (lead) options.silence_prefill_frames = std::min<int>(lead_frames, zonos3_generation().silence_prefill_max_frames);
    zonos3_prompt prompt;
    std::string err;
    if (!zonos3_build_prompt(model, spoken(*engine, text_in, language_code), options, prompt, &err)) {
        LOGW("prompt: %s", err.c_str());
        return STATUS_FAILED;
    }
    // The prompt and every generated frame must fit the trained context.
    const int frames = std::min<int>(std::max(max_frames, 1), static_cast<int>(model.hp.n_ctx_train) - prompt.n_rows);
    if (frames <= 0) return STATUS_FAILED;

    zonos3_sampling sampling;
    // Same seed, same audio: a cancelled load is retried from the byte it stopped at. A
    // retry's seed is derived from it, so a retried take comes out the same too.
    sampling.seed = static_cast<uint32_t>(static_cast<uint64_t>(seed) & 0xffffffffull);
    // Per-voice sampler overrides (tune page). With the model defaults passed in — what an
    // untuned voice sends — every field ends up equal to the struct's own default.
    if (std::isfinite(temperature) && temperature > 0.0f) sampling.temperature = temperature;
    if (top_k >= 0) sampling.top_k = top_k;
    if (std::isfinite(top_p)) sampling.top_p = std::clamp(top_p, 0.0f, 1.0f);
    if (std::isfinite(min_p)) sampling.min_p = std::clamp(min_p, 0.0f, 1.0f);
    if (std::isfinite(rep_penalty) && rep_penalty > 0.0f) sampling.rep_penalty = rep_penalty;
    if (rep_window >= 0) sampling.rep_window = rep_window;
    if (rep_codebooks >= 0) sampling.rep_codebooks = std::min(rep_codebooks, static_cast<int>(model.hp.n_codebooks));
    sampling.greedy = greedy != JNI_FALSE;

    const int ncb = static_cast<int>(model.hp.n_codebooks);
    const int prefill = prompt.prefill_frames;
    jclass cls = env->GetObjectClass(sink);
    Output out{env, sink, env->GetMethodID(cls, "onPcm", "([SI)Z"),
               lead ? 0 : static_cast<int64_t>(prefill) * zac_samples_per_frame(zac), zac_output_gain(zac, -1.0)};
    env->DeleteLocalRef(cls);

    // The pause kept after a run-on cut (Speech::trim): a voice's tune page may set its own,
    // negative/unset falls back to the previous constant.
    const int tail_silence = tail_frames >= 0 ? std::min(tail_frames, 30) : TAIL_SILENCE;
    Speech speech{model, zac, out, ncb, tail_silence};
    // The stream starts with the silence-prefill rows.
    const std::vector<int32_t> silence = zonos3_prefill_codes(model, prompt);
    for (int r = 0; r < prefill; ++r) speech.add(silence.data() + static_cast<size_t>(r) * ncb);

    const auto started = std::chrono::steady_clock::now();
    fit_threads(*engine);
    Take take(*engine, prompt, sampling);
    {
        const double t0 = clock_ms();
        // LACI is refused with speaker CFG (the server does the same), so the twin runs unguarded.
        const bool started_ok = take.start(cfg ? nullptr : engine->heads(language_code), frames, cfg_scale);
        engine->last_backbone_ms += clock_ms() - t0;
        if (!started_ok) {
            LOGW("prefill failed");
            return STATUS_FAILED;
        }
    }
    zonos3_laci::LaciSession * laci = take.laci.get();
    // Rows LACI has made final go to the codec; with LACI off, every row is final.
    const auto add_final = [&](zonos3_laci::RowRange range) {
        for (int r = range.begin; r < range.end; ++r) speech.add(laci->stream()[r].data());
    };
    const auto stop_row = [&]() -> int {
        const auto * detector = laci ? laci->detector() : nullptr;
        const auto row = detector ? detector->stop_row() : std::nullopt;
        return row ? *row : -1;
    };
    // The row at which LACI read the last text token: past it the model may still be finishing
    // the last word, and may also say something that was never in the text (Speech::tail). The
    // row is an estimate (with few bins the last bin's share alone can call the text read early),
    // so it only opens the search: what decides the cut is the pause and the speech after it.
    // First stream row at which the raw readout reached the end of the text. The detector's
    // done_row commits late (its bins only count a token once the share is settled), and by
    // then the pause right after the text can already be behind it - "马萨诸塞？" is read out
    // by row 17, done_row says 26, and the pause sits at 21-24. The raw position is the
    // earlier and truer opening point for Speech::trim; the detector's row stays as fallback.
    int readout_done_row = -1;
    const auto reading_done = [&]() -> int {
        const auto * detector = laci ? laci->detector() : nullptr;
        int row = -1;
        if (detector != nullptr && !detector->counts().empty()) {
            const auto done = detector->done_row();
            if (done) row = *done;
        }
        if (readout_done_row >= 0 && (row < 0 || readout_done_row < row)) return readout_done_row;
        return row;
    };
    // How far the stream may be decoded while the take is still running: never past the text
    // being read, since that is where the sound may have to be cut. Until the reading position
    // is known that is LACI's own stop row (a second after the text).
    const auto stream_limit = [&]() -> int {
        const int stop = stop_row(), done = reading_done();
        if (done < 0) return stop;
        return stop < 0 ? done : std::min(stop, done);
    };

    std::vector<int32_t> sampled;
    int retries = 0;
    for (;;) {
        if (engine->cancelled.load(std::memory_order_relaxed) || out.stopped) return STATUS_CANCELLED;
        fit_threads(*engine);
        zonos3_slot & slot = take.slot;
        if (laci && take.readout_ready) {
            take.readout_ready = false;
            try {
                laci->on_step(take.probe, slot.step, slot.readout.argmax, static_cast<double>(slot.readout.centroid));
            } catch (const std::exception & e) {
                LOGW("LACI: %s", e.what());
                return STATUS_FAILED;
            }
            const auto * detector = laci->detector();
            if (readout_done_row < 0 && detector != nullptr && detector->text_len > 0 &&
                slot.readout.argmax >= detector->text_len - 1) {
                readout_done_row = std::max(0, static_cast<int>(laci->stream().size()) - 1);
            }
            take.set_windows(take.probe.mask);
        }
        sampled.clear();
        const float * sample_logits = take.logits.data();
        if (take.cfg) {
            zonos3_cfg_mix(take.logits.data(), take.twin_logits.data(), take.cfg_scale, take.logits.size(),
                           take.guided.data());
            sample_logits = take.guided.data();
        }
        if (laci) take.sampler->stop_bias = static_cast<float>(laci->stop_boost());
        zonos3_slot_sample(model, slot, *take.sampler, sample_logits, sampled, take.max_frames, {});
        if (laci) {
            std::optional<int> eos;  // in the attempt's own generated rows
            if (slot.eos_frame >= 0) eos = std::max(0, slot.eos_frame - laci->attempt_start());
            laci->append(slot.next_ids, eos);
            if (take.probe.stop) slot.done = true;
            if (!slot.done) add_final(laci->drain());
        } else {
            speech.add(sampled.data());
        }
        {
            const double t0 = clock_ms();
            speech.decode(stream_limit());
            const double dt = clock_ms() - t0;
            engine->last_codec_ms += dt;
            if (!ggml_backend_is_cpu(engine->zac.backend)) {
                engine->npu_busy_ns.fetch_add(static_cast<int64_t>(dt * 1e6));
            }
        }
        if (speech.failed) break;

        if (slot.done) {
            if (!laci) break;
            std::optional<zonos3_laci::Continuation> again;
            try {
                again = laci->finish_attempt();
            } catch (const std::exception & e) {
                LOGW("LACI: %s", e.what());
                return STATUS_FAILED;
            }
            if (!again) {
                add_final(laci->drain(/*final=*/true));
                break;
            }
            const auto & f = laci->failures().back();
            LOGW("LACI: %s at row %d, again from row %d", f.kind.c_str(), f.detect_row, f.rollback_row);
            ++retries;
            {
                const double t0 = clock_ms();
                const bool resumed = take.resume(*again);
                engine->last_backbone_ms += clock_ms() - t0;
                if (!resumed) {
                    LOGW("LACI: re-prefill failed");
                    return STATUS_FAILED;
                }
            }
            add_final(laci->drain());
            readout_done_row = -1;  // the rows were rolled back: old row numbers no longer apply
            continue;  // the re-filled slot samples from its prefill logits first
        }
        {
            const double t0 = clock_ms();
            bool stepped;
            if (take.cfg) {
                // Both branches receive the frame slot 0 sampled (zonos3_generate's rule).
                take.twin_slot.next_ids = slot.next_ids;
                take.twin_slot.done = slot.done;
                stepped = zonos3_batch_step(take.bc, {&slot, &take.twin_slot});
            } else {
                stepped = zonos3_batch_step(take.bc, {&slot});
            }
            engine->last_backbone_ms += clock_ms() - t0;
            if (!stepped) {
                LOGW("decode step failed");
                return STATUS_FAILED;
            }
        }
        std::copy_n(zonos3_batch_slot_logits(take.bc, 0), take.logits.size(), take.logits.begin());
        if (take.cfg) {
            std::copy_n(zonos3_batch_slot_logits(take.bc, 1), take.twin_logits.size(), take.twin_logits.begin());
        }
        take.readout_ready = slot.probe.enabled();
    }
    if (engine->cancelled.load() || (out.stopped && !env->ExceptionCheck())) return STATUS_CANCELLED;
    if (speech.failed || env->ExceptionCheck()) {
        LOGW("synthesis failed (codec)");
        return STATUS_FAILED;
    }

    // Where the speech ends: LACI's end (the text read and a second more, or the model's
    // own stop), else the model's stop.
    int end = -1;
    if (laci) {
        const auto & e = laci->end();
        if (e && e->second) end = *e->second;
        const double took = std::chrono::duration<double>(std::chrono::steady_clock::now() - started).count();
        LOGW("LACI: %s after %d retries, %.1f s of speech in %.1f s", e ? e->first.c_str() : "?", retries,
             (end >= 0 ? end : static_cast<int>(speech.rows.size()) / ncb) / ZONOS3_FRAME_RATE, took);
    } else if (take.slot.eos_frame >= 0) {
        end = take.slot.eos_frame;
    }
    {
        const double t0 = clock_ms();
        const bool finished = speech.finish(end, reading_done());
        const double dt = clock_ms() - t0;
        engine->last_codec_ms += dt;
        if (!ggml_backend_is_cpu(engine->zac.backend)) {
            engine->npu_busy_ns.fetch_add(static_cast<int64_t>(dt * 1e6));
        }
        if (!finished) {
            LOGW("codec failed at the end");
            return STATUS_FAILED;
        }
    }
    if (env->ExceptionCheck()) return STATUS_FAILED;
    return out.stopped ? STATUS_CANCELLED : STATUS_OK;
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_app_rogertts_speech_NativeTts_lastStats(JNIEnv * env, jobject, jlong handle) {
    auto * engine = reinterpret_cast<Engine *>(handle);
    // Backbone milliseconds, codec milliseconds and 1/0 for "the codec ran on the NPU": one
    // call per passage instead of three (P7).
    double values[3] = {0, 0, 0};
    if (engine != nullptr) {
        values[0] = engine->last_backbone_ms;
        values[1] = engine->last_codec_ms;
        values[2] = ggml_backend_is_cpu(engine->zac.backend) ? 0.0 : 1.0;
    }
    jdoubleArray out = env->NewDoubleArray(3);
    if (out != nullptr) env->SetDoubleArrayRegion(out, 0, 3, values);
    return out;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_app_rogertts_speech_NativeTts_takeNativeLog(JNIEnv * env, jobject) {
    std::vector<std::string> lines;
    {
        std::lock_guard<std::mutex> lock(g_log_mutex);
        lines.assign(g_log_lines.begin(), g_log_lines.end());
        g_log_lines.clear();
    }
    jclass str_cls = env->FindClass("java/lang/String");
    jobjectArray out = env->NewObjectArray(static_cast<jsize>(lines.size()), str_cls, nullptr);
    for (size_t i = 0; i < lines.size(); ++i) {
        jstring j = env->NewStringUTF(lines[i].c_str());
        env->SetObjectArrayElement(out, static_cast<jsize>(i), j);
        env->DeleteLocalRef(j);
    }
    return out;
}

extern "C" JNIEXPORT jint JNICALL
Java_app_rogertts_speech_NativeTts_npuGeneration(JNIEnv *, jobject) {
    return npu_generation();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_app_rogertts_speech_NativeTts_onNpu(JNIEnv *, jobject, jlong handle) {
    return !ggml_backend_is_cpu(reinterpret_cast<Engine *>(handle)->zac.backend);
}

extern "C" JNIEXPORT jdouble JNICALL
Java_app_rogertts_speech_NativeTts_npuBusyMs(JNIEnv *, jobject, jlong handle) {
    auto * engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr) return 0.0;
    return static_cast<double>(engine->npu_busy_ns.load()) / 1e6;
}

extern "C" JNIEXPORT void JNICALL
Java_app_rogertts_speech_NativeTts_cancel(JNIEnv *, jobject, jlong handle) {
    auto * engine = reinterpret_cast<Engine *>(handle);
    if (engine) engine->cancelled.store(true);
}

extern "C" JNIEXPORT void JNICALL
Java_app_rogertts_speech_NativeTts_free(JNIEnv *, jobject, jlong handle) {
    auto * engine = reinterpret_cast<Engine *>(handle);
    if (engine) destroy(engine);
}
