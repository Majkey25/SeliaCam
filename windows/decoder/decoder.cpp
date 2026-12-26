// SPDX-License-Identifier: MIT
#include "../shared.h"
#include <mfapi.h>
#include <mferror.h>
#include <mfidl.h>
#include <mftransform.h>
#include <wmcodecdsp.h>
#include <wrl/client.h>
#include <memory>

using Microsoft::WRL::ComPtr;

namespace {
#define CHECK(expr) do { HRESULT result = (expr); if (FAILED(result)) return result; } while (false)

// Each chroma pixel is a UV pair. Rotate the two planes independently, then
// mirror in display coordinates. The filter handles any required letterboxing.
template<typename Pixel>
void orient(const Pixel* src, Pixel* dest, int width, int height, int stride, int rotation, bool mirror) {
    bool transpose = rotation == 90 || rotation == 270;
    bool reverseX = (rotation == 90 || rotation == 180) != mirror;
    bool reverseY = rotation >= 180;
    int rows = transpose ? width : height;
    int cols = transpose ? height : width;
    int dx = transpose ? stride : 1;
    int dy = transpose ? 1 : stride;
    if (reverseX) { src += (cols - 1) * dx; dx = -dx; }
    if (reverseY) { src += (rows - 1) * dy; dy = -dy; }
    for (int y = 0; y < rows; ++y) {
        const Pixel* row = src + y * dy;
        if (dx == 1) memcpy(dest, row, cols * sizeof(Pixel));
        else for (int x = 0; x < cols; ++x) dest[x] = row[x * dx];
        dest += cols;
    }
}

class Decoder {
    bool com = false;
    bool mf = false;
    HANDLE mapping = nullptr;
    HANDLE mutex = nullptr;
    HANDLE published = nullptr;
    SharedFrames* shared = nullptr;
    ComPtr<IMFTransform> transform;
    ComPtr<IMFSample> output;
    UINT32 width = 0, height = 0, stride = 0, codedHeight = 0;
    std::unique_ptr<BYTE[]> oriented;

    bool lock(DWORD timeout) {
        DWORD wait = WaitForSingleObject(mutex, timeout);
        return wait == WAIT_OBJECT_0 || wait == WAIT_ABANDONED;
    }

    HRESULT configureOutput() {
        // The first format can be a placeholder. The decoder negotiates again
        // once it has read SPS/PPS, and again if the phone changes resolution.
        output.Reset();
        for (DWORD i = 0;; ++i) {
            ComPtr<IMFMediaType> type;
            CHECK(transform->GetOutputAvailableType(0, i, &type));
            GUID subtype;
            CHECK(type->GetGUID(MF_MT_SUBTYPE, &subtype));
            if (subtype != MFVideoFormat_NV12) continue;

            CHECK(MFGetAttributeSize(type.Get(), MF_MT_FRAME_SIZE, &width, &codedHeight));
            stride = MFGetAttributeUINT32(type.Get(), MF_MT_DEFAULT_STRIDE, width);
            height = codedHeight;
            // H.264 stores full macroblocks, e.g. 1088 rows for 1080p.
            MFVideoArea visible{};
            if (SUCCEEDED(type->GetBlob(MF_MT_MINIMUM_DISPLAY_APERTURE,
                    reinterpret_cast<BYTE*>(&visible), sizeof(visible), nullptr))) {
                if (visible.OffsetX.value || visible.OffsetY.value ||
                    UINT32(visible.Area.cx) > width || UINT32(visible.Area.cy) > height)
                    return MF_E_INVALIDMEDIATYPE;
                width = visible.Area.cx;
                height = visible.Area.cy;
            }
            if (!width || !height || ((width | height | stride | codedHeight) & 1) ||
                width > 1920 || height > 1080 || stride < width || stride > 4096 || codedHeight > 1088)
                return MF_E_INVALIDMEDIATYPE;

            CHECK(transform->SetOutputType(0, type.Get(), 0));
            MFT_OUTPUT_STREAM_INFO info{};
            CHECK(transform->GetOutputStreamInfo(0, &info));
            if (!(info.dwFlags & MFT_OUTPUT_STREAM_PROVIDES_SAMPLES)) {
                ComPtr<IMFMediaBuffer> buffer;
                CHECK(MFCreateAlignedMemoryBuffer(info.cbSize, info.cbAlignment, &buffer));
                CHECK(MFCreateSample(&output));
                CHECK(output->AddBuffer(buffer.Get()));
            }
            return S_OK;
        }
    }

