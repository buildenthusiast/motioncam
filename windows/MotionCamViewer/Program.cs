namespace MotionCamViewer;

static class Program
{
    public const string ShowEventName = "MotionCamViewer_Show";
    const string MutexName = "MotionCamViewer_Single";

    [STAThread]
    static void Main(string[] args)
    {
        ApplicationConfiguration.Initialize();

        // Вече работи: показваме прозореца му.
        if (Mutex.TryOpenExisting(MutexName, out var existing))
        {
            existing.Dispose();
            try { EventWaitHandle.OpenExisting(ShowEventName).Set(); } catch { }
            return;
        }

        var portable = args.Contains("--portable");
        if (!portable && !Installer.IsInstalled)
        {
            if (Installer.InstallAndRelaunch()) return;
        }

        using var mutex = new Mutex(true, MutexName, out var first);
        if (!first)
        {
            try { EventWaitHandle.OpenExisting(ShowEventName).Set(); } catch { }
            return;
        }

        var startHidden = args.Contains("--tray");
        Application.Run(new MainForm(startHidden, args.Contains("--updated")));
        GC.KeepAlive(mutex);
    }
}
