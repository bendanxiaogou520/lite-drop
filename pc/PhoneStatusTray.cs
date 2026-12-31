using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Globalization;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;

namespace PhoneStatusTrayApp
{
    public enum ConnState
    {
        Disconnected = 0,
        Connecting = 1,
        ConnectedWifi = 2,
        ConnectedUsb = 3
    }

    public class TraySettings
    {
        public int x = int.MinValue;
        public int y = int.MinValue;
        public bool hasPosition = false;
        public bool showCapsule = true;
    }

    public class LastPhoneState
    {
        public string ip = "";
        public int port = 5555;
        public string target = "";
        public List<string> history = new List<string>();
        public string updatedAt = "";
    }

    public class StatusSnapshot
    {
        public ConnState State = ConnState.Disconnected;
        public string Model = "";
        public string Serial = "";
    }

    public class LiteDropPhoneInfo
    {
        public string ip = "";
        public string name = "";
        public string model = "";
        public int port = 53318;
        public bool? online = null;
        public int? battery = null;
        public bool? charging = null;
        public bool? hasAllFilesPerm = null;
    }

    public class LiteDropTransferInfo
    {
        public bool? active = null;
        public double? percent = null;
        public string filename = "";
        public long? speedBps = null;
    }

    public class LiteDropStateResp
    {
        public bool ok = false;
        public bool phoneOnline = false;
        public LiteDropPhoneInfo phone = null;
        public LiteDropTransferInfo transfer = null;
    }

    public class LiteDropApiResp
    {
        public bool ok = false;
        public string error = "";
        public string locationLabel = "";
    }

    public class NotifyPayload
    {
        public string pkg = "";
        public string appName = "";
        public string title = "";
        public string text = "";
        public string code = "";
        public long ts = 0;
    }

    public class NotifyRecentApp
    {
        public string pkg = "";
        public string appName = "";
        public long lastTs = 0;
    }

    public class NotifyConfigResp
    {
        public bool ok = false;
        public bool muted = false;
        public List<string> blacklist = new List<string>();
        public List<NotifyRecentApp> recentApps = new List<NotifyRecentApp>();
    }

    public class ControlCommand
    {
        public string action = "";
        public string key = "";
        public double? value = null;
    }

    public enum CapsuleFlashMode
    {
        None = 0,
        Success = 1,
        Error = 2
    }

    public class IosNotifyBannerForm : Form
    {
        private readonly float _scale;
        private readonly System.Windows.Forms.Timer _animTimer;
        private readonly System.Windows.Forms.Timer _holdTimer;
        private readonly Action<string> _onCodeCopied;

        private string _appName = "";
        private string _title = "";
        private string _body = "";
        private string _code = "";
        private bool _copied = false;
        private bool _hovering = false;
        private bool _hoverClose = false;
        private bool _hoverCopy = false;

        private int _animPhase = 0; // 1 = fadeIn, 0 = hold, 2 = fadeOut
        private int _targetY = 0;
        private int _startY = 0;
        private double _animStep = 0.0;

        private Rectangle _closeRect = Rectangle.Empty;
        private Rectangle _copyBtnRect = Rectangle.Empty;

        protected override bool ShowWithoutActivation
        {
            get { return true; }
        }

        protected override CreateParams CreateParams
        {
            get
            {
                CreateParams cp = base.CreateParams;
                cp.ExStyle |= 0x00000080 | 0x08000000; // WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE
                return cp;
            }
        }

        public IosNotifyBannerForm(Action<string> onCodeCopied)
        {
            _onCodeCopied = onCodeCopied;

            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.Manual;
            ShowInTaskbar = false;
            TopMost = true;
            DoubleBuffered = true;
            BackColor = Color.FromArgb(255, 255, 255);
            Opacity = 0.0;

            using (Graphics g = CreateGraphics())
            {
                _scale = Math.Max(1.0f, g.DpiX / 96f);
            }

            _animTimer = new System.Windows.Forms.Timer { Interval = 16 };
            _animTimer.Tick += OnAnimTick;

            _holdTimer = new System.Windows.Forms.Timer { Interval = 5000 };
            _holdTimer.Tick += delegate
            {
                _holdTimer.Stop();
                if (!_hovering)
                {
                    StartFadeOut();
                }
            };
        }

        public void ShowNotification(string appName, string title, string body, string code)
        {
            _appName = string.IsNullOrEmpty(appName) ? "手机通知" : appName;
            _title = title ?? "";
            _body = string.IsNullOrEmpty(body) ? "收到一条新通知" : body;
            _code = (code ?? "").Trim();
            _copied = false;
            _hovering = false;
            _hoverClose = false;
            _hoverCopy = false;

            int w = (int)(352 * _scale);
            bool hasTitle = !string.IsNullOrEmpty(_title) && !string.Equals(_title, _appName, StringComparison.OrdinalIgnoreCase);
            bool hasCode = !string.IsNullOrEmpty(_code);
            int h = (int)((hasCode ? 124 : (hasTitle ? 98 : 84)) * _scale);

            Size = new Size(w, h);
            UpdateBannerRegion();

            Rectangle wa = Screen.PrimaryScreen.WorkingArea;
            int x = wa.Right - Width - (int)(16 * _scale);
            _targetY = wa.Bottom - Height - (int)(14 * _scale);
            _startY = _targetY + (int)(16 * _scale);

            _holdTimer.Stop();
            _holdTimer.Interval = 5000;
            _animTimer.Stop();

            Location = new Point(x, _startY);
            Opacity = 0.0;
            _animPhase = 1;
            _animStep = 0.0;

            if (!Visible)
            {
                Show();
            }
            Invalidate();
            _animTimer.Start();
        }

        private void StartFadeOut()
        {
            if (!Visible) return;
            _holdTimer.Stop();
            _animPhase = 2;
            _animStep = 0.0;
            if (!_animTimer.Enabled)
            {
                _animTimer.Start();
            }
        }

        private void OnAnimTick(object sender, EventArgs e)
        {
            if (_animPhase == 1)
            {
                _animStep += 0.11;
                if (_animStep >= 1.0)
                {
                    _animStep = 1.0;
                    Opacity = 0.98;
                    Top = _targetY;
                    _animPhase = 0;
                    _animTimer.Stop();
                    if (!_hovering)
                    {
                        _holdTimer.Start();
                    }
                    return;
                }
                double ease = 1.0 - Math.Pow(1.0 - _animStep, 3.0);
                Opacity = 0.98 * ease;
                Top = _startY + (int)Math.Round((_targetY - _startY) * ease);
            }
            else if (_animPhase == 2)
            {
                if (_hovering)
                {
                    Opacity = 0.98;
                    Top = _targetY;
                    _animPhase = 0;
                    _animTimer.Stop();
                    return;
                }
                _animStep += 0.09;
                if (_animStep >= 1.0)
                {
                    _animTimer.Stop();
                    _animPhase = 0;
                    Opacity = 0.0;
                    Hide();
                    return;
                }
                Opacity = 0.98 * (1.0 - _animStep);
            }
            else
            {
                _animTimer.Stop();
            }
        }

        private void UpdateBannerRegion()
        {
            int radius = (int)(16 * _scale);
            using (GraphicsPath path = CreateRoundRect(new Rectangle(0, 0, Width, Height), radius))
            {
                Region oldRegion = Region;
                Region = new Region(path);
                if (oldRegion != null) oldRegion.Dispose();
            }
        }

        private static GraphicsPath CreateRoundRect(Rectangle r, int radius)
        {
            int d = Math.Max(2, radius * 2);
            GraphicsPath gp = new GraphicsPath();
            gp.AddArc(r.X, r.Y, d, d, 180, 90);
            gp.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            gp.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            gp.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            gp.CloseFigure();
            return gp;
        }

        protected override void OnMouseEnter(EventArgs e)
        {
            base.OnMouseEnter(e);
            _hovering = true;
            _holdTimer.Stop();
            if (_animPhase == 2)
            {
                _animPhase = 0;
                _animTimer.Stop();
                Opacity = 0.98;
                Top = _targetY;
            }
        }

        protected override void OnMouseLeave(EventArgs e)
        {
            base.OnMouseLeave(e);
            _hovering = false;
            _hoverClose = false;
            _hoverCopy = false;
            Cursor = Cursors.Default;
            Invalidate();
            if (Visible && _animPhase == 0)
            {
                _holdTimer.Stop();
                _holdTimer.Interval = _copied ? 1200 : 2500;
                _holdTimer.Start();
            }
        }

        protected override void OnMouseMove(MouseEventArgs e)
        {
            base.OnMouseMove(e);
            bool hc = _closeRect.Contains(e.Location);
            bool hb = !_copyBtnRect.IsEmpty && _copyBtnRect.Contains(e.Location);
            if (hc != _hoverClose || hb != _hoverCopy)
            {
                _hoverClose = hc;
                _hoverCopy = hb;
                Cursor = (hc || hb) ? Cursors.Hand : Cursors.Default;
                Invalidate();
            }
        }

        protected override void OnMouseDown(MouseEventArgs e)
        {
            base.OnMouseDown(e);
            if (e.Button != MouseButtons.Left) return;

            if (_closeRect.Contains(e.Location))
            {
                StartFadeOut();
                return;
            }

            if (!_copyBtnRect.IsEmpty && _copyBtnRect.Contains(e.Location) && !string.IsNullOrEmpty(_code))
            {
                try
                {
                    Clipboard.SetText(_code);
                    _copied = true;
                    Invalidate();
                    if (_onCodeCopied != null) _onCodeCopied(_code);
                    _holdTimer.Stop();
                    _holdTimer.Interval = 1200;
                    _holdTimer.Start();
                }
                catch { }
            }
        }

        private static readonly Font _fontApp = new Font("Microsoft YaHei UI", 8.5f, FontStyle.Bold);
        private static readonly Font _fontTitle = new Font("Microsoft YaHei UI", 9.5f, FontStyle.Bold);
        private static readonly Font _fontBody = new Font("Microsoft YaHei UI", 9.0f, FontStyle.Regular);
        private static readonly Font _fontBtn = new Font("Microsoft YaHei UI", 8.5f, FontStyle.Bold);

