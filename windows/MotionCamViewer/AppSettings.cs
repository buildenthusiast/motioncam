using System.Text.Json;

namespace MotionCamViewer;

/// <summary>Настройките се пазят в %APPDATA%\MotionCamViewer\settings.json.</summary>
public class AppSettings
{
    public string Phone { get; set; } = "";
    public bool Notify { get; set; } = true;
    public bool AutoUpdate { get; set; } = true;
    public bool StartHiddenHintShown { get; set; }

    public static string Folder => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "MotionCamViewer");
    static string FilePath => Path.Combine(Folder, "settings.json");

    public static AppSettings Load()
    {
        try
        {
            if (File.Exists(FilePath))
                return JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(FilePath)) ?? new AppSettings();
        }
        catch { }
        return new AppSettings();
    }

    public void Save()
    {
        try
        {
            Directory.CreateDirectory(Folder);
            File.WriteAllText(FilePath, JsonSerializer.Serialize(this, new JsonSerializerOptions { WriteIndented = true }));
        }
        catch { }
    }
}
