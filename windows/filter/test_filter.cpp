// From a VS x64 prompt, in the DLL output directory:
// cl /std:c++17 /EHsc /MT path\to\test_filter.cpp ole32.lib strmiids.lib && .\test_filter.exe
// Synthetic tests only. Never register the DLL, open a camera or start a receiver.
#ifdef NDEBUG
#undef NDEBUG
#endif
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <dshow.h>
#include <wrl/client.h>
#include <cassert>
#include <cstdio>
#include <thread>
#include <vector>
#include "frames.h"

using Microsoft::WRL::ComPtr;
using namespace selia;

// Expand to a common grid, then average the covered samples on each plane.
// The reference is intentionally independent of the production filter weights.
static void checkReduction(int width, int height, Mode out) {
    std::vector<BYTE> input(width * height * 3 / 2), actual(out.bytes());
    for (size_t i = 0; i < input.size(); ++i) input[i] = BYTE(i * 83 + i / width * 19);
    render(input.data(), width, height, actual.data(), out);
    for (int y = 0; y < out.height; ++y) {
        for (int x = 0; x < out.width; ++x) {
            int luma = 0, chroma = 0;
            for (int j = 0; j < height; j++) for (int i = 0; i < width; i++) {
                int row = (y * height + j) / out.height;
                luma += input[row * width + (x * width + i) / out.width];
                int col = (x / 2 * width + i) / out.width;
                chroma += input[(height + row / 2) * width + 2 * col + (x & 1)];
            }
            int n = width * height, offset = 2 * (y * out.width + x);
            assert(actual[offset] == (luma + n / 2) / n);
            assert(actual[offset+1] == (chroma + n / 2) / n);
        }
    }
}

// Compare the row cache and SIMD path against a scalar, per-pixel reference.
// Check the padding and non-vector tail as well as both interleaved components.
static void checkResize(int w, int h, Mode out, int width, int height) {
    std::vector<BYTE> input(w * h * 3 / 2), actual(out.bytes(), 0xcd);
    for (size_t i = 0; i < input.size(); ++i) input[i] = BYTE(i * 83 + i / w * 19);
    render(input.data(), w, h, actual.data(), out);
    int left = (out.width - width) / 4 * 2, top = (out.height - height) / 2;
    for (int j = 0; j < out.height; ++j) for (int i = 0; i < out.width; ++i) {
        int x = i - left, y = j - top;
        auto pixel = actual.data() + 2 * (j * out.width + i);
        if (x < 0 || y < 0 || x >= width || y >= height) {
            assert(pixel[0] == 16 && pixel[1] == 128);
            continue;
        }
        for (int channel = 0; channel < 2; ++channel) {
            int step = 1 + channel;
            auto u = tap(x / step, w / step, width / step);
            auto v = tap(y, h / step, height);
            auto line = [&](int row) {
                auto p = input.data() + (channel * h + row) * w + x % step;
                return (256 - u.weight) * p[u.a * step] + u.weight * p[u.b * step];
            };
            int sum = (256 - v.weight) * line(v.a) + v.weight * line(v.b);
            assert(pixel[channel] == (sum + 32768) / 65536);
        }
    }
}

