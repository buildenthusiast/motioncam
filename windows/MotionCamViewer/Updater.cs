using System.Diagnostics;
using System.Net.Http.Headers;
using System.Reflection;
using System.Text.Json;

namespace MotionCamViewer;

/// <summary>Обновяване от GitHub Releases: изданията са v1.0.N и съдържат MotionCamViewer.exe.</summary>
public static class Updater
{
    public const string Repo = "buildenthusiast/motioncam";
    const string AssetName = "MotionCamViewer.exe";

    public record Release(int Build, string Version, string Url, string Notes);

    public static Version Current => Assembly.GetExecutingAssembly().GetName().Version ?? new Version(1, 0, 0);
    public static string CurrentText => $"{Current.Major}.{Current.Minor}.{Current.Build}";

    static HttpClient NewClient()
    {
        var c = new HttpClient { Timeout = TimeSpan.FromMinutes(5) };
        c.DefaultRequestHeaders.UserAgent.Add(new ProductInfoHeaderValue("MotionCamViewer", CurrentText));
        c.DefaultRequestHeaders.Accept.Add(new MediaTypeWithQualityHeaderValue("application/vnd.github+json"));
        return c;
    }

    public static async Task<Release> LatestAsync()
    {
        using var c = NewClient();
        using var resp = await c.GetAsync($"https://api.github.com/repos/{Repo}/releases/latest");
        if (!resp.IsSuccessStatusCode) return null;
        using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync());
        var root = doc.RootElement;
        var tag = root.GetProperty("tag_name").GetString() ?? "";
        if (!int.TryParse(tag.Substring(tag.LastIndexOf('.') + 1), out var build)) return null;
        foreach (var a in root.GetProperty("assets").EnumerateArray())
        {
            if (a.GetProperty("name").GetString() == AssetName)
            {
                var notes = root.TryGetProperty("body", out var b) ? b.GetString() ?? "" : "";
                return new Release(build, tag.TrimStart('v'), a.GetProperty("browser_download_url").GetString(), notes);
            }
        }
        return null;
    }

    public static bool IsNewer(Release r) => r != null && r.Build > Current.Build;

    /// <summary>Тегли новия exe до стария и пуска скрипт, който ги разменя, след като програмата се затвори.</summary>
    public static async Task DownloadAndRestartAsync(Release r)
    {
        var exe = Environment.ProcessPath!;
        var newFile = exe + ".new";
        using (var c = NewClient())
        using (var s = await c.GetStreamAsync(r.Url))
        using (var f = File.Create(newFile))
        {
            await s.CopyToAsync(f);
        }
        if (new FileInfo(newFile).Length < 1_000_000) throw new IOException("Изтегленият файл е твърде малък");

        var pid = Environment.ProcessId;
        var script = Path.Combine(Path.GetTempPath(), "motioncam_update.cmd");
        File.WriteAllText(script,
            "@echo off\r\n" +
            ":wait\r\n" +
            "timeout /t 1 /nobreak >nul\r\n" +
            $"tasklist /fi \"PID eq {pid}\" | find \"{pid}\" >nul && goto wait\r\n" +
            $"move /y \"{newFile}\" \"{exe}\" >nul\r\n" +
            $"start \"\" \"{exe}\" --updated --tray\r\n" +
            "del \"%~f0\"\r\n");
        Process.Start(new ProcessStartInfo("cmd.exe", $"/c \"{script}\"")
        {
            CreateNoWindow = true,
            WindowStyle = ProcessWindowStyle.Hidden,
            UseShellExecute = false,
        });
    }
}
