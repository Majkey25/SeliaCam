using System;
using System.Threading;
using Microsoft.Win32;

// Separate from the receiver so an idle name sync never creates a capture graph,
// takes the receiver mutex, or reads Wi-Fi pairing credentials.
internal static class NameWatch
{
    const string StopEvent = @"Local\SeliaCam.StopNameWatch.v1";
    const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    const string StartupValue = "SeliaCam USB name";

    static void Stop()
    {
        EventWaitHandle stop;
        if (EventWaitHandle.TryOpenExisting(StopEvent, out stop))
            using (stop) stop.Set();
    }

    internal static bool Handle(string[] args)
    {
        if (args.Length != 1) return false;
        switch (args[0]) {
        case "--stop-name-watch":
            Stop();
            return true;
        case "--disable-name-watch":
            using (var key = Registry.CurrentUser.OpenSubKey(RunKey, true))
                if (key != null) key.DeleteValue(StartupValue, false);
            Stop();
            return true;
        case "--enable-name-watch":
            using (var key = Registry.CurrentUser.CreateSubKey(RunKey))
                key.SetValue(StartupValue, "\"" + System.Windows.Forms.Application.ExecutablePath + "\" --watch-name");
            break;
        case "--watch-name":
            break;
        default:
            return false;
        }

        bool first;
        using (var stop = new EventWaitHandle(false, EventResetMode.ManualReset, StopEvent, out first)) {
            if (!first) return true;
            bool startServer = true;
            int delay = 1000;
            do {
                bool connected = Network.RefreshUsbLabel(startServer);
                startServer = false;
                delay = connected ? 3000 : Math.Min(10000, delay * 2);
            } while (!stop.WaitOne(delay));
        }
        return true;
    }
}
