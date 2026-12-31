using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Runtime.Versioning;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

[assembly: TargetFramework(".NETFramework,Version=v4.8", FrameworkDisplayName = ".NET Framework 4.8")]

internal static class WindowsLauncher
{
    internal static string Title { get; private set; }
    internal static readonly uint ShowMessage = RegisterWindowMessage("VideoCollector.ShowDesktopWindow");

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern uint RegisterWindowMessage(string name);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr FindWindow(string className, string windowName);

    [DllImport("user32.dll")]
    private static extern uint GetWindowThreadProcessId(IntPtr window, out uint processId);

    [DllImport("user32.dll")]
    private static extern bool AllowSetForegroundWindow(uint processId);

    [DllImport("user32.dll")]
    private static extern bool PostMessage(IntPtr window, uint message, IntPtr wParam, IntPtr lParam);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool SetDllDirectory(string directory);

    [STAThread]
    private static void Main()
    {
        string project = AppDomain.CurrentDomain.BaseDirectory;
        bool embeddedPython = File.Exists(Path.Combine(project, "runtime", "python", "python.exe"));
        bool fullEdition = embeddedPython && File.Exists(Path.Combine(project, "runtime", "webview2", "msedgewebview2.exe"));
        Title = fullEdition ? "Media Collector 完整版" : "Media Collector";
        bool firstInstance;
        string mutex = fullEdition ? @"Local\MediaCollector.Full" : embeddedPython ? @"Local\MediaCollector.Installed" : @"Local\VideoCollector.Desktop";
        using (var instance = new Mutex(true, mutex, out firstInstance))
        {
            if (!firstInstance)
            {
                for (int attempt = 0; attempt < 40; attempt++)
                {
                    IntPtr window = FindWindow(null, Title);
                    if (window != IntPtr.Zero)
                    {
                        uint processId;
                        GetWindowThreadProcessId(window, out processId);
                        AllowSetForegroundWindow(processId);
                        PostMessage(window, ShowMessage, IntPtr.Zero, IntPtr.Zero);
                        break;
                    }
                    Thread.Sleep(50);
                }
                return;
            }

            try
            {
                if (!File.Exists(Path.Combine(project, "collector", "__main__.py")))
                    throw new InvalidOperationException("请从 Media Collector 项目目录或桌面快捷方式启动。");
                string runtime = Path.Combine(project, "launcher", "runtime");
                if (!File.Exists(Path.Combine(runtime, "WebView2Loader.dll")) || !SetDllDirectory(runtime))
                    throw new InvalidOperationException("缺少项目中的 WebView2 组件，请检查 launcher\\runtime 目录。");
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                using (var window = new DesktopWindow(project)) Application.Run(window);
            }
            catch (Exception error)
            {
                MessageBox.Show(error.Message, Title, MessageBoxButtons.OK, MessageBoxIcon.Error);
            }
        }
    }
}

internal sealed class DesktopWindow : Form
{
    private readonly DesktopService service;
    private readonly string profileDirectory;
    private readonly string browserDirectory;
    private readonly NotifyIcon tray;
    private readonly ContextMenuStrip trayMenu;
    private readonly WebView2 webView;
    private readonly LoadingPanel status;
    private readonly WindowAppearance appearance;
    private readonly JavaScriptSerializer json = new JavaScriptSerializer();
    private string themeScript;
    private string injectedTheme;
    private readonly System.Windows.Forms.Timer connectionTimer;
    private bool webViewReady;
    private bool pageLoaded;
    private bool waitingForFrame;
    private int revealGeneration;
    private Uri loadedOrigin;
    private bool navigationPending;
    private bool checkingConnection;
    private int failedChecks;
    private DateTime nextRetry;
    private bool exiting;
    private bool checkingExit;
    private bool choosingFolder;
    private bool cleaned;