static void frames() {
    checkReduction(24, 12, {16, 8});
    checkReduction(24, 12, {12, 6});
    checkReduction(24, 12, {8, 4});
    checkResize(16, 8, {24, 12}, 24, 12);
    checkResize(10, 4, {30, 12}, 30, 12);
    checkResize(18, 32, {64, 36}, 20, 36);
    checkResize(16, 2, {16, 2}, 16, 2);
    assert(!validSize(0, 0) && !validSize(3, 480) && !validSize(MAXDWORD, 2));
    assert(!validSize(1920, 1920) && validSize(1080, 1920) && validSize(1920, 1080));
    assert(!freshAt(100, 0) && !freshAt(100, 101));
    assert(freshAt(3000, 1501) && !freshAt(3000, 1500));

    const BYTE nv12[] = {50,51,52,53,54,55,56,57,80,90,81,91};
    const BYTE yuy2[] = {50,80,51,90,52,80,53,90,54,81,55,91,56,81,57,91};
    BYTE out[sizeof(yuy2)]{};
    render(nv12, 2, 4, out, {2,4});
    assert(memcmp(out, yuy2, sizeof(out)) == 0);

    Mode landscape{16,8};
    std::vector<BYTE> padded(landscape.bytes());
    render(nv12, 2, 4, padded.data(), landscape);
    for (int i = 0; i < landscape.bytes(); i += 2) {
        int x = (i / 2) % landscape.width;
        if (x < 6 || x >= 10) assert(padded[i] == 16 && padded[i+1] == 128);
        else assert(padded[i] >= 50 && padded[i] <= 57);
    }

    for (Mode size : {Mode{1280,720}, Mode{1920,1080}, Mode{640,360}}) {
        int area = size.width * size.height;
        std::vector<BYTE> input(area * 3 / 2), actual(size.bytes());
        for (size_t i = 0; i < input.size(); ++i) input[i] = BYTE(i * 19 + i / size.width);
        render(input.data(), size.width, size.height, actual.data(), size);
        for (int i = 0; i < area; ++i) {
            assert(actual[2*i] == input[i]);
            int y = i / size.width;
            int neighbor = std::clamp(y / 2 + ((y & 1) ? 1 : -1), 0, size.height / 2 - 1);
            auto uv = input.data() + area + i % size.width;
            assert(actual[2*i+1] == (3 * uv[y/2 * size.width] + uv[neighbor * size.width] + 2) / 4);
        }
    }
}

static void timing() {
    constexpr LONGLONG ms = 10000, video = 1000 * ms / 30, audio = 20 * ms;
    assert(sampleTime(video, video + ms, video, false) == video);
    auto late = video + 600 * ms;
    assert(sampleTime(video, late, video, false) == late);
    assert(nextTime(late, late + ms, video, false) == late + video);
    LONGLONG slow = 0;
    for (int i = 0; i < 25; ++i) {
        auto slot = sampleTime(slow, slow, video, false);
        slow = nextTime(slot, slow + 40 * ms, video, false);
    }
    assert(slow == 1000 * ms);
    assert(sampleTime(audio, audio + 600 * ms, audio, true) == audio + 600 * ms);
    LONGLONG due = 0, now = 0;
    int blocks = 0;
    while (now < 1000 * ms) {
        if (blocks == 5) now += 45 * ms;
        due = nextTime(sampleTime(due, now, audio, true), now, audio, true);
        now = std::max(now, due);
        ++blocks;
    }
    assert(blocks == 50);
}

static void contention() {
    wchar_t guard[64], map[64], event[64];
    swprintf_s(guard, L"Local\\SeliaTest.%lu.lock", GetCurrentProcessId());
    swprintf_s(map, L"Local\\SeliaTest.%lu.frames", GetCurrentProcessId());
    swprintf_s(event, L"Local\\SeliaTest.%lu.event", GetCurrentProcessId());
    Channel<SharedFrames> source(guard, map);
    FrameReader reader(guard, map, event);
    HANDLE signal = CreateEventW(nullptr, TRUE, TRUE, event);
    assert(signal);
    BYTE out[64]{};
    auto read = [&](DWORD wait) {
        reader.read(out, {16, 2}, wait, nullptr);
        return out[0];
    };
    assert(source.locked([&](SharedFrames& image, ULONGLONG) {
        // The owning thread can take the mutex recursively. A late viewer on
        // another thread has no time to wait and must use its last snapshot.
        image.width = 16;
        image.height = 2;
        image.pixels[0] = 77;
        image.frame = GetTickCount64();
        assert(read(0) == 77 && read(2) == 77);
        assert(WaitForSingleObject(signal, 0) == WAIT_TIMEOUT);
        image.frame = GetTickCount64() - 150;
        assert(read(0) == 77);
        std::thread([&] { assert(read(0) == 77); }).join();
        image.stopped = GetTickCount64();
        assert(read(0) == 16);
        std::thread([&] { assert(read(0) == 16); }).join();
        return true;
    }));
    CloseHandle(signal);
}

