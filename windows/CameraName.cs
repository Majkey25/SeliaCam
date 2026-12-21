using System;
using System.Drawing;
using System.IO;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Win32;

// Keep the DirectShow moniker stable. Change only the label in the video picker.
internal static class CameraName
{
    const string DefaultName = "SeliaCam";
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

    internal static string Model(string devices)
    {
        string model = null;
        foreach (string row in devices.Split('\n')) {
            var phone = Regex.Match(row, @"^(?!emulator-)\S+\s+device(?:\s+(.*))?$");
            if (!phone.Success) continue;
            string next = Regex.Match(phone.Groups[1].Value, @"(?:^|\s)model:(\S+)").Groups[1].Value.Replace('_', ' ').Trim();
            // USB and wireless ADB can list the same phone twice. Only suggest an unambiguous label.
            if (!Valid(next) || (model != null && model != next)) return null;
            model = next;
        }
        return model;
    }

    static string Registration(string name)
    {
        using (var key = Registry.CurrentUser.OpenSubKey(Instance, name != null)) {
            if (key == null || !String.Equals(key.GetValue("CLSID") as string, VideoId,
                    StringComparison.OrdinalIgnoreCase)) throw new IOException("Missing video source");
            if (name != null) key.SetValue("FriendlyName", name, RegistryValueKind.String);
            return key.GetValue("FriendlyName") as string;
        }
    }

    internal static Form Editor(string current, Func<string> detect, Action<string> save)
    {
        var dialog = new Form {
            Text = "SeliaCam", ClientSize = new Size(432, 260), StartPosition = FormStartPosition.CenterScreen,
            MaximizeBox = false, MinimizeBox = false, FormBorderStyle = FormBorderStyle.FixedDialog,
            Font = new Font("Segoe UI", 9.5f), BackColor = Color.White, AutoScaleMode = AutoScaleMode.Dpi
        };
        var name = new TextBox { Left = 22, Top = 62, Width = 388, MaxLength = Limit,
            Text = Valid(current) ? current : DefaultName, AccessibleName = "Camera name" };
        var reset = new Button { Left = 21, Top = 98, Width = 116, Height = 32, Text = DefaultName };
        var model = new Button { Left = 144, Top = 98, Width = 157, Height = 32, Text = "Use phone model" };
        var hint = new Label { Left = 21, Top = 143, Width = 392, Height = 52, ForeColor = Color.FromArgb(68, 87, 88),
            Text = "Restart your video app after saving to see the new name. The audio source stays SeliaCam Audio." };
        var cancel = new Button { Left = 210, Top = 206, Width = 96, Height = 34, Text = "Cancel", DialogResult = DialogResult.Cancel };
        var apply = new Button { Left = 314, Top = 206, Width = 98, Height = 34, Text = "Save" };
        dialog.Controls.AddRange(new Control[] {
            new Label { Left = 19, Top = 17, Width = 398, Height = 37, Text = "Camera name in Windows",
                Font = new Font("Segoe UI", 14, FontStyle.Bold), ForeColor = Color.FromArgb(8, 99, 83) },
            name, reset, model, hint, cancel, apply
        });
        dialog.AcceptButton = apply;
        dialog.CancelButton = cancel;
        reset.Click += (s, e) => { name.Text = DefaultName; name.Focus(); name.SelectAll(); };
        model.Click += async (s, e) => {
            model.Enabled = reset.Enabled = apply.Enabled = name.Enabled = false;
            hint.Text = "Checking connected ADB devices...";
            string value = null;
            try { value = await Task.Run(detect); }
            catch (Exception) { /* Model lookup is optional if ADB is unavailable. */ }
            if (dialog.IsDisposed) return;
            model.Enabled = reset.Enabled = apply.Enabled = name.Enabled = true;
            if (value == null) {
                hint.Text = "Connect one authorized ADB phone and try again, or type a name above.";
            } else {
                name.Text = value;
                hint.Text = "Save this model name or edit it first. Restart your video app after saving.";
            }
            name.Focus();
            name.SelectAll();
        };
        apply.Click += (s, e) => {
            string value = name.Text.Trim();
            if (!Valid(value)) {
                hint.Text = "Enter a visible, single-line name of up to 63 characters.";
                name.Focus();
                return;
            }
            try { save(value); }
            catch (Exception) {
                hint.Text = "Could not update the camera. Run Install.cmd for this Windows account and try again.";
                return;
            }
            dialog.DialogResult = DialogResult.OK;
        };
        return dialog;
    }

    internal static void Show()
    {
        string current;
        try { current = Registration(null); }
        catch (Exception) {
            MessageBox.Show("Run Install.cmd for this account before naming the camera.", DefaultName);
            return;
        }
        using (var editor = Editor(current, Network.PhoneModel, value => Registration(value)))
            editor.ShowDialog();
    }
}
