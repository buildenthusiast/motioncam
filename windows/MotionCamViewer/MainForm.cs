using System.Drawing.Drawing2D;
using System.Text.Json;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace MotionCamViewer;

/// <summary>
/// Прозорецът показва уеб страницата на телефона (живо видео и записи).
/// Затварянето и смаляването го скриват до часовника; там иконата показва
/// дали телефонът записва и изкарва известие при движение.
/// </summary>
public class MainForm : Form
{
    readonly AppSettings settings = AppSettings.Load();
    readonly WebView2 web = new();
    readonly NotifyIcon tray = new();
    readonly Panel connectPanel = new();
    readonly TextBox addressBox = new();
    readonly Label connectLabel = new();
    readonly HttpClient http = new() { Timeout = TimeSpan.FromSeconds(4) };
    readonly System.Windows.Forms.Timer pollTimer = new() { Interval = 3000 };
    readonly System.Windows.Forms.Timer updateTimer = new() { Interval = 6 * 3600 * 1000 };
    readonly EventWaitHandle showEvent;
    readonly Icon iconIdle, iconRec, iconOff;
    readonly ToolStripMenuItem notifyItem, autostartItem, autoUpdateItem;

    bool startHidden;
    bool reallyExit;
    bool webReady;
    bool online;
    bool polling;
    bool searching;
    string lastRecording;
    DateTime offlineSince = DateTime.MinValue;
    string loadedFor;

    public MainForm(bool startHidden, bool justUpdated)
    {
        this.startHidden = startHidden;
        Text = "MotionCam";
        Icon = MakeIcon(Color.FromArgb(31, 41, 55), Color.FromArgb(239, 68, 68));
        iconIdle = Icon;
        iconRec = MakeIcon(Color.FromArgb(220, 38, 38), Color.White);
        iconOff = MakeIcon(Color.FromArgb(107, 114, 128), Color.FromArgb(156, 163, 175));
        Size = new Size(1280, 820);
        MinimumSize = new Size(640, 420);
        StartPosition = FormStartPosition.CenterScreen;
        BackColor = Color.FromArgb(14, 15, 18);

        // ----- Панел за свързване -----
        connectPanel.Dock = DockStyle.Fill;
        connectPanel.BackColor = BackColor;
        connectLabel.ForeColor = Color.Gainsboro;
        connectLabel.Font = new Font("Segoe UI", 12f);
        connectLabel.AutoSize = false;
        connectLabel.SetBounds(40, 40, 900, 120);
        connectLabel.Text = "Търся телефона в мрежата...";
        addressBox.Font = new Font("Segoe UI", 12f);
        addressBox.SetBounds(40, 170, 300, 30);
        addressBox.PlaceholderText = "192.168.1.50:8080";
        var connectBtn = new Button { Text = "Свържи", Font = new Font("Segoe UI", 11f), ForeColor = Color.White, FlatStyle = FlatStyle.Flat };
        connectBtn.SetBounds(350, 168, 120, 34);
        connectBtn.Click += (_, _) => SetPhone(addressBox.Text.Trim());
        var searchBtn = new Button { Text = "Търси пак", Font = new Font("Segoe UI", 11f), ForeColor = Color.White, FlatStyle = FlatStyle.Flat };
        searchBtn.SetBounds(480, 168, 140, 34);
        searchBtn.Click += async (_, _) => await SearchAsync(true);
        addressBox.KeyDown += (_, e) => { if (e.KeyCode == Keys.Enter) SetPhone(addressBox.Text.Trim()); };
        connectPanel.Controls.AddRange(new Control[] { connectLabel, addressBox, connectBtn, searchBtn });

        web.Dock = DockStyle.Fill;
        web.DefaultBackgroundColor = BackColor;
        Controls.Add(web);
        Controls.Add(connectPanel);
        connectPanel.BringToFront();

        // ----- Икона до часовника -----
        var menu = new ContextMenuStrip();
        menu.Items.Add("Отвори", null, (_, _) => ShowWindow());
        menu.Items.Add("На живо", null, (_, _) => { ShowWindow(); ShowTab("live"); });
        menu.Items.Add("Записи", null, (_, _) => { ShowWindow(); ShowTab("clips"); });
        menu.Items.Add(new ToolStripSeparator());
        notifyItem = new ToolStripMenuItem("Известие при движение") { Checked = settings.Notify, CheckOnClick = true };
        notifyItem.CheckedChanged += (_, _) => { settings.Notify = notifyItem.Checked; settings.Save(); };
        menu.Items.Add(notifyItem);
        autostartItem = new ToolStripMenuItem("Стартирай с Windows") { Checked = SafeAutostart(), CheckOnClick = true };
        autostartItem.CheckedChanged += (_, _) => { try { Installer.SetAutostart(autostartItem.Checked); } catch { } };
        menu.Items.Add(autostartItem);
        autoUpdateItem = new ToolStripMenuItem("Обновявай автоматично") { Checked = settings.AutoUpdate, CheckOnClick = true };
        autoUpdateItem.CheckedChanged += (_, _) => { settings.AutoUpdate = autoUpdateItem.Checked; settings.Save(); };
        menu.Items.Add(autoUpdateItem);
        menu.Items.Add("Смени телефона...", null, (_, _) => { ShowWindow(); ShowConnect("Напиши адреса на телефона (виждаш го в приложението) или натисни „Търси пак“."); });
        menu.Items.Add("Провери за нова версия", null, async (_, _) => await CheckUpdateAsync(true));
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add($"Версия {Updater.CurrentText}", null).Enabled = false;
        menu.Items.Add("Изход", null, (_, _) => { reallyExit = true; Close(); });
        tray.ContextMenuStrip = menu;
        tray.Icon = iconOff;
        tray.Text = "MotionCam";
        tray.Visible = true;
        tray.DoubleClick += (_, _) => ShowWindow();
        tray.MouseClick += (_, e) => { if (e.Button == MouseButtons.Left) ShowWindow(); };
        tray.BalloonTipClicked += (_, _) => { ShowWindow(); ShowTab(lastRecording != null ? "live" : "clips"); };

        // Втори старт на програмата показва този прозорец.
        showEvent = new EventWaitHandle(false, EventResetMode.AutoReset, Program.ShowEventName);
        var t = new Thread(() =>
        {
            while (true)
            {
                showEvent.WaitOne();
                try { BeginInvoke(new Action(ShowWindow)); } catch { }
            }
        }) { IsBackground = true };
        t.Start();

        pollTimer.Tick += async (_, _) => await PollAsync();
        updateTimer.Tick += async (_, _) => await CheckUpdateAsync(false);

        if (justUpdated)
            tray.ShowBalloonTip(4000, "MotionCam", $"Обновено до версия {Updater.CurrentText}", ToolTipIcon.Info);
    }