        protected override void OnPaint(PaintEventArgs e)
        {
            base.OnPaint(e);
            Graphics g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.TextRenderingHint = System.Drawing.Text.TextRenderingHint.ClearTypeGridFit;

            int radius = (int)(16 * _scale);
            int padX = (int)(15 * _scale);
            int padY = (int)(12 * _scale);

            using (GraphicsPath bgPath = CreateRoundRect(new Rectangle(0, 0, Width - 1, Height - 1), radius))
            using (SolidBrush bgBrush = new SolidBrush(Color.FromArgb(255, 255, 255)))
            using (Pen borderPen = new Pen(Color.FromArgb(224, 224, 230), 1f))
            {
                g.FillPath(bgBrush, bgPath);
                g.DrawPath(borderPen, bgPath);
            }

            // Top row: blue accent dot + App Name + Close button
            int dotSize = (int)(8 * _scale);
            int dotY = padY + (int)(5 * _scale);
            using (SolidBrush dotBrush = new SolidBrush(Color.FromArgb(0, 122, 255)))
            {
                g.FillEllipse(dotBrush, padX, dotY, dotSize, dotSize);
            }

            int closeSize = (int)(22 * _scale);
            _closeRect = new Rectangle(Width - padX - closeSize, padY - (int)(2 * _scale), closeSize, closeSize);
            if (_hoverClose)
            {
                using (SolidBrush hb = new SolidBrush(Color.FromArgb(242, 242, 247)))
                {
                    g.FillEllipse(hb, _closeRect);
                }
            }
            using (Pen xPen = new Pen(_hoverClose ? Color.FromArgb(60, 60, 67) : Color.FromArgb(142, 142, 147), 1.5f * _scale))
            {
                xPen.StartCap = LineCap.Round;
                xPen.EndCap = LineCap.Round;
                int m = (int)(6 * _scale);
                g.DrawLine(xPen, _closeRect.Left + m, _closeRect.Top + m, _closeRect.Right - m, _closeRect.Bottom - m);
                g.DrawLine(xPen, _closeRect.Right - m, _closeRect.Top + m, _closeRect.Left + m, _closeRect.Bottom - m);
            }

            int curY = padY;
            Rectangle appRect = new Rectangle(padX + dotSize + (int)(7 * _scale), curY, Width - padX * 2 - dotSize - closeSize - (int)(12 * _scale), (int)(18 * _scale));
            TextRenderer.DrawText(g, _appName, _fontApp, appRect, Color.FromArgb(99, 99, 102),
                TextFormatFlags.Left | TextFormatFlags.VerticalCenter | TextFormatFlags.EndEllipsis | TextFormatFlags.NoPadding);
            curY += (int)(21 * _scale);

            bool hasTitle = !string.IsNullOrEmpty(_title) && !string.Equals(_title, _appName, StringComparison.OrdinalIgnoreCase);
            if (hasTitle)
            {
                Rectangle titleRect = new Rectangle(padX, curY, Width - padX * 2, (int)(20 * _scale));
                TextRenderer.DrawText(g, _title, _fontTitle, titleRect, Color.FromArgb(0, 0, 0),
                    TextFormatFlags.Left | TextFormatFlags.VerticalCenter | TextFormatFlags.EndEllipsis | TextFormatFlags.NoPadding);
                curY += (int)(22 * _scale);
            }

            int bodyHeight = (int)((!string.IsNullOrEmpty(_code) ? 34 : 38) * _scale);
            Rectangle bodyRect = new Rectangle(padX, curY, Width - padX * 2, bodyHeight);
            TextRenderer.DrawText(g, _body, _fontBody, bodyRect, Color.FromArgb(58, 58, 60),
                TextFormatFlags.Left | TextFormatFlags.Top | TextFormatFlags.WordBreak | TextFormatFlags.EndEllipsis | TextFormatFlags.NoPadding);

            if (!string.IsNullOrEmpty(_code))
            {
                int btnH = (int)(28 * _scale);
                int btnY = Height - padY - btnH;
                string btnText = _copied ? ("已复制 " + _code) : ("复制 " + _code);
                Size measured = TextRenderer.MeasureText(btnText, _fontBtn);
                int btnW = Math.Min(Width - padX * 2, measured.Width + (int)(22 * _scale));
                _copyBtnRect = new Rectangle(padX, btnY, btnW, btnH);
                Color btnBg = _copied
                    ? Color.FromArgb(52, 199, 89)
                    : (_hoverCopy ? Color.FromArgb(0, 108, 232) : Color.FromArgb(0, 122, 255));
                using (GraphicsPath bp = CreateRoundRect(_copyBtnRect, btnH / 2))
                using (SolidBrush bb = new SolidBrush(btnBg))
                {
                    g.FillPath(bb, bp);
                }
                TextRenderer.DrawText(g, btnText, _fontBtn, _copyBtnRect, Color.White,
                    TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPadding);
            }
            else
            {
                _copyBtnRect = Rectangle.Empty;
            }
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing)
            {
                _animTimer.Stop();
                _animTimer.Dispose();
                _holdTimer.Stop();
                _holdTimer.Dispose();
            }
            base.Dispose(disposing);
        }
    }

    public class CapsuleForm : Form
    {
        private ConnState _adbState = ConnState.Disconnected;
        private bool _litedropOnline = false;
        private string _labelText = "手机未连接";
        private bool _dragging = false;
        private bool _moved = false;
        private bool _isDragHover = false;
        private bool _transferActive = false;
        private int _transferPercent = 0;
        private string _transferText = "";
        private bool _serverTransferActive = false;
        private float _serverTransferPercent = 0f;
        private int _phoneBattery = -1;
        private bool _phoneCharging = false;
        private CapsuleFlashMode _flashMode = CapsuleFlashMode.None;
        private string _flashText = "";
        private float _scale = 1.0f;
        private Point _dragStartMouse;
        private Point _dragStartForm;
        private readonly Action _onDoubleClick;
        private readonly Action<Point> _onMoved;
        private readonly Action<string[]> _onFilesDropped;
        private readonly System.Windows.Forms.Timer _flashTimer;

        protected override CreateParams CreateParams
        {
            get
            {
                CreateParams cp = base.CreateParams;
                cp.ExStyle |= 0x00000080; // WS_EX_TOOLWINDOW: hide from Alt+Tab
                return cp;
            }
        }

        public CapsuleForm(ContextMenuStrip menu, Action onDoubleClick, Action<Point> onMoved, Action<string[]> onFilesDropped)
        {
            _onDoubleClick = onDoubleClick;
            _onMoved = onMoved;
            _onFilesDropped = onFilesDropped;

            Text = "手机连接状态";
            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.Manual;
            ShowInTaskbar = false;
            TopMost = true;
            DoubleBuffered = true;
            AllowDrop = true;
            using (Graphics g = CreateGraphics())
            {
                _scale = Math.Max(1.0f, g.DpiX / 96f);
            }
            Width = (int)(236 * _scale);
            Height = (int)(36 * _scale);
            Opacity = 0.93;
            BackColor = Color.FromArgb(28, 28, 30);
            ContextMenuStrip = menu;

            _flashTimer = new System.Windows.Forms.Timer { Interval = 2400 };
            _flashTimer.Tick += delegate
            {
                _flashTimer.Stop();
                _flashMode = CapsuleFlashMode.None;
                _flashText = "";
                Invalidate();
            };

            UpdateRoundedRegion();
        }

        public float DpiScale
        {
            get { return _scale; }
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing)
            {
                _flashTimer.Stop();
                _flashTimer.Dispose();
            }
            base.Dispose(disposing);
        }

        protected override void OnSizeChanged(EventArgs e)
        {
            base.OnSizeChanged(e);
            UpdateRoundedRegion();
        }

        private void UpdateRoundedRegion()
        {
            using (GraphicsPath path = CreateRoundRect(new Rectangle(0, 0, Width, Height), Height / 2))
            {
                Region oldRegion = Region;
                Region = new Region(path);
                if (oldRegion != null)
                {
                    oldRegion.Dispose();
                }
            }
        }

        public void SetDualStatus(ConnState adbState, bool litedropOnline, string model)
        {
            _adbState = adbState;
            _litedropOnline = litedropOnline;

            bool adbOnline = (adbState == ConnState.ConnectedWifi || adbState == ConnState.ConnectedUsb);
            if (litedropOnline && adbOnline)
            {
                _labelText = "已连接 · 传/投就绪";
            }
            else if (litedropOnline)
            {
                _labelText = "轻传在线 · 拖入秒传";
            }
            else if (adbState == ConnState.ConnectedWifi)
            {
                _labelText = "投屏在线 · 无线";
            }
            else if (adbState == ConnState.ConnectedUsb)
            {
                _labelText = "投屏在线 · 有线";
            }
            else if (adbState == ConnState.Connecting)
            {
                _labelText = "正在连接手机...";
            }
            else
            {
                _labelText = "手机未连接";
            }
            Invalidate();
        }

        public void SetTransferProgress(bool active, int percent, string text)
        {
            _transferActive = active;
            _transferPercent = Math.Max(0, Math.Min(100, percent));
            _transferText = text ?? "";
            if (active)
            {
                _flashTimer.Stop();
                _flashMode = CapsuleFlashMode.None;
                _flashText = "";
            }
            Invalidate();
        }

        public void SetPhoneTelemetry(int battery, bool charging, bool serverTransferActive, float serverTransferPercent)
        {
            int clampedBat = (battery >= 0 && battery <= 100) ? battery : -1;
            float clampedPct = Math.Max(0f, Math.Min(100f, serverTransferPercent));
            bool changed = (_phoneBattery != clampedBat)
                || (_phoneCharging != charging)
                || (_serverTransferActive != serverTransferActive)
                || (Math.Abs(_serverTransferPercent - clampedPct) >= 0.2f);
            _phoneBattery = clampedBat;
            _phoneCharging = charging;
            _serverTransferActive = serverTransferActive;
            _serverTransferPercent = clampedPct;
            if (changed)
            {
                Invalidate();
            }
        }

        public void ShowFlash(CapsuleFlashMode mode, string text, int durationMs)
        {
            _flashTimer.Stop();
            _flashMode = mode;
            _flashText = text ?? "";
            _flashTimer.Interval = Math.Max(1000, durationMs);
            _flashTimer.Start();
            Invalidate();
        }

        protected override void OnDragEnter(DragEventArgs drgevent)
        {
            base.OnDragEnter(drgevent);
            if (drgevent.Data != null && drgevent.Data.GetDataPresent(DataFormats.FileDrop))
            {
                drgevent.Effect = DragDropEffects.Copy;
                _isDragHover = true;
                Invalidate();
            }
            else
            {
                drgevent.Effect = DragDropEffects.None;
            }
        }

        protected override void OnDragLeave(EventArgs e)
        {
            base.OnDragLeave(e);
            if (_isDragHover)
            {
                _isDragHover = false;
                Invalidate();
            }
        }

        protected override void OnDragDrop(DragEventArgs drgevent)
        {
            base.OnDragDrop(drgevent);
            _isDragHover = false;
            Invalidate();
            if (drgevent.Data != null && drgevent.Data.GetDataPresent(DataFormats.FileDrop))
            {
                string[] dropped = drgevent.Data.GetData(DataFormats.FileDrop) as string[];
                if (dropped != null && dropped.Length > 0 && _onFilesDropped != null)
                {
                    _onFilesDropped(dropped);
                }
            }
        }

        protected override void OnMouseDown(MouseEventArgs e)
        {
            base.OnMouseDown(e);
            if (e.Button == MouseButtons.Left)
            {
                _dragging = true;
                _moved = false;
                _dragStartMouse = Control.MousePosition;
                _dragStartForm = Location;
            }
        }

        protected override void OnMouseMove(MouseEventArgs e)
        {
            base.OnMouseMove(e);
            if (_dragging)
            {
                Point cur = Control.MousePosition;
                int dx = cur.X - _dragStartMouse.X;
                int dy = cur.Y - _dragStartMouse.Y;
                if (Math.Abs(dx) > 3 || Math.Abs(dy) > 3)
                {
                    _moved = true;
                }
                if (_moved)
                {
                    Location = new Point(_dragStartForm.X + dx, _dragStartForm.Y + dy);
                }
            }
        }

        protected override void OnMouseUp(MouseEventArgs e)
        {
            base.OnMouseUp(e);
            if (e.Button == MouseButtons.Left && _dragging)
            {
                _dragging = false;
                if (_moved && _onMoved != null)
                {
                    _onMoved(Location);
                }
            }
        }

        protected override void OnMouseDoubleClick(MouseEventArgs e)
        {
            base.OnMouseDoubleClick(e);
            if (e.Button == MouseButtons.Left && !_moved && _onDoubleClick != null)
            {
                _onDoubleClick();
            }
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            base.OnPaint(e);
            Graphics g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.TextRenderingHint = System.Drawing.Text.TextRenderingHint.ClearTypeGridFit;

            Color bgColor = Color.FromArgb(28, 28, 30);
            Color borderColor = Color.FromArgb(72, 255, 255, 255);
            float borderWidth = 1f;
            Color dotColor = Color.FromArgb(142, 142, 147);
            bool glow = false;
            string displayText = _labelText;

            bool isConnected = _litedropOnline || _adbState == ConnState.ConnectedWifi || _adbState == ConnState.ConnectedUsb;
            bool anyTransferActive = _transferActive || _serverTransferActive;
            float activePercent = _transferActive ? (float)_transferPercent : _serverTransferPercent;

            if (_isDragHover)
            {
                bgColor = Color.FromArgb(24, 44, 72);
                borderColor = Color.FromArgb(230, 10, 132, 255);
                borderWidth = 1.8f;
                dotColor = Color.FromArgb(10, 132, 255);
                glow = true;
                displayText = "松手秒发手机";
            }
            else if (_transferActive)
            {
                bgColor = Color.FromArgb(28, 34, 44);
                borderColor = Color.FromArgb(170, 0, 122, 255);
                borderWidth = 1.4f;
                dotColor = Color.FromArgb(0, 122, 255);
                glow = true;
                displayText = string.IsNullOrEmpty(_transferText)
                    ? string.Format("发送中 {0}%", _transferPercent)
                    : _transferText;
            }
            else if (_flashMode == CapsuleFlashMode.Success)
            {
                bgColor = Color.FromArgb(22, 52, 34);
                borderColor = Color.FromArgb(220, 48, 209, 88);
                borderWidth = 1.6f;
                dotColor = Color.FromArgb(48, 209, 88);
                glow = true;
                displayText = string.IsNullOrEmpty(_flashText) ? "已发送至手机" : _flashText;
            }
            else if (_flashMode == CapsuleFlashMode.Error)
            {
                bgColor = Color.FromArgb(56, 26, 26);
                borderColor = Color.FromArgb(220, 255, 69, 58);
                borderWidth = 1.6f;
                dotColor = Color.FromArgb(255, 69, 58);
                glow = true;
                displayText = string.IsNullOrEmpty(_flashText) ? "发送失败" : _flashText;
            }
            else if (_serverTransferActive)
            {
                bgColor = Color.FromArgb(28, 34, 44);
                borderColor = Color.FromArgb(170, 0, 122, 255);
                borderWidth = 1.3f;
                dotColor = Color.FromArgb(0, 122, 255);
                glow = true;
                displayText = string.Format("传输中 {0}%", (int)Math.Round(_serverTransferPercent));
            }
            else if (isConnected)
            {
                dotColor = Color.FromArgb(48, 209, 88);
                glow = true;
            }
            else if (_adbState == ConnState.Connecting)
            {
                dotColor = Color.FromArgb(10, 132, 255);
            }

            Rectangle rect = new Rectangle(0, 0, Width - 1, Height - 1);
            using (GraphicsPath borderPath = CreateRoundRect(rect, (Height - 1) / 2))
            {
                using (SolidBrush bgBrush = new SolidBrush(bgColor))
                {
                    g.FillPath(bgBrush, borderPath);
                }

                if (anyTransferActive && activePercent > 0f)
                {
                    GraphicsState savedState = g.Save();
                    g.SetClip(borderPath);
                    float fillW = Width * (activePercent / 100.0f);
                    using (SolidBrush progBrush = new SolidBrush(Color.FromArgb(44, 0, 122, 255)))
                    {
                        g.FillRectangle(progBrush, 0f, 0f, fillW, Height);
                    }
                    float barH = 2.5f * _scale;
                    using (SolidBrush barBrush = new SolidBrush(Color.FromArgb(255, 0, 122, 255)))
                    {
                        g.FillRectangle(barBrush, 0f, Height - barH, fillW, barH);
                    }
                    g.Restore(savedState);
                }

                using (Pen borderPen = new Pen(borderColor, borderWidth))
                {
                    g.DrawPath(borderPen, borderPath);
                }
            }

            int dotSize = (int)(10 * _scale);
            int dotX = (int)(14 * _scale);
            int dotY = (Height - dotSize) / 2;

            if (glow)
            {
                using (SolidBrush glowBrush = new SolidBrush(Color.FromArgb(72, dotColor)))
                {
                    g.FillEllipse(glowBrush, dotX - 2, dotY - 2, dotSize + 4, dotSize + 4);
                }
            }

            using (SolidBrush dotBrush = new SolidBrush(dotColor))
            {
                g.FillEllipse(dotBrush, dotX, dotY, dotSize, dotSize);
            }

            bool showBattery = isConnected
                && _phoneBattery >= 0
                && _phoneBattery <= 100
                && !_isDragHover
                && _flashMode == CapsuleFlashMode.None;

            int gap = (int)(8 * _scale);
            int rightPad = (int)(12 * _scale);
            int batteryAreaW = 0;

            if (showBattery)
            {
                bool lowBat = (_phoneBattery < 20 && !_phoneCharging);
                Color batColor = lowBat
                    ? Color.FromArgb(255, 59, 48)       // Apple Red #FF3B30
                    : (_phoneCharging
                        ? Color.FromArgb(48, 209, 88)   // Apple Green #30D158
                        : Color.FromArgb(220, 255, 255, 255));

                string batText = _phoneBattery + "%";
                using (Font batFont = new Font("Microsoft YaHei UI", 8.2f, FontStyle.Bold, GraphicsUnit.Point))
                using (SolidBrush batTextBrush = new SolidBrush(lowBat ? batColor : Color.FromArgb(235, 255, 255, 255)))
                using (StringFormat batSf = new StringFormat())
                {
                    batSf.Alignment = StringAlignment.Far;
                    batSf.LineAlignment = StringAlignment.Center;
                    batSf.FormatFlags = StringFormatFlags.NoWrap;

                    SizeF measured = g.MeasureString(batText, batFont, 100, batSf);
                    int textW = (int)Math.Ceiling(measured.Width);
                    int iconW = _phoneCharging ? (int)(9 * _scale) : (int)(16 * _scale);
                    int iconGap = (int)(3 * _scale);
                    batteryAreaW = iconW + iconGap + textW + (int)(6 * _scale);

                    int textRight = Width - rightPad;
                    Rectangle batTextRect = new Rectangle(textRight - textW - 2, 0, textW + 2, Height);
                    g.DrawString(batText, batFont, batTextBrush, batTextRect, batSf);

                    int iconX = textRight - textW - iconGap - iconW;
                    if (_phoneCharging)
                    {
                        // Tiny crisp Apple-style lightning bolt
                        float cy = Height / 2.0f;
                        float s = _scale;
                        PointF[] bolt = new PointF[]
                        {
                            new PointF(iconX + 5.2f * s, cy - 5.5f * s),
                            new PointF(iconX + 0.8f * s, cy + 0.6f * s),
                            new PointF(iconX + 4.0f * s, cy + 0.6f * s),
                            new PointF(iconX + 2.8f * s, cy + 5.5f * s),
                            new PointF(iconX + 7.6f * s, cy - 0.8f * s),
                            new PointF(iconX + 4.4f * s, cy - 0.8f * s)
                        };
                        using (SolidBrush boltBrush = new SolidBrush(batColor))
                        {
                            g.FillPolygon(boltBrush, bolt);
                        }
                    }
                    else
                    {
                        // Compact battery glyph
                        int bw = (int)(13 * _scale);
                        int bh = (int)(8 * _scale);
                        int by = (Height - bh) / 2;
                        Rectangle bodyRect = new Rectangle(iconX, by, bw, bh);
                        using (Pen batPen = new Pen(batColor, Math.Max(1f, 1.1f * _scale)))
                        {
                            g.DrawRectangle(batPen, bodyRect);
                        }
                        // Battery cap
                        int capH = Math.Max(3, (int)(4 * _scale));
                        int capW = Math.Max(1, (int)(1.8f * _scale));
                        using (SolidBrush capBrush = new SolidBrush(batColor))
                        {
                            g.FillRectangle(capBrush, iconX + bw + 1, (Height - capH) / 2, capW, capH);
                            int innerMaxW = Math.Max(1, bw - 3);
                            int fillBatW = Math.Max(1, (int)Math.Round(innerMaxW * (_phoneBattery / 100.0)));
                            g.FillRectangle(capBrush, iconX + 2, by + 2, fillBatW, Math.Max(1, bh - 3));
                        }
                    }
                }
            }

            Rectangle textRect = new Rectangle(dotX + dotSize + gap, 0, Width - (dotX + dotSize + gap + rightPad + batteryAreaW), Height);
            using (Font font = new Font("Microsoft YaHei UI", 9.0f, FontStyle.Bold, GraphicsUnit.Point))
            using (SolidBrush textBrush = new SolidBrush(Color.White))
            using (StringFormat sf = new StringFormat())
            {
                sf.Alignment = StringAlignment.Near;
                sf.LineAlignment = StringAlignment.Center;
                sf.Trimming = StringTrimming.EllipsisCharacter;
                sf.FormatFlags = StringFormatFlags.NoWrap;
                g.DrawString(displayText, font, textBrush, textRect, sf);
            }
        }

        private static GraphicsPath CreateRoundRect(Rectangle r, int radius)
        {
            GraphicsPath path = new GraphicsPath();
            int d = radius * 2;
            path.AddArc(r.X, r.Y, d, d, 180, 90);
            path.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            path.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            path.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            path.CloseFigure();
            return path;
        }
    }

    public class TrayContext : ApplicationContext
    {
        private static readonly string BASE_DIR = AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\', '/');
        private static readonly string SETTINGS_PATH = Path.Combine(BASE_DIR, "tray-settings.json");
        private static readonly string LAST_PHONE_PATH = Path.Combine(BASE_DIR, "last-phone.json");
        private static readonly string LAUNCH_VBS = Path.Combine(BASE_DIR, "launch.vbs");
        private static readonly string LAUNCH_PS1 = Path.Combine(BASE_DIR, "launch.ps1");
        private const string LITEDROP_STATE_URL = "http://127.0.0.1:19876/api/state";
        private const string LITEDROP_SEND_URL = "http://127.0.0.1:19876/api/send-file";
        private const string LITEDROP_RING_URL = "http://127.0.0.1:19876/api/phone/device/ring";
        private const string LITEDROP_SCREEN_URL = "http://127.0.0.1:19876/api/phone/device/screen";
        private const string LITEDROP_NOTIFY_CONFIG_URL = "http://127.0.0.1:19876/api/notify/config";
        private const int ADB_PORT = 5555;

        private readonly string _adbPath;
        private string _scrcpyExe;
        private readonly JavaScriptSerializer _json = new JavaScriptSerializer();
        private readonly Win32LocalEngine _localEngine;

        private readonly NotifyIcon _trayIcon;
        private readonly ContextMenuStrip _menu;
        private readonly ToolStripMenuItem _miLiteDropStatus;
        private readonly ToolStripMenuItem _miAdbStatus;
        private readonly ToolStripMenuItem _miMuteNotif;
        private readonly ToolStripMenuItem _miBlacklistMenu;
        private readonly ToolStripMenuItem _miToggleCapsule;
        private readonly CapsuleForm _capsule;
        private readonly System.Windows.Forms.Timer _pollTimer;
        private readonly System.Windows.Forms.Timer _autoReconnectTimer;
        private readonly System.Windows.Forms.Timer _clickTimer;
        private readonly System.Windows.Forms.Timer _memTrimTimer;

        private TraySettings _settings;
        private ConnState _currentState = ConnState.Disconnected;
        private string _currentModel = "";
        private string _currentSerial = "";
        private bool _litedropOnline = false;
        private string _litedropPhoneName = "";
        private string _litedropPhoneIp = "";
        private int _phoneBattery = -1;
        private bool _phoneCharging = false;
        private bool _serverTransferActive = false;
        private float _serverTransferPercent = 0f;
        private int _isChecking = 0;
        private int _isReconnecting = 0;
        private int _isEnablingTcpip = 0;
        private readonly object _usbTcpipLock = new object();
        private readonly HashSet<string> _usbTcpipEnabledSerials = new HashSet<string>();
        private readonly object _dropQueueLock = new object();
        private readonly Queue<string> _dropFileQueue = new Queue<string>();
        private bool _isDropUploading = false;
        private Icon _currentTrayIconHandle = null;
        private string _lastSavedTarget = "";
        private bool _notifyMuted = false;
        private string _lastNotifCode = "";
        private DateTime _lastNotifCodeAt = DateTime.MinValue;
        private IosNotifyBannerForm _notifyBanner = null;

        [DllImport("user32.dll", SetLastError = true)]
        private static extern bool DestroyIcon(IntPtr hIcon);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool SetProcessWorkingSetSize(IntPtr hProcess, IntPtr minSize, IntPtr maxSize);

        private static void TrimMemory()
        {
            try
            {
                GC.Collect(GC.MaxGeneration, GCCollectionMode.Optimized, false);
                using (Process p = Process.GetCurrentProcess())
                {
                    SetProcessWorkingSetSize(p.Handle, (IntPtr)(-1), (IntPtr)(-1));
                }
            }
            catch { }
        }

        public TrayContext()
        {
            _adbPath = ResolveAdbPath();
            _scrcpyExe = ResolveScrcpyPath();

            _settings = LoadSettings();

            _menu = new ContextMenuStrip();
            _miLiteDropStatus = new ToolStripMenuItem("轻传：正在检测...") { Enabled = false };
            _miAdbStatus = new ToolStripMenuItem("投屏/ADB：正在检测...") { Enabled = false };
            ToolStripMenuItem miOpenTransfer = new ToolStripMenuItem("打开轻传", null, delegate { OpenTransferWeb(); });
            ToolStripMenuItem miOpenScrcpy = new ToolStripMenuItem("打开手机投屏", null, delegate { OpenScrcpy(); });
            ToolStripMenuItem miRingPhone = new ToolStripMenuItem("查找手机（响铃）", null, delegate { TriggerPhoneRing(); });
            ToolStripMenuItem miTogglePhoneScreen = new ToolStripMenuItem("手机息屏 / 亮屏", null, delegate { TriggerPhoneScreenToggle(); });
            ToolStripMenuItem miReconnect = new ToolStripMenuItem("立即重连手机", null, delegate { TriggerManualReconnect(); });
            _miMuteNotif = new ToolStripMenuItem("静音手机通知", null, delegate { ToggleNotifyMute(); });
            _miMuteNotif.Checked = false;
            _miBlacklistMenu = new ToolStripMenuItem("通知黑名单管理");
            _miBlacklistMenu.DropDownItems.Add(new ToolStripMenuItem("加载中...") { Enabled = false });
            _miBlacklistMenu.DropDownOpening += delegate { RefreshBlacklistMenuItems(); };
            _miToggleCapsule = new ToolStripMenuItem("显示桌面小胶囊", null, delegate { ToggleCapsule(); });
            _miToggleCapsule.Checked = _settings.showCapsule;
            ToolStripMenuItem miResetPos = new ToolStripMenuItem("重置胶囊位置", null, delegate { ResetCapsulePosition(); });
            ToolStripMenuItem miExit = new ToolStripMenuItem("退出", null, delegate { ExitApp(); });

            _menu.Items.Add(_miLiteDropStatus);
            _menu.Items.Add(_miAdbStatus);
            _menu.Items.Add(new ToolStripSeparator());
            _menu.Items.Add(miOpenTransfer);
            _menu.Items.Add(miOpenScrcpy);
            _menu.Items.Add(miRingPhone);
            _menu.Items.Add(miTogglePhoneScreen);
            _menu.Items.Add(miReconnect);
            _menu.Items.Add(new ToolStripSeparator());
            _menu.Items.Add(_miMuteNotif);
            _menu.Items.Add(_miBlacklistMenu);
            _menu.Items.Add(new ToolStripSeparator());
            _menu.Items.Add(_miToggleCapsule);
            _menu.Items.Add(miResetPos);
            _menu.Items.Add(new ToolStripSeparator());
            _menu.Items.Add(miExit);

            _localEngine = new Win32LocalEngine(OnNotifyReceived);
            _localEngine.Start();

            _capsule = new CapsuleForm(_menu, OpenTransferWeb, OnCapsuleMoved, OnCapsuleFilesDropped);
            ApplyCapsulePosition();
            if (_settings.showCapsule)
            {
                _capsule.Show();
                _capsule.BringToFront();
            }

            _trayIcon = new NotifyIcon();
            _trayIcon.ContextMenuStrip = _menu;
            UpdateVisuals(ConnState.Disconnected, "", "", false, "", "");
            _trayIcon.Visible = true;

            _clickTimer = new System.Windows.Forms.Timer { Interval = 220 };
            _clickTimer.Tick += delegate
            {
                _clickTimer.Stop();
                ToggleCapsule();
            };

            _trayIcon.MouseClick += delegate(object sender, MouseEventArgs e)
            {
                if (e.Button == MouseButtons.Left)
                {
                    _clickTimer.Stop();
                    _clickTimer.Start();
                }
            };

            _trayIcon.MouseDoubleClick += delegate(object sender, MouseEventArgs e)
            {
                if (e.Button == MouseButtons.Left)
                {
                    _clickTimer.Stop();
                    OpenTransferWeb();
                }
            };

            _trayIcon.BalloonTipClicked += delegate
            {
                OnBalloonTipClicked();
            };

            _pollTimer = new System.Windows.Forms.Timer { Interval = 5000 };
            _pollTimer.Tick += delegate { PollStatusAsync(false); };
            _pollTimer.Start();

            _autoReconnectTimer = new System.Windows.Forms.Timer { Interval = 30000 };
            _autoReconnectTimer.Tick += delegate
            {
                if (_currentState == ConnState.Disconnected)
                {
                    SilentAutoReconnectAsync();
                }
            };
            _autoReconnectTimer.Start();

            _memTrimTimer = new System.Windows.Forms.Timer { Interval = 60000 };
            _memTrimTimer.Tick += delegate { TrimMemory(); };
            _memTrimTimer.Start();

            // Initial check + quick auto-reconnect on startup + ensure LiteDrop receiver running
            Task.Run(async delegate
            {
                try
                {
                    if (File.Exists(LAUNCH_PS1))
                    {
                        RunProcessCapture(
                            "powershell.exe",
                            "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File \"" + LAUNCH_PS1 + "\" -NoBrowser",
                            8000
                        );
                    }
                }
                catch { }
                StatusSnapshot snap = CheckAdbDevices();
                LiteDropStateResp gd = FetchLiteDropState();
                NotifyConfigResp ncfg = FetchNotifyConfig();
                SafeUi(delegate
                {
                    ApplyStateSnapshot(snap, gd);
                    if (ncfg != null && ncfg.ok)
                    {
                        _notifyMuted = ncfg.muted;
                        _miMuteNotif.Checked = _notifyMuted;
                    }
                });
                if (snap.State == ConnState.Disconnected)
                {
                    await Task.Delay(1500);
                    SilentAutoReconnectAsync();
                }
                await Task.Delay(2500);
                TrimMemory();
            });
        }

        private static string FindWinGetScrcpyTool(string exeName)
        {
            try
            {
                string localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
                if (!string.IsNullOrEmpty(localAppData))
                {
                    string linkPath = Path.Combine(localAppData, @"Microsoft\WinGet\Links\" + exeName);
                    if (File.Exists(linkPath)) return linkPath;

                    string pkgRoot = Path.Combine(localAppData, @"Microsoft\WinGet\Packages");
                    if (Directory.Exists(pkgRoot))
                    {
                        string[] pkgDirs = Directory.GetDirectories(pkgRoot, "Genymobile.scrcpy_*");
                        Array.Sort(pkgDirs, StringComparer.OrdinalIgnoreCase);
                        Array.Reverse(pkgDirs);
                        foreach (string pkgDir in pkgDirs)
                        {
                            string direct = Path.Combine(pkgDir, exeName);
                            if (File.Exists(direct)) return direct;

                            string[] subDirs = Directory.GetDirectories(pkgDir);
                            Array.Sort(subDirs, StringComparer.OrdinalIgnoreCase);
                            Array.Reverse(subDirs);
                            foreach (string sub in subDirs)
                            {
                                string nested = Path.Combine(sub, exeName);
                                if (File.Exists(nested)) return nested;
                            }
                        }
                    }
                }
            }
            catch { }

            try
            {
                string pathEnv = Environment.GetEnvironmentVariable("PATH") ?? "";
                foreach (string rawDir in pathEnv.Split(Path.PathSeparator))
                {
                    string dir = (rawDir ?? "").Trim().Trim('"');
                    if (string.IsNullOrEmpty(dir)) continue;
                    string candidate = Path.Combine(dir, exeName);
                    if (File.Exists(candidate)) return candidate;
                }
            }
            catch { }

            return "";
        }

        private string ResolveScrcpyPath()
        {
            return FindWinGetScrcpyTool("scrcpy.exe");
        }

        private string ResolveAdbPath()
        {
            const string fixedAdb = @"C:\android-toolchain\sdk\platform-tools\adb.exe";
            if (File.Exists(fixedAdb)) return fixedAdb;
            string fromWinGet = FindWinGetScrcpyTool("adb.exe");
            return string.IsNullOrEmpty(fromWinGet) ? "adb.exe" : fromWinGet;
        }

        private TraySettings LoadSettings()
        {
            try
            {
                if (File.Exists(SETTINGS_PATH))
                {
                    string txt = File.ReadAllText(SETTINGS_PATH, Encoding.UTF8);
                    TraySettings s = _json.Deserialize<TraySettings>(txt);
                    if (s != null) return s;
                }
            }
            catch { }
            return new TraySettings();
        }

        private static void WriteTextAtomic(string targetPath, string content)
        {
            string dir = Path.GetDirectoryName(targetPath);
            if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
            string tmpPath = targetPath + "." + Process.GetCurrentProcess().Id + "." + Guid.NewGuid().ToString("N").Substring(0, 8) + ".tmp";
            try
            {
                File.WriteAllText(tmpPath, content, Encoding.UTF8);
                for (int attempt = 0; attempt < 5; attempt++)
                {
                    try
                    {
                        if (File.Exists(targetPath))
                        {
                            File.Replace(tmpPath, targetPath, null, true);
                        }
                        else
                        {
                            File.Move(tmpPath, targetPath);
                        }
                        return;
                    }
                    catch (IOException)
                    {
                        if (attempt == 4) throw;
                        Thread.Sleep(25);
                    }
                    catch (UnauthorizedAccessException)
                    {
                        if (attempt == 4) throw;
                        Thread.Sleep(25);
                    }
                }
            }
            finally
            {
                try { if (File.Exists(tmpPath)) File.Delete(tmpPath); } catch { }
            }
        }

        private void SaveSettings()
        {
            try
            {
                Directory.CreateDirectory(BASE_DIR);
                File.WriteAllText(SETTINGS_PATH, _json.Serialize(_settings), Encoding.UTF8);
            }
            catch { }
        }

        private void SaveLastPhone(string target)
        {
            try
            {
                if (string.IsNullOrEmpty(target) || target == _lastSavedTarget) return;
                Match m = Regex.Match(target ?? "", @"^(\d{1,3}(?:\.\d{1,3}){3}):(\d+)$");
                if (!m.Success) return;
                _lastSavedTarget = target;
                Directory.CreateDirectory(BASE_DIR);

                LastPhoneState prev = LoadLastPhone();
                List<string> merged = new List<string>();
                merged.Add(target);
                if (prev != null)
                {
                    if (prev.history != null)
                    {
                        foreach (string h in prev.history)
                        {
                            if (!string.IsNullOrEmpty(h) && !merged.Contains(h) && merged.Count < 10)
                            {
                                merged.Add(h);
                            }
                        }
                    }
                    if (!string.IsNullOrEmpty(prev.target) && !merged.Contains(prev.target) && merged.Count < 10)
                    {
                        merged.Add(prev.target);
                    }
                }

                LastPhoneState st = new LastPhoneState
                {
                    ip = m.Groups[1].Value,
                    port = int.Parse(m.Groups[2].Value),
                    target = target,
                    history = merged,
                    updatedAt = DateTime.UtcNow.ToString("o")
                };
                File.WriteAllText(LAST_PHONE_PATH, _json.Serialize(st), Encoding.UTF8);
            }
            catch { }
        }

        private LastPhoneState LoadLastPhone()
        {
            try
            {
                if (File.Exists(LAST_PHONE_PATH))
                {
                    string txt = File.ReadAllText(LAST_PHONE_PATH, Encoding.UTF8);
                    return _json.Deserialize<LastPhoneState>(txt);
                }
            }
            catch { }
            return null;
        }

        private void ApplyCapsulePosition()
        {
            Rectangle wa = Screen.PrimaryScreen.WorkingArea;
            float sc = _capsule.DpiScale;
            int defaultX = wa.Right - _capsule.Width - (int)(28 * sc);
            int defaultY = wa.Top + (int)(56 * sc);

            bool hasSaved = _settings.hasPosition ||
                (_settings.x != int.MinValue && _settings.y != int.MinValue && !(_settings.x == -1 && _settings.y == -1));

            if (hasSaved)
            {
                Rectangle savedRect = new Rectangle(_settings.x, _settings.y, _capsule.Width, _capsule.Height);
                bool visibleOnAny = false;
                foreach (Screen scr in Screen.AllScreens)
                {
                    Rectangle inter = Rectangle.Intersect(scr.WorkingArea, savedRect);
                    if (inter.Width >= 24 && inter.Height >= 16)
                    {
                        visibleOnAny = true;
                        break;
                    }
                }
                if (visibleOnAny)
                {
                    _capsule.Location = new Point(_settings.x, _settings.y);
                    return;
                }
            }
            _capsule.Location = new Point(defaultX, defaultY);
        }

        private void ResetCapsulePosition()
        {
            _settings.x = int.MinValue;
            _settings.y = int.MinValue;
            _settings.hasPosition = false;
            _settings.showCapsule = true;
            _miToggleCapsule.Checked = true;
            SaveSettings();
            ApplyCapsulePosition();
            _capsule.Show();
        }

        private void OnCapsuleMoved(Point pt)
        {
            _settings.x = pt.X;
            _settings.y = pt.Y;
            _settings.hasPosition = true;
            SaveSettings();
        }

        private void ToggleCapsule()
        {
            _settings.showCapsule = !_settings.showCapsule;
            _miToggleCapsule.Checked = _settings.showCapsule;
            SaveSettings();
            if (_settings.showCapsule)
            {
                _capsule.Show();
            }
            else
            {
                _capsule.Hide();
            }
        }

        private void SafeUi(Action action)
        {
            try
            {
                if (_capsule != null && !_capsule.IsDisposed)
                {
                    if (_capsule.InvokeRequired)
                    {
                        _capsule.BeginInvoke(action);
                    }
                    else
                    {
                        action();
                    }
                }
            }
            catch { }
        }

        private void ApplyStateSnapshot(StatusSnapshot snap, LiteDropStateResp gd)
        {
            bool gdOnline = (gd != null && (gd.phoneOnline || (gd.phone != null && gd.phone.online == true)));
            string gdName = "";
            string gdIp = "";
            int bat = -1;
            bool chg = false;
            if (gdOnline && gd.phone != null)
            {
                gdName = !string.IsNullOrEmpty(gd.phone.name) ? gd.phone.name : (gd.phone.model ?? "");
                gdIp = gd.phone.ip ?? "";
                if (gd.phone.battery.HasValue) bat = gd.phone.battery.Value;
                if (gd.phone.charging.HasValue) chg = gd.phone.charging.Value;
            }

            bool xferActive = (gd != null && gd.transfer != null && gd.transfer.active == true);
            float xferPct = (xferActive && gd.transfer.percent.HasValue) ? (float)gd.transfer.percent.Value : 0f;

            _phoneBattery = bat;
            _phoneCharging = chg;
            _serverTransferActive = xferActive;
            _serverTransferPercent = xferPct;

            int desiredInterval = xferActive ? 1000 : 5000;
            if (_pollTimer.Interval != desiredInterval)
            {
                _pollTimer.Interval = desiredInterval;
            }

            _capsule.SetPhoneTelemetry(_phoneBattery, _phoneCharging, _serverTransferActive, _serverTransferPercent);
            UpdateVisuals(snap.State, snap.Model, snap.Serial, gdOnline, gdName, gdIp);
        }

        private void UpdateVisuals(ConnState state, string model, string serial)
        {
            UpdateVisuals(state, model, serial, _litedropOnline, _litedropPhoneName, _litedropPhoneIp);
        }

        private void UpdateVisuals(ConnState state, string model, string serial, bool litedropOnline, string litedropPhoneName, string litedropPhoneIp)
        {
            _currentState = state;
            _currentModel = model ?? "";
            _currentSerial = serial ?? "";
            _litedropOnline = litedropOnline;
            _litedropPhoneName = litedropPhoneName ?? "";
            _litedropPhoneIp = litedropPhoneIp ?? "";

            string gdMenuText;
            if (_litedropOnline)
            {
                string gdLabel = !string.IsNullOrEmpty(_litedropPhoneName) ? _litedropPhoneName : "手机";
                gdMenuText = string.IsNullOrEmpty(_litedropPhoneIp)
                    ? string.Format("轻传：在线 ({0})", gdLabel)
                    : string.Format("轻传：在线 ({0} · {1})", gdLabel, _litedropPhoneIp);
            }
            else
            {
                gdMenuText = "轻传：离线";
            }

            string adbMenuText;
            string adbShort;
            if (state == ConnState.ConnectedWifi)
            {
                string disp = string.IsNullOrEmpty(_currentModel) ? _currentSerial : _currentModel;
                adbMenuText = string.Format("投屏/ADB：无线已连 ({0})", disp);
                adbShort = "无线";
            }
            else if (state == ConnState.ConnectedUsb)
            {
                string disp = string.IsNullOrEmpty(_currentModel) ? _currentSerial : _currentModel;
                adbMenuText = string.Format("投屏/ADB：有线已连 ({0})", disp);
                adbShort = "有线";
            }
            else if (state == ConnState.Connecting)
            {
                adbMenuText = "投屏/ADB：正在连接...";
                adbShort = "连接中";
            }
            else
            {
                adbMenuText = "投屏/ADB：未连接";
                adbShort = "未连";
            }

            string tip = string.Format("轻传:{0} | 投屏:{1}", _litedropOnline ? "在线" : "离线", adbShort);
            if (_litedropOnline && !string.IsNullOrEmpty(_litedropPhoneIp))
            {
                tip = tip + "\n" + _litedropPhoneIp;
            }
            if ((_litedropOnline || state == ConnState.ConnectedWifi || state == ConnState.ConnectedUsb) && _phoneBattery >= 0 && _phoneBattery <= 100)
            {
                tip = tip + (_phoneCharging ? string.Format(" ⚡{0}%", _phoneBattery) : string.Format(" {0}%", _phoneBattery));
            }

            _miLiteDropStatus.Text = gdMenuText;
            _miAdbStatus.Text = adbMenuText;
            _trayIcon.Text = tip.Length > 63 ? tip.Substring(0, 63) : tip;
            _capsule.SetDualStatus(state, _litedropOnline, _currentModel);

            ConnState effectiveIconState = state;
            if (_litedropOnline && state != ConnState.ConnectedWifi && state != ConnState.ConnectedUsb)
            {
                effectiveIconState = ConnState.ConnectedWifi;
            }

            Icon nextIcon = CreateTrayIcon(effectiveIconState);
            Icon prevIcon = _currentTrayIconHandle;
            _trayIcon.Icon = nextIcon;
            _currentTrayIconHandle = nextIcon;
            if (prevIcon != null)
            {
                try
                {
                    IntPtr h = prevIcon.Handle;
                    prevIcon.Dispose();
                    DestroyIcon(h);
                }
                catch { }
            }
        }

        private Icon CreateTrayIcon(ConnState state)
        {
            using (Bitmap bmp = new Bitmap(32, 32))
            using (Graphics g = Graphics.FromImage(bmp))
            {
                g.SmoothingMode = SmoothingMode.AntiAlias;
                g.Clear(Color.Transparent);

                // Phone body
                Rectangle phoneRect = new Rectangle(6, 3, 16, 25);
                using (GraphicsPath p = CreateRoundRectPath(phoneRect, 3))
                using (SolidBrush bodyBrush = new SolidBrush(Color.FromArgb(44, 44, 46)))
                using (Pen borderPen = new Pen(Color.FromArgb(235, 235, 240), 2f))
                {
                    g.FillPath(bodyBrush, p);
                    g.DrawPath(borderPen, p);
                }

                // Screen notch / speaker bar
                using (Pen barPen = new Pen(Color.FromArgb(180, 180, 188), 1.6f))
                {
                    g.DrawLine(barPen, 12, 6, 16, 6);
                }

                // Big status badge at bottom-right
                Color dotColor = Color.FromArgb(142, 142, 147);
                if (state == ConnState.ConnectedWifi || state == ConnState.ConnectedUsb)
                {
                    dotColor = Color.FromArgb(52, 199, 89);
                }
                else if (state == ConnState.Connecting)
                {
                    dotColor = Color.FromArgb(10, 132, 255);
                }

                Rectangle dotRect = new Rectangle(17, 17, 13, 13);
                using (SolidBrush ringBrush = new SolidBrush(Color.FromArgb(24, 24, 26)))
                {
                    g.FillEllipse(ringBrush, 15, 15, 17, 17);
                }
                using (SolidBrush dotBrush = new SolidBrush(dotColor))
                {
                    g.FillEllipse(dotBrush, dotRect);
                }

                IntPtr hIcon = bmp.GetHicon();
                return Icon.FromHandle(hIcon);
            }
        }

        private static GraphicsPath CreateRoundRectPath(Rectangle r, int radius)
        {
            GraphicsPath path = new GraphicsPath();
            int d = radius * 2;
            path.AddArc(r.X, r.Y, d, d, 180, 90);
            path.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            path.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            path.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            path.CloseFigure();
            return path;
        }

        private string RunProcessCapture(string fileName, string args, int timeoutMs)
        {
            try
            {
                ProcessStartInfo psi = new ProcessStartInfo
                {
                    FileName = fileName,
                    Arguments = args,
                    UseShellExecute = false,
                    CreateNoWindow = true,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    StandardOutputEncoding = Encoding.UTF8,
                    StandardErrorEncoding = Encoding.UTF8
                };
                using (Process proc = Process.Start(psi))
                {
                    if (proc == null) return "";

                    StringBuilder outSb = new StringBuilder();
                    object outLock = new object();
                    using (ManualResetEventSlim outDone = new ManualResetEventSlim(false))
                    using (ManualResetEventSlim errDone = new ManualResetEventSlim(false))
                    {
                        proc.OutputDataReceived += delegate(object sender, DataReceivedEventArgs e)
                        {
                            if (e.Data == null)
                            {
                                outDone.Set();
                            }
                            else
                            {
                                lock (outLock)
                                {
                                    outSb.AppendLine(e.Data);
                                }
                            }
                        };
                        proc.ErrorDataReceived += delegate(object sender, DataReceivedEventArgs e)
                        {
                            if (e.Data == null)
                            {
                                errDone.Set();
                            }
                        };

                        proc.BeginOutputReadLine();
                        proc.BeginErrorReadLine();

                        bool exited = proc.WaitForExit(timeoutMs);
                        if (!exited)
                        {
                            try { proc.Kill(); } catch { }
                            try { proc.WaitForExit(1000); } catch { }
                        }
                        else
                        {
                            outDone.Wait(500);
                            errDone.Wait(500);
                        }
                    }

                    lock (outLock)
                    {
                        return outSb.ToString();
                    }
                }
            }
            catch
            {
                return "";
            }
        }

        private LiteDropStateResp FetchLiteDropState()
        {
            try
            {
                HttpWebRequest req = (HttpWebRequest)WebRequest.Create(LITEDROP_STATE_URL);
                req.Method = "GET";
                req.Proxy = null;
                req.Timeout = 1500;
                req.ReadWriteTimeout = 1500;
                req.KeepAlive = false;
                using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
                using (Stream st = resp.GetResponseStream())
                using (StreamReader sr = new StreamReader(st, Encoding.UTF8))
                {
                    string body = sr.ReadToEnd();
                    JavaScriptSerializer ser = new JavaScriptSerializer();
                    return ser.Deserialize<LiteDropStateResp>(body);
                }
            }
            catch
            {
                return null;
            }
        }

        private static void CollectDroppedFiles(string[] rawPaths, List<string> result)
        {
            if (rawPaths == null) return;
            foreach (string raw in rawPaths)
            {
                if (string.IsNullOrEmpty(raw)) continue;
                try
                {
                    if (File.Exists(raw))
                    {
                        result.Add(raw);
                    }
                    else if (Directory.Exists(raw))
                    {
                        CollectDirectoryFiles(raw, result);
                    }
                }
                catch { }
            }
        }

        private static void CollectDirectoryFiles(string dir, List<string> result)
        {
            try
            {
                foreach (string f in Directory.GetFiles(dir))
                {
                    result.Add(f);
                }
            }
            catch { }

            try
            {
                foreach (string sub in Directory.GetDirectories(dir))
                {
                    CollectDirectoryFiles(sub, result);
                }
            }
            catch { }
        }

        private void OnCapsuleFilesDropped(string[] droppedPaths)
        {
            List<string> files = new List<string>();
            CollectDroppedFiles(droppedPaths, files);
            if (files.Count == 0)
            {
                SafeUi(delegate
                {
                    _capsule.ShowFlash(CapsuleFlashMode.Error, "未发现可发文件", 2000);
                });
                return;
            }

            bool startWorker = false;
            lock (_dropQueueLock)
            {
                foreach (string f in files)
                {
                    _dropFileQueue.Enqueue(f);
                }
                if (!_isDropUploading)
                {
                    _isDropUploading = true;
                    startWorker = true;
                }
            }

            if (startWorker)
            {
                Task.Run(delegate { ProcessDropUploadQueue(); });
            }
        }

        private void ProcessDropUploadQueue()
        {
            int totalSent = 0;
            int totalFailed = 0;
            int batchTotal = 0;
            string lastError = "";

            try
            {
                while (true)
                {
                    string nextFile;
                    lock (_dropQueueLock)
                    {
                        if (_dropFileQueue.Count == 0)
                        {
                            _isDropUploading = false;
                            break;
                        }
                        int remaining = _dropFileQueue.Count;
                        if (batchTotal < totalSent + totalFailed + remaining)
                        {
                            batchTotal = totalSent + totalFailed + remaining;
                        }
                        nextFile = _dropFileQueue.Dequeue();
                    }

                    int currentIndex = totalSent + totalFailed + 1;
                    string err;
                    bool ok = UploadSingleFileToLiteDrop(nextFile, currentIndex, batchTotal, out err);
                    if (ok)
                    {
                        totalSent += 1;
                    }
                    else
                    {
                        totalFailed += 1;
                        if (!string.IsNullOrEmpty(err)) lastError = err;
                    }
                }
            }
            catch (Exception ex)
            {
                lock (_dropQueueLock)
                {
                    _isDropUploading = false;
                }
                totalFailed += 1;
                lastError = ex.Message;
            }

            LiteDropStateResp gd = FetchLiteDropState();
            StatusSnapshot curSnap = new StatusSnapshot { State = _currentState, Model = _currentModel, Serial = _currentSerial };

            SafeUi(delegate
            {
                _capsule.SetTransferProgress(false, 0, "");
                ApplyStateSnapshot(curSnap, gd);

                if (totalFailed == 0 && totalSent > 0)
                {
                    string msg = totalSent == 1 ? "已发送至手机" : string.Format("已发送 {0} 个文件", totalSent);
                    _capsule.ShowFlash(CapsuleFlashMode.Success, msg, 2200);
                }
                else
                {
                    string shortErr = string.IsNullOrEmpty(lastError) ? "请确认手机已打开轻传" : lastError;
                    string capMsg = totalSent > 0
                        ? string.Format("成功{0} 失败{1}", totalSent, totalFailed)
                        : "发送失败";
                    _capsule.ShowFlash(CapsuleFlashMode.Error, capMsg, 2600);
                    try
                    {
                        _trayIcon.ShowBalloonTip(3200, "轻传发送失败", shortErr, ToolTipIcon.Warning);
                    }
                    catch { }
                }
            });
        }

        private bool UploadSingleFileToLiteDrop(string filePath, int index, int total, out string errorMsg)
        {
            errorMsg = "";
            try
            {
                FileInfo fi = new FileInfo(filePath);
                if (!fi.Exists)
                {
                    errorMsg = "文件不存在";
                    return false;
                }

                HttpWebRequest req = (HttpWebRequest)WebRequest.Create(LITEDROP_SEND_URL);
                req.Method = "POST";
                req.Proxy = null;
                req.AllowWriteStreamBuffering = false;
                req.SendChunked = false;
                req.ContentLength = fi.Length;
                req.ContentType = "application/octet-stream";
                req.Timeout = 180000;
                req.ReadWriteTimeout = 180000;
                req.KeepAlive = false;
                req.Headers["X-File-Name"] = Uri.EscapeDataString(fi.Name);

                string prefix = total > 1 ? string.Format("发 {0}/{1} · ", index, total) : "发送中 ";
                SafeUi(delegate { _capsule.SetTransferProgress(true, 0, prefix + "0%"); });

                long totalBytes = fi.Length;
                long sentBytes = 0;
                int lastPct = -1;
                long lastTick = Environment.TickCount;

                using (FileStream fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
                using (Stream reqStream = req.GetRequestStream())
                {
                    byte[] buffer = new byte[65536];
                    int read;
                    while ((read = fs.Read(buffer, 0, buffer.Length)) > 0)
                    {
                        reqStream.Write(buffer, 0, read);
                        sentBytes += read;
                        int pct = totalBytes > 0 ? (int)Math.Min(99, (sentBytes * 100L) / totalBytes) : 99;
                        long nowTick = Environment.TickCount;
                        if (pct != lastPct && (nowTick - lastTick >= 80 || pct >= 99))
                        {
                            lastPct = pct;
                            lastTick = nowTick;
                            int capPct = pct;
                            string capTxt = prefix + capPct + "%";
                            SafeUi(delegate { _capsule.SetTransferProgress(true, capPct, capTxt); });
                        }
                    }
                    reqStream.Flush();
                }

                using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
                using (Stream rs = resp.GetResponseStream())
                using (StreamReader sr = new StreamReader(rs, Encoding.UTF8))
                {
                    string body = sr.ReadToEnd();
                    JavaScriptSerializer ser = new JavaScriptSerializer();
                    LiteDropApiResp parsed = ser.Deserialize<LiteDropApiResp>(body);
                    if (resp.StatusCode == HttpStatusCode.OK && parsed != null && parsed.ok)
                    {
                        SafeUi(delegate { _capsule.SetTransferProgress(true, 100, prefix + "100%"); });
                        return true;
                    }
                    errorMsg = (parsed != null && !string.IsNullOrEmpty(parsed.error)) ? parsed.error : "手机接收失败";
                    return false;
                }
            }
            catch (WebException wex)
            {
                try
                {
                    if (wex.Response != null)
                    {
                        using (Stream rs = wex.Response.GetResponseStream())
                        using (StreamReader sr = new StreamReader(rs, Encoding.UTF8))
                        {
                            string body = sr.ReadToEnd();
                            JavaScriptSerializer ser = new JavaScriptSerializer();
                            LiteDropApiResp parsed = ser.Deserialize<LiteDropApiResp>(body);
                            if (parsed != null && !string.IsNullOrEmpty(parsed.error))
                            {
                                errorMsg = parsed.error;
                                return false;
                            }
                        }
                    }
                }
                catch { }
                errorMsg = "无法连接本机轻传服务（请确认服务运行中）";
                return false;
            }
            catch (Exception ex)
            {
                errorMsg = ex.Message;
                return false;
            }
        }

        private StatusSnapshot CheckAdbDevices()
        {
            StatusSnapshot snap = new StatusSnapshot();
            string output = RunProcessCapture(_adbPath, "devices -l", 5000);
            string[] lines = output.Split(new char[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries);

            string wifiSerial = "";
            string wifiModel = "";
            string usbSerial = "";
            string usbModel = "";

            foreach (string raw in lines)
            {
                string line = raw.Trim();
                if (line.Length == 0 || line.StartsWith("List of devices")) continue;
                Match m = Regex.Match(line, @"^(\S+)\s+(\S+)(.*)$");
                if (!m.Success) continue;
                string serial = m.Groups[1].Value;
                string state = m.Groups[2].Value;
                string rest = m.Groups[3].Value;
                if (state != "device") continue;

                Match mm = Regex.Match(rest, @"model:(\S+)");
                string model = mm.Success ? mm.Groups[1].Value.Replace("_", " ") : serial;
                bool isWifi = Regex.IsMatch(serial, @"^(\d{1,3}\.){3}\d{1,3}:\d+$");
                if (isWifi && string.IsNullOrEmpty(wifiSerial))
                {
                    wifiSerial = serial;
                    wifiModel = model;
                }
                else if (!isWifi && string.IsNullOrEmpty(usbSerial))
                {
                    usbSerial = serial;
                    usbModel = model;
                }
            }

            if (!string.IsNullOrEmpty(wifiSerial))
            {
                snap.State = ConnState.ConnectedWifi;
                snap.Serial = wifiSerial;
                snap.Model = wifiModel;
                SaveLastPhone(wifiSerial);
            }
            else if (!string.IsNullOrEmpty(usbSerial))
            {
                snap.State = ConnState.ConnectedUsb;
                snap.Serial = usbSerial;
                snap.Model = usbModel;
            }
            return snap;
        }

        private void PollStatusAsync(bool forceReconnectCheck)
        {
            if (Interlocked.CompareExchange(ref _isChecking, 1, 0) != 0) return;
            Task.Run(delegate
            {
                try
                {
                    LiteDropStateResp gd = FetchLiteDropState();

                    if (Volatile.Read(ref _isReconnecting) == 1)
                    {
                        StatusSnapshot keepSnap = new StatusSnapshot { State = _currentState, Model = _currentModel, Serial = _currentSerial };
                        SafeUi(delegate { ApplyStateSnapshot(keepSnap, gd); });
                        return;
                    }

                    StatusSnapshot snap = CheckAdbDevices();
                    SafeUi(delegate { ApplyStateSnapshot(snap, gd); });

                    if (snap.State == ConnState.Disconnected)
                    {
                        lock (_usbTcpipLock)
                        {
                            _usbTcpipEnabledSerials.Clear();
                        }
                    }
                    else if (snap.State == ConnState.ConnectedUsb && !string.IsNullOrEmpty(snap.Serial))
                    {
                        EnsureTcpipFromUsbAsync(snap.Serial);
                    }
                }
                finally
                {
                    Interlocked.Exchange(ref _isChecking, 0);
                }
            });
        }

        private void EnsureTcpipFromUsbAsync(string usbSerial)
        {
            lock (_usbTcpipLock)
            {
                if (_usbTcpipEnabledSerials.Contains(usbSerial)) return;
            }
            if (Interlocked.CompareExchange(ref _isEnablingTcpip, 1, 0) != 0) return;

            Task.Run(delegate
            {
                try
                {
                    // Re-check inside task in case WiFi already came up
                    StatusSnapshot cur = CheckAdbDevices();
                    if (cur.State == ConnState.ConnectedWifi) return;

                    lock (_usbTcpipLock)
                    {
                        _usbTcpipEnabledSerials.Add(usbSerial);
                    }

                    RunProcessCapture(_adbPath, "-s " + usbSerial + " tcpip " + ADB_PORT, 6000);
                    Thread.Sleep(1800);
                    SilentAutoReconnectAsync();
                }
                catch { }
                finally
                {
                    Interlocked.Exchange(ref _isEnablingTcpip, 0);
                }
            });
        }

        private bool ProbePort(string ip, int port, int timeoutMs)
        {
            try
            {
                using (TcpClient client = new TcpClient())
                {
                    IAsyncResult ar = client.BeginConnect(ip, port, null, null);
                    bool ok = ar.AsyncWaitHandle.WaitOne(timeoutMs, false);
                    if (ok && client.Connected)
                    {
                        client.EndConnect(ar);
                        return true;
                    }
                    return false;
                }
            }
            catch
            {
                return false;
            }
        }

        private bool TryAdbConnect(string target)
        {
            if (string.IsNullOrEmpty(target)) return false;
            RunProcessCapture(_adbPath, "connect " + target, 6000);
            string echo = RunProcessCapture(_adbPath, "-s " + target + " shell echo ok", 4000);
            if (echo.IndexOf("ok", StringComparison.Ordinal) >= 0)
            {
                SaveLastPhone(target);
                return true;
            }
            RunProcessCapture(_adbPath, "disconnect " + target, 4000);
            return false;
        }

        private void SilentAutoReconnectAsync()
        {
            if (Interlocked.CompareExchange(ref _isReconnecting, 1, 0) != 0) return;
            SafeUi(delegate { UpdateVisuals(ConnState.Connecting, "", ""); });

            Task.Run(delegate
            {
                try
                {
                    // 0. Check if already connected or clean stale entries
                    string rawDevs = RunProcessCapture(_adbPath, "devices", 4000);
                    foreach (string raw in rawDevs.Split(new char[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries))
                    {
                        Match m = Regex.Match(raw.Trim(), @"^(\S+)\s+(offline|unauthorized)");
                        if (m.Success)
                        {
                            RunProcessCapture(_adbPath, "disconnect " + m.Groups[1].Value, 3000);
                        }
                    }

                    StatusSnapshot pre = CheckAdbDevices();
                    if (pre.State != ConnState.Disconnected)
                    {
                        SafeUi(delegate { UpdateVisuals(pre.State, pre.Model, pre.Serial); });
                        return;
                    }

                    // 1. Hotspot default gateways + remembered last IP
                    List<string> candidates = new List<string>();
                    HashSet<string> seen = new HashSet<string>();

                    try
                    {
                        foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
                        {
                            if (ni.OperationalStatus != OperationalStatus.Up) continue;
                            if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                            foreach (GatewayIPAddressInformation gw in ni.GetIPProperties().GatewayAddresses)
                            {
                                string gip = gw.Address.ToString();
                                if (Regex.IsMatch(gip, @"^(\d{1,3}\.){3}\d{1,3}$") && gip != "0.0.0.0")
                                {
                                    string t = gip + ":" + ADB_PORT;
                                    if (seen.Add(t)) candidates.Add(t);
                                }
                            }
                        }
                    }
                    catch { }

                    LastPhoneState last = LoadLastPhone();
                    if (last != null)
                    {
                        List<string> histTargets = new List<string>();
                        if (!string.IsNullOrEmpty(last.target)) histTargets.Add(last.target);
                        if (last.history != null) histTargets.AddRange(last.history);
                        foreach (string ht in histTargets)
                        {
                            if (string.IsNullOrEmpty(ht)) continue;
                            if (seen.Add(ht)) candidates.Add(ht);
                            string hip = ht.Split(':')[0];
                            string t2 = hip + ":" + ADB_PORT;
                            if (seen.Add(t2)) candidates.Add(t2);
                        }
                    }

                    foreach (string cand in candidates)
                    {
                        string[] parts = cand.Split(':');
                        string ip = parts[0];
                        int port = parts.Length > 1 ? int.Parse(parts[1]) : ADB_PORT;
                        if (ProbePort(ip, port, 400))
                        {
                            if (TryAdbConnect(cand))
                            {
                                StatusSnapshot okSnap = CheckAdbDevices();
                                SafeUi(delegate { UpdateVisuals(okSnap.State, okSnap.Model, okSnap.Serial); });
                                return;
                            }
                        }
                    }

                    // 2. Android 11+ mDNS auto discovery
                    string mdns = RunProcessCapture(_adbPath, "mdns services", 4000);
                    foreach (string row in mdns.Split(new char[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries))
                    {
                        if (row.IndexOf("_adb-tls-connect._tcp", StringComparison.Ordinal) >= 0)
                        {
                            Match mm = Regex.Match(row, @"((\d{1,3}\.){3}\d{1,3}:\d+)");
                            if (mm.Success && TryAdbConnect(mm.Groups[1].Value))
                            {
                                StatusSnapshot okSnap = CheckAdbDevices();
                                SafeUi(delegate { UpdateVisuals(okSnap.State, okSnap.Model, okSnap.Serial); });
                                return;
                            }
                        }
                    }

                    StatusSnapshot after = CheckAdbDevices();
                    SafeUi(delegate { UpdateVisuals(after.State, after.Model, after.Serial); });
                }
                finally
                {
                    Interlocked.Exchange(ref _isReconnecting, 0);
                }
            });
        }

        private void TriggerManualReconnect()
        {
            SilentAutoReconnectAsync();
        }

        private void OpenTransferWeb()
        {
            try
            {
                if (File.Exists(LAUNCH_VBS))
                {
                    Process.Start(new ProcessStartInfo
                    {
                        FileName = "wscript.exe",
                        Arguments = "\"" + LAUNCH_VBS + "\"",
                        WorkingDirectory = BASE_DIR,
                        UseShellExecute = true
                    });
                }
            }
            catch { }
        }

        private void OpenScrcpy()
        {
            try
            {
                if (Process.GetProcessesByName("scrcpy").Length > 0) return;
                if (string.IsNullOrEmpty(_scrcpyExe) || !File.Exists(_scrcpyExe))
                {
                    _scrcpyExe = ResolveScrcpyPath();
                }
                if (!string.IsNullOrEmpty(_scrcpyExe) && File.Exists(_scrcpyExe))
                {
                    string args = string.IsNullOrEmpty(_currentSerial)
                        ? "--no-audio"
                        : "--no-audio -s " + _currentSerial;
                    ProcessStartInfo psi = new ProcessStartInfo
                    {
                        FileName = _scrcpyExe,
                        Arguments = args,
                        WorkingDirectory = Path.GetDirectoryName(_scrcpyExe),
                        UseShellExecute = false,
                        CreateNoWindow = true
                    };
                    psi.EnvironmentVariables["ADB"] = _adbPath;
                    Process.Start(psi);
                }
            }
            catch { }
        }

        private void PostLiteDropActionAsync(string url, string jsonBody, string okFlash, string errFlash)
        {
            Task.Run(delegate
            {
                bool ok = false;
                try
                {
                    byte[] payload = Encoding.UTF8.GetBytes(string.IsNullOrEmpty(jsonBody) ? "{}" : jsonBody);
                    HttpWebRequest req = (HttpWebRequest)WebRequest.Create(url);
                    req.Method = "POST";
                    req.Proxy = null;
                    req.Timeout = 4000;
                    req.ReadWriteTimeout = 4000;
                    req.KeepAlive = false;
                    req.ContentType = "application/json; charset=utf-8";
                    req.ContentLength = payload.Length;
                    using (Stream rs = req.GetRequestStream())
                    {
                        rs.Write(payload, 0, payload.Length);
                    }
                    using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
                    {
                        ok = ((int)resp.StatusCode >= 200 && (int)resp.StatusCode < 300);
                    }
                }
                catch
                {
                    ok = false;
                }

                SafeUi(delegate
                {
                    _capsule.ShowFlash(ok ? CapsuleFlashMode.Success : CapsuleFlashMode.Error, ok ? okFlash : errFlash, 2000);
                });
            });
        }

        private void TriggerPhoneRing()
        {
            PostLiteDropActionAsync(LITEDROP_RING_URL, "{}", "已响铃查找手机", "响铃失败 · 请查连接");
        }

        private void TriggerPhoneScreenToggle()
        {
            PostLiteDropActionAsync(LITEDROP_SCREEN_URL, "{\"action\":\"toggle\"}", "已切换手机屏幕", "切换失败 · 请查连接");
        }

        private NotifyConfigResp FetchNotifyConfig()
        {
            try
            {
                HttpWebRequest req = (HttpWebRequest)WebRequest.Create(LITEDROP_NOTIFY_CONFIG_URL);
                req.Method = "GET";
                req.Proxy = null;
                req.Timeout = 2000;
                req.ReadWriteTimeout = 2000;
                req.KeepAlive = false;
                using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
                using (Stream st = resp.GetResponseStream())
                using (StreamReader sr = new StreamReader(st, Encoding.UTF8))
                {
                    string body = sr.ReadToEnd();
                    JavaScriptSerializer ser = new JavaScriptSerializer();
                    return ser.Deserialize<NotifyConfigResp>(body);
                }
            }
            catch
            {
                return null;
            }
        }

        private NotifyConfigResp PostNotifyConfig(object payloadObj)
        {
            try
            {
                JavaScriptSerializer ser = new JavaScriptSerializer();
                byte[] payload = Encoding.UTF8.GetBytes(ser.Serialize(payloadObj));
                HttpWebRequest req = (HttpWebRequest)WebRequest.Create(LITEDROP_NOTIFY_CONFIG_URL);
                req.Method = "POST";
                req.Proxy = null;
                req.Timeout = 2500;
                req.ReadWriteTimeout = 2500;
                req.KeepAlive = false;
                req.ContentType = "application/json; charset=utf-8";
                req.ContentLength = payload.Length;
                using (Stream rs = req.GetRequestStream())
                {
                    rs.Write(payload, 0, payload.Length);
                }
                using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
                using (Stream st = resp.GetResponseStream())
                using (StreamReader sr = new StreamReader(st, Encoding.UTF8))
                {
                    string body = sr.ReadToEnd();
                    return ser.Deserialize<NotifyConfigResp>(body);
                }
            }
            catch
            {
                return null;
            }
        }

        private void ToggleNotifyMute()
        {
            bool nextMuted = !_notifyMuted;
            _notifyMuted = nextMuted;
            _miMuteNotif.Checked = nextMuted;
            Task.Run(delegate
            {
                NotifyConfigResp res = PostNotifyConfig(new { muted = nextMuted });
                SafeUi(delegate
                {
                    if (res != null && res.ok)
                    {
                        _notifyMuted = res.muted;
                        _miMuteNotif.Checked = _notifyMuted;
                        _capsule.ShowFlash(CapsuleFlashMode.Success, _notifyMuted ? "已静音手机通知" : "已恢复手机通知", 1800);
                    }
                    else
                    {
                        _capsule.ShowFlash(CapsuleFlashMode.Error, "通知配置同步失败", 1800);
                    }
                });
            });
        }

        private void RefreshBlacklistMenuItems()
        {
            NotifyConfigResp cfg = FetchNotifyConfig();
            _miBlacklistMenu.DropDownItems.Clear();
            if (cfg == null || !cfg.ok)
            {
                _miBlacklistMenu.DropDownItems.Add(new ToolStripMenuItem("服务未就绪") { Enabled = false });
                return;
            }

            _notifyMuted = cfg.muted;
            _miMuteNotif.Checked = _notifyMuted;

            HashSet<string> blSet = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            if (cfg.blacklist != null)
            {
                foreach (string b in cfg.blacklist)
                {
                    if (!string.IsNullOrEmpty(b)) blSet.Add(b);
                }
            }

            Dictionary<string, string> pkgToName = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            List<string> orderedPkgs = new List<string>();
            if (cfg.recentApps != null)
            {
                foreach (NotifyRecentApp app in cfg.recentApps)
                {
                    if (app == null || string.IsNullOrEmpty(app.pkg)) continue;
                    if (!pkgToName.ContainsKey(app.pkg))
                    {
                        pkgToName[app.pkg] = string.IsNullOrEmpty(app.appName) ? app.pkg : app.appName;
                        orderedPkgs.Add(app.pkg);
                    }
                }
            }
            foreach (string b in blSet)
            {
                if (!pkgToName.ContainsKey(b))
                {
                    pkgToName[b] = b;
                    orderedPkgs.Add(b);
                }
            }

            if (orderedPkgs.Count == 0)
            {
                _miBlacklistMenu.DropDownItems.Add(new ToolStripMenuItem("暂无近期推送通知的应用") { Enabled = false });
                return;
            }

            foreach (string pkg in orderedPkgs)
            {
                string capturedPkg = pkg;
                string capturedName = pkgToName[pkg];
                bool isBlocked = blSet.Contains(pkg);
                string label = isBlocked
                    ? string.Format("已屏蔽 · {0}", capturedName)
                    : capturedName;
                ToolStripMenuItem item = new ToolStripMenuItem(label);
                item.Checked = isBlocked;
                item.Click += delegate
                {
                    ToggleNotifyBlacklistPkg(capturedPkg, capturedName);
                };
                _miBlacklistMenu.DropDownItems.Add(item);
            }
        }

        private void ToggleNotifyBlacklistPkg(string pkg, string appName)
        {
            Task.Run(delegate
            {
                NotifyConfigResp res = PostNotifyConfig(new { togglePkg = pkg, appName = appName });
                SafeUi(delegate
                {
                    if (res != null && res.ok)
                    {
                        bool nowBlocked = res.blacklist != null && res.blacklist.Contains(pkg);
                        string msg = nowBlocked
                            ? string.Format("已屏蔽 {0} 通知", appName)
                            : string.Format("已解除 {0} 屏蔽", appName);
                        _capsule.ShowFlash(CapsuleFlashMode.Success, msg, 1800);
                    }
                });
            });
        }

        private void OnNotifyReceived(NotifyPayload payload)
        {
            if (payload == null) return;
            SafeUi(delegate
            {
                if (_notifyMuted) return;
                string appName = (payload.appName ?? "").Trim();
                string title = (payload.title ?? "").Trim();
                string text = (payload.text ?? "").Trim();
                string code = (payload.code ?? "").Trim();

                if (!string.IsNullOrEmpty(code))
                {
                    _lastNotifCode = code;
                    _lastNotifCodeAt = DateTime.UtcNow;
                }
                else
                {
                    _lastNotifCode = "";
                    _lastNotifCodeAt = DateTime.MinValue;
                }

                string balloonBody = !string.IsNullOrEmpty(text) ? text : title;
                if (string.IsNullOrEmpty(balloonBody)) balloonBody = "收到一条新通知";
                if (balloonBody.Length > 240) balloonBody = balloonBody.Substring(0, 240) + "...";

                try
                {
                    if (_notifyBanner == null || _notifyBanner.IsDisposed)
                    {
                        _notifyBanner = new IosNotifyBannerForm(delegate(string copiedCode)
                        {
                            SafeUi(delegate
                            {
                                _capsule.ShowFlash(CapsuleFlashMode.Success, "已复制验证码 " + copiedCode, 2400);
                            });
                        });
                    }
                    string bannerApp = !string.IsNullOrEmpty(appName) ? appName : "手机通知";
                    string bannerTitle = !string.IsNullOrEmpty(title) ? title : "";
                    _notifyBanner.ShowNotification(bannerApp, bannerTitle, balloonBody, code);
                }
                catch { }
            });
        }

        private void OnBalloonTipClicked()
        {
            if (string.IsNullOrEmpty(_lastNotifCode)) return;
            if ((DateTime.UtcNow - _lastNotifCodeAt).TotalSeconds > 120) return;
            string codeToCopy = _lastNotifCode;
            try
            {
                Clipboard.SetText(codeToCopy);
                _capsule.ShowFlash(CapsuleFlashMode.Success, "已复制验证码 " + codeToCopy, 2400);
            }
            catch { }
        }

        private void ExitApp()
        {
            try
            {
                if (_notifyBanner != null && !_notifyBanner.IsDisposed)
                {
                    _notifyBanner.Close();
                    _notifyBanner.Dispose();
                }
                if (_localEngine != null)
                {
                    _localEngine.Dispose();
                }
                _pollTimer.Stop();
                _autoReconnectTimer.Stop();
                _clickTimer.Stop();
                _memTrimTimer.Stop();
                _trayIcon.Visible = false;
                _trayIcon.Dispose();
                if (_currentTrayIconHandle != null)
                {
                    IntPtr h = _currentTrayIconHandle.Handle;
                    _currentTrayIconHandle.Dispose();
                    DestroyIcon(h);
                }
                _capsule.Close();
            }
            catch { }
            ExitThread();
        }
    }

    public class InputCommand
    {
        public string cmd = "";
        public double? dx = null;
        public double? dy = null;
        public double? x = null;
        public double? y = null;
        public double? delta = null;
        public string text = "";
        public string key = "";
        public string action = "";
        public double? value = null;
        public double? minutes = null;
        public double? seconds = null;
        public string button = "";
        public int? display = null;
        public string[] keys = null;
    }

    public class DisplayInfoItem
    {
        public int index = 0;
        public string name = "";
        public bool primary = false;
        public int x = 0;
        public int y = 0;
        public int width = 0;
        public int height = 0;
        public double scale = 1.0;
    }

    public class OcrRequest
    {
        public string path = "";
    }

    internal static class CoreAudioVolume
    {
        [ComImport]
        [Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
        private class MMDeviceEnumeratorComObject
        {
        }

        [Guid("A95664D2-9614-4F35-A746-DE8DB63617E6")]
        [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IMMDeviceEnumerator
        {
            int NotImpl1();
            [PreserveSig]
            int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice ppDevice);
        }

        [Guid("D666063F-1587-4E43-81F1-B948E807363F")]
        [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IMMDevice
        {
            [PreserveSig]
            int Activate(ref Guid iid, int dwClsCtx, IntPtr pActivationParams, [MarshalAs(UnmanagedType.IUnknown)] out object ppInterface);
        }

        [Guid("5CDF2C82-841E-4546-9722-0CF74078229A")]
        [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IAudioEndpointVolume
        {
            int NotImpl1();
            int NotImpl2();
            int NotImpl3();
            int NotImpl4();
            [PreserveSig]
            int SetMasterVolumeLevelScalar(float fLevel, ref Guid pguidEventContext);
            int NotImpl5();
            [PreserveSig]
            int GetMasterVolumeLevelScalar(out float pfLevel);
            int NotImpl6();
            int NotImpl7();
            int NotImpl8();
            int NotImpl9();
            [PreserveSig]
            int SetMute([MarshalAs(UnmanagedType.Bool)] bool bMute, ref Guid pguidEventContext);
            [PreserveSig]
            int GetMute([MarshalAs(UnmanagedType.Bool)] out bool pbMute);
        }

        private static readonly Guid IID_IAudioEndpointVolume = new Guid("5CDF2C82-841E-4546-9722-0CF74078229A");

        public static bool GetVolume(out int volumePercent, out bool muted)
        {
            volumePercent = -1;
            muted = false;
            IMMDeviceEnumerator enumerator = null;
            IMMDevice device = null;
            IAudioEndpointVolume endpoint = null;
            try
            {
                enumerator = (IMMDeviceEnumerator)(new MMDeviceEnumeratorComObject());
                if (enumerator.GetDefaultAudioEndpoint(0, 1, out device) != 0 || device == null) return false;
                Guid iid = IID_IAudioEndpointVolume;
                object obj;
                if (device.Activate(ref iid, 23, IntPtr.Zero, out obj) != 0 || obj == null) return false;
                endpoint = (IAudioEndpointVolume)obj;
                float scalar;
                if (endpoint.GetMasterVolumeLevelScalar(out scalar) == 0)
                {
                    volumePercent = (int)Math.Round(Math.Max(0f, Math.Min(1f, scalar)) * 100f);
                }
                bool isMuted;
                if (endpoint.GetMute(out isMuted) == 0)
                {
                    muted = isMuted;
                }
                return true;
            }
            catch
            {
                return false;
            }
            finally
            {
                if (endpoint != null) try { Marshal.ReleaseComObject(endpoint); } catch { }
                if (device != null) try { Marshal.ReleaseComObject(device); } catch { }
                if (enumerator != null) try { Marshal.ReleaseComObject(enumerator); } catch { }
            }
        }

        public static bool SetVolume(int volumePercent)
        {
            IMMDeviceEnumerator enumerator = null;
            IMMDevice device = null;
            IAudioEndpointVolume endpoint = null;
            try
            {
                enumerator = (IMMDeviceEnumerator)(new MMDeviceEnumeratorComObject());
                if (enumerator.GetDefaultAudioEndpoint(0, 1, out device) != 0 || device == null) return false;
                Guid iid = IID_IAudioEndpointVolume;
                object obj;
                if (device.Activate(ref iid, 23, IntPtr.Zero, out obj) != 0 || obj == null) return false;
                endpoint = (IAudioEndpointVolume)obj;
                float scalar = Math.Max(0, Math.Min(100, volumePercent)) / 100.0f;
                Guid ctx = Guid.Empty;
                return endpoint.SetMasterVolumeLevelScalar(scalar, ref ctx) == 0;
            }
            catch
            {
                return false;
            }
            finally
            {
                if (endpoint != null) try { Marshal.ReleaseComObject(endpoint); } catch { }
                if (device != null) try { Marshal.ReleaseComObject(device); } catch { }
                if (enumerator != null) try { Marshal.ReleaseComObject(enumerator); } catch { }
            }
        }
    }

    internal sealed class Win32LocalEngine : IDisposable
    {
        private const string LISTEN_PREFIX = "http://127.0.0.1:19877/";
        private const uint INPUT_MOUSE = 0;
        private const uint INPUT_KEYBOARD = 1;
        private const uint MOUSEEVENTF_MOVE = 0x0001;
        private const uint MOUSEEVENTF_LEFTDOWN = 0x0002;
        private const uint MOUSEEVENTF_LEFTUP = 0x0004;
        private const uint MOUSEEVENTF_RIGHTDOWN = 0x0008;
        private const uint MOUSEEVENTF_RIGHTUP = 0x0010;
        private const uint MOUSEEVENTF_MIDDLEDOWN = 0x0020;
        private const uint MOUSEEVENTF_MIDDLEUP = 0x0040;
        private const uint MOUSEEVENTF_WHEEL = 0x0800;
        private const uint MOUSEEVENTF_VIRTUALDESK = 0x4000;
        private const uint MOUSEEVENTF_ABSOLUTE = 0x8000;
        private const uint KEYEVENTF_EXTENDEDKEY = 0x0001;
        private const uint KEYEVENTF_KEYUP = 0x0002;
        private const uint KEYEVENTF_UNICODE = 0x0004;
        private const int SM_XVIRTUALSCREEN = 76;
        private const int SM_YVIRTUALSCREEN = 77;
        private const int SM_CXVIRTUALSCREEN = 78;
        private const int SM_CYVIRTUALSCREEN = 79;
        private const int CURSOR_SHOWING = 0x00000001;
        private const uint DI_NORMAL = 0x0003;
        private const int ENUM_CURRENT_SETTINGS = -1;
        private const uint MONITORINFOF_PRIMARY = 0x00000001;

        private static readonly DateTime UnixEpoch = new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc);
        private static readonly ImageCodecInfo JpegCodec = FindJpegCodec();

        private HttpListener _listener;
        private volatile bool _running = false;
        private long _shutdownAtMs = 0;
        private readonly object _shutdownLock = new object();
        private readonly Action<NotifyPayload> _onNotify;

        public Win32LocalEngine(Action<NotifyPayload> onNotify)
        {
            _onNotify = onNotify;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct INPUT
        {
            public uint type;
            public InputUnion U;
        }

        [StructLayout(LayoutKind.Explicit)]
        private struct InputUnion
        {
            [FieldOffset(0)] public MOUSEINPUT mi;
            [FieldOffset(0)] public KEYBDINPUT ki;
            [FieldOffset(0)] public HARDWAREINPUT hi;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct MOUSEINPUT
        {
            public int dx;
            public int dy;
            public uint mouseData;
            public uint dwFlags;
            public uint time;
            public IntPtr dwExtraInfo;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct KEYBDINPUT
        {
            public ushort wVk;
            public ushort wScan;
            public uint dwFlags;
            public uint time;
            public IntPtr dwExtraInfo;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct HARDWAREINPUT
        {
            public uint uMsg;
            public ushort wParamL;
            public ushort wParamH;
        }

        [DllImport("user32.dll", SetLastError = true)]
        private static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);

        [DllImport("user32.dll", SetLastError = true)]
        private static extern bool LockWorkStation();

        [DllImport("user32.dll")]
        private static extern void keybd_event(byte bVk, byte bScan, uint dwFlags, UIntPtr dwExtraInfo);

        [DllImport("powrprof.dll", SetLastError = true)]
        private static extern bool SetSuspendState(bool hibernate, bool forceCritical, bool disableWakeEvent);

        [DllImport("user32.dll", SetLastError = true)]
        private static extern IntPtr SendMessageTimeout(
            IntPtr hWnd, uint Msg, IntPtr wParam, IntPtr lParam,
            uint fuFlags, uint uTimeout, out IntPtr lpdwResult);

        [StructLayout(LayoutKind.Sequential)]
        private struct RECT
        {
            public int Left;
            public int Top;
            public int Right;
            public int Bottom;
        }

        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        private struct MONITORINFOEX
        {
            public int cbSize;
            public RECT rcMonitor;
            public RECT rcWork;
            public uint dwFlags;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)]
            public string szDevice;
        }

        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        private struct DEVMODEW
        {
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)]
            public string dmDeviceName;
            public ushort dmSpecVersion;
            public ushort dmDriverVersion;
            public ushort dmSize;
            public ushort dmDriverExtra;
            public uint dmFields;
            public int dmPositionX;
            public int dmPositionY;
            public uint dmDisplayOrientation;
            public uint dmDisplayFixedOutput;
            public short dmColor;
            public short dmDuplex;
            public short dmYResolution;
            public short dmTTOption;
            public short dmCollate;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)]
            public string dmFormName;
            public ushort dmLogPixels;
            public uint dmBitsPerPel;
            public uint dmPelsWidth;
            public uint dmPelsHeight;
            public uint dmDisplayFlags;
            public uint dmDisplayFrequency;
            public uint dmICMMethod;
            public uint dmICMIntent;
            public uint dmMediaType;
            public uint dmDitherType;
            public uint dmReserved1;
            public uint dmReserved2;
            public uint dmPanningWidth;
            public uint dmPanningHeight;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct POINT
        {
            public int x;
            public int y;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct CURSORINFO
        {
            public int cbSize;
            public int flags;
            public IntPtr hCursor;
            public POINT ptScreenPos;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct ICONINFO
        {
            public bool fIcon;
            public int xHotspot;
            public int yHotspot;
            public IntPtr hbmMask;
            public IntPtr hbmColor;
        }

        private delegate bool MonitorEnumProc(IntPtr hMonitor, IntPtr hdcMonitor, ref RECT lprcMonitor, IntPtr dwData);

        [DllImport("user32.dll")]
        private static extern bool EnumDisplayMonitors(IntPtr hdc, IntPtr lprcClip, MonitorEnumProc lpfnEnum, IntPtr dwData);

        [DllImport("user32.dll", CharSet = CharSet.Unicode)]
        private static extern bool GetMonitorInfo(IntPtr hMonitor, ref MONITORINFOEX lpmi);

        [DllImport("user32.dll", CharSet = CharSet.Unicode)]
        private static extern bool EnumDisplaySettings(string lpszDeviceName, int iModeNum, ref DEVMODEW lpDevMode);

        [DllImport("shcore.dll")]
        private static extern int GetDpiForMonitor(IntPtr hmonitor, int dpiType, out uint dpiX, out uint dpiY);

        [DllImport("user32.dll")]
        private static extern int GetSystemMetrics(int nIndex);

        [DllImport("user32.dll")]
        private static extern bool GetCursorInfo(ref CURSORINFO pci);

        [DllImport("user32.dll")]
        private static extern IntPtr CopyIcon(IntPtr hIcon);

        [DllImport("user32.dll")]
        private static extern bool GetIconInfo(IntPtr hIcon, out ICONINFO piconinfo);

        [DllImport("user32.dll")]
        private static extern bool DrawIconEx(
            IntPtr hdc, int xLeft, int yTop, IntPtr hIcon,
            int cxWidth, int cyWidth, int istepIfAniCur, IntPtr hbrFlickerFreeDraw, uint diFlags);

        [DllImport("user32.dll")]
        private static extern bool DestroyIcon(IntPtr hIcon);

        [DllImport("gdi32.dll")]
        private static extern bool DeleteObject(IntPtr hObject);

        private static ImageCodecInfo FindJpegCodec()
        {
            foreach (ImageCodecInfo codec in ImageCodecInfo.GetImageEncoders())
            {
                if (codec.FormatID == ImageFormat.Jpeg.Guid)
                {
                    return codec;
                }
            }
            return null;
        }

        private readonly object _mouseHoldLock = new object();
        private bool _leftButtonHeld = false;
        private bool _rightButtonHeld = false;
        private bool _middleButtonHeld = false;
        private long _mouseHoldLastTickMs = 0;
        private System.Threading.Timer _mouseHoldWatchdog = null;
        private const long MOUSE_HOLD_TIMEOUT_MS = 15000;

        private static long NowUtcMs()
        {
            return (long)(DateTime.UtcNow - UnixEpoch).TotalMilliseconds;
        }

        private void TouchMouseHoldActivity()
        {
            lock (_mouseHoldLock)
            {
                if (_leftButtonHeld || _rightButtonHeld || _middleButtonHeld)
                {
                    _mouseHoldLastTickMs = NowUtcMs();
                }
            }
        }

        private void ReleaseAllHeldMouseButtons()
        {
            bool relLeft = false;
            bool relRight = false;
            bool relMiddle = false;
            lock (_mouseHoldLock)
            {
                relLeft = _leftButtonHeld;
                relRight = _rightButtonHeld;
                relMiddle = _middleButtonHeld;
                _leftButtonHeld = false;
                _rightButtonHeld = false;
                _middleButtonHeld = false;
                _mouseHoldLastTickMs = 0;
            }
            if (relLeft) SendMouse(0, 0, 0, MOUSEEVENTF_LEFTUP);
            if (relRight) SendMouse(0, 0, 0, MOUSEEVENTF_RIGHTUP);
            if (relMiddle) SendMouse(0, 0, 0, MOUSEEVENTF_MIDDLEUP);
        }

        private void CheckMouseHoldTimeout(object state)
        {
            bool expired = false;
            lock (_mouseHoldLock)
            {
                if ((_leftButtonHeld || _rightButtonHeld || _middleButtonHeld) && _mouseHoldLastTickMs > 0)
                {
                    if (NowUtcMs() - _mouseHoldLastTickMs >= MOUSE_HOLD_TIMEOUT_MS)
                    {
                        expired = true;
                    }
                }
            }
            if (expired)
            {
                try { ReleaseAllHeldMouseButtons(); } catch { }
            }
        }

        public void Start()
        {
            if (_running) return;
            try
            {
                _listener = new HttpListener();
                _listener.Prefixes.Add(LISTEN_PREFIX);
                _listener.Start();
                _running = true;
                _mouseHoldWatchdog = new System.Threading.Timer(CheckMouseHoldTimeout, null, 3000, 3000);
                ThreadPool.QueueUserWorkItem(delegate { AcceptLoop(); });
            }
            catch
            {
                _running = false;
            }
        }

        public void Dispose()
        {
            _running = false;
            try
            {
                if (_mouseHoldWatchdog != null)
                {
                    _mouseHoldWatchdog.Dispose();
                    _mouseHoldWatchdog = null;
                }
            }
            catch { }
            try { ReleaseAllHeldMouseButtons(); } catch { }
            try
            {
                if (_listener != null)
                {
                    _listener.Stop();
                    _listener.Close();
                    _listener = null;
                }
            }
            catch { }
        }

        private void AcceptLoop()
        {
            while (_running && _listener != null && _listener.IsListening)
            {
                try
                {
                    HttpListenerContext ctx = _listener.GetContext();
                    ThreadPool.QueueUserWorkItem(delegate { HandleContext(ctx); });
                }
                catch
                {
                    if (!_running) break;
                }
            }
        }

        private void HandleContext(HttpListenerContext ctx)
        {
            try
            {
                HttpListenerRequest req = ctx.Request;
                HttpListenerResponse resp = ctx.Response;
                resp.Headers["Access-Control-Allow-Origin"] = "*";
                resp.Headers["Cache-Control"] = "no-store";

                string path = (req.Url != null ? req.Url.AbsolutePath : "/").TrimEnd('/').ToLowerInvariant();
                if (string.IsNullOrEmpty(path)) path = "/";

                if (req.HttpMethod == "OPTIONS")
                {
                    resp.Headers["Access-Control-Allow-Methods"] = "GET, POST, OPTIONS";
                    resp.Headers["Access-Control-Allow-Headers"] = "Content-Type";
                    resp.StatusCode = 204;
                    resp.Close();
                    return;
                }

                if (req.HttpMethod == "GET" && path == "/displays")
                {
                    HandleDisplays(resp);
                    return;
                }
                if (req.HttpMethod == "GET" && path == "/screen")
                {
                    HandleScreen(req, resp);
                    return;
                }
                if (req.HttpMethod == "POST" && path == "/input")
                {
                    HandleInput(req, resp);
                    return;
                }
                if (req.HttpMethod == "GET" && path == "/status")
                {
                    HandleStatus(resp);
                    return;
                }
                if (req.HttpMethod == "POST" && path == "/ocr")
                {
                    HandleOcr(req, resp);
                    return;
                }
                if (req.HttpMethod == "POST" && path == "/notify")
                {
                    HandleNotify(req, resp);
                    return;
                }
                if (req.HttpMethod == "POST" && path == "/control")
                {
                    HandleControl(req, resp);
                    return;
                }

                WriteJson(resp, 404, new { ok = false, error = "not_found" });
            }
            catch
            {
                try { ctx.Response.Abort(); } catch { }
            }
        }

        private static List<DisplayInfoItem> GetPhysicalDisplays()
        {
            List<DisplayInfoItem> list = new List<DisplayInfoItem>();
            try
            {
                EnumDisplayMonitors(IntPtr.Zero, IntPtr.Zero, delegate(IntPtr hMon, IntPtr hdcMon, ref RECT lprcMon, IntPtr data)
                {
                    MONITORINFOEX mi = new MONITORINFOEX();
                    mi.cbSize = Marshal.SizeOf(typeof(MONITORINFOEX));
                    if (GetMonitorInfo(hMon, ref mi))
                    {
                        bool isPrimary = (mi.dwFlags & MONITORINFOF_PRIMARY) != 0;
                        int x = mi.rcMonitor.Left;
                        int y = mi.rcMonitor.Top;
                        int w = mi.rcMonitor.Right - mi.rcMonitor.Left;
                        int h = mi.rcMonitor.Bottom - mi.rcMonitor.Top;

                        DEVMODEW dm = new DEVMODEW();
                        dm.dmSize = (ushort)Marshal.SizeOf(typeof(DEVMODEW));
                        if (!string.IsNullOrEmpty(mi.szDevice) && EnumDisplaySettings(mi.szDevice, ENUM_CURRENT_SETTINGS, ref dm))
                        {
                            if (dm.dmPelsWidth > 0 && dm.dmPelsHeight > 0)
                            {
                                x = dm.dmPositionX;
                                y = dm.dmPositionY;
                                w = (int)dm.dmPelsWidth;
                                h = (int)dm.dmPelsHeight;
                            }
                        }

                        double scale = 1.0;
                        try
                        {
                            uint dpiX;
                            uint dpiY;
                            if (GetDpiForMonitor(hMon, 0, out dpiX, out dpiY) == 0 && dpiX > 0)
                            {
                                scale = Math.Round(dpiX / 96.0, 2);
                            }
                        }
                        catch
                        {
                            int logicalW = mi.rcMonitor.Right - mi.rcMonitor.Left;
                            if (logicalW > 0 && w > 0)
                            {
                                scale = Math.Round((double)w / logicalW, 2);
                            }
                        }

                        string rawName = mi.szDevice ?? "";
                        if (rawName.StartsWith("\\\\.\\", StringComparison.Ordinal))
                        {
                            rawName = rawName.Substring(4);
                        }
                        if (string.IsNullOrEmpty(rawName))
                        {
                            rawName = "DISPLAY" + (list.Count + 1);
                        }

                        list.Add(new DisplayInfoItem
                        {
                            index = 0,
                            name = rawName,
                            primary = isPrimary,
                            x = x,
                            y = y,
                            width = Math.Max(1, w),
                            height = Math.Max(1, h),
                            scale = scale > 0.1 ? scale : 1.0
                        });
                    }
                    return true;
                }, IntPtr.Zero);
            }
            catch { }

            if (list.Count == 0)
            {
                Rectangle b = Screen.PrimaryScreen.Bounds;
                list.Add(new DisplayInfoItem
                {
                    index = 0,
                    name = "DISPLAY1",
                    primary = true,
                    x = b.X,
                    y = b.Y,
                    width = Math.Max(1, b.Width),
                    height = Math.Max(1, b.Height),
                    scale = 1.0
                });
            }
            else
            {
                list.Sort(delegate(DisplayInfoItem a, DisplayInfoItem b)
                {
                    if (a.primary != b.primary) return a.primary ? -1 : 1;
                    int cmpX = a.x.CompareTo(b.x);
                    if (cmpX != 0) return cmpX;
                    return a.y.CompareTo(b.y);
                });
                for (int i = 0; i < list.Count; i++)
                {
                    list[i].index = i;
                }
            }

            return list;
        }

        private static DisplayInfoItem ResolveDisplay(int? displayIndex)
        {
            List<DisplayInfoItem> displays = GetPhysicalDisplays();
            int idx = displayIndex ?? 0;
            if (idx < 0 || idx >= displays.Count) idx = 0;
            return displays[idx];
        }

        private void HandleDisplays(HttpListenerResponse resp)
        {
            List<DisplayInfoItem> displays = GetPhysicalDisplays();
            WriteJson(resp, 200, new
            {
                ok = true,
                displays = displays
            });
        }

        private void HandleScreen(HttpListenerRequest req, HttpListenerResponse resp)
        {
            int quality = 60;
            float scale = 0.6f;
            int displayIdx = 0;
            bool drawCursor = true;

            string qStr = req.QueryString["q"];
            int parsedQ;
            if (!string.IsNullOrEmpty(qStr) && int.TryParse(qStr, NumberStyles.Integer, CultureInfo.InvariantCulture, out parsedQ))
            {
                quality = Math.Max(10, Math.Min(100, parsedQ));
            }

            string sStr = req.QueryString["scale"];
            float parsedS;
            if (!string.IsNullOrEmpty(sStr) && float.TryParse(sStr, NumberStyles.Float, CultureInfo.InvariantCulture, out parsedS))
            {
                scale = Math.Max(0.1f, Math.Min(1.0f, parsedS));
            }

            string dStr = req.QueryString["display"];
            int parsedD;
            if (!string.IsNullOrEmpty(dStr) && int.TryParse(dStr, NumberStyles.Integer, CultureInfo.InvariantCulture, out parsedD))
            {
                displayIdx = Math.Max(0, parsedD);
            }

            string cStr = req.QueryString["cursor"];
            if (!string.IsNullOrEmpty(cStr))
            {
                string lc = cStr.Trim().ToLowerInvariant();
                if (lc == "0" || lc == "false" || lc == "no")
                {
                    drawCursor = false;
                }
            }

            byte[] jpegBytes = CaptureScreenJpeg(quality, scale, displayIdx, drawCursor);
            if (jpegBytes == null || jpegBytes.Length == 0)
            {
                WriteJson(resp, 500, new { ok = false, error = "capture_failed" });
                return;
            }

            resp.StatusCode = 200;
            resp.ContentType = "image/jpeg";
            resp.ContentLength64 = jpegBytes.Length;
            using (Stream os = resp.OutputStream)
            {
                os.Write(jpegBytes, 0, jpegBytes.Length);
            }
        }

        private static void DrawCursorOnGraphics(Graphics g, int displayX, int displayY, int displayW, int displayH, float scaleX, float scaleY)
        {
            CURSORINFO ci = new CURSORINFO();
            ci.cbSize = Marshal.SizeOf(typeof(CURSORINFO));
            if (!GetCursorInfo(ref ci)) return;
            if ((ci.flags & CURSOR_SHOWING) == 0 || ci.hCursor == IntPtr.Zero) return;

            IntPtr hIcon = CopyIcon(ci.hCursor);
            if (hIcon == IntPtr.Zero) return;

            ICONINFO ii = new ICONINFO();
            bool hasInfo = false;
            try
            {
                hasInfo = GetIconInfo(hIcon, out ii);
                int hotX = hasInfo ? ii.xHotspot : 0;
                int hotY = hasInfo ? ii.yHotspot : 0;
                int rawX = ci.ptScreenPos.x - displayX - hotX;
                int rawY = ci.ptScreenPos.y - displayY - hotY;

                if (rawX < -128 || rawY < -128 || rawX > displayW + 128 || rawY > displayH + 128)
                {
                    return;
                }

                int drawX = (int)Math.Round(rawX * scaleX);
                int drawY = (int)Math.Round(rawY * scaleY);
                int drawW = 0;
                int drawH = 0;
                if (scaleX < 0.999f || scaleY < 0.999f)
                {
                    // Draw at native size when drawing onto fullBmp (scaleX == 1.0),
                    // or explicitly scaled if ever drawn onto a pre-scaled bitmap.
                    drawW = Math.Max(12, (int)Math.Round(32 * scaleX));
                    drawH = Math.Max(12, (int)Math.Round(32 * scaleY));
                }

                IntPtr hdc = g.GetHdc();
                try
                {
                    DrawIconEx(hdc, drawX, drawY, hIcon, drawW, drawH, 0, IntPtr.Zero, DI_NORMAL);
                }
                finally
                {
                    g.ReleaseHdc(hdc);
                }
            }
            catch { }
            finally
            {
                if (hasInfo)
                {
                    if (ii.hbmMask != IntPtr.Zero) DeleteObject(ii.hbmMask);
                    if (ii.hbmColor != IntPtr.Zero) DeleteObject(ii.hbmColor);
                }
                DestroyIcon(hIcon);
            }
        }

        private static byte[] CaptureScreenJpeg(int quality, float scale, int displayIdx, bool drawCursor)
        {
            DisplayInfoItem disp = ResolveDisplay(displayIdx);
            int sw = disp.width;
            int sh = disp.height;
            if (sw <= 0 || sh <= 0) return null;

            using (Bitmap fullBmp = new Bitmap(sw, sh, PixelFormat.Format24bppRgb))
            {
                using (Graphics g = Graphics.FromImage(fullBmp))
                {
                    g.CopyFromScreen(disp.x, disp.y, 0, 0, new Size(sw, sh), CopyPixelOperation.SourceCopy);
                    if (drawCursor)
                    {
                        DrawCursorOnGraphics(g, disp.x, disp.y, sw, sh, 1.0f, 1.0f);
                    }
                }

                if (scale < 0.999f)
                {
                    int tw = Math.Max(16, (int)Math.Round(sw * scale));
                    int th = Math.Max(16, (int)Math.Round(sh * scale));
                    using (Bitmap resized = new Bitmap(tw, th, PixelFormat.Format24bppRgb))
                    {
                        using (Graphics rg = Graphics.FromImage(resized))
                        {
                            rg.InterpolationMode = InterpolationMode.Bilinear;
                            rg.CompositingQuality = CompositingQuality.HighSpeed;
                            rg.PixelOffsetMode = PixelOffsetMode.HighSpeed;
                            rg.DrawImage(fullBmp, 0, 0, tw, th);
                        }
                        return EncodeJpeg(resized, quality);
                    }
                }

                return EncodeJpeg(fullBmp, quality);
            }
        }

        private static byte[] EncodeJpeg(Bitmap bmp, int quality)
        {
            using (MemoryStream ms = new MemoryStream(65536))
            {
                if (JpegCodec != null)
                {
                    using (EncoderParameters ep = new EncoderParameters(1))
                    using (EncoderParameter p = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, (long)quality))
                    {
                        ep.Param[0] = p;
                        bmp.Save(ms, JpegCodec, ep);
                    }
                }
                else
                {
                    bmp.Save(ms, ImageFormat.Jpeg);
                }
                return ms.ToArray();
            }
        }

        private void HandleStatus(HttpListenerResponse resp)
        {
            DisplayInfoItem primaryDisp = ResolveDisplay(0);
            int vol;
            bool muted;
            if (!CoreAudioVolume.GetVolume(out vol, out muted))
            {
                vol = -1;
                muted = false;
            }

            long nowMs = (long)(DateTime.UtcNow - UnixEpoch).TotalMilliseconds;
            object shutdownAtObj = null;
            lock (_shutdownLock)
            {
                if (_shutdownAtMs > nowMs)
                {
                    shutdownAtObj = _shutdownAtMs;
                }
                else if (_shutdownAtMs != 0)
                {
                    _shutdownAtMs = 0;
                }
            }

            WriteJson(resp, 200, new
            {
                ok = true,
                screenW = primaryDisp.width,
                screenH = primaryDisp.height,
                scale = primaryDisp.scale,
                shutdownAt = shutdownAtObj,
                volume = vol,
                muted = muted
            });
        }

        private void HandleInput(HttpListenerRequest req, HttpListenerResponse resp)
        {
            string body = ReadBodyUtf8(req);
            JavaScriptSerializer ser = new JavaScriptSerializer();
            InputCommand cmd = null;
            try
            {
                cmd = ser.Deserialize<InputCommand>(body);
            }
            catch
            {
                WriteJson(resp, 400, new { ok = false, error = "invalid_json" });
                return;
            }

            if (cmd == null || string.IsNullOrEmpty(cmd.cmd))
            {
                WriteJson(resp, 400, new { ok = false, error = "missing_cmd" });
                return;
            }

            string op = cmd.cmd.Trim().ToLowerInvariant();
            switch (op)
            {
                case "move":
                case "move_rel":
                    SendMouse((int)Math.Round(cmd.dx ?? 0), (int)Math.Round(cmd.dy ?? 0), 0, MOUSEEVENTF_MOVE);
                    TouchMouseHoldActivity();
                    break;

                case "moveabs":
                    MoveAbs(cmd.x ?? 0.5, cmd.y ?? 0.5, cmd.display);
                    TouchMouseHoldActivity();
                    break;

                case "click":
                    if (cmd.x.HasValue && cmd.y.HasValue) MoveAbs(cmd.x.Value, cmd.y.Value, cmd.display);
                    SendMouseClick(false);
                    break;

                case "rclick":
                    if (cmd.x.HasValue && cmd.y.HasValue) MoveAbs(cmd.x.Value, cmd.y.Value, cmd.display);
                    SendMouseClick(true);
                    break;

                case "dblclick":
                    if (cmd.x.HasValue && cmd.y.HasValue) MoveAbs(cmd.x.Value, cmd.y.Value, cmd.display);
                    SendMouseClick(false);
                    Thread.Sleep(35);
                    SendMouseClick(false);
                    break;

                case "down":
                case "mousedown":
                    if (cmd.x.HasValue && cmd.y.HasValue) MoveAbs(cmd.x.Value, cmd.y.Value, cmd.display);
                    bool rightDown = string.Equals(cmd.action, "right", StringComparison.OrdinalIgnoreCase)
                        || string.Equals(cmd.button, "right", StringComparison.OrdinalIgnoreCase);
                    bool middleDown = string.Equals(cmd.action, "middle", StringComparison.OrdinalIgnoreCase)
                        || string.Equals(cmd.button, "middle", StringComparison.OrdinalIgnoreCase);
                    lock (_mouseHoldLock)
                    {
                        if (rightDown) _rightButtonHeld = true;
                        else if (middleDown) _middleButtonHeld = true;
                        else _leftButtonHeld = true;
                        _mouseHoldLastTickMs = NowUtcMs();
                    }
                    SendMouse(0, 0, 0, rightDown ? MOUSEEVENTF_RIGHTDOWN : (middleDown ? MOUSEEVENTF_MIDDLEDOWN : MOUSEEVENTF_LEFTDOWN));
                    break;

                case "up":
                case "mouseup":
                    if (cmd.x.HasValue && cmd.y.HasValue) MoveAbs(cmd.x.Value, cmd.y.Value, cmd.display);
                    bool rightUp = string.Equals(cmd.action, "right", StringComparison.OrdinalIgnoreCase)
                        || string.Equals(cmd.button, "right", StringComparison.OrdinalIgnoreCase);
                    bool middleUp = string.Equals(cmd.action, "middle", StringComparison.OrdinalIgnoreCase)
                        || string.Equals(cmd.button, "middle", StringComparison.OrdinalIgnoreCase);
                    lock (_mouseHoldLock)
                    {
                        if (rightUp) _rightButtonHeld = false;
                        else if (middleUp) _middleButtonHeld = false;
                        else _leftButtonHeld = false;
                        if (!_leftButtonHeld && !_rightButtonHeld && !_middleButtonHeld) _mouseHoldLastTickMs = 0;
                    }
                    SendMouse(0, 0, 0, rightUp ? MOUSEEVENTF_RIGHTUP : (middleUp ? MOUSEEVENTF_MIDDLEUP : MOUSEEVENTF_LEFTUP));
                    break;

                case "scroll":
                    int wheelDelta = (int)Math.Round(cmd.delta ?? 0);
                    SendMouse(0, 0, unchecked((uint)wheelDelta), MOUSEEVENTF_WHEEL);
                    break;

                case "type":
                case "text":
                    SendUnicodeText(cmd.text ?? "");
                    break;

                case "key":
                    SendSpecialKey(cmd.key ?? "");
                    break;

                case "hotkey":
                    SendHotkey(cmd.keys, cmd.key);
                    break;

                case "media":
                    SendMediaKey(!string.IsNullOrEmpty(cmd.action) ? cmd.action : (cmd.key ?? ""));
                    break;

                case "vol":
                    HandleVolumeCommand(!string.IsNullOrEmpty(cmd.action) ? cmd.action : (cmd.key ?? ""), cmd.value);
                    break;

                case "power":
                    long powerShutdownAt;
                    bool powerOk = HandlePowerCommand(cmd.action ?? "", cmd.minutes, cmd.seconds, out powerShutdownAt);
                    WriteJson(resp, powerOk ? 200 : 500, new { ok = powerOk, shutdownAt = powerShutdownAt });
                    return;

                default:
                    WriteJson(resp, 400, new { ok = false, error = "unknown_cmd" });
                    return;
            }

            WriteJson(resp, 200, new { ok = true });
        }

        private void HandleNotify(HttpListenerRequest req, HttpListenerResponse resp)
        {
            string body = ReadBodyUtf8(req);
            JavaScriptSerializer ser = new JavaScriptSerializer();
            NotifyPayload payload = null;
            try
            {
                payload = ser.Deserialize<NotifyPayload>(body);
            }
            catch
            {
                WriteJson(resp, 400, new { ok = false, error = "invalid_json" });
                return;
            }
            if (payload == null)
            {
                WriteJson(resp, 400, new { ok = false, error = "empty_payload" });
                return;
            }
            if (_onNotify != null)
            {
                _onNotify(payload);
            }
            WriteJson(resp, 200, new { ok = true });
        }

        private static void TapVirtualKey(byte vk)
        {
            const uint KEYEVENTF_EXT = 0x0001;
            const uint KEYEVENTF_UP = 0x0002;
            keybd_event(vk, 0, KEYEVENTF_EXT, UIntPtr.Zero);
            keybd_event(vk, 0, KEYEVENTF_EXT | KEYEVENTF_UP, UIntPtr.Zero);
        }

        private void HandleControl(HttpListenerRequest req, HttpListenerResponse resp)
        {
            string body = ReadBodyUtf8(req);
            JavaScriptSerializer ser = new JavaScriptSerializer();
            ControlCommand cmd = null;
            try
            {
                cmd = ser.Deserialize<ControlCommand>(body);
            }
            catch
            {
                WriteJson(resp, 400, new { ok = false, error = "invalid_json" });
                return;
            }

            string action = (cmd != null ? (cmd.action ?? "") : "").Trim().ToLowerInvariant();
            if (string.IsNullOrEmpty(action))
            {
                WriteJson(resp, 400, new { ok = false, error = "missing_action" });
                return;
            }

            switch (action)
            {
                case "vol_up":
                case "volume_up":
                    TapVirtualKey(0xAF); // VK_VOLUME_UP
                    break;
                case "vol_down":
                case "volume_down":
                    TapVirtualKey(0xAE); // VK_VOLUME_DOWN
                    break;
                case "vol_mute":
                case "volume_mute":
                case "mute":
                    TapVirtualKey(0xAD); // VK_VOLUME_MUTE
                    break;
                case "media_play_pause":
                case "play_pause":
                case "playpause":
                    TapVirtualKey(0xB3); // VK_MEDIA_PLAY_PAUSE
                    break;
                case "media_next":
                case "next":
                    TapVirtualKey(0xB0); // VK_MEDIA_NEXT_TRACK
                    break;
                case "media_prev":
                case "prev":
                    TapVirtualKey(0xB1); // VK_MEDIA_PREV_TRACK
                    break;
                case "lock":
                    LockWorkStation();
                    break;
                case "sleep":
                case "suspend":
                    ThreadPool.QueueUserWorkItem(delegate
                    {
                        Thread.Sleep(150);
                        try { SetSuspendState(false, true, false); } catch { }
                    });
                    break;
                case "ctrl_c":
                case "ctrl_v":
                case "win_d":
                case "alt_tab":
                case "ctrl_z":
                case "ctrl_a":
                case "alt_f4":
                    SendSpecialKey(action);
                    break;
                default:
                    WriteJson(resp, 400, new { ok = false, error = "unknown_action" });
                    return;
            }

            WriteJson(resp, 200, new { ok = true, action = action });
        }

        private void HandleOcr(HttpListenerRequest req, HttpListenerResponse resp)
        {
            string body = ReadBodyUtf8(req);
            JavaScriptSerializer ser = new JavaScriptSerializer();
            OcrRequest ocrReq = null;
            try
            {
                ocrReq = ser.Deserialize<OcrRequest>(body);
            }
            catch
            {
                WriteJson(resp, 400, new { ok = false, error = "invalid_json" });
                return;
            }

            string imgPath = (ocrReq != null ? (ocrReq.path ?? "").Trim() : "");
            if (string.IsNullOrEmpty(imgPath) || !File.Exists(imgPath))
            {
                WriteJson(resp, 400, new { ok = false, error = "file_not_found" });
                return;
            }

            string text;
            string err;
            if (RunWinRtOcr(imgPath, out text, out err))
            {
                WriteJson(resp, 200, new { ok = true, text = text ?? "" });
            }
            else
            {
                WriteJson(resp, 500, new { ok = false, error = string.IsNullOrEmpty(err) ? "ocr_failed" : err });
            }
        }

        private static bool RunWinRtOcr(string imagePath, out string ocrText, out string error)
        {
            ocrText = "";
            error = "";
            try
            {
                string psScript =
                    "$OutputEncoding = [Console]::OutputEncoding = [System.Text.Encoding]::UTF8; " +
                    "Add-Type -AssemblyName System.Runtime.WindowsRuntime; " +
                    "$null = [Windows.Storage.StorageFile, Windows.Storage, ContentType=WindowsRuntime]; " +
                    "$null = [Windows.Graphics.Imaging.BitmapDecoder, Windows.Graphics.Imaging, ContentType=WindowsRuntime]; " +
                    "$null = [Windows.Media.Ocr.OcrEngine, Windows.Foundation, ContentType=WindowsRuntime]; " +
                    "$null = [Windows.Globalization.Language, Windows.Globalization, ContentType=WindowsRuntime]; " +
                    "$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]; " +
                    "function Await($WinRtTask, $ResultType) { $m = $asTaskGeneric.MakeGenericMethod($ResultType); $t = $m.Invoke($null, @($WinRtTask)); $t.Wait(-1) | Out-Null; $t.Result }; " +
                    "$p = $env:LITEDROP_OCR_PATH; " +
                    "$file = Await ([Windows.Storage.StorageFile]::GetFileFromPathAsync($p)) ([Windows.Storage.StorageFile]); " +
                    "$stream = Await ($file.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream]); " +
                    "$decoder = Await ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($stream)) ([Windows.Graphics.Imaging.BitmapDecoder]); " +
                    "$bitmap = Await ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap]); " +
                    "$engine = $null; " +
                    "foreach ($tag in @('zh-Hans-CN','zh-Hans','en-US','en')) { $lang = New-Object Windows.Globalization.Language($tag); if ([Windows.Media.Ocr.OcrEngine]::IsLanguageSupported($lang)) { $engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage($lang); if ($engine -ne $null) { break } } }; " +
                    "if ($engine -eq $null) { $engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages() }; " +
                    "$res = Await ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult]); " +
                    "$stream.Dispose(); " +
                    "$lines = @(); foreach ($ln in $res.Lines) { $lines += $ln.Text }; " +
                    "[Console]::Out.Write(($lines -join [Environment]::NewLine))";

                ProcessStartInfo psi = new ProcessStartInfo
                {
                    FileName = "powershell.exe",
                    Arguments = "-NoProfile -NonInteractive -ExecutionPolicy Bypass -Command \"" + psScript.Replace("\"", "\\\"") + "\"",
                    UseShellExecute = false,
                    CreateNoWindow = true,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    StandardOutputEncoding = Encoding.UTF8,
                    StandardErrorEncoding = Encoding.UTF8
                };
                psi.EnvironmentVariables["LITEDROP_OCR_PATH"] = Path.GetFullPath(imagePath);

                using (Process proc = Process.Start(psi))
                {
                    if (proc == null)
                    {
                        error = "spawn_failed";
                        return false;
                    }

                    string stdout = "";
                    string stderr = "";
                    Thread tOut = new Thread(new ThreadStart(delegate { try { stdout = proc.StandardOutput.ReadToEnd(); } catch { } }));
                    Thread tErr = new Thread(new ThreadStart(delegate { try { stderr = proc.StandardError.ReadToEnd(); } catch { } }));
                    tOut.IsBackground = true;
                    tErr.IsBackground = true;
                    tOut.Start();
                    tErr.Start();

                    if (!proc.WaitForExit(20000))
                    {
                        try { proc.Kill(); } catch { }
                        error = "ocr_timeout";
                        return false;
                    }
                    tOut.Join(2000);
                    tErr.Join(2000);

                    if (proc.ExitCode != 0 && string.IsNullOrEmpty(stdout))
                    {
                        error = string.IsNullOrEmpty(stderr) ? "ocr_exit_error" : stderr.Trim();
                        return false;
                    }

                    ocrText = (stdout ?? "").Replace("\r\n", "\n").Trim();
                    return true;
                }
            }
            catch (Exception ex)
            {
                error = ex.Message;
                return false;
            }
        }

        private static void MoveAbs(double normX, double normY, int? displayIndex)
        {
            DisplayInfoItem disp = ResolveDisplay(displayIndex);
            double cx = Math.Max(0.0, Math.Min(1.0, normX));
            double cy = Math.Max(0.0, Math.Min(1.0, normY));

            double px = disp.x + cx * Math.Max(1, disp.width - 1);
            double py = disp.y + cy * Math.Max(1, disp.height - 1);

            int vx = GetSystemMetrics(SM_XVIRTUALSCREEN);
            int vy = GetSystemMetrics(SM_YVIRTUALSCREEN);
            int vw = GetSystemMetrics(SM_CXVIRTUALSCREEN);
            int vh = GetSystemMetrics(SM_CYVIRTUALSCREEN);
            if (vw <= 1) vw = Math.Max(2, disp.width);
            if (vh <= 1) vh = Math.Max(2, disp.height);

            int absX = (int)Math.Round(((px - vx) * 65535.0) / Math.Max(1, vw - 1));
            int absY = (int)Math.Round(((py - vy) * 65535.0) / Math.Max(1, vh - 1));
            absX = Math.Max(0, Math.Min(65535, absX));
            absY = Math.Max(0, Math.Min(65535, absY));

            SendMouse(absX, absY, 0, MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK);
        }

        private static void SendMouse(int dx, int dy, uint mouseData, uint flags)
        {
            INPUT[] arr = new INPUT[1];
            arr[0].type = INPUT_MOUSE;
            arr[0].U.mi.dx = dx;
            arr[0].U.mi.dy = dy;
            arr[0].U.mi.mouseData = mouseData;
            arr[0].U.mi.dwFlags = flags;
            SendInput(1, arr, Marshal.SizeOf(typeof(INPUT)));
        }

        private static void SendMouseClick(bool rightButton)
        {
            INPUT[] arr = new INPUT[2];
            arr[0].type = INPUT_MOUSE;
            arr[0].U.mi.dwFlags = rightButton ? MOUSEEVENTF_RIGHTDOWN : MOUSEEVENTF_LEFTDOWN;
            arr[1].type = INPUT_MOUSE;
            arr[1].U.mi.dwFlags = rightButton ? MOUSEEVENTF_RIGHTUP : MOUSEEVENTF_LEFTUP;
            SendInput(2, arr, Marshal.SizeOf(typeof(INPUT)));
        }

        private static void SendKeyTap(ushort vk, bool extended)
        {
            uint ext = extended ? KEYEVENTF_EXTENDEDKEY : 0u;
            INPUT[] arr = new INPUT[2];
            arr[0].type = INPUT_KEYBOARD;
            arr[0].U.ki.wVk = vk;
            arr[0].U.ki.dwFlags = ext;
            arr[1].type = INPUT_KEYBOARD;
            arr[1].U.ki.wVk = vk;
            arr[1].U.ki.dwFlags = ext | KEYEVENTF_KEYUP;
            SendInput(2, arr, Marshal.SizeOf(typeof(INPUT)));
        }

        private static void SendKeyCombo(ushort modVk, ushort keyVk)
        {
            INPUT[] arr = new INPUT[4];
            arr[0].type = INPUT_KEYBOARD;
            arr[0].U.ki.wVk = modVk;
            arr[1].type = INPUT_KEYBOARD;
            arr[1].U.ki.wVk = keyVk;
            arr[2].type = INPUT_KEYBOARD;
            arr[2].U.ki.wVk = keyVk;
            arr[2].U.ki.dwFlags = KEYEVENTF_KEYUP;
            arr[3].type = INPUT_KEYBOARD;
            arr[3].U.ki.wVk = modVk;
            arr[3].U.ki.dwFlags = KEYEVENTF_KEYUP;
            SendInput(4, arr, Marshal.SizeOf(typeof(INPUT)));
        }

        private static void SendUnicodeText(string text)
        {
            if (string.IsNullOrEmpty(text)) return;
            List<INPUT> list = new List<INPUT>(text.Length * 2);
            foreach (char ch in text)
            {
                if (ch == '\r') continue;
                if (ch == '\n')
                {
                    INPUT d = new INPUT { type = INPUT_KEYBOARD };
                    d.U.ki.wVk = 0x0D;
                    INPUT u = new INPUT { type = INPUT_KEYBOARD };
                    u.U.ki.wVk = 0x0D;
                    u.U.ki.dwFlags = KEYEVENTF_KEYUP;
                    list.Add(d);
                    list.Add(u);
                }
                else
                {
                    INPUT d = new INPUT { type = INPUT_KEYBOARD };
                    d.U.ki.wVk = 0;
                    d.U.ki.wScan = (ushort)ch;
                    d.U.ki.dwFlags = KEYEVENTF_UNICODE;
                    INPUT u = new INPUT { type = INPUT_KEYBOARD };
                    u.U.ki.wVk = 0;
                    u.U.ki.wScan = (ushort)ch;
                    u.U.ki.dwFlags = KEYEVENTF_UNICODE | KEYEVENTF_KEYUP;
                    list.Add(d);
                    list.Add(u);
                }
            }
            if (list.Count > 0)
            {
                INPUT[] arr = list.ToArray();
                SendInput((uint)arr.Length, arr, Marshal.SizeOf(typeof(INPUT)));
            }
        }

        private static void SendSpecialKey(string keyName)
        {
            switch ((keyName ?? "").Trim().ToLowerInvariant())
            {
                case "enter": SendKeyTap(0x0D, false); break;
                case "backspace": SendKeyTap(0x08, false); break;
                case "escape":
                case "esc": SendKeyTap(0x1B, false); break;
                case "tab": SendKeyTap(0x09, false); break;
                case "space": SendKeyTap(0x20, false); break;
                case "left": SendKeyTap(0x25, true); break;
                case "up": SendKeyTap(0x26, true); break;
                case "right": SendKeyTap(0x27, true); break;
                case "down": SendKeyTap(0x28, true); break;
                case "win": SendKeyTap(0x5B, true); break;
                case "delete":
                case "del": SendKeyTap(0x2E, true); break;
                case "ctrl_c": SendKeyCombo(0x11, 0x43); break;
                case "ctrl_v": SendKeyCombo(0x11, 0x56); break;
                case "ctrl_z": SendKeyCombo(0x11, 0x5A); break;
                case "ctrl_a": SendKeyCombo(0x11, 0x41); break;
                case "alt_f4": SendKeyCombo(0x12, 0x73); break;
                case "alt_tab": SendKeyCombo(0x12, 0x09); break;
                case "win_d": SendKeyCombo(0x5B, 0x44); break;
                case "win_tab": SendKeyCombo(0x5B, 0x09); break;
                case "win_l": LockWorkStation(); break;
            }
        }

        private static bool TryMapVirtualKey(string rawKey, out ushort vk, out bool extended)
        {
            vk = 0;
            extended = false;
            string k = (rawKey ?? "").Trim().ToLowerInvariant();
            if (string.IsNullOrEmpty(k)) return false;

            if (k.Length == 1)
            {
                char ch = k[0];
                if (ch >= 'a' && ch <= 'z')
                {
                    vk = (ushort)('A' + (ch - 'a'));
                    return true;
                }
                if (ch >= '0' && ch <= '9')
                {
                    vk = (ushort)ch;
                    return true;
                }
            }

            switch (k)
            {
                case "ctrl":
                case "control":
                case "lctrl":
                    vk = 0x11; return true;
                case "alt":
                case "menu":
                case "lalt":
                    vk = 0x12; return true;
                case "shift":
                case "lshift":
                    vk = 0x10; return true;
                case "win":
                case "lwin":
                case "meta":
                case "cmd":
                case "super":
                    vk = 0x5B; extended = true; return true;
                case "esc":
                case "escape":
                    vk = 0x1B; return true;
                case "enter":
                case "return":
                    vk = 0x0D; return true;
                case "backspace":
                case "bs":
                    vk = 0x08; return true;
                case "tab":
                    vk = 0x09; return true;
                case "space":
                    vk = 0x20; return true;
                case "left":
                case "arrowleft":
                    vk = 0x25; extended = true; return true;
                case "up":
                case "arrowup":
                    vk = 0x26; extended = true; return true;
                case "right":
                case "arrowright":
                    vk = 0x27; extended = true; return true;
                case "down":
                case "arrowdown":
                    vk = 0x28; extended = true; return true;
                case "del":
                case "delete":
                    vk = 0x2E; extended = true; return true;
                case "ins":
                case "insert":
                    vk = 0x2D; extended = true; return true;
                case "home":
                    vk = 0x24; extended = true; return true;
                case "end":
                    vk = 0x23; extended = true; return true;
                case "pgup":
                case "pageup":
                    vk = 0x21; extended = true; return true;
                case "pgdn":
                case "pagedown":
                    vk = 0x22; extended = true; return true;
                case "printscreen":
                case "prtsc":
                    vk = 0x2C; extended = true; return true;
                case "f1": vk = 0x70; return true;
                case "f2": vk = 0x71; return true;
                case "f3": vk = 0x72; return true;
                case "f4": vk = 0x73; return true;
                case "f5": vk = 0x74; return true;
                case "f6": vk = 0x75; return true;
                case "f7": vk = 0x76; return true;
                case "f8": vk = 0x77; return true;
                case "f9": vk = 0x78; return true;
                case "f10": vk = 0x79; return true;
                case "f11": vk = 0x7A; return true;
                case "f12": vk = 0x7B; return true;
                default:
                    return false;
            }
        }

        private static void SendHotkey(string[] keys, string fallbackKey)
        {
            List<string> normalized = new List<string>();
            if (keys != null && keys.Length > 0)
            {
                foreach (string k in keys)
                {
                    if (!string.IsNullOrWhiteSpace(k)) normalized.Add(k.Trim().ToLowerInvariant());
                }
            }
            else if (!string.IsNullOrWhiteSpace(fallbackKey))
            {
                string[] parts = fallbackKey.Split(new char[] { '+', '_', ' ' }, StringSplitOptions.RemoveEmptyEntries);
                foreach (string p in parts)
                {
                    normalized.Add(p.Trim().ToLowerInvariant());
                }
            }

            if (normalized.Count == 0) return;

            // Windows blocks synthetic Win+L via SendInput for security; invoke LockWorkStation directly
            if (normalized.Count == 2 &&
                ((normalized[0] == "win" || normalized[0] == "lwin" || normalized[0] == "meta") && normalized[1] == "l"))
            {
                LockWorkStation();
                return;
            }

            List<ushort> vks = new List<ushort>(normalized.Count);
            List<bool> exts = new List<bool>(normalized.Count);
            for (int i = 0; i < normalized.Count; i++)
            {
                ushort vk;
                bool ext;
                if (TryMapVirtualKey(normalized[i], out vk, out ext))
                {
                    vks.Add(vk);
                    exts.Add(ext);
                }
            }

            if (vks.Count == 0) return;

            INPUT[] arr = new INPUT[vks.Count * 2];
            int idx = 0;
            for (int i = 0; i < vks.Count; i++)
            {
                arr[idx].type = INPUT_KEYBOARD;
                arr[idx].U.ki.wVk = vks[i];
                arr[idx].U.ki.dwFlags = exts[i] ? KEYEVENTF_EXTENDEDKEY : 0u;
                idx++;
            }
            for (int i = vks.Count - 1; i >= 0; i--)
            {
                arr[idx].type = INPUT_KEYBOARD;
                arr[idx].U.ki.wVk = vks[i];
                arr[idx].U.ki.dwFlags = (exts[i] ? KEYEVENTF_EXTENDEDKEY : 0u) | KEYEVENTF_KEYUP;
                idx++;
            }

            SendInput((uint)arr.Length, arr, Marshal.SizeOf(typeof(INPUT)));
        }

        private static void SendMediaKey(string action)
        {
            switch ((action ?? "").Trim().ToLowerInvariant())
            {
                case "playpause": SendKeyTap(0xB3, true); break;
                case "next": SendKeyTap(0xB0, true); break;
                case "prev": SendKeyTap(0xB1, true); break;
            }
        }

        private static void HandleVolumeCommand(string action, double? value)
        {
            string act = (action ?? "").Trim().ToLowerInvariant();
            if (act == "up")
            {
                SendKeyTap(0xAF, true);
            }
            else if (act == "down")
            {
                SendKeyTap(0xAE, true);
            }
            else if (act == "mute")
            {
                SendKeyTap(0xAD, true);
            }
            else if (act == "set" && value.HasValue)
            {
                int target = (int)Math.Round(Math.Max(0.0, Math.Min(100.0, value.Value)));
                CoreAudioVolume.SetVolume(target);
            }
        }

        private bool HandlePowerCommand(string action, double? minutes, double? seconds, out long shutdownAtMs)
        {
            shutdownAtMs = 0;
            string act = (action ?? "").Trim().ToLowerInvariant();
            if (act == "lock")
            {
                LockWorkStation();
                return true;
            }
            else if (act == "sleep" || act == "suspend")
            {
                ThreadPool.QueueUserWorkItem(delegate
                {
                    Thread.Sleep(150);
                    try { SetSuspendState(false, true, false); } catch { }
                });
                return true;
            }
            else if (act == "screenoff")
            {
                IntPtr res;
                SendMessageTimeout((IntPtr)0xFFFF, 0x0112, (IntPtr)0xF170, (IntPtr)2, 0x0002, 1500, out res);
                return true;
            }
            else if (act == "shutdown_now" || act == "shutdownnow")
            {
                int secs = seconds.HasValue ? Math.Max(0, Math.Min(3600, (int)Math.Round(seconds.Value))) : 5;
                lock (_shutdownLock)
                {
                    RunHidden("shutdown.exe", "/a");
                    RunHidden("shutdown.exe", "/s /t " + secs);
                    long targetMs = (long)(DateTime.UtcNow.AddSeconds(secs) - UnixEpoch).TotalMilliseconds;
                    _shutdownAtMs = secs > 0 ? targetMs : 0;
                    shutdownAtMs = _shutdownAtMs;
                }
                return true;
            }
            else if (act == "shutdown")
            {
                int mins = Math.Max(1, (int)Math.Round(minutes ?? 1.0));
                int secs = mins * 60;
                lock (_shutdownLock)
                {
                    RunHidden("shutdown.exe", "/a");
                    RunHidden("shutdown.exe", "/s /t " + secs);
                    long targetMs = (long)(DateTime.UtcNow.AddSeconds(secs) - UnixEpoch).TotalMilliseconds;
                    _shutdownAtMs = targetMs;
                    shutdownAtMs = _shutdownAtMs;
                }
                return true;
            }
            else if (act == "cancelshutdown" || act == "cancel")
            {
                lock (_shutdownLock)
                {
                    RunHidden("shutdown.exe", "/a");
                    _shutdownAtMs = 0;
                    shutdownAtMs = 0;
                }
                return true;
            }
            return false;
        }

        private static void RunHidden(string exe, string args)
        {
            try
            {
                ProcessStartInfo psi = new ProcessStartInfo
                {
                    FileName = exe,
                    Arguments = args,
                    UseShellExecute = false,
                    CreateNoWindow = true
                };
                using (Process p = Process.Start(psi))
                {
                    if (p != null) p.WaitForExit(3000);
                }
            }
            catch { }
        }

        private static string ReadBodyUtf8(HttpListenerRequest req)
        {
            if (req.InputStream == null) return "";
            using (StreamReader sr = new StreamReader(req.InputStream, Encoding.UTF8))
            {
                return sr.ReadToEnd();
            }
        }

        private static void WriteJson(HttpListenerResponse resp, int statusCode, object payload)
        {
            JavaScriptSerializer ser = new JavaScriptSerializer();
            byte[] buf = Encoding.UTF8.GetBytes(ser.Serialize(payload));
            resp.StatusCode = statusCode;
            resp.ContentType = "application/json; charset=utf-8";
            resp.ContentLength64 = buf.Length;
            using (Stream os = resp.OutputStream)
            {
                os.Write(buf, 0, buf.Length);
            }
        }
    }

    internal static class Program
    {
        [DllImport("user32.dll")]
        private static extern bool SetProcessDpiAwarenessContext(IntPtr value);

        [DllImport("shcore.dll")]
        private static extern int SetProcessDpiAwareness(int awareness);

        [DllImport("user32.dll")]
        private static extern bool SetProcessDPIAware();

        private static void EnablePerMonitorV2DpiAwareness()
        {
            try
            {
                // DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = (IntPtr)(-4)
                if (SetProcessDpiAwarenessContext(new IntPtr(-4)))
                {
                    return;
                }
            }
            catch { }

            try
            {
                // PROCESS_PER_MONITOR_DPI_AWARE = 2
                if (SetProcessDpiAwareness(2) == 0)
                {
                    return;
                }
            }
            catch { }

            try
            {
                SetProcessDPIAware();
            }
            catch { }
        }

        [STAThread]
        private static void Main()
        {
            Application.ThreadException += delegate(object s, System.Threading.ThreadExceptionEventArgs e)
            {
                LogFatal(e.Exception);
            };
            AppDomain.CurrentDomain.UnhandledException += delegate(object s, UnhandledExceptionEventArgs e)
            {
                LogFatal(e.ExceptionObject);
            };

            bool createdNew;
            using (Mutex mutex = new Mutex(true, "Global\\LiteDropPhoneStatusTray", out createdNew))
            {
                if (!createdNew) return;
                EnablePerMonitorV2DpiAwareness();
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                Application.Run(new TrayContext());
            }
        }

        private static void LogFatal(object ex)
        {
            try
            {
                string p = Path.Combine(Path.GetTempPath(), "PhoneStatusTray_err.log");
                File.AppendAllText(p, DateTime.Now.ToString("s") + " " + Convert.ToString(ex) + Environment.NewLine);
            }
            catch { }
        }
    }
}