static void audio() {
    SharedAudio ring{};
    BYTE block[blockBytes];
    AudioCursor cursor;
    assert(!cursor.copy(ring, 1000, block));
    auto write = [&](int count, BYTE value) {
        ring.updated = 1000;
        for (int i = 0; i < count; ++i) ring.pcm[ring.written++ % sizeof(ring.pcm)] = value;
    };
    write(blockBytes, 1);
    write(blockBytes, 2);
    assert(!cursor.copy(ring, 1000, block));
    write(blockBytes, 3);
    for (int i = 1; i <= 3; ++i) {
        assert(cursor.copy(ring, 1000, block));
        assert(cursor.canCatchUp() == (i > 1));
        for (BYTE b : block) assert(b == i);
    }
    assert(!cursor.copy(ring, 1020, block)); // An underrun must not replay old speech.
    write(int(sizeof(ring.pcm)) - 3 * blockBytes - 24, 4);
    write(3 * blockBytes, 5);
    assert(cursor.copy(ring, 1040, block)); // Skip the backlog. This block wraps.
    assert(!cursor.canCatchUp());
    write(5 * blockBytes, 5);
    assert(cursor.copy(ring, 1085, block));
    assert(sampleTime(0, 850000, 200000, cursor.canCatchUp()) == 850000);
    for (BYTE b : block) assert(b == 5);
    assert(!cursor.copy(ring, 1501, block));
    ring.written = 0;
    write(3 * blockBytes, 6);
    assert(cursor.copy(ring, 1000, block));
    for (BYTE b : block) assert(b == 6);
    ring.updated = 0;
    assert(!cursor.copy(ring, 1000, block));
}

// A client that accepts all YUY2 media types but cannot allocate Full HD.
class SmallSink final : public IPin, public IMemInputPin {
public:
    int width = 0, attempts = 0;
    STDMETHODIMP QueryInterface(REFIID id, void** out) override {
        *out = nullptr;
        if (id == IID_IMemInputPin) *out = static_cast<IMemInputPin*>(this);
        else if (id == IID_IUnknown || id == IID_IPin) *out = static_cast<IPin*>(this);
        else return E_NOINTERFACE;
        AddRef();
        return S_OK;
    }
    // The test owns this stack object through Disconnect.
    STDMETHODIMP_(ULONG) AddRef() override { return 2; }
    STDMETHODIMP_(ULONG) Release() override { return 1; }
    STDMETHODIMP ReceiveConnection(IPin*, const AM_MEDIA_TYPE* mt) override {
        assert(!width);
        ++attempts;
        width = reinterpret_cast<VIDEOINFOHEADER*>(mt->pbFormat)->bmiHeader.biWidth;
        return S_OK;
    }
    STDMETHODIMP Disconnect() override { width = 0; return S_OK; }
    STDMETHODIMP NotifyAllocator(IMemAllocator* pool, BOOL) override {
        ALLOCATOR_PROPERTIES size{};
        assert(pool->GetProperties(&size) == S_OK);
        return size.cbBuffer <= 2 * 1024 * 1024 ? S_OK : E_OUTOFMEMORY;
    }
    STDMETHODIMP GetAllocator(IMemAllocator**) override { return E_NOTIMPL; }
    STDMETHODIMP GetAllocatorRequirements(ALLOCATOR_PROPERTIES*) override { return E_NOTIMPL; }
    STDMETHODIMP Receive(IMediaSample*) override { return E_NOTIMPL; }
    STDMETHODIMP ReceiveMultiple(IMediaSample**, long, long*) override { return E_NOTIMPL; }
    STDMETHODIMP ReceiveCanBlock() override { return S_FALSE; }
    STDMETHODIMP Connect(IPin*, const AM_MEDIA_TYPE*) override { return E_NOTIMPL; }
    STDMETHODIMP ConnectedTo(IPin**) override { return E_NOTIMPL; }
    STDMETHODIMP ConnectionMediaType(AM_MEDIA_TYPE*) override { return E_NOTIMPL; }
    STDMETHODIMP QueryPinInfo(PIN_INFO*) override { return E_NOTIMPL; }
    STDMETHODIMP QueryDirection(PIN_DIRECTION*) override { return E_NOTIMPL; }
    STDMETHODIMP QueryId(LPWSTR*) override { return E_NOTIMPL; }
    STDMETHODIMP QueryAccept(const AM_MEDIA_TYPE*) override { return S_OK; }
    STDMETHODIMP EnumMediaTypes(IEnumMediaTypes**) override { return E_NOTIMPL; }
    STDMETHODIMP QueryInternalConnections(IPin**, ULONG*) override { return E_NOTIMPL; }
    STDMETHODIMP EndOfStream() override { return E_NOTIMPL; }
    STDMETHODIMP BeginFlush() override { return E_NOTIMPL; }
    STDMETHODIMP EndFlush() override { return E_NOTIMPL; }
    STDMETHODIMP NewSegment(REFERENCE_TIME, REFERENCE_TIME, double) override { return E_NOTIMPL; }
};

