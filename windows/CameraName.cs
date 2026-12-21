using System;
using System.Text;
using System.IO;
using System.Text.RegularExpressions;
using Microsoft.Win32;

// Keep the DirectShow moniker stable. Change only the label in the video picker.
internal static class CameraName
{
    const string VideoId = "{3683C252-916C-49B8-BF53-83FBA06748B4}";
    const string Instance = @"Software\Classes\CLSID\{860BB310-5D01-11D0-BD3B-00A0C911CE86}\Instance\" + VideoId;
    const int Limit = 63;

    internal static bool Valid(string name)
    {
        if (String.IsNullOrWhiteSpace(name) || name.Length > Limit ||
            Regex.IsMatch(name, @"[\p{Cc}\p{Cf}\p{Zl}\p{Zp}-[\u200d]]") ||
            String.IsNullOrWhiteSpace(name.Replace("\u200d", ""))) return false;
        for (int i = 0; i < name.Length; i++) {
            if (!Char.IsSurrogate(name[i])) continue;
            if (!Char.IsSurrogatePair(name, i)) return false;
            i++;
        }
        return true;
    }

    internal static string Decode(string response)
    {
        if (!response.StartsWith("NAME ", StringComparison.Ordinal)) throw new InvalidDataException();
        string value = new UTF8Encoding(false, true).GetString(Convert.FromBase64String(response.Substring(5)));
        if (!Valid(value)) throw new InvalidDataException();
        return value;
    }

    internal static void Apply(string response)
    {
        string name = Decode(response);
        using (var key = Registry.CurrentUser.OpenSubKey(Instance, true)) {
            if (key == null || !String.Equals(key.GetValue("CLSID") as string, VideoId,
                    StringComparison.OrdinalIgnoreCase)) throw new IOException("Missing video source");
            if (key.GetValue("FriendlyName") as string != name)
                key.SetValue("FriendlyName", name, RegistryValueKind.String);
        }
    }
}
