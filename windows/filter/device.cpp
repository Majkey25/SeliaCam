// Lensvia DirectShow video and audio sources for the current Windows user.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <dshow.h>
#include <wrl/client.h>
#include <atomic>
#include <mutex>
#include <new>
#include <optional>
#include <type_traits>
#include "frames.h"

using Microsoft::WRL::ComPtr;

namespace selia {
HMODULE module;
std::atomic<long> objects{0};
constexpr wchar_t pinName[] = L"Capture";

struct Format {
    Mode video;
    REFERENCE_TIME period = 10'000'000 / 30; // DirectShow uses units of 100 ns.
    bool audio = false;
    int bytes() const { return audio ? blockBytes : video.bytes(); }
};
constexpr Format modes[] = {{{1920,1080}}, {{1280,720}}, {{640,360}}};
constexpr Format pcm{{}, 10'000'000 / 50, true};
constexpr WAVEFORMATEX sound{WAVE_FORMAT_PCM, 1, 48000, 96000, 2, 16, 0};
constexpr REFERENCE_TIME fastest = modes[0].period;
constexpr REFERENCE_TIME slowest = 10'000'000 / 5;

struct Device {
    CLSID id;
    LPCWSTR name;
    const CLSID& category;
    const Format* formats;
    int count;
};
const Device videoDevice{
    {0x3683c252, 0x916c, 0x49b8, {0xbf,0x53,0x83,0xfb,0xa0,0x67,0x48,0xb4}},
    L"Lensvia", CLSID_VideoInputDeviceCategory, modes, _countof(modes)
};
const Device audioDevice{
    {0x49dcd8c2, 0xa39c, 0x47d7, {0x86,0x02,0xf3,0x0b,0x5f,0x5a,0x6a,0x93}},
    L"Lensvia Audio", CLSID_AudioInputDeviceCategory, &pcm, 1
};

template<class First, class... Other>
class Object : public First, public Other... {
    std::atomic<ULONG> refs{1};
public:
    Object() { ++objects; }
    virtual ~Object() { --objects; }
    STDMETHODIMP_(ULONG) AddRef() override { return ++refs; }
    STDMETHODIMP_(ULONG) Release() override {
        ULONG remaining = --refs;
        if (!remaining) delete this;
        return remaining;
    }
    STDMETHODIMP QueryInterface(REFIID id, void** out) override {
        if (!out) return E_POINTER;
        *out = nullptr;
        if (id == IID_IUnknown || id == __uuidof(First)) *out = static_cast<First*>(this);
        else ((id == __uuidof(Other) && (*out = static_cast<Other*>(this))), ...);
        if (!*out) return E_NOINTERFACE;
        AddRef();
        return S_OK;
    }
};

HRESULT makeType(Format mode, AM_MEDIA_TYPE* mt) {
    *mt = {};
    mt->bFixedSizeSamples = TRUE;
    if (mode.audio) {
        mt->majortype = MEDIATYPE_Audio;
        mt->subtype = MEDIASUBTYPE_PCM;
        mt->lSampleSize = sound.nBlockAlign;
        mt->formattype = FORMAT_WaveFormatEx;
        mt->cbFormat = sizeof(sound);
        mt->pbFormat = static_cast<BYTE*>(CoTaskMemAlloc(sizeof(sound)));
        if (!mt->pbFormat) return E_OUTOFMEMORY;
        memcpy(mt->pbFormat, &sound, sizeof(sound));
        return S_OK;
    }
    auto info = static_cast<VIDEOINFOHEADER*>(CoTaskMemAlloc(sizeof(VIDEOINFOHEADER)));
    if (!info) return E_OUTOFMEMORY;
    *info = {};
    info->AvgTimePerFrame = mode.period;
    info->dwBitRate = DWORD(mode.bytes() * 8LL * 10'000'000 / mode.period);
    auto& bmi = info->bmiHeader;
    bmi.biSize = sizeof(bmi);
    bmi.biWidth = mode.video.width;
    bmi.biHeight = mode.video.height;
    bmi.biPlanes = 1;
    bmi.biBitCount = 16;
    bmi.biCompression = MEDIASUBTYPE_YUY2.Data1;
    bmi.biSizeImage = mode.bytes();
    mt->majortype = MEDIATYPE_Video;
    mt->subtype = MEDIASUBTYPE_YUY2;
    mt->lSampleSize = mode.bytes();
    mt->formattype = FORMAT_VideoInfo;
    mt->cbFormat = sizeof(*info);
    mt->pbFormat = reinterpret_cast<BYTE*>(info);
    return S_OK;
}

HRESULT newType(Format mode, AM_MEDIA_TYPE** out) {
    *out = static_cast<AM_MEDIA_TYPE*>(CoTaskMemAlloc(sizeof(AM_MEDIA_TYPE)));
    if (!*out) return E_OUTOFMEMORY;
    HRESULT hr = makeType(mode, *out);
    if (FAILED(hr)) {
        CoTaskMemFree(*out);
        *out = nullptr;
    }
    return hr;
}

// Null GUIDs are wildcards in IPin::Connect. A complete VIDEOINFOHEADER
// selects one size and may request a slower frame rate than the default.
bool matches(const AM_MEDIA_TYPE* mt, Format& candidate) {
    if (!mt) return true;
    GUID major = candidate.audio ? MEDIATYPE_Audio : MEDIATYPE_Video;
    GUID subtype = candidate.audio ? MEDIASUBTYPE_PCM : MEDIASUBTYPE_YUY2;
    if ((mt->majortype != GUID_NULL && mt->majortype != major)
        || (mt->subtype != GUID_NULL && mt->subtype != subtype)) return false;
    if (mt->formattype == GUID_NULL || mt->formattype == FORMAT_None) return true;
    if (candidate.audio) {
        return mt->formattype == FORMAT_WaveFormatEx && mt->pbFormat
            && mt->cbFormat >= sizeof(PCMWAVEFORMAT)
            && !memcmp(mt->pbFormat, &sound, sizeof(PCMWAVEFORMAT));
    }
    if (mt->formattype != FORMAT_VideoInfo || !mt->pbFormat ||
        mt->cbFormat < sizeof(VIDEOINFOHEADER)) return false;
    auto info = reinterpret_cast<const VIDEOINFOHEADER*>(mt->pbFormat);
    const auto& bmi = info->bmiHeader;
    if (bmi.biWidth != candidate.video.width || bmi.biHeight != candidate.video.height
        || bmi.biCompression != MEDIASUBTYPE_YUY2.Data1 || bmi.biBitCount != 16) return false;
    if (info->AvgTimePerFrame != 0) candidate.period = info->AvgTimePerFrame;
    return candidate.period >= fastest && candidate.period <= slowest;
}

template<class Interface, class Item>
class Enumerator final : public Object<Interface> {
    ComPtr<IPin> pin;
    Format preferred;
    ULONG pos = 0;
    ULONG count;
public:
    Enumerator(IPin* pin, Format mode, ULONG length) : pin(pin), preferred(mode), count(length) {}
    STDMETHODIMP Next(ULONG n, Item** out, ULONG* fetched) override {
        if (!out || (n != 1 && !fetched)) return E_POINTER;
        if (fetched) *fetched = 0;
        ULONG i = 0;
        for (; i < n && pos < count; ++i, ++pos) {
            if constexpr (std::is_same_v<Item, IPin>) pin.CopyTo(out+i);
            else {
                HRESULT hr = newType(count == 1 ? preferred : modes[pos], out+i);
                if (FAILED(hr)) {
                    pos -= i;
                    while (i) {
                        auto type = out[--i];
                        CoTaskMemFree(type->pbFormat);
                        CoTaskMemFree(type);
                    }
                    return hr;
                }
            }
        }
        if (fetched) *fetched = i;
        return i == n ? S_OK : S_FALSE;
    }
    STDMETHODIMP Skip(ULONG n) override {
        ULONG step = std::min(n, count - pos);
        pos += step;
        return n == step ? S_OK : S_FALSE;
    }
    STDMETHODIMP Reset() override { pos = 0; return S_OK; }
    STDMETHODIMP Clone(Interface** out) override {
        if (!out) return E_POINTER;
        auto copy = new (std::nothrow) Enumerator(pin.Get(), preferred, count);
        if (copy) copy->pos = pos;
        *out = copy;
        return copy ? S_OK : E_OUTOFMEMORY;
    }
};

void startReceiver() {
    HANDLE existing = OpenMutexW(SYNCHRONIZE, FALSE, L"Local\\SeliaCam.Receiver.v1");
    if (existing) { CloseHandle(existing); return; }
    if (GetLastError() != ERROR_FILE_NOT_FOUND) return;

    wchar_t exe[MAX_PATH], command[MAX_PATH + 16], folder[MAX_PATH];
    DWORD length = GetModuleFileNameW(module, exe, MAX_PATH);
    if (!length || length >= MAX_PATH) return;
    auto file = wcsrchr(exe, L'\\');
    if (!file || size_t(file - exe + 1) + _countof(L"SeliaCam.exe") > MAX_PATH) return;
    wcsncpy_s(folder, exe, file + 1 - exe);
    wcscpy_s(file+1, MAX_PATH - (file+1-exe), L"SeliaCam.exe");
    swprintf_s(command, L"\"%s\" --auto", exe);
    STARTUPINFOW startup{};
    startup.cb = sizeof(startup);
    startup.dwFlags = STARTF_USESHOWWINDOW;
    startup.wShowWindow = SW_HIDE;
    PROCESS_INFORMATION process{};
    if (CreateProcessW(exe, command, nullptr, nullptr, FALSE, CREATE_NO_WINDOW, nullptr,
                       folder, &startup, &process)) {
        CloseHandle(process.hThread);
        CloseHandle(process.hProcess);
    }
}

// One capture pin per filter. The pin has its own COM identity and shares
// the filter's reference count. A graph may enumerate without using the phone.
class Camera;
class Output final : public IPin, public IAMStreamConfig, public IKsPropertySet {
    Camera& camera;
    HRESULT negotiate(IMemInputPin* input, Format mode);
public:
    const Device& device;
    Format format;
    bool fixed = false;
    ComPtr<IPin> peer;
    ComPtr<IMemInputPin> input;
    ComPtr<IMemAllocator> allocator;
    Output(Camera& owner, const Device& spec) : camera(owner), device(spec), format(spec.formats[0]) {}
    STDMETHODIMP_(ULONG) AddRef() override;
    STDMETHODIMP_(ULONG) Release() override;
    STDMETHODIMP QueryInterface(REFIID id, void** out) override {
        if (!out) return E_POINTER;
        if (id == IID_IUnknown || id == IID_IPin) *out = static_cast<IPin*>(this);
        else if (id == IID_IAMStreamConfig) *out = static_cast<IAMStreamConfig*>(this);
        else if (id == IID_IKsPropertySet) *out = static_cast<IKsPropertySet*>(this);
        else { *out = nullptr; return E_NOINTERFACE; }
        AddRef();
        return S_OK;
    }
    STDMETHODIMP Connect(IPin*, const AM_MEDIA_TYPE*) override;
    STDMETHODIMP Disconnect() override;
    STDMETHODIMP ConnectedTo(IPin**) override;
    STDMETHODIMP ConnectionMediaType(AM_MEDIA_TYPE*) override;
    STDMETHODIMP QueryPinInfo(PIN_INFO*) override;
    STDMETHODIMP QueryAccept(const AM_MEDIA_TYPE*) override;
    STDMETHODIMP EnumMediaTypes(IEnumMediaTypes**) override;
    STDMETHODIMP QueryDirection(PIN_DIRECTION* direction) override {
        if (!direction) return E_POINTER;
        *direction = PINDIR_OUTPUT;
        return S_OK;
    }
    STDMETHODIMP QueryId(LPWSTR* id) override {
        if (!id) return E_POINTER;
        *id = static_cast<LPWSTR>(CoTaskMemAlloc(sizeof(pinName)));
        if (!*id) return E_OUTOFMEMORY;
        memcpy(*id, pinName, sizeof(pinName));
        return S_OK;
    }
    STDMETHODIMP QueryInternalConnections(IPin**, ULONG*) override { return E_NOTIMPL; }
    STDMETHODIMP ReceiveConnection(IPin*, const AM_MEDIA_TYPE*) override { return VFW_E_INVALID_DIRECTION; }
    STDMETHODIMP BeginFlush() override { return E_UNEXPECTED; }
    STDMETHODIMP EndFlush() override { return E_UNEXPECTED; }
    STDMETHODIMP EndOfStream() override { return E_UNEXPECTED; }
    STDMETHODIMP NewSegment(REFERENCE_TIME, REFERENCE_TIME, double) override { return E_UNEXPECTED; }