// Exercise the real DirectShow allocator and pin negotiation against a local
// null renderer. The graph stays stopped throughout the test.
static void connect(IBaseFilter* source, IPin* pin, bool microphone) {
    CLSID nullRenderer{};
    assert(SUCCEEDED(CLSIDFromString(L"{C1F400A4-3F08-11D3-9F0B-006008039E37}", &nullRenderer)));
    ComPtr<IGraphBuilder> graph;
    ComPtr<IBaseFilter> sink;
    ComPtr<IEnumPins> pins;
    ComPtr<IPin> in;
    assert(CoCreateInstance(CLSID_FilterGraph, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&graph)) == S_OK);
    assert(CoCreateInstance(nullRenderer, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&sink)) == S_OK);
    assert(SUCCEEDED(graph->AddFilter(source, L"Source")) && SUCCEEDED(graph->AddFilter(sink.Get(), L"Sink")));
    assert(sink->EnumPins(&pins) == S_OK && pins->Next(1, &in, nullptr) == S_OK);
    assert(graph->ConnectDirect(pin, in.Get(), nullptr) == S_OK);
    AM_MEDIA_TYPE type{};
    assert(pin->ConnectionMediaType(&type) == S_OK);
    assert(type.majortype == (microphone ? MEDIATYPE_Audio : MEDIATYPE_Video));
    CoTaskMemFree(type.pbFormat);
    assert(SUCCEEDED(graph->Disconnect(pin)) && SUCCEEDED(graph->Disconnect(in.Get())));
    assert(SUCCEEDED(graph->RemoveFilter(source)) && SUCCEEDED(graph->RemoveFilter(sink.Get())));
}