    internal DesktopWindow(string project)
    {
        service = new DesktopService(project);
        profileDirectory = Path.Combine(project, "data", "desktop-profile");
        string fixedRuntime = Path.Combine(project, "runtime", "webview2");
        browserDirectory = service.IsPortable && File.Exists(Path.Combine(fixedRuntime, "msedgewebview2.exe")) ? fixedRuntime : null;
        appearance = new WindowAppearance(Path.Combine(project, "data", "desktop-theme.txt"));
        Text = WindowsLauncher.Title;
        Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
        StartPosition = FormStartPosition.CenterScreen;
        AutoScaleMode = AutoScaleMode.Dpi;
        Rectangle area = Screen.PrimaryScreen.WorkingArea;
        int margin = WindowAppearance.PrimaryPixels(32);
        Size = new Size(Math.Min(WindowAppearance.PrimaryPixels(1260), area.Width - margin),
            Math.Min(WindowAppearance.PrimaryPixels(850), area.Height - margin));
        MinimumSize = new Size(WindowAppearance.PrimaryPixels(640), WindowAppearance.PrimaryPixels(460));
        BackColor = appearance.Background;
        // Older profiles stored their choice only in the page. Wait for it before drawing a splash.
        if (!appearance.HasSavedTheme && Directory.Exists(Path.Combine(profileDirectory, "EBWebView"))) Opacity = 0;
        status = new LoadingPanel { BackColor = BackColor, ForeColor = appearance.Foreground };
        webView = new WebView2 { Dock = DockStyle.Fill, DefaultBackgroundColor = BackColor, Visible = false };
        Controls.Add(webView);
        Controls.Add(status);
        status.BringToFront();

        connectionTimer = new System.Windows.Forms.Timer { Interval = 3000 };
        connectionTimer.Tick += async delegate { await EnsureServiceAsync(false); };
        trayMenu = new TrayMenu();
        trayMenu.Items.Add("打开 Media Collector", null, RestoreWindow);
        trayMenu.Items.Add("退出", null, Quit);
        tray = new NotifyIcon { Text = WindowsLauncher.Title, Icon = Icon, ContextMenuStrip = trayMenu, Visible = true };
        tray.DoubleClick += RestoreWindow;
        Shown += StartDesktop;
    }

    private async void StartDesktop(object sender, EventArgs args)
    {
        Shown -= StartDesktop;
        try
        {
            if (browserDirectory != null && !File.Exists(Path.Combine(browserDirectory, "msedgewebview2.exe")))
                throw new InvalidOperationException("完整版的 WebView2 文件缺失，请重新完整解压。");
            CoreWebView2Environment.GetAvailableBrowserVersionString(browserDirectory);
            var environment = await CoreWebView2Environment.CreateAsync(browserDirectory, profileDirectory);
            if (exiting || IsDisposed) return;
            await webView.EnsureCoreWebView2Async(environment);
            if (exiting || IsDisposed) return;

            var browser = webView.CoreWebView2;
            browser.Settings.IsStatusBarEnabled = false;
            browser.Settings.AreDevToolsEnabled = false;
            browser.Settings.IsZoomControlEnabled = true;
            browser.WebMessageReceived += ReceiveWebMessage;
            browser.NavigationStarting += delegate(object source, CoreWebView2NavigationStartingEventArgs navigation)
            {
                if (!service.IsLocal(navigation.Uri)) navigation.Cancel = true;
            };
            browser.NavigationCompleted += async delegate(object source, CoreWebView2NavigationCompletedEventArgs navigation)
            {
                navigationPending = false;
                if (!navigation.IsSuccess)
                {
                    if (!pageLoaded && navigation.WebErrorStatus != CoreWebView2WebErrorStatus.OperationCanceled)
                    {
                        status.Text = "正在重新连接工作台…";
                        Opacity = 1;
                    }
                    return;
                }
                pageLoaded = true;
                waitingForFrame = true;
                int generation = ++revealGeneration;
                if (Opacity < 1) Opacity = 1;
                Rectangle image, label;
                status.GetLayout(out image, out label);
                browser.PostWebMessageAsJson(json.Serialize(new {
                    type = "video-collector.prepare-reveal",
                    splash = new { width = status.Width, height = status.Height, x = image.Left,
                        y = image.Top, size = image.Width, gap = label.Top - image.Bottom }
                }));
                // Recover if page scripts are unavailable or the rendering callback is throttled.
                await Task.Delay(900);
                if (generation == revealGeneration) RevealPage();
            };
            browser.NewWindowRequested += OpenLink;
            browser.PermissionRequested += delegate(object source, CoreWebView2PermissionRequestedEventArgs permission)
            {
                if (permission.PermissionKind == CoreWebView2PermissionKind.ClipboardRead &&
                    permission.IsUserInitiated && service.IsLocal(permission.Uri))
                    permission.State = CoreWebView2PermissionState.Allow;
            };
            webViewReady = true;
            connectionTimer.Start();
            await EnsureServiceAsync(true);
        }
        catch (WebView2RuntimeNotFoundException)
        {
            StartupError("找不到 Microsoft Edge WebView2 Runtime。是否打开微软下载页面？安装后请重新启动 Media Collector。",
                "https://developer.microsoft.com/microsoft-edge/webview2/#download-section");
        }
        catch (Exception error)
        {
            if (!exiting && !IsDisposed) StartupError(error.Message);
        }
    }

