#pragma once
#include "../shared.h"
#include "../audio.h"
#include <algorithm>
#include <chrono>
#include <emmintrin.h>
#include <memory>

namespace selia {

struct Mode {
    int width, height;
    int bytes() const { return width * height * 2; }
};

inline bool validSize(DWORD w, DWORD h) {
    return w >= 2 && h >= 2 && w <= 1920 && h <= 1920 && !((w | h) & 1)
        && w * h <= 1920 * 1080;
}

inline bool freshAt(ULONGLONG now, ULONGLONG frame) {
    return frame && now - frame < 1500;
}

// Use the latest video after a missed slot. Audio can catch up a short scheduling
// delay from its ring, but must resync before the ring's backlog limit.
inline LONGLONG sampleTime(LONGLONG due, LONGLONG wake, LONGLONG period, bool catchUp) {
    return wake - due >= (catchUp ? 3 * period : period) ? wake : due;
}

inline LONGLONG nextTime(LONGLONG slot, LONGLONG now, LONGLONG period, bool audio) {
    return audio ? slot + period : std::max(slot + period, now);
}

inline void black(BYTE* dest, Mode out) {
    std::fill_n(reinterpret_cast<WORD*>(dest), out.width * out.height, WORD(0x8010));
}

// Packed YUY2 is understood by both Chromium's DirectShow path and FFmpeg.
// NV12 chroma sits between two luma rows. Reconstruct the chroma at each
// YUY2 row center with 3/4 of this sample and 1/4 of its nearest neighbor.
inline void pack(const BYTE* src, BYTE* dst, Mode out) {
    const BYTE* uv = src + out.width * out.height;
    for (int row = 0; row < out.height; ++row) {
        const BYTE* neighbor = (row == 0 || row == out.height - 1) ? uv
            : uv + ((row & 1) ? out.width : -out.width);
        for (int x = 0; x < out.width; x += 16) {
            __m128i y = _mm_loadu_si128(reinterpret_cast<const __m128i*>(src + x));
            __m128i c = _mm_loadu_si128(reinterpret_cast<const __m128i*>(uv + x));
            __m128i n = _mm_loadu_si128(reinterpret_cast<const __m128i*>(neighbor + x));
            // avg rounds up. Round the midpoint down to avoid a double rounding bias.
            __m128i odd = _mm_and_si128(_mm_xor_si128(c, n), _mm_set1_epi8(1));
            c = _mm_avg_epu8(c, _mm_sub_epi8(_mm_avg_epu8(c, n), odd));
            _mm_storeu_si128(reinterpret_cast<__m128i*>(dst + 2*x), _mm_unpacklo_epi8(y, c));
            _mm_storeu_si128(reinterpret_cast<__m128i*>(dst + 2*x + 16), _mm_unpackhi_epi8(y, c));
        }
        dst += 2 * out.width;
        src += out.width;
        if (row & 1) uv += out.width;
    }
}

// Q8 sample coordinates at pixel centers, clamped to the image boundary.
struct Tap { int a, b, weight; };
inline Tap tap(int x, int input, int output) {
    int p = std::max(0, (2*x + 1) * input * 128 / output - 128);
    return {p >> 8, std::min(input - 1, (p >> 8) + 1), p & 255};
}

// Adjacent output rows often share source rows. Cache the two horizontal
// interpolations per plane in Q8, so the vertical blend rounds only once.
template<int Step>
class ScaledRows {
    const BYTE* source;
    int stride, width;
    Tap columns[1920 / Step];
    int cached[2]{-1, -1};
    WORD rows[2][1920];
public:
    ScaledRows(const BYTE* src, int w, int target) : source(src), stride(w), width(target) {
        for (int i = 0; i < width / Step; ++i)
            columns[i] = tap(i, w / Step, width / Step);
    }

