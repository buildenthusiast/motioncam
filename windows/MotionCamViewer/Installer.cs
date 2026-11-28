using System.Diagnostics;
using Microsoft.Win32;

namespace MotionCamViewer;

/// <summary>
/// При първо пускане програмата се копира в %LOCALAPPDATA%\Programs\MotionCamViewer,
/// прави икони на работния плот и в менюто „Старт“ и се пуска с Windows.
/// Оттам може да се обновява сама, без права на администратор.
/// </summary>
public static class Installer
{
    const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    const string RunName = "MotionCamViewer";

    public static string InstallDir => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", "MotionCamViewer");
    public static string InstalledExe => Path.Combine(InstallDir, "MotionCamViewer.exe");

    public static bool IsInstalled =>
        string.Equals(Path.GetFullPath(Environment.ProcessPath!), Path.GetFullPath(InstalledExe), StringComparison.OrdinalIgnoreCase);

    /// <summary>Връща true, ако инсталираното копие е пуснато и тази програма трябва да спре.</summary>
    public static bool InstallAndRelaunch()
    {
        try
        {
            Directory.CreateDirectory(InstallDir);
            // Ако вече има стара инсталация и тя работи, тя ще бъде затворена от потребителя; копираме отгоре.
            File.Copy(Environment.ProcessPath!, InstalledExe, true);
            CreateShortcut(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), "MotionCam.lnk"));
            CreateShortcut(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), "MotionCam.lnk"));
            SetAutostart(true);
            Process.Start(new ProcessStartInfo(InstalledExe) { UseShellExecute = true });
            return true;
        }
        catch (Exception ex)
        {
            MessageBox.Show("Не успях да инсталирам програмата:\n" + ex.Message + "\n\nЩе работи от текущата папка.", "MotionCam",
                MessageBoxButtons.OK, MessageBoxIcon.Warning);
            return false;
        }
    }

    static void CreateShortcut(string lnk)
    {
        // WScript.Shell чрез PowerShell - без допълнителни библиотеки.
        string Esc(string s) => s.Replace("'", "''");
        var ps = $"$s=(New-Object -ComObject WScript.Shell).CreateShortcut('{Esc(lnk)}');" +
                 $"$s.TargetPath='{Esc(InstalledExe)}';$s.WorkingDirectory='{Esc(InstallDir)}';" +
                 $"$s.IconLocation='{Esc(InstalledExe)},0';$s.Description='MotionCam - камера с движение';$s.Save()";
        var p = Process.Start(new ProcessStartInfo("powershell.exe", $"-NoProfile -ExecutionPolicy Bypass -Command \"{ps}\"")
        {
            CreateNoWindow = true,
            UseShellExecute = false,
            WindowStyle = ProcessWindowStyle.Hidden,
        });
        p?.WaitForExit(15000);
    }

    public static bool Autostart
    {
        get
        {
            using var k = Registry.CurrentUser.OpenSubKey(RunKey);
            return k?.GetValue(RunName) != null;
        }
    }

    public static void SetAutostart(bool on)
    {
        using var k = Registry.CurrentUser.CreateSubKey(RunKey);
        var exe = IsInstalled ? Environment.ProcessPath! : InstalledExe;
        if (on) k.SetValue(RunName, $"\"{exe}\" --tray");
        else k.DeleteValue(RunName, false);
    }
}