    private async Task EnsureServiceAsync(bool force)
    {
        if (!webViewReady || checkingConnection || exiting || IsDisposed) return;
        checkingConnection = true;
        try
        {
            if (!await service.IsReadyAsync())
            {
                if (exiting || IsDisposed) return;
                failedChecks++;
                if (!force && (failedChecks < 2 || DateTime.UtcNow < nextRetry)) return;
                await service.StartAsync();
            }
            if (exiting || IsDisposed) return;
            failedChecks = 0;
            nextRetry = DateTime.MinValue;
            Uri home = service.Home;
            if (!navigationPending && (!pageLoaded || loadedOrigin != home))
            {
                if (injectedTheme != appearance.Theme)
                {
                    var browser = webView.CoreWebView2;
                    if (themeScript != null) browser.RemoveScriptToExecuteOnDocumentCreated(themeScript);
                    string theme = appearance.Theme;
                    themeScript = await browser.AddScriptToExecuteOnDocumentCreatedAsync(
                        "window.mediaCollectorTheme = '" + theme + "'; window.mediaCollectorFolderPicker = true;");
                    injectedTheme = theme;
                    if (exiting || IsDisposed) return;
                }
                status.Text = "正在加载…";
                string fragment = webView.Source == null ? "" : webView.Source.Fragment.TrimStart('#');
                pageLoaded = false;
                waitingForFrame = false;
                webView.Show();
                if (status.Visible) status.BringToFront();
                webView.CoreWebView2.Navigate(new UriBuilder(home) { Fragment = fragment }.Uri.AbsoluteUri);
                loadedOrigin = home;
                navigationPending = true;
            }
        }
        catch (Exception error)
        {
            if (exiting || IsDisposed) return;
            nextRetry = DateTime.UtcNow.AddSeconds(12);
            if (!pageLoaded)
            {
                status.Text = "启动失败，稍后自动重试。\n" + error.Message;
                Opacity = 1;
            }
        }
        finally { checkingConnection = false; }
    }

    private void ReceiveWebMessage(object sender, CoreWebView2WebMessageReceivedEventArgs args)
    {
        if (!service.IsLocal(args.Source) || exiting || IsDisposed) return;
        Dictionary<string, string> data;
        try { data = json.Deserialize<Dictionary<string, string>>(args.WebMessageAsJson); }
        catch (ArgumentException) { return; }
        catch (InvalidOperationException) { return; }
        string type;
        if (data == null || !data.TryGetValue("type", out type)) return;
        if (type == "video-collector.choose-folder")
        {
            Guid request;
            string id, field, current;
            if (choosingFolder || !data.TryGetValue("id", out id) || !Guid.TryParseExact(id, "D", out request) ||
                !data.TryGetValue("field", out field) || (field != "download-dir" && field != "audio-dir"))
                return;
            data.TryGetValue("path", out current);
            choosingFolder = true;
            // Open the modal after the WebView callback returns.
            BeginInvoke(new Action(() => ChooseFolder(id, field, current)));
        }
        else if (type == "video-collector.first-frame")
        {
            RevealPage();
        }
        else if (type == "video-collector.theme" && appearance.ReadTheme(Handle, data))
        {
            BackColor = appearance.Background;
            status.BackColor = BackColor;
            status.ForeColor = appearance.Foreground;
            webView.DefaultBackgroundColor = BackColor;
            if (Opacity < 1) Opacity = 1;
        }
    }

    private void RevealPage()
    {
        if (!pageLoaded || !waitingForFrame || exiting || IsDisposed) return;
        waitingForFrame = false;
        status.Hide();
        webView.CoreWebView2.PostWebMessageAsJson("{\"type\":\"video-collector.reveal\"}");
    }