static void enumerate(HMODULE dll, bool microphone) {
    auto create = reinterpret_cast<decltype(&DllGetClassObject)>(
        reinterpret_cast<void*>(GetProcAddress(dll, "DllGetClassObject")));
    CLSID cls{};
    auto id = microphone ? L"{49DCD8C2-A39C-47D7-8602-F30B5F5A6A93}" : L"{3683C252-916C-49B8-BF53-83FBA06748B4}";
    assert(create && SUCCEEDED(CLSIDFromString(id, &cls)));
    ComPtr<IClassFactory> factory;
    ComPtr<IBaseFilter> source;
    assert(create(cls, IID_PPV_ARGS(&factory)) == S_OK);
    assert(factory->CreateInstance(nullptr, IID_PPV_ARGS(&source)) == S_OK);
    ComPtr<IEnumPins> pins;
    ComPtr<IPin> pin, extra;
    assert(source->EnumPins(&pins) == S_OK && pins->Next(1, &pin, nullptr) == S_OK);
    assert(pins->Next(1, &extra, nullptr) == S_FALSE);
    connect(source.Get(), pin.Get(), microphone);
    ComPtr<IKsPropertySet> props;
    GUID category{};
    DWORD returned = 0;
    assert(pin.As(&props) == S_OK);
    assert(props->Get(AMPROPSETID_Pin, AMPROPERTY_PIN_CATEGORY, nullptr, 0,
                      &category, sizeof(category), &returned) == S_OK);
    assert(category == PIN_CATEGORY_CAPTURE && returned == sizeof(GUID));
    ComPtr<IAMStreamConfig> config;
    int count, bytes;
    assert(pin.As(&config) == S_OK);
    assert(config->GetNumberOfCapabilities(&count, &bytes) == S_OK);
    if (microphone) {
        assert(count == 1 && bytes == sizeof(AUDIO_STREAM_CONFIG_CAPS));
        AUDIO_STREAM_CONFIG_CAPS caps{};
        AM_MEDIA_TYPE* mt = nullptr;
        assert(config->GetStreamCaps(0, &mt, reinterpret_cast<BYTE*>(&caps)) == S_OK);
        assert(mt->majortype == MEDIATYPE_Audio && mt->subtype == MEDIASUBTYPE_PCM);
        assert(mt->formattype == FORMAT_WaveFormatEx && mt->cbFormat == sizeof(WAVEFORMATEX));
        auto wave = reinterpret_cast<WAVEFORMATEX*>(mt->pbFormat);
        assert(wave->wFormatTag == WAVE_FORMAT_PCM && wave->nChannels == 1 && wave->nSamplesPerSec == 48000);
        assert(wave->nBlockAlign == 2 && wave->wBitsPerSample == 16 && wave->nAvgBytesPerSec == 96000);
        assert(config->SetFormat(mt) == S_OK && pin->QueryAccept(mt) == S_OK);
        wave->nSamplesPerSec = 44100;
        assert(FAILED(config->SetFormat(mt)) && pin->QueryAccept(mt) == S_FALSE);
        CoTaskMemFree(mt->pbFormat);
        CoTaskMemFree(mt);
        return;
    }
    assert(count == 3 && bytes == sizeof(VIDEO_STREAM_CONFIG_CAPS));
    AM_MEDIA_TYPE* preferred = nullptr;
    assert(config->GetFormat(&preferred) == S_OK);
    auto defaults = reinterpret_cast<VIDEOINFOHEADER*>(preferred->pbFormat);
    assert(defaults->bmiHeader.biWidth == 1920 && defaults->bmiHeader.biHeight == 1080);
    SmallSink limited;
    assert(pin->Connect(&limited, preferred) == E_OUTOFMEMORY);
    assert(!limited.width && limited.attempts == 1);
    assert(pin->Connect(&limited, nullptr) == S_OK);
    assert(limited.width == 1280 && limited.attempts == 3);
    assert(pin->Disconnect() == S_OK && limited.Disconnect() == S_OK);
    CoTaskMemFree(preferred->pbFormat);
    CoTaskMemFree(preferred);
    for (int i = 0; i < count; ++i) {
        VIDEO_STREAM_CONFIG_CAPS caps{};
        AM_MEDIA_TYPE* mt = nullptr;
        assert(config->GetStreamCaps(i, &mt, reinterpret_cast<BYTE*>(&caps)) == S_OK);
        assert(mt->subtype == MEDIASUBTYPE_YUY2 && mt->formattype == FORMAT_VideoInfo);
        auto info = reinterpret_cast<VIDEOINFOHEADER*>(mt->pbFormat);
        assert(info->bmiHeader.biWidth == caps.InputSize.cx);
        assert(info->bmiHeader.biHeight == caps.InputSize.cy);
        assert(info->AvgTimePerFrame == 333333);
        assert(config->SetFormat(mt) == S_OK && pin->QueryAccept(mt) == S_OK);
        info->AvgTimePerFrame = 1;
        assert(FAILED(config->SetFormat(mt)) && pin->QueryAccept(mt) == S_FALSE);
        CoTaskMemFree(mt->pbFormat);
        CoTaskMemFree(mt);
    }
    assert(config->SetFormat(nullptr) == S_OK);
    ComPtr<IEnumMediaTypes> types;
    AM_MEDIA_TYPE* all[4]{};
    ULONG fetched = 0;
    assert(pin->EnumMediaTypes(&types) == S_OK && types->Next(4, all, &fetched) == S_FALSE);
    assert(fetched == 3);
    for (auto type : all) if (type) {
        CoTaskMemFree(type->pbFormat);
        CoTaskMemFree(type);
    }
}

int main() {
    timing();
    frames();
    contention();
    audio();
    assert(SUCCEEDED(CoInitializeEx(nullptr, COINIT_MULTITHREADED)));
    HMODULE dll = LoadLibraryExW(L"SeliaCam.dll", nullptr,
                                LOAD_LIBRARY_SEARCH_APPLICATION_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32);
    assert(dll);
    enumerate(dll, false);
    enumerate(dll, true);
    auto unload = reinterpret_cast<decltype(&DllCanUnloadNow)>(
        reinterpret_cast<void*>(GetProcAddress(dll, "DllCanUnloadNow")));
    assert(unload && unload() == S_OK);
    FreeLibrary(dll);
    CoUninitialize();
    puts("PASS: NV12 conversion, aspect ratio, stale frames, PCM ring, COM and media negotiation");
}