    const WORD* get(int row) {
        int slot = row & 1;
        WORD* out = rows[slot];
        if (cached[slot] == row) return out;
        const BYTE* line = source + row * stride;
        for (int i = 0; i < width / Step; ++i) {
            auto t = columns[i];
            for (int j = 0; j < Step; ++j) {
                int a = line[t.a * Step + j], b = line[t.b * Step + j];
                out[i * Step + j] = WORD(256 * a + t.weight * (b - a));
            }
        }
        cached[slot] = row;
        return out;
    }
};

struct Blend {
    const WORD *a, *b;
    int weight;

    BYTE one(int x) const {
        return BYTE(((256 - weight) * a[x] + weight * b[x] + 32768) >> 16);
    }

    __m128i eight(int x) const {
        // madd operates on signed words. Center both rows, then undo the
        // offset in the 32-bit accumulator together with the rounding term.
        auto sign = _mm_set1_epi16(-32768);
        auto top = _mm_xor_si128(_mm_loadu_si128(reinterpret_cast<const __m128i*>(a + x)), sign);
        auto bottom = _mm_xor_si128(_mm_loadu_si128(reinterpret_cast<const __m128i*>(b + x)), sign);
        auto weights = _mm_set1_epi32((weight << 16) | (256 - weight));
        auto mix = [&](const __m128i pairs) {
            auto sum = _mm_madd_epi16(pairs, weights);
            return _mm_srli_epi32(_mm_add_epi32(sum, _mm_set1_epi32(32768 * 257)), 16);
        };
        return _mm_packs_epi32(mix(_mm_unpacklo_epi16(top, bottom)), mix(_mm_unpackhi_epi16(top, bottom)));
    }
};

// Exact area averages for the three reductions between 1080p, 720p and 360p.
// Integrate in units of 1/D of an input pixel, rounding only after both axes.
// Chroma has half as many input rows as luma but YUY2 needs it on every row.
template<int N, int D>
struct AreaRow {
    const BYTE* a;
    const BYTE* b;
    const BYTE* c;
    int first, second;

    AreaRow(const BYTE* plane, int stride, int y) {
        a = plane + (y * N / D) * stride;
        first = std::min(N, D - y * N % D);
        second = std::min(N - first, D);
        b = second ? a + stride : a;
        c = N > first + second ? b + stride : b;
    }

    int sum(int x) const {
        if constexpr (D == 1 && N == 3) return a[x] + b[x] + c[x];
        else if constexpr (D == 1) return a[x] + b[x];
        else return first * a[x] + second * b[x];
    }

    // At 3:2 the middle input column contributes to both neighbors.
    template<int Step>
    void pair(int x, BYTE* dst) const {
        int center = sum(x + Step) + 4;
        dst[0] = BYTE((2 * sum(x) + center) / 9);
        dst[2 * Step] = BYTE((center + 2 * sum(x + 2 * Step)) / 9);
    }

