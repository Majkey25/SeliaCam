using System;
using System.IO;
using System.Text;

// No registry, ADB server or camera is used.
static class Receiver
{
    public const string Folder = ".";
    public static readonly string Instance = @"Local\SeliaCam.Test." + Guid.NewGuid().ToString("N");
    public static string status;
    public static bool viewer;
    public static bool Demand() { return viewer; }
    public static void StreamVideo(Stream stream, string mode) { throw new Exception("Unexpected capture"); }
}

static class NameTransportTest
{
    sealed class ScriptedAdb : MemoryStream
    {
        public readonly StringBuilder Sent = new StringBuilder();
        public ScriptedAdb(string replies) : base(Encoding.ASCII.GetBytes(replies)) {}
        public override void Write(byte[] data, int offset, int count) {
            Sent.Append(Encoding.ASCII.GetString(data, offset, count));
        }
    }

    static string Command(string text) { return text.Length.ToString("x4") + text; }

    static void Main()
    {
        using (var receiver = new System.Threading.Mutex(false, Receiver.Instance))
            if (!NameWatch.ReceiverRunning()) throw new Exception("Active receiver not detected");
        if (NameWatch.ReceiverRunning()) throw new Exception("Leaked receiver handle");
        string transport = Command("host:transport-usb");
        string endpoint = Command("localabstract:com.majkeylab.seliacam.name.v1");
        using (var stream = new ScriptedAdb("OKAYOKAYNAME U2VsaWFDYW0=\n")) {
            Receiver.viewer = true;
            if (CameraName.Decode(Network.ReadUsbLabel(stream)) != "SeliaCam" ||
                    stream.Sent.ToString() != transport + endpoint + "N") throw new Exception("Unexpected name probe");
            Receiver.viewer = false;
            foreach (var command in new[] { "S", "W", "synthetic-token" })
                if (Network.RequestVideo(stream, command)) throw new Exception("No demand");
            if (stream.Sent.ToString() != transport + endpoint + "N") throw new Exception("Activation after exit");
            Receiver.viewer = true;
            if (!Network.RequestVideo(stream, "S") || stream.Sent.ToString() != transport + endpoint + "NS")
                throw new Exception("Active viewer rejected");
        }
        foreach (var reply in new[] { "FAIL", "OKAYFAIL" }) {
            using (var stream = new ScriptedAdb(reply)) {
                try { Network.ReadUsbLabel(stream); throw new Exception("Missing device accepted"); }
                catch (IOException) {}
                if (stream.Sent.ToString() != (reply == "FAIL" ? transport : transport + endpoint))
                    throw new Exception("Unexpected fallback");
            }
        }
        Console.WriteLine("PASS: USB metadata only, missing transport, no activation after demand expires");
    }
}