    private void ChooseFolder(string id, string field, string current)
    {
        string path = null;
        bool error = false;
        try
        {
            if (exiting || IsDisposed) return;
            current = (current ?? "").Trim();
            bool local = current.Length >= 3 && current.Length <= 1024 && current[1] == ':' &&
                (current[2] == '\\' || current[2] == '/');
            using (var dialog = new FolderBrowserDialog())
            {
                dialog.Description = field == "download-dir" ? "选择视频保存目录" : "选择音频保存目录";
                dialog.ShowNewFolderButton = true;
                dialog.SelectedPath = local && Directory.Exists(current) ? current :
                    Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments);
                if (dialog.ShowDialog(this) == DialogResult.OK) path = dialog.SelectedPath;
            }
        }
        catch (Win32Exception) { error = true; }
        catch (COMException) { error = true; }
        finally { choosingFolder = false; }

        if (!exiting && !IsDisposed && webView.Source != null && service.IsLocal(webView.Source.AbsoluteUri))
        {
            webView.CoreWebView2.PostWebMessageAsJson(json.Serialize(new {
                type = "video-collector.folder-result", id = id, path = path, error = error
            }));
        }
    }

    private async void RestoreWindow(object sender, EventArgs args)
    {
        ShowWindow();
        await EnsureServiceAsync(true);
    }

    private void StartupError(string message, string helpUrl = null)
    {
        Opacity = 1;
        ShowWindow();
        var buttons = helpUrl == null ? MessageBoxButtons.OK : MessageBoxButtons.YesNo;
        var choice = MessageBox.Show(this, message, WindowsLauncher.Title, buttons, MessageBoxIcon.Error);
        if (choice == DialogResult.Yes) OpenInBrowser(helpUrl);
        exiting = true;
        Close();
    }

    private void OpenLink(object sender, CoreWebView2NewWindowRequestedEventArgs args)
    {
        args.Handled = true;
        Uri link;
        if (!args.IsUserInitiated || !Uri.TryCreate(args.Uri, UriKind.Absolute, out link) ||
            (link.Scheme != Uri.UriSchemeHttps && link.Scheme != Uri.UriSchemeHttp)) return;
        OpenInBrowser(link.AbsoluteUri);
    }

    private void OpenInBrowser(string url)
    {
        try
        {
            using (Process.Start(new ProcessStartInfo(url) { UseShellExecute = true })) { }
        }
        catch (Win32Exception)
        {
            MessageBox.Show(this, "无法用默认浏览器打开链接。", WindowsLauncher.Title);
        }
    }

    private void ShowWindow()
    {
        Show();
        if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
        Activate();
    }

    protected override void WndProc(ref Message message)
    {
        if (message.Msg == WindowsLauncher.ShowMessage)
        {
            RestoreWindow(this, EventArgs.Empty);
            return;
        }
        base.WndProc(ref message);
    }

    protected override void OnHandleCreated(EventArgs args)
    {
        base.OnHandleCreated(args);
        appearance.Apply(Handle);
    }

    protected override void OnFormClosing(FormClosingEventArgs args)
    {
        if (!exiting && args.CloseReason == CloseReason.UserClosing)
        {
            args.Cancel = true;
            Hide();
        }
        base.OnFormClosing(args);
    }

    private async void Quit(object sender, EventArgs args)
    {
        if (checkingExit) return;
        checkingExit = true;
        try
        {
            if (service.OwnsService && await service.MayHaveActiveDownloadsAsync())
            {
                ShowWindow();
                var choice = MessageBox.Show(this, "退出会中断正在进行的下载。确定退出吗？",
                    WindowsLauncher.Title, MessageBoxButtons.YesNo, MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2);
                if (choice != DialogResult.Yes) return;
            }
            exiting = true;
            Close();
        }
        catch (Exception ex)
        {
            MessageBox.Show(this, "退出时发生错误：" + ex.Message, WindowsLauncher.Title,
                MessageBoxButtons.OK, MessageBoxIcon.Error);
        }
        finally { checkingExit = false; }
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing && !cleaned)
        {
            cleaned = true;
            connectionTimer.Dispose();
            service.Dispose();
            tray.Visible = false;
            tray.Dispose();
            trayMenu.Dispose();
        }
        base.Dispose(disposing);
    }
}