    STDMETHODIMP GetFormat(AM_MEDIA_TYPE**) override;
    STDMETHODIMP SetFormat(AM_MEDIA_TYPE*) override;
    STDMETHODIMP GetNumberOfCapabilities(int* count, int* size) override {
        if (!count || !size) return E_POINTER;
        *count = device.count;
        *size = device.formats[0].audio ? sizeof(AUDIO_STREAM_CONFIG_CAPS) : sizeof(VIDEO_STREAM_CONFIG_CAPS);
        return S_OK;
    }
    STDMETHODIMP GetStreamCaps(int index, AM_MEDIA_TYPE** out, BYTE* buffer) override {
        if (!out || !buffer) return E_POINTER;
        *out = nullptr;
        if (index < 0 || index >= device.count) return S_FALSE;
        Format m = device.formats[index];
        if (m.audio) {
            AUDIO_STREAM_CONFIG_CAPS caps{};
            caps.guid = FORMAT_WaveFormatEx;
            caps.MinimumChannels = caps.MaximumChannels = sound.nChannels;
            caps.MinimumBitsPerSample = caps.MaximumBitsPerSample = sound.wBitsPerSample;
            caps.MinimumSampleFrequency = caps.MaximumSampleFrequency = sound.nSamplesPerSec;
            caps.ChannelsGranularity = caps.BitsPerSampleGranularity = caps.SampleFrequencyGranularity = 1;
            memcpy(buffer, &caps, sizeof(caps));
            return newType(m, out);
        }
        VIDEO_STREAM_CONFIG_CAPS caps{};
        caps.guid = FORMAT_VideoInfo;
        caps.InputSize = caps.MinCroppingSize = caps.MaxCroppingSize =
            caps.MinOutputSize = caps.MaxOutputSize = {m.video.width, m.video.height};
        caps.CropGranularityX = caps.CropGranularityY = 1;
        caps.OutputGranularityX = caps.OutputGranularityY = 1;
        caps.MinFrameInterval = fastest;
        caps.MaxFrameInterval = slowest;
        caps.MinBitsPerSecond = m.bytes() * 8 * 5;
        caps.MaxBitsPerSecond = m.bytes() * 8 * 30;
        memcpy(buffer, &caps, sizeof(caps));
        return newType(m, out);
    }

