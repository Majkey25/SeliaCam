using System;
using System.Text;
using System.IO;

internal static class CameraNameTest
{
    static void Check(bool success)
    {
        if (!success) throw new Exception("Camera name check failed");
    }

    static void Main()
    {
        Check(CameraName.Valid("St\u016fl \u2013 Studio \ud83c\udfa5"));
        Check(CameraName.Valid(new string('x', 63)));
        Check(CameraName.Valid(new string('x', 61) + "\ud83c\udfa5"));
        Check(!CameraName.Valid(new string('x', 62) + "\ud83c\udfa5"));
        Check(CameraName.Valid("\ud83d\udc68\u200d\ud83d\udcbb Desk"));
        Check(!CameraName.Valid("\u200d"));
        foreach (var bad in new[] { null, " ", "a\nb", "a\u0000b", "a\u202eb", "\ud800", new string('x',64) })
            Check(!CameraName.Valid(bad));

        const string custom = "Studio \u017d";
        Check(CameraName.Decode("NAME " + Convert.ToBase64String(Encoding.UTF8.GetBytes(custom))) == custom);
        foreach (var reply in new[] { "USB", "NAME ", "NAME YQpi", "NAME AA==" }) {
            try { CameraName.Decode(reply); throw new Exception("Invalid reply accepted"); }
            catch (InvalidDataException) {}
        }
        Console.WriteLine("PASS: Unicode camera names and metadata validation");
    }
}
