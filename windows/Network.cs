using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Windows.Forms;

internal static class Network
{
    [DllImport("kernel32.dll")]
    static extern long GetTickCount64();

    static readonly string PairFile = Path.Combine(Receiver.Folder, "phone.bin");
    static readonly object PairLock = new object();
    static long lastStart = -10000;
    static volatile bool wirelessAdb;
    public static bool WirelessAdb { get { return wirelessAdb; } }

    public static void ToggleWirelessAdb()
    {
        wirelessAdb = !wirelessAdb;
        Receiver.status = wirelessAdb ? "Wireless ADB on next connection" : "USB on next connection";
    }

    public static void Forget()
    {
        lock (PairLock) File.Delete(PairFile);
    }

    static void Send(Stream stream, string text)
    {
        byte[] data = Encoding.ASCII.GetBytes(text);
        stream.Write(data, 0, data.Length);
    }

    public static void Read(Stream stream, byte[] data, int length)
    {
        int n;
        for (int i = 0; i < length; i += n) {
            n = stream.Read(data, i, length - i);
            if (n == 0) throw new EndOfStreamException();
        }
    }

    static string Line(Stream stream)
    {
        var line = new StringBuilder();
        while (line.Length < 270) {
            int b = stream.ReadByte();
            if (b == 10) return line.ToString();
            if (b < 32 || b > 126) break;
            line.Append((char)b);
        }
        throw new InvalidDataException();
    }

    static void Adb(Stream stream, string command)
    {
        Send(stream, command.Length.ToString("x4") + command);
        var bytes = new byte[4];
        Read(stream, bytes, 4);
        if (Encoding.ASCII.GetString(bytes) != "OKAY") throw new IOException("ADB device unavailable");
    }

    static void StartAdb()
    {
        if (GetTickCount64() - lastStart < 10000) return;
        lastStart = GetTickCount64();
        string config = Path.Combine(Receiver.Folder, "adb.path");
        if (!File.Exists(config)) return;
        string path = File.ReadAllText(config).Trim();
        if (!Path.IsPathRooted(path) || !File.Exists(path) ||
            !String.Equals(Path.GetFileName(path), "adb.exe", StringComparison.OrdinalIgnoreCase)) return;
        try {
            using (var process = Process.Start(new ProcessStartInfo(path, "start-server") {
                UseShellExecute = false, CreateNoWindow = true
            })) process.WaitForExit(2000);
        } catch (System.ComponentModel.Win32Exception ex) {
            // A missing or blocked ADB executable must not prevent paired network connections.
            throw new IOException("ADB unavailable", ex);
        }
    }

    static bool PrivateIPv4(string address)
    {
        IPAddress ip;
        if (!IPAddress.TryParse(address, out ip) || ip.AddressFamily != AddressFamily.InterNetwork
                || ip.ToString() != address) return false;
        var a = ip.GetAddressBytes();
        return a[0] == 10 || (a[0] == 192 && a[1] == 168) || (a[0] == 172 && a[1] >= 16 && a[1] <= 31);
    }

    static TcpClient Connect(IPAddress address, int port, int timeout)
    {
        var client = new TcpClient();
        try {
            IAsyncResult result = client.BeginConnect(address, port, null, null);
            using (var wait = result.AsyncWaitHandle) {
                if (!wait.WaitOne(timeout)) throw new IOException("Connection timed out");
                client.EndConnect(result);
            }
            client.NoDelay = true;
            client.ReceiveTimeout = 4000;
            client.SendTimeout = 1200;
            return client;
        } catch {
            client.Close();
            throw;
        }
    }

    static TcpClient AdbServer()
    {
        try { return Connect(IPAddress.Loopback, 5037, 250); }
        catch (Exception ex) {
            if (!(ex is SocketException || ex is IOException)) throw;
            StartAdb();
            return Connect(IPAddress.Loopback, 5037, 250);
        }
    }

    // Only select an already connected phone. Never enable TCP debugging or choose an emulator.
    static string WirelessSerial()
    {
        using (var client = AdbServer()) {
            var stream = client.GetStream();
            Adb(stream, "host:devices");
            var header = new byte[4];
            Read(stream, header, 4);
            var devices = new byte[Convert.ToUInt16(Encoding.ASCII.GetString(header), 16)];
            Read(stream, devices, devices.Length);
            string selected = null;
            foreach (string row in Encoding.ASCII.GetString(devices).Split('\n')) {
                string[] fields = row.Split('\t');
                if (fields.Length != 2 || fields[1] != "device") continue;
                string serial = fields[0];
                var parts = serial.Split(':');
                if (!Regex.IsMatch(serial, @"^[\w.-]+\._adb-tls-connect\._tcp\.?$")
                        && !(parts.Length == 2 && PrivateIPv4(parts[0]) && Regex.IsMatch(parts[1], "^[0-9]{1,5}$"))) continue;
                if (selected != null) throw new IOException("Multiple wireless ADB devices");
                selected = serial;
            }
            if (selected == null) throw new IOException("No wireless ADB phone");
            return selected;
        }
    }

