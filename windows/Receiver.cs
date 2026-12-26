using System;
using System.Drawing;
using System.IO;
using System.IO.MemoryMappedFiles;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Forms;

[assembly: System.Reflection.AssemblyTitle("Lensvia")]
[assembly: System.Reflection.AssemblyProduct("Lensvia")]

internal static class Receiver
{
    [DllImport("SeliaDecode.dll", CallingConvention = CallingConvention.Cdecl)]
    static extern IntPtr decoderOpen();
    [DllImport("SeliaDecode.dll", CallingConvention = CallingConvention.Cdecl)]
    static extern int decoderFeed(IntPtr ctx, byte[] bytes, int length, long pts, int rotation, int mirror);
    [DllImport("SeliaDecode.dll", CallingConvention = CallingConvention.Cdecl)]
    static extern void decoderClose(IntPtr ctx);
    [DllImport("kernel32.dll")]
    static extern long GetTickCount64();

    internal static readonly string Folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "SeliaCam");
    internal const string Instance = @"Local\SeliaCam.Receiver.v1";
    static readonly ManualResetEvent Quit = new ManualResetEvent(false);
    static volatile bool pairRequested;
    static volatile bool usingMenu;
    internal static volatile string status = "Ready";
    static Mutex gate;
    static MemoryMappedViewAccessor shared;
    const int StopOffset = 24 + 1920 * 1080 * 3 / 2;

    static void StopCurrentGraphs()
    {
        try { gate.WaitOne(); } catch (AbandonedMutexException) { }
        try {
            shared.Write(StopOffset, GetTickCount64());
            shared.Write(0, 0L);
        } finally { gate.ReleaseMutex(); }
        Quit.Set();
    }

    internal static bool Demand()
    {
        long last = 0;
        return Demand(ref last);
    }

    static bool Demand(ref long last)
    {
        if (Quit.WaitOne(0)) return false;
        bool acquired;
        try { acquired = gate.WaitOne(150); }
        catch (AbandonedMutexException) { acquired = true; }
        if (acquired) {
            try { last = shared.ReadInt64(0); }
            finally { gate.ReleaseMutex(); }
        }
        // Only a running stream may reuse a previous observation during contention.
        // A busy mutex never extends the original viewer deadline.
        long age = GetTickCount64() - last;
        return last > 0 && age >= 0 && age < 700 && !Quit.WaitOne(0);
    }

    internal static void StreamVideo(Stream stream, string mode)
    {
        long demand = 0;
        if (!Demand(ref demand)) return;
        status = "Opening " + mode;
        Audio audio = null;
        IntPtr decoder = decoderOpen();
        if (decoder == IntPtr.Zero) throw new InvalidOperationException("Decoder unavailable");
        var done = new ManualResetEvent(false);
        long deadline = GetTickCount64() + 10000;
        // A slow first frame must not look like a disconnected PC to the phone.
        var heartbeat = new Thread(() => {
            try {
                do {
                    if (!Demand(ref demand) || GetTickCount64() >= Interlocked.Read(ref deadline)) break;
                    stream.WriteByte(1);
                } while (!done.WaitOne(250));
            } catch (Exception) { /* The other end closed the connection. */ }
            if (!done.WaitOne(0)) {
                try { stream.Close(); } catch (IOException) { }
            }
        });
        heartbeat.Start();
        try {
            stream.ReadTimeout = 11000;
            var header = new byte[13];
            var bytes = new byte[4 * 1024 * 1024];
            long last = GetTickCount64();
            int frames = 0;
            while (true) {
                long now = GetTickCount64();
                Network.Read(stream, header, 13);
                int size = IPAddress.NetworkToHostOrder(BitConverter.ToInt32(header, 0));
                long pts = IPAddress.NetworkToHostOrder(BitConverter.ToInt64(header, 4));
                if (size >= -1920 && size < 0 && (size & 1) == 0) {
                    Network.Read(stream, bytes, -size);
                    if (audio == null) audio = new Audio();
                    audio.Push(bytes, -size);
                    continue;
                }
                if (size <= 0 || size > bytes.Length || header[12] > 7) throw new InvalidDataException();
                Network.Read(stream, bytes, size);
                int n = decoderFeed(decoder, bytes, size, pts, (header[12] & 3) * 90, header[12] >> 2);
                if (n < 0) throw new InvalidDataException("Decoder error " + n.ToString("X8"));
                if (n > 0) Interlocked.Exchange(ref deadline, GetTickCount64() + 4000);
                frames += n;
                if (now - last >= 1000) {
                    status = mode + "  " + Math.Round(1000d * frames / (now - last)) + " fps";
                    frames = 0;
                    last = now;
                }
            }
        } finally {
            done.Set();
            heartbeat.Join();
            done.Dispose();
            if (audio != null) audio.Dispose();
            decoderClose(decoder);
        }
    }

    static void Run(bool auto)
    {
        long last = GetTickCount64();
        while (!Quit.WaitOne(0)) {
            bool pair = pairRequested;
            pairRequested = false;
            if (pair || Demand()) {
                status = pair ? "Pairing via USB" : "Waiting for phone";
                try {
                    bool usb = false;
                    bool wireless = !pair && Network.WirelessAdb;
                    try { usb = Network.Usb(pair, wireless); }
                    catch (IOException) { }
                    catch (SocketException) { }
                    if (!usb && pair) status = "Connect one USB phone and choose Wi-Fi";
                    else if (!usb && wireless) status = "Waiting for wireless ADB";
                    else if (!usb && Demand()) Network.Wifi();
                } catch (Exception ex) {
                    status = "Reconnect: " + ex.GetType().Name;
                }
                last = GetTickCount64();
                if (!pair && !Demand()) status = "Ready";
                Quit.WaitOne(350);
            } else {
                if (auto && !usingMenu && GetTickCount64() - last > 4500) break;
                Quit.WaitOne(150);
            }
        }
        Quit.Set();
    }

    static void ShowSyncResult(bool success)
    {
        MessageBox.Show(success
            ? "Camera name updated. Reopen your video app to refresh its camera list."
            : "Open Lensvia on your USB phone, or enable the webcam on an older or paired phone. Check the connection and try again.",
            "Lensvia");
    }

    [STAThread]
    static void Main(string[] args)
    {
        if (NameWatch.Handle(args)) return;
        Application.EnableVisualStyles();
        if (Array.IndexOf(args, "--sync-name") >= 0) {
            ShowSyncResult(Network.SyncName());
            return;
        }
        bool auto = Array.IndexOf(args, "--auto") >= 0;
        bool first;
        using (var single = new Mutex(true, Instance, out first)) {
            if (!first) return;
            using (gate = new Mutex(false, @"Local\SeliaCam.Mutex.v1"))
            using (var memory = MemoryMappedFile.CreateOrOpen(@"Local\SeliaCam.v1", StopOffset + 8))
            using (shared = memory.CreateViewAccessor())
            using (var menu = new ContextMenuStrip())
            using (var icon = new NotifyIcon())
            using (var timer = new System.Windows.Forms.Timer()) {
                icon.Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
                icon.Text = "Lensvia";
                menu.Items.Add("Lensvia").Enabled = false;
                menu.Items.Add("Sync camera name", null, async (s, e) => {
                    if (usingMenu) return;
                    usingMenu = true;
                    try {
                        bool ok = await System.Threading.Tasks.Task.Run(() => Network.SyncName());
                        if (!Quit.WaitOne(0)) ShowSyncResult(ok);
                    } finally { usingMenu = false; }
                });
                menu.Items.Add("Pair Wi-Fi via USB", null, (s, e) => pairRequested = true);
                menu.Items.Add("Pair manually", null, (s, e) => {
                    if (usingMenu) return;
                    usingMenu = true;
                    try { Network.PairManually(); } finally { usingMenu = false; }
                });
                var wireless = new ToolStripMenuItem("Use connected wireless ADB");
                wireless.Click += (s, e) => {
                    Network.ToggleWirelessAdb();
                    wireless.Checked = Network.WirelessAdb;
                };
                menu.Items.Add(wireless);
                menu.Items.Add("Forget Wi-Fi", null, (s, e) => {
                    Network.Forget();
                    status = "Wi-Fi pairing removed";
                });
                menu.Items.Add("Exit", null, (s, e) => StopCurrentGraphs());
                icon.ContextMenuStrip = menu;
                icon.Visible = true;
                var worker = new Thread(() => Run(auto));
                worker.Start();
                timer.Interval = 250;
                timer.Tick += (s, e) => {
                    if (Quit.WaitOne(0)) Application.ExitThread();
                    else icon.Text = menu.Items[0].Text = "Lensvia | " + status;
                };
                timer.Start();
                Application.Run();
                Quit.Set();
                worker.Join();
                icon.Visible = false;
            }
        }
    }
}
