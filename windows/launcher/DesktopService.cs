using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Net.Http;
using System.Threading.Tasks;
using System.Web.Script.Serialization;

internal sealed class DesktopService : IDisposable
{
    private const string PortAnnouncement = "MEDIA_COLLECTOR_PORT=";
    private volatile Uri home;
    private readonly string embeddedPython;
    private readonly string savedPortFile;
    private readonly string project;
    private readonly HttpClient client;
    private readonly JavaScriptSerializer json = new JavaScriptSerializer();
    private readonly Queue<string> stderrLines = new Queue<string>();
    private readonly object stderrLock = new object();
    private Process process;
    private bool disposed;

    internal DesktopService(string directory)
    {
        project = directory;
        embeddedPython = Path.Combine(project, "runtime", "python", "python.exe");
        IsPortable = File.Exists(embeddedPython);
        savedPortFile = Path.Combine(project, "data", "desktop-port.txt");
        if (!IsPortable) home = Loopback(8765);
        client = new HttpClient(new HttpClientHandler { UseProxy = false, AllowAutoRedirect = false });
        client.Timeout = TimeSpan.FromSeconds(1.2);
    }

    internal bool OwnsService { get { return process != null && !process.HasExited; } }
    internal bool IsPortable { get; private set; }
    internal Uri Home { get { return home; } }

    private static Uri Loopback(int port)
    {
        return new UriBuilder("http", "127.0.0.1", port).Uri;
    }

    internal bool IsLocal(string value)
    {
        Uri current = home;
        Uri location;
        return current != null && Uri.TryCreate(value, UriKind.Absolute, out location) && location.UserInfo.Length == 0 &&
            location.Scheme == current.Scheme && location.Host == current.Host && location.Port == current.Port;
    }

    private async Task<Dictionary<string, object>> ReadAsync(string endpoint)
    {
        Uri current = home;
        if (current == null || (IsPortable && !OwnsService)) return null;
        try
        {
            return json.Deserialize<Dictionary<string, object>>(await client.GetStringAsync(new Uri(current, endpoint)));
        }
        catch (HttpRequestException) { return null; }
        catch (TaskCanceledException) { return null; }
        catch (ArgumentException) { return null; }
        catch (InvalidOperationException) { return null; }
    }

    internal async Task<bool> IsReadyAsync()
    {
        var health = await ReadAsync("api/system/health");
        object name;
        return health != null && health.TryGetValue("app", out name) && Equals(name, "media-collector");
    }

    internal async Task StartAsync()
    {
        if (await IsReadyAsync() || disposed) return;
        if (!OwnsService) StartProcess();

        var timer = Stopwatch.StartNew();
        while (timer.Elapsed < TimeSpan.FromSeconds(16))
        {
            if (await IsReadyAsync())
            {
                if (IsPortable) SavePort();
                return;
            }
            if (disposed) return;
            if (process.HasExited) break;
            await Task.Delay(180);
        }
        string detail = StartupErrorText();
        if (OwnsService)
        {
            StopProcess(0);
            detail = (detail + "\n服务未响应，已结束本次启动，稍后会自动重试。").Trim();
        }
        string hint = IsPortable ? "请将压缩包完整解压到可写的本地目录。" : "可双击 run.bat 查看启动信息。";
        throw new InvalidOperationException("无法连接下载服务。" + hint +
            (String.IsNullOrEmpty(detail) ? "" : "\n" + detail));
    }

    private void StartProcess()
    {
        int preferred = IsPortable ? PreferredPort() : 8765;
        if (process != null) process.Dispose();
        process = null;
        lock (stderrLock) stderrLines.Clear();
        string interpreter = Path.Combine(project, ".venv", "Scripts", "python.exe");
        var child = new Process
        {
            StartInfo = new ProcessStartInfo
            {
                FileName = IsPortable ? embeddedPython : File.Exists(interpreter) ? interpreter : "python.exe",
                Arguments = "-X utf8 -m collector --desktop" + (IsPortable ? " --portable-port " + preferred : ""),
                WorkingDirectory = project,
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardInput = true,
                RedirectStandardError = true,
                StandardErrorEncoding = System.Text.Encoding.UTF8
            }
        };
        if (IsPortable)
        {
            home = null;
            child.StartInfo.RedirectStandardOutput = true;
            child.StartInfo.StandardOutputEncoding = System.Text.Encoding.UTF8;
            child.OutputDataReceived += delegate(object sender, DataReceivedEventArgs output)
            {
                int port;
                if (ReferenceEquals(process, child) && output.Data != null &&
                    output.Data.StartsWith(PortAnnouncement, StringComparison.Ordinal) &&
                    Int32.TryParse(output.Data.Substring(PortAnnouncement.Length), out port) && port >= 1024 && port <= 65535)
                    home = Loopback(port);
            };
        }
        child.ErrorDataReceived += delegate(object sender, DataReceivedEventArgs output)
        {
            if (ReferenceEquals(process, child) && !String.IsNullOrWhiteSpace(output.Data))
            {
                lock (stderrLock)
                {
                    stderrLines.Enqueue(output.Data);
                    while (stderrLines.Count > 12) stderrLines.Dequeue();
                }
            }
        };
        try
        {
            if (!child.Start()) throw new InvalidOperationException("无法启动 Python 下载服务。");
        }
        catch
        {
            child.Dispose();
            throw;
        }
        process = child;
        child.BeginErrorReadLine();
        if (IsPortable) child.BeginOutputReadLine();
    }

    private int PreferredPort()
    {
        Uri current = home;
        if (current != null) return current.Port;
        try
        {
            int port;
            if (Int32.TryParse(File.ReadAllText(savedPortFile), out port) && port >= 1024 && port <= 65535) return port;
        }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
        return 18765;
    }

    private void SavePort()
    {
        try { File.WriteAllText(savedPortFile, home.Port.ToString()); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }

    private string StartupErrorText()
    {
        lock (stderrLock) return String.Join("\n", stderrLines.ToArray());
    }

    private static void TerminateTree(int pid)
    {
        try
        {
            var info = new ProcessStartInfo
            {
                FileName = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.System), "taskkill.exe"),
                Arguments = "/PID " + pid + " /T /F",
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            };
            using (var killer = Process.Start(info))
            {
                if (killer != null) killer.WaitForExit(5000);
            }
        }
        catch (Exception) { }
    }

    private void StopProcess(int gracefulWaitMs)
    {
        Process child = process;
        process = null;
        if (child == null) return;
        try { child.StandardInput.Close(); }
        catch (IOException) { }
        catch (InvalidOperationException) { }
        bool exited = false;
        try { exited = child.HasExited || (gracefulWaitMs > 0 && child.WaitForExit(gracefulWaitMs)); }
        catch (InvalidOperationException) { exited = true; }
        if (!exited)
        {
            try
            {
                if (!child.HasExited) TerminateTree(child.Id);
                if (!child.HasExited) child.Kill();
                child.WaitForExit(3000);
            }
            catch (InvalidOperationException) { }
            catch (System.ComponentModel.Win32Exception) { }
        }
        try { child.Dispose(); }
        catch (InvalidOperationException) { }
    }

    internal async Task<bool> MayHaveActiveDownloadsAsync()
    {
        var result = await ReadAsync("api/downloads?scope=active&limit=1");
        object count;
        return result == null || !result.TryGetValue("total", out count) || !(count is int) || (int)count > 0;
    }

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        client.Dispose();
        StopProcess(4000);
    }
}
