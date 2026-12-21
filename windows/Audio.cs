using System;
using System.IO.MemoryMappedFiles;
using System.Runtime.InteropServices;
using System.Threading;

// Single receiver, multiple readers. Layout and object names must match audio.h.
internal sealed class Audio : IDisposable
{
    const int Header = 16;
    const int Capacity = 96000; // one second of 48 kHz mono PCM16
    static readonly byte[] Empty = new byte[Header + Capacity];
    readonly Mutex gate;
    readonly MemoryMappedViewAccessor view;
    long written;
    bool disposed;

    [DllImport("kernel32.dll")]
    static extern long GetTickCount64();

    public Audio()
    {
        gate = new Mutex(false, @"Local\SeliaCam.Audio.Mutex.v1");
        try {
            using (var memory = MemoryMappedFile.CreateOrOpen(@"Local\SeliaCam.Audio.v1", Empty.Length))
                view = memory.CreateViewAccessor(0, Empty.Length);
        } catch {
            gate.Dispose();
            throw;
        }
    }

    bool Acquire(int timeout)
    {
        try { return gate.WaitOne(timeout); }
        catch (AbandonedMutexException) { return true; }
    }

    public void Push(byte[] pcm, int size)
    {
        if (pcm == null) throw new ArgumentNullException("pcm");
        if (size <= 0 || size > pcm.Length || size > Capacity || (size & 1) != 0)
            throw new ArgumentOutOfRangeException("size");
        lock (gate) {
            if (disposed) throw new ObjectDisposedException("Audio");
            if (!Acquire(8)) return;
            try {
                if (written == 0) view.WriteArray(0, Empty, 0, Empty.Length);
                int pos = (int)(written % Capacity);
                int first = Math.Min(size, Capacity - pos);
                view.WriteArray(Header + pos, pcm, 0, first);
                if (first < size) view.WriteArray(Header, pcm, first, size - first);
                written += size;
                view.Write(8, written);
                view.Write(0, GetTickCount64());
            } finally { gate.ReleaseMutex(); }
        }
    }

    public void Dispose()
    {
        lock (gate) {
            if (disposed) return;
            disposed = true;
            try {
                if (Acquire(250)) {
                    try { view.WriteArray(0, Empty, 0, Empty.Length); }
                    finally { gate.ReleaseMutex(); }
                }
            } finally {
                view.Dispose();
                gate.Dispose();
            }
        }
    }
}