    static bool ValidPair(string[] fields)
    {
        return fields.Length == 4 && fields[0] == "PAIR" && PrivateIPv4(fields[1]) &&
            fields[2].Length == 44 && fields[3].Length == 44 &&
            Convert.FromBase64String(fields[2]).Length == 32 && Convert.FromBase64String(fields[3]).Length == 32;
    }

    static void Save(string reply, string expectedIP, string expectedPin)
    {
        string[] fields = reply.Split(' ');
        if (!ValidPair(fields) || (expectedIP != null && (fields[1] != expectedIP || fields[2] != expectedPin)))
            throw new InvalidDataException();
        lock (PairLock) {
            Directory.CreateDirectory(Receiver.Folder);
            File.WriteAllBytes(PairFile, ProtectedData.Protect(Encoding.ASCII.GetBytes(reply), null, DataProtectionScope.CurrentUser));
        }
        Receiver.status = "Phone paired";
    }

    const string UsbTransport = "host:transport-usb";
    const string VideoSocket = "localabstract:com.majkeylab.seliacam.v1";
    const string NameSocket = "localabstract:com.majkeylab.seliacam.name.v1";

    // This connection has no capture or pairing command and no network fallback.
    internal static string ReadUsbLabel(Stream stream)
    {
        Adb(stream, UsbTransport);
        Adb(stream, NameSocket);
        Send(stream, "N");
        return Line(stream);
    }

    internal static bool RefreshUsbLabel(bool startServer, bool automatic = false)
    {
        try {
            using (var client = startServer ? AdbServer() : Connect(IPAddress.Loopback, 5037, 250)) {
                client.ReceiveTimeout = 1500;
                string label = ReadUsbLabel(client.GetStream());
                if (automatic && NameWatch.ReceiverRunning()) return false;
                CameraName.Apply(label);
                return true;
            }
        } catch (Exception) { return false; } // Unplugged, older phone or no authorized transport.
    }

    static bool UsbName(string transport)
    {
        TcpClient client;
        try { client = AdbServer(); }
        catch (IOException) { return false; }
        catch (SocketException) { return false; }
        using (client) {
            var stream = client.GetStream();
            try { Adb(stream, transport); }
            catch (IOException) { return false; }
            Adb(stream, VideoSocket);
            Send(stream, "N");
            CameraName.Apply(Line(stream));
            return true;
        }
    }

    static void WifiName(string[] fields)
    {
        WithPhone(fields[1], fields[2], tls => {
            Send(tls, "?" + fields[3]);
            CameraName.Apply(Line(tls));
        });
    }

    // Only metadata requests. Never fall through to video on an older phone.
    public static bool SyncName()
    {
        try {
            if (wirelessAdb) return UsbName("host:transport:" + WirelessSerial());
            if (RefreshUsbLabel(true) || UsbName(UsbTransport)) return true;
            string[] fields = PairedPhone();
            if (fields == null) return false;
            WifiName(fields);
            return true;
        } catch (Exception) { return false; }
    }

    internal static bool RequestVideo(Stream stream, string command)
    {
        if (!Receiver.Demand()) return false;
        Send(stream, command);
        return true;
    }

    public static bool Usb(bool pairOnly, bool remote)
    {
        string transport = remote ? "host:transport:" + WirelessSerial() : UsbTransport;
        try { UsbName(transport); } catch (Exception) { /* Version 1.0 has no name endpoint. */ }
        using (var client = AdbServer()) {
            var stream = client.GetStream();
            Adb(stream, transport);
            Adb(stream, VideoSocket);
            if (pairOnly) Send(stream, "P");
            else if (!RequestVideo(stream, remote ? "W" : "S")) return true;
            string reply = Line(stream);
            if (reply == "USB") {
                if (pairOnly) Receiver.status = "Select Wi-Fi or USB tethering first";
                else Receiver.StreamVideo(stream, remote ? "Wireless ADB" : "USB");
                return true;
            }
            if (remote) throw new InvalidDataException();
            Save(reply, null, null);
            return pairOnly;
        }
    }

    // An unpinned probe may only obtain a fingerprint. Credentials and video require a full pin match.
    static string WithPhone(string address, string pin, Action<SslStream> authenticated)
    {
        if (!PrivateIPv4(address) || (pin == null && authenticated != null)) throw new InvalidDataException();
        string fingerprint = null;
        using (var client = Connect(IPAddress.Parse(address), 47562, 1400))
        using (var tls = new SslStream(client.GetStream(), false, (sender, cert, chain, errors) => {
            if (cert == null) return false;
            using (var sha = SHA256.Create())
                fingerprint = Convert.ToBase64String(sha.ComputeHash(cert.GetRawCertData()));
            return pin == null || fingerprint == pin;
        })) {
            tls.AuthenticateAsClient("SeliaCam", null, SslProtocols.Tls12, false);
            if (fingerprint == null || (pin != null && fingerprint != pin)) throw new AuthenticationException();
            if (authenticated != null) authenticated(tls);
        }
        return fingerprint;
    }