    template<int Step>
    BYTE pixel(int x) const {
        int total = sum(x) + sum(x + Step);
        if constexpr (N == 3) total += sum(x + 2 * Step);
        return BYTE((total + N * N / 2) / (N * N));
    }
};

template<int N, int D>
inline void reduce(const BYTE* src, int w, int h, BYTE* dst, Mode out) {
    for (int y = 0; y < out.height; ++y) {
        AreaRow<N, D> luma(src, w, y);
        AreaRow<N, 2 * D> chroma(src + w * h, w, y);
        if constexpr (D == 2) {
            // Six input pixels produce four YUY2 pixels (two U and two V).
            for (int i = 0, x = 0; i < w; i += 6, x += 8) {
                luma.template pair<1>(i, dst + x);
                luma.template pair<1>(i + 3, dst + x + 4);
                chroma.template pair<2>(i, dst + x + 1);
                chroma.template pair<2>(i + 1, dst + x + 3);
            }
        } else {
            for (int i = 0, x = 0; i < w; i += 2 * N, x += 4) {
                dst[x] = luma.template pixel<1>(i);
                dst[x+1] = chroma.template pixel<2>(i);
                dst[x+2] = luma.template pixel<1>(i + N);
                dst[x+3] = chroma.template pixel<2>(i + 1);
            }
        }
        dst += out.width * 2;
    }
}

inline void render(const BYTE* src, int w, int h, BYTE* dst, Mode out) {
    if (w == out.width && h == out.height && !(w % 16)) {
        pack(src, dst, out);
        return;
    }
    if (w == out.width * 2 && h == out.height * 2) return reduce<2,1>(src, w, h, dst, out);
    if (w == out.width * 3 && h == out.height * 3) return reduce<3,1>(src, w, h, dst, out);
    if (w * 2 == out.width * 3 && h * 2 == out.height * 3) return reduce<3,2>(src, w, h, dst, out);
    // Fit landscape or portrait into the negotiated dimensions without distortion.
    int width = std::min(out.width, out.height * w / h) & ~1;
    int height = std::min(out.height, out.width * h / w) & ~1;
    if (width != out.width || height != out.height) black(dst, out);
    if (!width || !height) return;
    dst += (out.width - width) / 4 * 4 + (out.height - height) * out.width;
    ScaledRows<1> luma(src, w, width);
    ScaledRows<2> chroma(src + w * h, w, width);
    for (int row = 0; row < height; ++row) {
        auto y = tap(row, h, height);
        auto v = tap(row, h / 2, height);
        Blend brightness{luma.get(y.a), luma.get(y.b), y.weight};
        Blend color{chroma.get(v.a), chroma.get(v.b), v.weight};
        int x = 0;
        for (; x + 8 <= width; x += 8) {
            auto pixels = _mm_or_si128(brightness.eight(x), _mm_slli_epi16(color.eight(x), 8));
            _mm_storeu_si128(reinterpret_cast<__m128i*>(dst + 2*x), pixels);
        }
        for (; x < width; ++x) {
            dst[x*2] = brightness.one(x);
            dst[x*2+1] = color.one(x);
        }
        dst += out.width * 2;
    }
}

template<class T>
class Channel {
    HANDLE mutex;
    HANDLE mapping;
    T* shared;
public:
    Channel(LPCWSTR guard, LPCWSTR map) :
        mutex(CreateMutexW(nullptr, FALSE, guard)),
        mapping(CreateFileMappingW(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE, 0, sizeof(T), map)),
        shared(mapping ? static_cast<T*>(MapViewOfFile(mapping, FILE_MAP_WRITE, 0, 0, sizeof(T))) : nullptr) {}
    Channel(const Channel&) = delete;
    Channel& operator=(const Channel&) = delete;
    ~Channel() {
        if (shared) UnmapViewOfFile(shared);
        if (mapping) CloseHandle(mapping);
        if (mutex) CloseHandle(mutex);
    }
    template<class Callback> bool locked(Callback fn, DWORD timeout = 12) {
        DWORD result = mutex && shared ? WaitForSingleObject(mutex, timeout) : WAIT_FAILED;
        if (result != WAIT_OBJECT_0 && result != WAIT_ABANDONED) return false;
        if (result == WAIT_ABANDONED) ZeroMemory(shared, sizeof(T));
        bool ok = fn(*shared, GetTickCount64());
        ReleaseMutex(mutex);
        return ok;
    }
};

class FrameReader {
    Channel<SharedFrames> source;
    LPCWSTR eventName;
    ULONGLONG started = GetTickCount64();
    ULONGLONG check = 0, lastFrame = 0;
    DWORD lastWidth = 0, lastHeight = 0;
    HANDLE published = nullptr;
    std::unique_ptr<BYTE[]> snapshot{new (std::nothrow) BYTE[sizeof(SharedFrames::pixels)]};
public:
    FrameReader(LPCWSTR guard = kMutex, LPCWSTR map = kMap, LPCWSTR event = kPublished)
        : source(guard, map), eventName(event) {}
    ~FrameReader() { if (published) CloseHandle(published); }

