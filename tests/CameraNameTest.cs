using System;
using System.Linq;
using System.Windows.Forms;

// Use a synthetic ADB response and a private in-memory store. No camera, registry or phone access.
internal static class CameraNameTest
{
    static void Check(bool success)
    {
        if (!success) throw new Exception("Camera name check failed");
    }

    [STAThread]
    static void Main()
    {
        const string phone = "test1    device usb:1-1 product:demo model:Example_Phone device:demo transport_id:1\n";
        Check(CameraName.Model(phone) == "Example Phone");
        Check(CameraName.Model("emulator-5554 device model:Emulator\n" + phone) == "Example Phone");
        Check(CameraName.Model("test2 unauthorized model:Other\n" + phone) == "Example Phone");
        Check(CameraName.Model(phone + "test2 device model:Other\n") == null);
        Check(CameraName.Model(phone + "test2 device\n") == null);
        Check(CameraName.Model(phone + "192.168.1.2:5555 device model:Example_Phone\n") == "Example Phone");
        Check(CameraName.Model("test2 offline model:Other\n") == null);
        Check(CameraName.Model("test1 device product:test\n") == null);
        Check(CameraName.Model("") == null);
        Check(CameraName.Valid("St\u016fl \u2013 Studio \ud83c\udfa5"));
        Check(CameraName.Valid(new string('x', 63)));
        Check(CameraName.Valid("\ud83d\udc68\u200d\ud83d\udcbb Desk"));
        Check(!CameraName.Valid("\u200d"));
        foreach (var bad in new[] { null, " ", "a\nb", "a\u0000b", "a\u202eb", "\ud800", new string('x',64) })
            Check(!CameraName.Valid(bad));

        Application.SetUnhandledExceptionMode(UnhandledExceptionMode.ThrowException);
        Application.EnableVisualStyles();
        string saved = null;
        using (var form = CameraName.Editor("Office", () => CameraName.Model(phone), value => saved = value)) {
            form.ShowInTaskbar = false;
            form.Opacity = 0;
            form.Shown += async (s, e) => {
                var name = form.Controls.OfType<TextBox>().Single();
                var buttons = form.Controls.OfType<Button>();
                Check(name.Text == "Office");
                buttons.Single(b => b.Text == "Use phone model").PerformClick();
                for (int i = 0; !name.Enabled && i < 100; i++) await System.Threading.Tasks.Task.Delay(10);
                Check(name.Text == "Example Phone");
                buttons.Single(b => b.Text == "SeliaCam").PerformClick();
                Check(name.Text == "SeliaCam");
                name.Text = "   ";
                ((Button)form.AcceptButton).PerformClick();
                Check(saved == null);
                name.Text = "  Studio  ";
                ((Button)form.AcceptButton).PerformClick();
            };
            Check(form.ShowDialog() == DialogResult.OK && saved == "Studio");
        }
        Console.WriteLine("PASS: model detection, ambiguity, Unicode, name editor and save");
    }
}
