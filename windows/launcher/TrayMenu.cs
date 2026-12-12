using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;

internal sealed class TrayMenu : ContextMenuStrip
{
    private static readonly Color Pink = Color.FromArgb(0xff, 0xd0, 0xdf);
    private static readonly Color Ink = Color.FromArgb(0x2e, 0x10, 0x20);
    private static readonly Color Hover = Color.FromArgb(0xff, 0xe8, 0xef);
    private static readonly Color Edge = Color.FromArgb(0xe8, 0xa3, 0xba);

    internal TrayMenu()
    {
        ShowImageMargin = false;
        ShowCheckMargin = false;
        if (!SystemInformation.HighContrast)
        {
            BackColor = Pink;
            ForeColor = Ink;
            AllowTransparency = true;
            Opacity = 0.94;
            Padding = new Padding(5);
            Renderer = new PinkRenderer();
        }
    }

    protected override void OnItemAdded(ToolStripItemEventArgs args)
    {
        base.OnItemAdded(args);
        if (Renderer is PinkRenderer) args.Item.Padding = new Padding(10, 4, 10, 4);
    }

    protected override void OnSizeChanged(EventArgs args)
    {
        base.OnSizeChanged(args);
        if (!(Renderer is PinkRenderer) || ClientSize.Width <= 0 || ClientSize.Height <= 0) return;
        using (var shape = Rounded(ClientRectangle, LogicalToDeviceUnits(10))) Region = new Region(shape);
    }

    private static GraphicsPath Rounded(Rectangle bounds, int radius)
    {
        var path = new GraphicsPath();
        int diameter = Math.Min(radius * 2, Math.Min(bounds.Width, bounds.Height));
        path.AddArc(bounds.Left, bounds.Top, diameter, diameter, 180, 90);
        path.AddArc(bounds.Right - diameter, bounds.Top, diameter, diameter, 270, 90);
        path.AddArc(bounds.Right - diameter, bounds.Bottom - diameter, diameter, diameter, 0, 90);
        path.AddArc(bounds.Left, bounds.Bottom - diameter, diameter, diameter, 90, 90);
        path.CloseFigure();
        return path;
    }

    private sealed class PinkRenderer : ToolStripRenderer
    {
        protected override void OnRenderToolStripBackground(ToolStripRenderEventArgs args)
        {
            using (var brush = new SolidBrush(Pink)) args.Graphics.FillRectangle(brush, args.AffectedBounds);
        }

        protected override void OnRenderToolStripBorder(ToolStripRenderEventArgs args)
        {
            var bounds = Rectangle.Inflate(args.ToolStrip.ClientRectangle, -1, -1);
            if (bounds.Width <= 0 || bounds.Height <= 0) return;
            var smoothing = args.Graphics.SmoothingMode;
            args.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            using (var shape = Rounded(bounds, args.ToolStrip.LogicalToDeviceUnits(9)))
            using (var pen = new Pen(Edge)) args.Graphics.DrawPath(pen, shape);
            args.Graphics.SmoothingMode = smoothing;
        }

        protected override void OnRenderMenuItemBackground(ToolStripItemRenderEventArgs args)
        {
            if (!args.Item.Selected || !args.Item.Enabled) return;
            var bounds = Rectangle.Inflate(new Rectangle(Point.Empty, args.Item.Size), -2, -1);
            if (bounds.Width <= 0 || bounds.Height <= 0) return;
            var smoothing = args.Graphics.SmoothingMode;
            args.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            using (var shape = Rounded(bounds, args.ToolStrip.LogicalToDeviceUnits(6)))
            using (var brush = new SolidBrush(Hover)) args.Graphics.FillPath(brush, shape);
            args.Graphics.SmoothingMode = smoothing;
        }

        protected override void OnRenderItemText(ToolStripItemTextRenderEventArgs args)
        {
            args.TextColor = Ink;
            base.OnRenderItemText(args);
        }
    }
}