    static bool SafeAutostart() { try { return Installer.Autostart; } catch { return false; } }

    protected override void SetVisibleCore(bool value)
    {
        // При пускане с Windows започва скрит до часовника.
        if (startHidden && !IsHandleCreated)
        {
            CreateHandle();
            value = false;
            OnLoad(EventArgs.Empty);
        }
        base.SetVisibleCore(value);
    }

    bool loaded;
    protected override async void OnLoad(EventArgs e)
    {
        if (loaded) return;
        loaded = true;
        base.OnLoad(e);
        try
        {
            var env = await CoreWebView2Environment.CreateAsync(null, Path.Combine(AppSettings.Folder, "WebView2"));
            await web.EnsureCoreWebView2Async(env);
            web.CoreWebView2.Settings.IsStatusBarEnabled = false;
            web.CoreWebView2.Settings.AreDevToolsEnabled = false;
            webReady = true;
        }
        catch (Exception ex)
        {
            ShowConnect("Липсва Microsoft Edge WebView2 Runtime. Изтегли го от\nhttps://go.microsoft.com/fwlink/p/?LinkId=2124703\nи пусни програмата пак.\n\n" + ex.Message);
        }
        pollTimer.Start();
        updateTimer.Start();
        if (string.IsNullOrEmpty(settings.Phone)) await SearchAsync(true);
        else await PollAsync();
        _ = Task.Delay(15000).ContinueWith(_ => BeginInvoke(new Action(async () => await CheckUpdateAsync(false))));
    }

    // ---------- Свързване ----------

    void ShowConnect(string text)
    {
        connectLabel.Text = text;
        addressBox.Text = settings.Phone;
        connectPanel.Visible = true;
        connectPanel.BringToFront();
    }

    void SetPhone(string addr)
    {
        if (string.IsNullOrWhiteSpace(addr)) return;
        addr = addr.Replace("http://", "").Replace("https://", "").TrimEnd('/');
        if (!addr.Contains(':')) addr += ":8080";
        settings.Phone = addr;
        settings.Save();
        loadedFor = null;
        _ = PollAsync();
    }

    async Task SearchAsync(bool showPanel)
    {
        if (searching) return;
        searching = true;
        try
        {
            if (showPanel) ShowConnect("Търся телефона в мрежата...");
            var found = await Discovery.FindAsync();
            if (found != null)
            {
                SetPhone(found);
            }
            else if (showPanel || !online)
            {
                ShowConnect("Не намерих телефона.\n\n• Приложението MotionCam на телефона трябва да е включено.\n• Телефонът и компютърът трябва да са в една и съща мрежа.\n" +
                            "• Ако пак не става, напиши адреса, който се вижда в приложението:");
            }
        }
        finally { searching = false; }
    }

    // ---------- Състояние ----------

