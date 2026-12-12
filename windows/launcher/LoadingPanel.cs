using System;
using System.Drawing;
using System.Reflection;
using System.Windows.Forms;

internal sealed class LoadingPanel : Control
{
    private Bitmap icon;
    private int iconSize;

    internal LoadingPanel()
    {
        DoubleBuffered = true;
        Dock = DockStyle.Fill;
        Font = new Font("Microsoft YaHei UI", 11f);
        Text = "正在加载…";
        AccessibleRole = AccessibleRole.StaticText;
    }

    protected override void OnTextChanged(EventArgs e)
    {
        base.OnTextChanged(e);
        AccessibleName = Text;
        Invalidate();
    }

    protected override void OnResize(EventArgs e)
    {
        base.OnResize(e);
        Invalidate();
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        base.OnPaint(e);
        Rectangle image, label;
        GetLayout(out image, out label);
        int size = image.Width;
        if (icon == null || iconSize != size)
        {
            if (icon != null) icon.Dispose();
            using (var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("MediaCollector.Icon"))
            using (var selected = new Icon(stream, new Size(size, size)))
                icon = selected.ToBitmap();
            iconSize = size;
        }
        e.Graphics.DrawImage(icon, image);
        TextRenderer.DrawText(e.Graphics, Text, Font, label, ForeColor, LabelFormat);
    }

    private const TextFormatFlags LabelFormat = TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.WordBreak;

    internal void GetLayout(out Rectangle image, out Rectangle label)
    {
        int size = LogicalToDeviceUnits(64);
        int textWidth = Math.Max(1, Math.Min(Width - LogicalToDeviceUnits(48), LogicalToDeviceUnits(480)));
        int textHeight = Math.Max(LogicalToDeviceUnits(22),
            TextRenderer.MeasureText(Text, Font, new Size(textWidth, Height), LabelFormat).Height);
        int gap = LogicalToDeviceUnits(12);
        int top = (Height - size - gap - textHeight) / 2;
        image = new Rectangle((Width - size) / 2, top, size, size);
        label = new Rectangle((Width - textWidth) / 2, top + size + gap, textWidth, textHeight);
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            if (icon != null) icon.Dispose();
            Font.Dispose();
        }
        base.Dispose(disposing);
    }
}