    STDMETHODIMP QuerySupported(REFGUID group, DWORD id, DWORD* flags) override {
        if (!flags) return E_POINTER;
        *flags = 0;
        if (group != AMPROPSETID_Pin) return E_PROP_SET_UNSUPPORTED;
        if (id != AMPROPERTY_PIN_CATEGORY) return E_PROP_ID_UNSUPPORTED;
        *flags = KSPROPERTY_SUPPORT_GET;
        return S_OK;
    }
    STDMETHODIMP Get(REFGUID group, DWORD id, void*, DWORD, void* data, DWORD size, DWORD* bytes) override {
        DWORD flags;
        HRESULT hr = QuerySupported(group, id, &flags);
        if (FAILED(hr)) return hr;
        if (bytes) *bytes = sizeof(GUID);
        if (!data) return bytes ? S_OK : E_POINTER;
        if (size < sizeof(GUID)) return HRESULT_FROM_WIN32(ERROR_MORE_DATA);
        memcpy(data, &PIN_CATEGORY_CAPTURE, sizeof(GUID));
        return S_OK;
    }
    STDMETHODIMP Set(REFGUID, DWORD, void*, DWORD, void*, DWORD) override { return E_NOTIMPL; }
};

class Camera final : public Object<IBaseFilter, IAMFilterMiscFlags> {
    friend class Output;
    std::recursive_mutex lock;
    FILTER_STATE state = State_Stopped;
    bool stopping = false;
    IFilterGraph* graph = nullptr; // The graph holds us. Do not make a cycle.
    WCHAR graphName[128]{};
    ComPtr<IReferenceClock> clock;
    Output output;
    // Keep the receiver's explicit Exit decision for the lifetime of this connection.
    std::optional<FrameReader> video;
    HANDLE stopEvent = nullptr;
    HANDLE thread = nullptr;
    REFERENCE_TIME offset = 0;

