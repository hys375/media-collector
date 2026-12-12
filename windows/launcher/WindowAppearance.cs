using System;
using System.Collections.Generic;
using System.Drawing;
using System.Globalization;
using System.IO;
using System.Runtime.InteropServices;
using System.Windows.Forms;

internal sealed class WindowAppearance
{
    private const int UseImmersiveDarkMode = 20;
    private const int BorderColor = 34;
    private const int CaptionColor = 35;
    private const int TextColor = 36;

    private readonly string themeFile;
    private Color background;
    private Color caption;
    private Color text;
    private Color border;

    internal WindowAppearance(string themeFile)
    {
        this.themeFile = themeFile;
        string saved = null;
        try { saved = File.ReadAllText(themeFile).Trim(); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
        HasSavedTheme = saved == "dark" || saved == "light";
        Theme = saved == "light" ? "light" : "dark";
        bool dark = Theme == "dark";
        background = ColorTranslator.FromHtml(dark ? "#10121a" : "#f5f6f8");
        caption = ColorTranslator.FromHtml(dark ? "#13151f" : "#fafbfd");
        text = ColorTranslator.FromHtml(dark ? "#f0f1f7" : "#20242c");
        border = ColorTranslator.FromHtml(dark ? "#2a2e3d" : "#e5e9ef");
    }

    internal string Theme { get; private set; }
    internal bool HasSavedTheme { get; private set; }
    internal Color Background { get { return SystemInformation.HighContrast ? SystemColors.Window : background; } }
    internal Color Foreground { get { return SystemInformation.HighContrast ? SystemColors.WindowText : text; } }

    [DllImport("user32.dll")]
    private static extern uint GetDpiForSystem();

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr window, int attribute, ref int value, int valueSize);

    internal static int PrimaryPixels(int logicalPixels)
    {
        return (int)Math.Round(logicalPixels * GetDpiForSystem() / 96.0);
    }

    internal void Apply(IntPtr window)
    {
        if (SystemInformation.HighContrast) return;
        SetAttribute(window, UseImmersiveDarkMode, Theme == "dark" ? 1 : 0);
        SetAttribute(window, CaptionColor, ColorTranslator.ToWin32(caption));
        SetAttribute(window, TextColor, ColorTranslator.ToWin32(text));
        SetAttribute(window, BorderColor, ColorTranslator.ToWin32(border));
    }

    internal bool ReadTheme(IntPtr window, Dictionary<string, string> data)
    {
        string theme;
        Color newBackground, newCaption, newText, newBorder;
        if (!data.TryGetValue("theme", out theme) || (theme != "dark" && theme != "light") ||
            !ReadColor(data, "background", out newBackground) ||
            !ReadColor(data, "caption", out newCaption) || !ReadColor(data, "text", out newText) ||
            !ReadColor(data, "border", out newBorder)) return false;

        bool save = !HasSavedTheme || Theme != theme;
        Theme = theme;
        background = newBackground;
        caption = newCaption;
        text = newText;
        border = newBorder;
        Apply(window);
        if (save)
        {
            try
            {
                Directory.CreateDirectory(Path.GetDirectoryName(themeFile));
                File.WriteAllText(themeFile, Theme);
                HasSavedTheme = true;
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }
        return true;
    }

    private static bool ReadColor(Dictionary<string, string> data, string key, out Color color)
    {
        string value;
        int rgb;
        color = Color.Empty;
        if (!data.TryGetValue(key, out value) || value == null || value.Length != 7 || value[0] != '#' ||
            !Int32.TryParse(value.Substring(1), NumberStyles.AllowHexSpecifier, CultureInfo.InvariantCulture, out rgb)) return false;
        color = Color.FromArgb(255, (rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255);
        return true;
    }

    private static void SetAttribute(IntPtr window, int attribute, int value)
    {
        DwmSetWindowAttribute(window, attribute, ref value, sizeof(int));
    }
}