    async Task PollAsync()
    {
        if (polling || string.IsNullOrEmpty(settings.Phone)) return;
        polling = true;
        try
        {
            var json = await http.GetStringAsync($"http://{settings.Phone}/api/status");
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            var rec = root.GetProperty("recording").ValueKind == JsonValueKind.String ? root.GetProperty("recording").GetString() : null;
            var camera = root.GetProperty("camera").GetBoolean();
            var battery = root.GetProperty("battery").GetInt32();
            online = true;
            offlineSince = DateTime.MinValue;

            if (webReady && loadedFor != settings.Phone)
            {
                loadedFor = settings.Phone;
                web.CoreWebView2.Navigate($"http://{settings.Phone}/");
            }
            if (webReady) { connectPanel.Visible = false; web.BringToFront(); }

            tray.Icon = rec != null ? iconRec : camera ? iconIdle : iconOff;
            var state = rec != null ? "ЗАПИСВА" : camera ? "наблюдава" : "камерата е изключена";
            SetTrayText($"MotionCam: {state}\nБатерия на телефона {battery}%");

            if (rec != null && lastRecording == null && settings.Notify && !(Visible && ContainsFocus))
                tray.ShowBalloonTip(5000, "Движение", $"Телефонът записва ({DateTime.Now:HH:mm:ss})", ToolTipIcon.Warning);
            lastRecording = rec;
        }
        catch
        {
            if (online || offlineSince == DateTime.MinValue) offlineSince = DateTime.Now;
            online = false;
            tray.Icon = iconOff;
            SetTrayText("MotionCam: няма връзка с телефона");
            // Ако адресът на телефона се е сменил, го търсим пак.
            if ((DateTime.Now - offlineSince).TotalSeconds > 20)
            {
                offlineSince = DateTime.Now;
                await SearchAsync(false);
                if (!online && loadedFor == null) ShowConnect($"Няма връзка с телефона ({settings.Phone}). Търся го...\n\nПровери дали приложението MotionCam е включено и телефонът е на Wi-Fi.");
            }
        }
        finally { polling = false; }
    }

    void SetTrayText(string s) => tray.Text = s.Length > 127 ? s[..127] : s;

    void ShowTab(string tab)
    {
        if (!webReady || loadedFor == null) return;
        _ = web.CoreWebView2.ExecuteScriptAsync($"typeof showTab==='function'&&showTab('{tab}')");
    }

    // ---------- Обновяване ----------

    async Task CheckUpdateAsync(bool manual)
    {
        try
        {
            var r = await Updater.LatestAsync();
            if (!Updater.IsNewer(r))
            {
                if (manual) MessageBox.Show(r == null ? "Няма връзка с GitHub или още няма издание." : $"Това е последната версия ({Updater.CurrentText}).", "MotionCam");
                return;
            }
            if (!manual && !settings.AutoUpdate) return;
            if (manual && MessageBox.Show($"Има нова версия {r.Version}. Да я инсталирам ли сега?\n\n{r.Notes}", "MotionCam",
                    MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes) return;
            await Updater.DownloadAndRestartAsync(r);
            reallyExit = true;
            Close();
        }
        catch (Exception ex)
        {
            if (manual) MessageBox.Show("Обновяването не стана: " + ex.Message, "MotionCam");
        }
    }

    // ---------- Прозорец ----------

    void ShowWindow()
    {
        startHidden = false;
        Show();
        if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
        Activate();
        BringToFront();
    }

    protected override void OnResize(EventArgs e)
    {
        base.OnResize(e);
        if (WindowState == FormWindowState.Minimized) HideToTray();
    }

    void HideToTray()
    {
        Hide();
        if (!settings.StartHiddenHintShown)
        {
            settings.StartHiddenHintShown = true;
            settings.Save();
            tray.ShowBalloonTip(4000, "MotionCam", "Програмата продължава да работи тук, до часовника.", ToolTipIcon.Info);
        }
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        if (!reallyExit && e.CloseReason == CloseReason.UserClosing)
        {
            e.Cancel = true;
            HideToTray();
            return;
        }
        tray.Visible = false;
        base.OnFormClosing(e);
    }

    // ---------- Иконки ----------

    static Icon MakeIcon(Color body, Color dot)
    {
        using var bmp = new Bitmap(32, 32);
        using (var g = Graphics.FromImage(bmp))
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Color.Transparent);
            using var bg = new SolidBrush(body);
            g.FillEllipse(bg, 0, 0, 31, 31);
            using var fg = new SolidBrush(Color.FromArgb(229, 231, 235));
            using var path = new GraphicsPath();
            path.AddRectangle(new Rectangle(5, 11, 17, 11));
            g.FillPath(fg, path);
            g.FillPolygon(fg, new[] { new Point(23, 14), new Point(28, 11), new Point(28, 22), new Point(23, 19) });
            using var d = new SolidBrush(dot);
            g.FillEllipse(d, 8, 14, 5, 5);
        }
        return Icon.FromHandle(bmp.GetHicon());
    }
}