    bool read(BYTE* dest, Mode mode, DWORD graceMs, HANDLE timer) {
        using namespace std::chrono;
        auto deadline = steady_clock::now() + milliseconds(graceMs);
        auto remaining = [&]() {
            auto ms = duration_cast<milliseconds>(deadline - steady_clock::now()).count();
            return ms > 0 ? DWORD(ms) : 0U;
        };
        bool launch = false, retry = false;
        auto copy = [&](SharedFrames& shared, ULONGLONG now) {
            if (started <= shared.stopped) {
                lastFrame = 0;
                return false;
            }
            shared.demand = now;
            if (now >= check) {
                check = now + 2000;
                launch = true;
            }
            DWORD w = shared.width, h = shared.height;
            if (!snapshot || !validSize(w, h) || !freshAt(now, shared.frame)) {
                lastFrame = 0;
                return false;
            }
            // A frame arriving just after the output clock would otherwise be repeated
            // and then skipped. Arm the notification under the same lock as publication.
            if (!retry && graceMs && shared.frame == lastFrame && now - lastFrame < 50
                && w == lastWidth && h == lastHeight) {
                if (!published) published = OpenEventW(SYNCHRONIZE | EVENT_MODIFY_STATE, FALSE, eventName);
                if (published && ResetEvent(published)) {
                    retry = true;
                    return false;
                }
            }
            lastFrame = shared.frame;
            lastWidth = w;
            lastHeight = h;
            memcpy(snapshot.get(), shared.pixels, w * h * 3 / 2);
            return true;
        };
        bool fresh = source.locked(copy, graceMs);
        if (retry) {
            // Share one deadline across the mutex and the publication event. The
            // prior snapshot is still fresh if the writer holds the lock at expiry.
            DWORD wait = remaining();
            LARGE_INTEGER timeout;
            timeout.QuadPart = -10'000LL * wait;
            HANDLE events[] = {published, timer};
            if (wait && timer && SetWaitableTimer(timer, &timeout, 0, nullptr, nullptr, FALSE))
                WaitForMultipleObjects(2, events, FALSE, wait);
            else
                WaitForSingleObject(published, wait);
            fresh = source.locked(copy, remaining());
        }
        // Use the same freshness limit if the writer holds the lock. Observing
        // Stop or an invalid publication above invalidates the snapshot immediately.
        if (!fresh && freshAt(GetTickCount64(), lastFrame)) fresh = true;
        if (fresh) render(snapshot.get(), lastWidth, lastHeight, dest, mode);
        else black(dest, mode);
        return launch && !fresh;
    }
};

constexpr int blockBytes = 48000 * 2 / 50; // 20 ms of 16-bit mono PCM

// Each audio client follows the writer independently. Wait for 60 ms of
// fresh audio at startup or after starvation and skip a backlog over 120 ms.
class AudioCursor {
    ULONGLONG consumed = 0, previous = 0;
    bool playing = false, continuous = false;
public:
    bool canCatchUp() const { return continuous; }

    bool copy(const SharedAudio& ring, ULONGLONG now, BYTE* dst) {
        continuous = false;
        constexpr size_t size = sizeof(ring.pcm);
        static_assert(size >= 6 * blockBytes);
        ULONGLONG end = ring.written;
        if (end < previous) { consumed = 0; playing = false; }
        previous = end;
        if (!ring.updated || now - ring.updated > 500 || (end & 1)) {
            consumed = end;
            playing = false;
            return false;
        }
        auto available = end - consumed;
        if (available < blockBytes) playing = false;
        if (!playing || available > 6 * blockBytes) {
            if (available < 3 * blockBytes) return false;
            consumed = end - 3 * blockBytes;
            playing = true;
        } else continuous = true;
        size_t start = consumed % size;
        size_t first = std::min<size_t>(size - start, blockBytes);
        memcpy(dst, ring.pcm + start, first);
        memcpy(dst + first, ring.pcm, blockBytes - first);
        consumed += blockBytes;
        return true;
    }
};

class AudioReader {
    Channel<SharedAudio> source{kAudioMutex, kAudioMap};
    AudioCursor cursor;
public:
    bool read(BYTE* dest) {
        bool copied = source.locked([&](SharedAudio& audio, ULONGLONG now) {
            return cursor.copy(audio, now, dest);
        });
        if (!copied) ZeroMemory(dest, blockBytes);
        return copied && cursor.canCatchUp();
    }
};
} // namespace selia