    HRESULT publish(IMFSample* sample, int rotation, bool mirror, int& count) {
        ComPtr<IMFMediaBuffer> buffer;
        CHECK(sample->ConvertToContiguousBuffer(&buffer));
        BYTE* src;
        DWORD length;
        CHECK(buffer->Lock(&src, nullptr, &length));
        if (length < stride * codedHeight * 3 / 2) {
            buffer->Unlock();
            return MF_E_BUFFERTOOSMALL;
        }
        bool portrait = rotation == 90 || rotation == 270;
        DWORD size = width * height;
        BYTE* uv = src + stride * codedHeight;
        if (rotation || mirror || width != stride) {
            orient(src, oriented.get(), width, height, stride, rotation, mirror);
            orient(reinterpret_cast<WORD*>(uv),
                   reinterpret_cast<WORD*>(oriented.get() + size),
                   width / 2, height / 2, stride / 2, rotation, mirror);
            src = oriented.get();
            uv = src + size;
        }
        // A busy reader should cause a dropped frame, not a growing queue.
        if (lock(8)) {
            shared->width = portrait ? height : width;
            shared->height = portrait ? width : height;
            memcpy(shared->pixels, src, size);
            memcpy(shared->pixels + size, uv, size / 2);
            shared->frame = GetTickCount64();
            if (published) SetEvent(published);
            ReleaseMutex(mutex);
            ++count;
        }
        CHECK(buffer->Unlock());
        // The system decoder expects an empty buffer on every ProcessOutput,
        // even when we reuse its allocation for the whole stream.
        if (output) {
            CHECK(buffer->SetCurrentLength(0));
            CHECK(output->DeleteAllItems());
        }
        return S_OK;
    }

public:
    HRESULT open() {
        HRESULT hr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
        if (FAILED(hr) && hr != RPC_E_CHANGED_MODE) return hr;
        com = SUCCEEDED(hr);
        CHECK(MFStartup(MF_VERSION, MFSTARTUP_LITE));
        mf = true;
        CHECK(CoCreateInstance(CLSID_CMSH264DecoderMFT, nullptr,
                               CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&transform)));
        ComPtr<IMFAttributes> attributes;
        CHECK(transform->GetAttributes(&attributes));
        CHECK(attributes->SetUINT32(MF_LOW_LATENCY, TRUE));
        ComPtr<IMFMediaType> input;
        CHECK(MFCreateMediaType(&input));
        CHECK(input->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video));
        CHECK(input->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_H264));
        CHECK(transform->SetInputType(0, input.Get(), 0));
        CHECK(configureOutput());
        CHECK(transform->ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0));
        CHECK(transform->ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0));

        oriented.reset(new (std::nothrow) BYTE[sizeof(SharedFrames::pixels)]);
        if (!oriented) return E_OUTOFMEMORY;
        mutex = CreateMutexW(nullptr, FALSE, kMutex);
        if (!mutex) return HRESULT_FROM_WIN32(GetLastError());
        published = CreateEventW(nullptr, TRUE, FALSE, kPublished);
        mapping = CreateFileMappingW(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE,
                                     0, sizeof(SharedFrames), kMap);
        if (!mapping) return HRESULT_FROM_WIN32(GetLastError());
        shared = static_cast<SharedFrames*>(MapViewOfFile(mapping, FILE_MAP_WRITE, 0, 0, sizeof(SharedFrames)));
        return shared ? S_OK : HRESULT_FROM_WIN32(GetLastError());
    }

    int feed(const BYTE* data, int length, LONGLONG timestampUs, int rotation, bool mirror) {
        ComPtr<IMFMediaBuffer> buffer;
        CHECK(MFCreateMemoryBuffer(length, &buffer));
        BYTE* dest;
        CHECK(buffer->Lock(&dest, nullptr, nullptr));
        memcpy(dest, data, length);
        CHECK(buffer->Unlock());
        CHECK(buffer->SetCurrentLength(length));
        ComPtr<IMFSample> input;
        CHECK(MFCreateSample(&input));
        CHECK(input->AddBuffer(buffer.Get()));
        CHECK(input->SetSampleTime(timestampUs * 10));
        CHECK(transform->ProcessInput(0, input.Get(), 0));

        int count = 0;
        for (;;) {
            DWORD status = 0;
            MFT_OUTPUT_DATA_BUFFER out{};
            out.pSample = output.Get();
            HRESULT hr = transform->ProcessOutput(0, 1, &out, &status);
            ComPtr<IMFSample> provided;
            if (!output) provided.Attach(out.pSample);
            if (out.pEvents) out.pEvents->Release();
            if (hr == MF_E_TRANSFORM_NEED_MORE_INPUT) return count;
            if (hr == MF_E_TRANSFORM_STREAM_CHANGE) {
                CHECK(configureOutput());
                continue;
            }
            CHECK(hr);
            if (!out.pSample || (out.dwStatus & MFT_OUTPUT_DATA_BUFFER_NO_SAMPLE)) return E_UNEXPECTED;
            CHECK(publish(out.pSample, rotation, mirror, count));
        }
    }

    ~Decoder() {
        if (shared) {
            if (lock(250)) {
                shared->frame = 0;
                shared->width = shared->height = 0;
                SecureZeroMemory(shared->pixels, sizeof(shared->pixels));
                ReleaseMutex(mutex);
            }
            UnmapViewOfFile(shared);
        }
        if (mapping) CloseHandle(mapping);
        if (published) CloseHandle(published);
        if (mutex) CloseHandle(mutex);
        output.Reset();
        transform.Reset();
        if (mf) MFShutdown();
        if (com) CoUninitialize();
    }
};
}

extern "C" __declspec(dllexport) void* decoderOpen() {
    std::unique_ptr<Decoder> decoder(new (std::nothrow) Decoder);
    if (!decoder || FAILED(decoder->open())) return nullptr;
    return decoder.release();
}

extern "C" __declspec(dllexport) int decoderFeed(void* ctx, const BYTE* data, int length,
                                                LONGLONG timestampUs, int rotation, int mirror) {
    if (!ctx || !data || length <= 0 || length > 4 * 1024 * 1024 ||
        timestampUs < 0 || timestampUs > LLONG_MAX / 10 ||
        rotation < 0 || rotation > 270 || rotation % 90) return E_INVALIDARG;
    return static_cast<Decoder*>(ctx)->feed(data, length, timestampUs, rotation, mirror != 0);
}

extern "C" __declspec(dllexport) void decoderClose(void* ctx) {
    delete static_cast<Decoder*>(ctx);
}