    static DWORD WINAPI stream(void* self) {
        HRESULT hr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
        static_cast<Camera*>(self)->pump();
        if (SUCCEEDED(hr)) CoUninitialize();
        return 0;
    }

    void pump() {
        const Format mode = output.format;
        std::optional<AudioReader> audio;
        if (mode.audio) audio.emplace();
        else if (!video) video.emplace();
        using namespace std::chrono;
        auto zero = steady_clock::now();
        auto elapsed = [&]() {
            return duration_cast<nanoseconds>(steady_clock::now() - zero).count() / 100;
        };
        HANDLE timer = CreateWaitableTimerExW(nullptr, nullptr,
            CREATE_WAITABLE_TIMER_HIGH_RESOLUTION, TIMER_ALL_ACCESS);
        HANDLE events[] = {stopEvent, timer};
        REFERENCE_TIME due = 0;
        bool first = true;
        while (WaitForSingleObject(stopEvent, 0) == WAIT_TIMEOUT) {
            ComPtr<IMediaSample> sample;
            HRESULT hr = output.allocator->GetBuffer(&sample, nullptr, nullptr, AM_GBF_NOWAIT);
            if (hr == S_OK && sample) {
                BYTE* data = nullptr;
                if (FAILED(sample->GetPointer(&data)) || !data || sample->GetSize() < mode.bytes()) break;
                // Charge conversion time to this slot, even if it takes an entire period.
                auto wake = elapsed();
                bool catchUp = false;
                if (mode.audio) catchUp = audio->read(data);
                else {
                    // Spend only spare time in this slot. A late host never waits for a new frame.
                    auto spare = due + mode.period - wake - 150'000;
                    DWORD grace = DWORD(std::clamp<REFERENCE_TIME>(spare / 10'000, 0, 12));
                    if (video->read(data, mode.video, grace, timer)) startReceiver();
                }
                auto slot = sampleTime(due, wake, mode.period, catchUp);
                REFERENCE_TIME start = offset + slot, end = start + mode.period;
                sample->SetActualDataLength(mode.bytes());
                sample->SetTime(&start, &end);
                sample->SetDiscontinuity(first || slot != due);
                due = slot;
                sample->SetPreroll(FALSE);
                sample->SetSyncPoint(TRUE);
                if (WaitForSingleObject(stopEvent, 0) != WAIT_TIMEOUT ||
                    output.input->Receive(sample.Get()) != S_OK) break;
                first = false;
                sample.Reset();
            }
            // Drop missed slots instead of queuing stale video. Avoid changing
            // the host application's global timer resolution.
            auto now = elapsed();
            due = nextTime(due, now, mode.period, mode.audio && hr == S_OK);
            LARGE_INTEGER delay;
            delay.QuadPart = now - due;
            if (delay.QuadPart < 0) {
                if (timer && SetWaitableTimer(timer, &delay, 0, nullptr, nullptr, FALSE))
                    WaitForMultipleObjects(2, events, FALSE, INFINITE);
                else
                    WaitForSingleObject(stopEvent, DWORD((-delay.QuadPart + 9999) / 10000));
            }
        }
        if (timer) CloseHandle(timer);
    }

    HRESULT halt(FILTER_STATE next) {
        std::unique_lock guard(lock);
        if (stopping || (thread && GetThreadId(thread) == GetCurrentThreadId())) return VFW_E_WRONG_STATE;
        state = next;
        if (!thread) return S_OK;
        stopping = true;
        SetEvent(stopEvent);
        guard.unlock();
        // Receive may be blocked in a downstream renderer. Let it return
        // before releasing any graph objects or joining the worker.
        output.peer->BeginFlush();
        output.allocator->Decommit();
        WaitForSingleObject(thread, INFINITE);
        output.peer->EndFlush();
        guard.lock();
        CloseHandle(thread);
        CloseHandle(stopEvent);
        thread = stopEvent = nullptr;
        stopping = false;
        return S_OK;
    }

public:
    explicit Camera(const Device& spec) : output(*this, spec) { wcscpy_s(graphName, spec.name); }
    ~Camera() override { Stop(); }
    STDMETHODIMP QueryInterface(REFIID id, void** out) override {
        if (id == IID_IPersist || id == IID_IMediaFilter) return Object::QueryInterface(IID_IBaseFilter, out);
        return Object::QueryInterface(id, out);
    }
    STDMETHODIMP GetClassID(CLSID* id) override {
        if (!id) return E_POINTER;
        *id = output.device.id;
        return S_OK;
    }
    STDMETHODIMP Stop() override { return halt(State_Stopped); }
    STDMETHODIMP Pause() override { return halt(State_Paused); }
    STDMETHODIMP Run(REFERENCE_TIME start) override {
        std::lock_guard guard(lock);
        if (stopping) return VFW_E_WRONG_STATE;
        if (output.peer && !thread) {
            HRESULT hr = output.allocator->Commit();
            if (FAILED(hr)) return hr;
            REFERENCE_TIME now = 0;
            offset = clock && start > 0 && SUCCEEDED(clock->GetTime(&now)) && now > start ? now - start : 0;
            stopEvent = CreateEventW(nullptr, TRUE, FALSE, nullptr);
            if (stopEvent) thread = CreateThread(nullptr, 0, stream, this, 0, nullptr);
            if (!thread) {
                hr = HRESULT_FROM_WIN32(GetLastError());
                if (stopEvent) CloseHandle(stopEvent);
                stopEvent = nullptr;
                output.allocator->Decommit();
                return hr;
            }
        }
        state = State_Running;
        return S_OK;
    }
    STDMETHODIMP GetState(DWORD, FILTER_STATE* out) override {
        if (!out) return E_POINTER;
        std::lock_guard guard(lock);
        *out = state;
        return state == State_Paused ? VFW_S_CANT_CUE : S_OK;
    }
    STDMETHODIMP SetSyncSource(IReferenceClock* value) override {
        std::lock_guard guard(lock);
        clock = value;
        return S_OK;
    }
    STDMETHODIMP GetSyncSource(IReferenceClock** out) override {
        if (!out) return E_POINTER;
        std::lock_guard guard(lock);
        return clock.CopyTo(out);
    }
    STDMETHODIMP EnumPins(IEnumPins** out) override {
        if (!out) return E_POINTER;
        *out = new (std::nothrow) Enumerator<IEnumPins, IPin>(&output, output.device.formats[0], 1);
        return *out ? S_OK : E_OUTOFMEMORY;
    }
    STDMETHODIMP FindPin(LPCWSTR id, IPin** out) override {
        if (!out || !id) return E_POINTER;
        *out = nullptr;
        if (wcscmp(id, pinName)) return VFW_E_NOT_FOUND;
        *out = &output;
        AddRef();
        return S_OK;
    }
    STDMETHODIMP QueryFilterInfo(FILTER_INFO* info) override {
        if (!info) return E_POINTER;
        std::lock_guard guard(lock);
        wcscpy_s(info->achName, graphName);
        if (graph) graph->AddRef();
        info->pGraph = graph;
        return S_OK;
    }
    STDMETHODIMP JoinFilterGraph(IFilterGraph* value, LPCWSTR label) override {
        std::lock_guard guard(lock);
        graph = value;
        wcsncpy_s(graphName, label ? label : output.device.name, _TRUNCATE);
        return S_OK;
    }
    STDMETHODIMP QueryVendorInfo(LPWSTR*) override { return E_NOTIMPL; }
    STDMETHODIMP_(ULONG) GetMiscFlags() override { return AM_FILTER_MISC_FLAGS_IS_SOURCE; }
};

STDMETHODIMP_(ULONG) Output::AddRef() { return camera.AddRef(); }
STDMETHODIMP_(ULONG) Output::Release() { return camera.Release(); }

STDMETHODIMP Output::QueryPinInfo(PIN_INFO* info) {
    if (!info) return E_POINTER;
    info->pFilter = &camera;
    camera.AddRef();
    info->dir = PINDIR_OUTPUT;
    wcscpy_s(info->achName, pinName);
    return S_OK;
}

STDMETHODIMP Output::GetFormat(AM_MEDIA_TYPE** out) {
    if (!out) return E_POINTER;
    std::lock_guard guard(camera.lock);
    return newType(format, out);
}

STDMETHODIMP Output::SetFormat(AM_MEDIA_TYPE* mt) {
    std::lock_guard guard(camera.lock);
    if (camera.state != State_Stopped || camera.stopping) return VFW_E_NOT_STOPPED;
    if (peer) return VFW_E_ALREADY_CONNECTED;
    if (mt && mt->formattype != (format.audio ? FORMAT_WaveFormatEx : FORMAT_VideoInfo))
        return VFW_E_INVALIDMEDIATYPE;
    for (int i = 0; i < device.count; ++i) {
        Format mode = device.formats[i];
        if (!matches(mt, mode)) continue;
        fixed = mt != nullptr;
        format = mode;
        return S_OK;
    }
    return VFW_E_INVALIDMEDIATYPE;
}

STDMETHODIMP Output::QueryAccept(const AM_MEDIA_TYPE* mt) {
    if (!mt) return E_POINTER;
    std::lock_guard guard(camera.lock);
    Format selected = format;
    if (fixed || peer) return matches(mt, selected) && selected.period == format.period ? S_OK : S_FALSE;
    for (int i = 0; i < device.count; ++i) {
        Format candidate = device.formats[i];
        if (matches(mt, candidate)) return S_OK;
    }
    return S_FALSE;
}

STDMETHODIMP Output::EnumMediaTypes(IEnumMediaTypes** out) {
    if (!out) return E_POINTER;
    std::lock_guard guard(camera.lock);
    *out = new (std::nothrow) Enumerator<IEnumMediaTypes, AM_MEDIA_TYPE>(
        nullptr, format, fixed || peer ? 1 : device.count);
    return *out ? S_OK : E_OUTOFMEMORY;
}

STDMETHODIMP Output::ConnectedTo(IPin** out) {
    if (!out) return E_POINTER;
    std::lock_guard guard(camera.lock);
    peer.CopyTo(out);
    return peer ? S_OK : VFW_E_NOT_CONNECTED;
}

STDMETHODIMP Output::ConnectionMediaType(AM_MEDIA_TYPE* out) {
    if (!out) return E_POINTER;
    std::lock_guard guard(camera.lock);
    return peer ? makeType(format, out) : VFW_E_NOT_CONNECTED;
}

HRESULT Output::negotiate(IMemInputPin* receiver, Format mode) {
    ALLOCATOR_PROPERTIES request{}, actual{};
    if (FAILED(receiver->GetAllocatorRequirements(&request))) request = {};
    request.cBuffers = std::max(3L, request.cBuffers);
    request.cbBuffer = std::max<LONG>(mode.bytes(), request.cbBuffer);
    request.cbAlign = std::max(1L, request.cbAlign);
    ComPtr<IMemAllocator> pool;
    if (FAILED(receiver->GetAllocator(&pool)) || !pool) {
        HRESULT hr = CoCreateInstance(CLSID_MemoryAllocator, nullptr, CLSCTX_INPROC_SERVER,
                                      IID_PPV_ARGS(&pool));
        if (FAILED(hr)) return hr;
    }
    HRESULT hr = pool->SetProperties(&request, &actual);
    if (FAILED(hr)) return hr;
    if (actual.cbBuffer < mode.bytes() || actual.cBuffers < 1) return VFW_E_SIZENOTSET;
    hr = receiver->NotifyAllocator(pool.Get(), FALSE);
    if (FAILED(hr)) return hr;
    allocator = pool;
    return S_OK;
}

STDMETHODIMP Output::Connect(IPin* sink, const AM_MEDIA_TYPE* requested) {
    if (!sink) return E_POINTER;
    std::lock_guard guard(camera.lock);
    if (camera.state != State_Stopped || camera.stopping) return VFW_E_NOT_STOPPED;
    if (peer) return VFW_E_ALREADY_CONNECTED;
    ComPtr<IMemInputPin> receiver;
    if (FAILED(sink->QueryInterface(IID_PPV_ARGS(&receiver)))) return VFW_E_NO_TRANSPORT;
    HRESULT failure = VFW_E_NO_ACCEPTABLE_TYPES;
    for (int i = 0; i < (fixed ? 1 : device.count); ++i) {
        Format candidate = fixed ? format : device.formats[i];
        if (!matches(requested, candidate) || (fixed && candidate.period != format.period)) continue;
        AM_MEDIA_TYPE mt{};
        HRESULT hr = makeType(candidate, &mt);
        if (FAILED(hr)) return hr;
        hr = sink->ReceiveConnection(this, &mt);
        CoTaskMemFree(mt.pbFormat);
        if (hr != S_OK) continue;
        hr = negotiate(receiver.Get(), candidate);
        if (FAILED(hr)) {
            if (FAILED(sink->Disconnect())) return hr;
            failure = hr;
            continue;
        }
        format = candidate;
        peer = sink;
        input = receiver;
        return S_OK;
    }
    return failure;
}

STDMETHODIMP Output::Disconnect() {
    std::lock_guard guard(camera.lock);
    if (camera.state != State_Stopped || camera.stopping) return VFW_E_NOT_STOPPED;
    if (!peer) return S_FALSE;
    camera.video.reset();
    allocator.Reset();
    input.Reset();
    peer.Reset();
    if (!fixed) format = device.formats[0];
    return S_OK;
}

class Factory final : public Object<IClassFactory> {
    const Device& device;
public:
    explicit Factory(const Device& spec) : device(spec) {}
    STDMETHODIMP CreateInstance(IUnknown* outer, REFIID id, void** out) override {
        if (!out) return E_POINTER;
        *out = nullptr;
        if (outer) return CLASS_E_NOAGGREGATION;
        auto camera = new (std::nothrow) Camera(device);
        if (!camera) return E_OUTOFMEMORY;
        HRESULT hr = camera->QueryInterface(id, out);
        camera->Release();
        return hr;
    }
    STDMETHODIMP LockServer(BOOL hold) override {
        objects += hold ? 1 : -1;
        return S_OK;
    }
};

LSTATUS setText(LPCWSTR path, LPCWSTR key, LPCWSTR value) {
    return RegSetKeyValueW(HKEY_CURRENT_USER, path, key, REG_SZ, value,
                           DWORD((wcslen(value) + 1) * sizeof(wchar_t)));
}

LSTATUS removeKey(LPCWSTR path) {
    LSTATUS result = RegDeleteTreeW(HKEY_CURRENT_USER, path);
    return result == ERROR_FILE_NOT_FOUND || result == ERROR_PATH_NOT_FOUND ? ERROR_SUCCESS : result;
}

LSTATUS registration(const Device& device, LPCWSTR file) {
    wchar_t id[39], category[39], server[128], dll[128], instance[128];
    StringFromGUID2(device.id, id, _countof(id));
    StringFromGUID2(device.category, category, _countof(category));
    swprintf_s(server, L"Software\\Classes\\CLSID\\%s", id);
    swprintf_s(dll, L"%s\\InprocServer32", server);
    swprintf_s(instance, L"Software\\Classes\\CLSID\\%s\\Instance\\%s", category, id);
    if (!file) {
        LSTATUS first = removeKey(instance);
        LSTATUS second = removeKey(server);
        return first ? first : second;
    }
    // Only migrate the old default when updating the previous filter registration.
    wchar_t previous[64]{};
    DWORD previousBytes = sizeof(previous);
    const bool upgrading = device.id == videoDevice.id &&
        RegGetValueW(HKEY_CURRENT_USER, server, nullptr, RRF_RT_REG_SZ,
                     nullptr, previous, &previousBytes) == ERROR_SUCCESS &&
        wcscmp(previous, L"SeliaCam") == 0;
    LSTATUS error = setText(server, nullptr, device.name);
    if (!error) error = setText(dll, nullptr, file);
    if (!error) error = setText(dll, L"ThreadingModel", L"Both");
    if (!error) error = setText(instance, L"CLSID", id);
    // Preserve this user's camera label when they install an update.
    wchar_t current[64]{};
    DWORD bytes = sizeof(current);
    if (!error && (device.id != videoDevice.id ||
        RegGetValueW(HKEY_CURRENT_USER, instance, L"FriendlyName", RRF_RT_REG_SZ,
                     nullptr, current, &bytes) != ERROR_SUCCESS || !*current ||
        (upgrading && wcscmp(current, previous) == 0)))
        error = setText(instance, L"FriendlyName", device.name);
    return error;
}
} // namespace selia

using namespace selia;
BOOL WINAPI DllMain(HINSTANCE dll, DWORD reason, LPVOID) {
    if (reason == DLL_PROCESS_ATTACH) module = dll;
    return TRUE;
}

STDAPI DllCanUnloadNow() { return objects == 0 ? S_OK : S_FALSE; }

STDAPI DllGetClassObject(REFCLSID clsid, REFIID id, void** out) {
    if (!out) return E_POINTER;
    *out = nullptr;
    if (clsid != videoDevice.id && clsid != audioDevice.id) return CLASS_E_CLASSNOTAVAILABLE;
    auto factory = new (std::nothrow) Factory(clsid == videoDevice.id ? videoDevice : audioDevice);
    if (!factory) return E_OUTOFMEMORY;
    HRESULT hr = factory->QueryInterface(id, out);
    factory->Release();
    return hr;
}

STDAPI DllUnregisterServer() {
    LSTATUS video = registration(videoDevice, nullptr);
    LSTATUS audio = registration(audioDevice, nullptr);
    return HRESULT_FROM_WIN32(video ? video : audio);
}

STDAPI DllRegisterServer() {
    wchar_t file[MAX_PATH];
    DWORD length = GetModuleFileNameW(module, file, MAX_PATH);
    if (!length || length >= MAX_PATH) return HRESULT_FROM_WIN32(ERROR_BAD_PATHNAME);
    LSTATUS error = registration(videoDevice, file);
    if (!error) error = registration(audioDevice, file);
    if (error) DllUnregisterServer();
    return HRESULT_FROM_WIN32(error);
}