    static string[] PairedPhone()
    {
        string[] fields;
        lock (PairLock) {
            if (!File.Exists(PairFile)) return null;
            fields = Encoding.ASCII.GetString(ProtectedData.Unprotect(File.ReadAllBytes(PairFile),
                null, DataProtectionScope.CurrentUser)).Split(' ');
        }
        return ValidPair(fields) ? fields : null;
    }

    public static void Wifi()
    {
        string[] fields = PairedPhone();
        if (fields == null) return;
        try { WifiName(fields); }
        catch (IOException) { /* Older phones close unknown requests. */ }
        catch (SocketException) { }
        catch (InvalidDataException) { }
        catch (FormatException) { }
        catch (DecoderFallbackException) { }
        catch (UnauthorizedAccessException) { /* Video remains available with a read-only registry. */ }
        catch (System.Security.SecurityException) { }
        WithPhone(fields[1], fields[2], tls => {
            if (!RequestVideo(tls, fields[3])) return;
            string reply = Line(tls);
            if (reply != "WIFI" && reply != "TETHER") throw new InvalidDataException();
            Receiver.StreamVideo(tls, reply == "TETHER" ? "USB tethering" : "Wi-Fi");
        });
    }

    static string ShortPin(string pin)
    {
        string hex = BitConverter.ToString(Convert.FromBase64String(pin), 0, 8).Replace("-", "");
        return hex.Substring(0, 4) + " " + hex.Substring(4, 4) + " " + hex.Substring(8, 4) + " " + hex.Substring(12);
    }

    public static void PairManually()
    {
        using (var dialog = new Form {
            Text = "SeliaCam | Pair over Wi-Fi or USB tethering", ClientSize = new Size(430, 214),
            StartPosition = FormStartPosition.CenterScreen, FormBorderStyle = FormBorderStyle.FixedDialog,
            MinimizeBox = false, MaximizeBox = false, Font = SystemFonts.MessageBoxFont
        }) {
            var ip = new TextBox { Left = 18, Top = 87, Width = 210, MaxLength = 15 };
            var code = new TextBox { Left = 242, Top = 87, Width = 168, MaxLength = 8, UseSystemPasswordChar = true };
            var info = new Label { Left = 18, Top = 120, Width = 390, Height = 40 };
            var pair = new Button { Left = 304, Top = 168, Width = 106, Height = 30, Text = "Verify phone" };
            dialog.Controls.AddRange(new Control[] {
                new Label { Left = 18, Top = 16, Width = 390, Height = 39,
                    Text = "Open pairing on your phone. Enter its IP and one-time PIN, then compare the fingerprint before you approve." },
                new Label { Left = 18, Top = 66, Width = 210, Text = "Phone IP" },
                new Label { Left = 242, Top = 66, Width = 168, Text = "8-digit PIN" },
                ip, code, info, pair
            });
            dialog.AcceptButton = pair;
            pair.Click += async (s, e) => {
                string address = ip.Text.Trim(), digits = code.Text;
                if (!PrivateIPv4(address) || !Regex.IsMatch(digits, "^[0-9]{8}$")) {
                    info.Text = "Check your phone's local IPv4 address and eight digits.";
                    return;
                }
                ip.Enabled = code.Enabled = pair.Enabled = false;
                info.Text = "Checking the phone...";
                try {
                    string pin = await Task.Run(() => WithPhone(address, null, null));
                    if (dialog.IsDisposed) return;
                    if (MessageBox.Show(dialog, "Is this the exact SHA-256 prefix on your phone?\n\n" + ShortPin(pin),
                            "Verify phone", MessageBoxButtons.YesNo, MessageBoxIcon.Question,
                            MessageBoxDefaultButton.Button2) != DialogResult.Yes) {
                        info.Text = "Pairing cancelled. No PIN was sent.";
                        return;
                    }
                    await Task.Run(() => WithPhone(address, pin, tls => {
                        Send(tls, "!" + digits);
                        Save(Line(tls), address, pin);
                    }));
                    if (!dialog.IsDisposed) {
                        MessageBox.Show(dialog, "Paired. Select your camera in your video app.", "SeliaCam");
                        dialog.Close();
                    }
                } catch (Exception) {
                    if (!dialog.IsDisposed) info.Text = "Pairing failed. Check the connection and request a new PIN.";
                } finally {
                    if (!dialog.IsDisposed) ip.Enabled = code.Enabled = pair.Enabled = true;
                }
            };
            dialog.ShowDialog();
        }
    }
}
