#pragma once
#include <windows.h>

// The receiver and camera filters run in the interactive user's session.
constexpr wchar_t kMap[] = L"Local\\SeliaCam.v1";
constexpr wchar_t kMutex[] = L"Local\\SeliaCam.Mutex.v1";
constexpr wchar_t kPublished[] = L"Local\\SeliaCam.Published.v1";
struct SharedFrames {
    ULONGLONG demand; // GetTickCount64() updated by running filters only
    ULONGLONG frame;  // GetTickCount64() of last decoded frame; 0 means no stream
    DWORD width;
    DWORD height;
    BYTE pixels[1920 * 1080 * 3 / 2]; // tightly packed NV12, top-down
    ULONGLONG stopped; // user chose Exit; only a newly opened graph may restart the receiver
};
