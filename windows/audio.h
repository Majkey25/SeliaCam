#pragma once
#include <windows.h>
constexpr wchar_t kAudioMap[] = L"Local\\SeliaCam.Audio.v1";
constexpr wchar_t kAudioMutex[] = L"Local\\SeliaCam.Audio.Mutex.v1";
struct SharedAudio {
    ULONGLONG updated; // GetTickCount64() timestamp, 0 when closed
    ULONGLONG written; // monotonic byte count, reset on new session
    BYTE pcm[96000];   // circular buffer indexed by written % sizeof(pcm)
};
