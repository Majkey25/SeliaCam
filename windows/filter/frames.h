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

inline void black(BYTE* dest, Mode out) {
    std::fill_n(reinterpret_cast<WORD*>(dest), out.width * out.height, WORD(0x8010));
}

// Packed YUY2 is understood by both Chromium's DirectShow path and FFmpeg.
// Most cameras can skip scaling and just interleave the two planes with SSE2.
inline void pack(const BYTE* src, BYTE* dst, Mode out) {
    const BYTE* uv = src + out.width * out.height;
    for (int row = 0; row < out.height; ++row) {
        for (int x = 0; x < out.width; x += 16) {
            __m128i y = _mm_loadu_si128(reinterpret_cast<const __m128i*>(src + x));
            __m128i c = _mm_loadu_si128(reinterpret_cast<const __m128i*>(uv + x));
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

inline BYTE sample(const BYTE* a, const BYTE* b, Tap x, int y) {
    int top = (256 - x.weight) * a[x.a] + x.weight * a[x.b];
    int bottom = (256 - x.weight) * b[x.a] + x.weight * b[x.b];
    return BYTE(((256 - y) * top + y * bottom + 32768) >> 16);
}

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

    template<int Step, int Horizontal>
    BYTE pixel(int x, int i) const {
        int total = 0;
        if constexpr (Horizontal == 2) {
            // The two output pixels cover [0, 1.5) and [1.5, 3).
            int left = (i & 1) ? 1 : 2;
            total = left * sum(x) + (3 - left) * sum(x + Step);
        } else {
            total = sum(x) + sum(x + Step);
            if constexpr (N == 3) total += sum(x + 2 * Step);
        }
        return BYTE((total + N * N / 2) / (N * N));
    }
};

template<int N, int D>
inline void reduce(const BYTE* src, int w, int h, BYTE* dst, Mode out) {
    for (int y = 0; y < out.height; ++y) {
        AreaRow<N, D> luma(src, w, y);
        AreaRow<N, 2 * D> chroma(src + w * h, w, y);
        for (int x = 0; x < out.width; x += 2) {
            int u = x / 2 * N / D * 2;
            dst[2*x] = luma.template pixel<1,D>(x * N / D, x);
            dst[2*x+1] = chroma.template pixel<2,D>(u, x / 2);
            dst[2*x+2] = luma.template pixel<1,D>((x + 1) * N / D, x + 1);
            dst[2*x+3] = chroma.template pixel<2,D>(u + 1, x / 2);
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
    Tap columns[1920];
    Tap chroma[960];
    for (int x = 0; x < width; ++x) columns[x] = tap(x, w, width);
    for (int x = 0; x < width / 2; ++x) {
        auto u = tap(x, w / 2, width / 2);
        chroma[x] = {2 * u.a, 2 * u.b, u.weight};
    }
    for (int row = 0; row < height; ++row) {
        auto y = tap(row, h, height);
        auto a = src + y.a * w;
        auto b = src + y.b * w;
        auto v = h == height ? Tap{row/2, row/2, 0} : tap(row, h / 2, height);
        auto uv = src + w * (h + v.a);
        auto next = src + w * (h + v.b);
        for (int x = 0; x < width; x += 2) {
            auto u = chroma[x/2];
            dst[x*2] = sample(a, b, columns[x], y.weight);
            dst[x*2+1] = sample(uv, next, u, v.weight);
            dst[x*2+2] = sample(a, b, columns[x+1], y.weight);
            dst[x*2+3] = sample(uv + 1, next + 1, u, v.weight);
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
        // A busy writer can block either lock. Reuse at most a few frames, and
        // never reuse a snapshot after observing Stop or an invalid publication.
        if (!fresh && lastFrame && GetTickCount64() - lastFrame < 100) fresh = true;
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
    bool playing = false;
public:
    bool copy(const SharedAudio& ring, ULONGLONG now, BYTE* dst) {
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
        }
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
    void read(BYTE* dest) {
        if (!source.locked([&](SharedAudio& audio, ULONGLONG now) {
            return cursor.copy(audio, now, dest);
        })) ZeroMemory(dest, blockBytes);
    }
};
} // namespace selia
