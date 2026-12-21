#pragma once
#include "../shared.h"
#include "../audio.h"
#include <algorithm>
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

inline void render(const BYTE* src, int w, int h, BYTE* dst, Mode out) {
    if (w == out.width && h == out.height && !(w % 16)) {
        pack(src, dst, out);
        return;
    }
    // Fit landscape or portrait into the negotiated dimensions without distortion.
    int width = std::min(out.width, out.height * w / h) & ~1;
    int height = std::min(out.height, out.width * h / w) & ~1;
    if (width != out.width || height != out.height) black(dst, out);
    if (!width || !height) return;
    dst += (out.width - width) / 4 * 4 + (out.height - height) * out.width;
    Tap columns[1920];
    int chroma[960];
    for (int x = 0; x < width; ++x) columns[x] = tap(x, w, width);
    for (int x = 0; x < width; x += 2) chroma[x/2] = ((x + 1) * w / width) & ~1;
    for (int row = 0; row < height; ++row) {
        auto y = tap(row, h, height);
        auto a = src + y.a * w;
        auto b = src + y.b * w;
        auto uv = src + w * (h + (2*row + 1) * h / (4*height));
        for (int x = 0; x < width; x += 2) {
            int u = chroma[x/2];
            dst[x*2] = sample(a, b, columns[x], y.weight);
            dst[x*2+1] = uv[u];
            dst[x*2+2] = sample(a, b, columns[x+1], y.weight);
            dst[x*2+3] = uv[u+1];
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
    template<class Callback> bool locked(Callback fn) {
        DWORD result = mutex && shared ? WaitForSingleObject(mutex, 12) : WAIT_FAILED;
        if (result != WAIT_OBJECT_0 && result != WAIT_ABANDONED) return false;
        if (result == WAIT_ABANDONED) ZeroMemory(shared, sizeof(T));
        bool ok = fn(*shared, GetTickCount64());
        ReleaseMutex(mutex);
        return ok;
    }
};

class FrameReader {
    Channel<SharedFrames> source{kMutex, kMap};
    ULONGLONG started = GetTickCount64();
    ULONGLONG check = 0;
    std::unique_ptr<BYTE[]> snapshot{new (std::nothrow) BYTE[sizeof(SharedFrames::pixels)]};
public:
    bool read(BYTE* dest, Mode mode) {
        DWORD w = 0, h = 0;
        bool launch = false;
        bool fresh = source.locked([&](SharedFrames& shared, ULONGLONG now) {
            if (started <= shared.stopped) return false;
            shared.demand = now;
            if (now >= check) {
                check = now + 2000;
                launch = true;
            }
            w = shared.width;
            h = shared.height;
            if (!snapshot || !validSize(w, h) || !freshAt(now, shared.frame)) return false;
            memcpy(snapshot.get(), shared.pixels, w * h * 3 / 2);
            return true;
        });
        if (fresh) render(snapshot.get(), w, h, dest, mode);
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
