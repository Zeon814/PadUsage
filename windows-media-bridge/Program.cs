using System.Collections.Concurrent;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using Windows.Media.Control;
using Windows.Storage.Streams;

namespace PadUsage.MediaBridge;

internal sealed class BridgeRequest
{
    public long Id { get; set; }
    public string Action { get; set; } = "status";
}

internal sealed class MediaController
{
    private readonly GlobalSystemMediaTransportControlsSessionManager manager;

    private MediaController(GlobalSystemMediaTransportControlsSessionManager manager)
    {
        this.manager = manager;
    }

    public static async Task<MediaController> CreateAsync()
    {
        var request = GlobalSystemMediaTransportControlsSessionManager.RequestAsync().AsTask();
        var completed = await Task.WhenAny(request, Task.Delay(TimeSpan.FromSeconds(15)));
        if (completed != request) throw new TimeoutException("Windows system media manager timed out");
        return new MediaController(await request);
    }

    public async Task<object> ExecuteAsync(string action)
    {
        var session = manager.GetSessions().FirstOrDefault(item =>
            item.SourceAppUserModelId.Contains("AppleMusic", StringComparison.OrdinalIgnoreCase));
        if (session is null)
        {
            return new { available = false, source = "Apple Music", playbackStatus = "Closed" };
        }

        if (action is "toggle" or "next" or "previous")
        {
            _ = action switch
            {
                "toggle" => await session.TryTogglePlayPauseAsync(),
                "next" => await session.TrySkipNextAsync(),
                "previous" => await session.TrySkipPreviousAsync(),
                _ => false,
            };
            await Task.Delay(180);
        }

        var properties = await session.TryGetMediaPropertiesAsync();
        var playback = session.GetPlaybackInfo();
        var timeline = session.GetTimelineProperties();
        var observedAtMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var timelineUpdatedAtMs = timeline.LastUpdatedTime.ToUnixTimeMilliseconds();
        var rawPositionMs = (long)Math.Round(timeline.Position.TotalMilliseconds);
        var durationMs = (long)Math.Round(timeline.EndTime.TotalMilliseconds);
        var positionMs = rawPositionMs;
        var status = playback.PlaybackStatus.ToString();
        if (status == "Playing" && timelineUpdatedAtMs > 0)
        {
            positionMs += Math.Max(0, observedAtMs - timelineUpdatedAtMs);
        }
        positionMs = Math.Clamp(positionMs, 0, Math.Max(0, durationMs));

        string? artworkBase64 = null;
        string? artworkContentType = null;
        if (action == "artwork" && properties.Thumbnail is not null)
        {
            using var stream = await properties.Thumbnail.OpenReadAsync();
            artworkContentType = stream.ContentType;
            if (stream.Size <= 5 * 1024 * 1024)
            {
                using var reader = new DataReader(stream.GetInputStreamAt(0));
                var size = (uint)stream.Size;
                await reader.LoadAsync(size);
                var bytes = new byte[size];
                reader.ReadBytes(bytes);
                artworkBase64 = Convert.ToBase64String(bytes);
            }
        }

        var controls = playback.Controls;
        return new
        {
            available = true,
            source = "Apple Music System Media",
            transport = "GSMTC",
            sourceAppId = session.SourceAppUserModelId,
            title = properties.Title ?? string.Empty,
            artist = properties.Artist ?? string.Empty,
            album = properties.AlbumTitle ?? string.Empty,
            trackNumber = properties.TrackNumber,
            playbackStatus = status,
            positionSeconds = positionMs / 1000,
            durationSeconds = durationMs / 1000,
            positionMs,
            durationMs,
            rawPositionMs,
            observedAtMs,
            timelineUpdatedAtMs,
            canToggle = controls.IsPlayPauseToggleEnabled,
            canNext = controls.IsNextEnabled,
            canPrevious = controls.IsPreviousEnabled,
            artworkBase64,
            artworkContentType,
        };
    }
}

internal static class Program
{
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
    };

    [STAThread]
    public static int Main(string[] args)
    {
        if (args.Contains("--screen", StringComparer.OrdinalIgnoreCase))
        {
            return ScreenStreamer.Run(args);
        }
        Console.InputEncoding = new UTF8Encoding(false);
        Console.OutputEncoding = new UTF8Encoding(false);
        return SingleThreadSynchronizationContext.Run(RunAsync);
    }

    private static async Task<int> RunAsync()
    {
        MediaController controller;
        try
        {
            controller = await MediaController.CreateAsync();
        }
        catch (Exception error)
        {
            WriteResponse(new { id = 0L, ok = false, error = error.Message });
            return 1;
        }

        string? line;
        while ((line = await Console.In.ReadLineAsync()) is not null)
        {
            BridgeRequest? request = null;
            try
            {
                request = JsonSerializer.Deserialize<BridgeRequest>(line, JsonOptions);
                if (request is null) throw new InvalidOperationException("Invalid media bridge request");
                var state = await controller.ExecuteAsync(request.Action);
                WriteResponse(new { request.Id, ok = true, state });
            }
            catch (Exception error)
            {
                var message = string.IsNullOrWhiteSpace(error.Message)
                    ? $"{error.GetType().FullName} (0x{error.HResult:X8})"
                    : $"{error.Message} (0x{error.HResult:X8})";
                WriteResponse(new { id = request?.Id ?? 0, ok = false, error = message });
            }
        }
        return 0;
    }

    private static void WriteResponse(object response)
    {
        Console.Out.WriteLine(JsonSerializer.Serialize(response, JsonOptions));
        Console.Out.Flush();
    }
}

internal static class ScreenStreamer
{
    private const int SmXVirtualScreen = 76;
    private const int SmYVirtualScreen = 77;
    private const int SmCxVirtualScreen = 78;
    private const int SmCyVirtualScreen = 79;
    private const int CursorShowing = 1;
    private const int DiNormal = 3;
    private const int SrcCopy = 0x00CC0020;
    private const int CaptureBlt = 0x40000000;
    private static readonly nint DpiAwarenessContextPerMonitorAwareV2 = new(-4);

    [StructLayout(LayoutKind.Sequential)]
    private struct Point { public int X; public int Y; }

    [StructLayout(LayoutKind.Sequential)]
    private struct CursorInfo
    {
        public int Size;
        public int Flags;
        public nint Cursor;
        public Point ScreenPosition;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct IconInfo
    {
        [MarshalAs(UnmanagedType.Bool)] public bool IsIcon;
        public int HotspotX;
        public int HotspotY;
        public nint MaskBitmap;
        public nint ColorBitmap;
    }

    [DllImport("user32.dll")] private static extern int GetSystemMetrics(int index);
    [DllImport("user32.dll")] private static extern bool SetProcessDpiAwarenessContext(nint value);
    [DllImport("user32.dll")] private static extern bool GetCursorInfo(ref CursorInfo cursorInfo);
    [DllImport("user32.dll")] private static extern bool GetIconInfo(nint icon, out IconInfo iconInfo);
    [DllImport("user32.dll")] private static extern bool DrawIconEx(nint dc, int x, int y, nint icon, int width, int height, int step, nint brush, int flags);
    [DllImport("user32.dll")] private static extern nint GetDC(nint window);
    [DllImport("user32.dll")] private static extern int ReleaseDC(nint window, nint dc);
    [DllImport("gdi32.dll", SetLastError = true)] private static extern bool BitBlt(nint destination, int destinationX, int destinationY,
        int width, int height, nint source, int sourceX, int sourceY, int operation);
    [DllImport("gdi32.dll")] private static extern bool DeleteObject(nint handle);

    public static int Run(string[] args)
    {
        SetProcessDpiAwarenessContext(DpiAwarenessContextPerMonitorAwareV2);
        var fps = Math.Clamp(ReadInt(args, "--fps", 60), 2, 60);
        var maximumWidth = Math.Clamp(ReadInt(args, "--width", 1600), 640, 3840);
        var quality = Math.Clamp(ReadInt(args, "--quality", 72), 35, 95);
        var sourceX = GetSystemMetrics(SmXVirtualScreen);
        var sourceY = GetSystemMetrics(SmYVirtualScreen);
        var sourceWidth = GetSystemMetrics(SmCxVirtualScreen);
        var sourceHeight = GetSystemMetrics(SmCyVirtualScreen);
        if (sourceWidth <= 0 || sourceHeight <= 0) return 2;

        var targetWidth = Math.Min(maximumWidth, sourceWidth);
        var targetHeight = Math.Max(1, (int)Math.Round(sourceHeight * (targetWidth / (double)sourceWidth)));
        var frameDuration = TimeSpan.FromSeconds(1d / fps);
        var jpegCodec = ImageCodecInfo.GetImageEncoders().First(item => item.MimeType == "image/jpeg");
        var needsResize = targetWidth != sourceWidth || targetHeight != sourceHeight;
        if (!needsResize)
        {
            return RunParallelNative(sourceX, sourceY, sourceWidth, sourceHeight, fps, quality, jpegCodec);
        }
        using var encoderParameters = new EncoderParameters(1);
        encoderParameters.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, quality);
        using var source = new Bitmap(sourceWidth, sourceHeight, PixelFormat.Format24bppRgb);
        using var target = new Bitmap(targetWidth, targetHeight, PixelFormat.Format24bppRgb);
        using var sourceGraphics = Graphics.FromImage(source);
        using var targetGraphics = Graphics.FromImage(target);
        targetGraphics.CompositingMode = System.Drawing.Drawing2D.CompositingMode.SourceCopy;
        targetGraphics.CompositingQuality = System.Drawing.Drawing2D.CompositingQuality.HighSpeed;
        targetGraphics.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.Bilinear;
        targetGraphics.SmoothingMode = System.Drawing.Drawing2D.SmoothingMode.None;
        targetGraphics.PixelOffsetMode = System.Drawing.Drawing2D.PixelOffsetMode.HighSpeed;
        using var output = Console.OpenStandardOutput();
        var header = new byte[4];
        var timer = Stopwatch.StartNew();
        var nextFrame = timer.Elapsed;

        try
        {
            while (true)
            {
                CaptureDesktop(sourceGraphics, sourceX, sourceY, sourceWidth, sourceHeight);
                DrawCursor(sourceGraphics, sourceX, sourceY);
                targetGraphics.DrawImage(source, new Rectangle(0, 0, targetWidth, targetHeight), 0, 0, sourceWidth, sourceHeight, GraphicsUnit.Pixel);
                using var frame = new MemoryStream(256 * 1024);
                target.Save(frame, jpegCodec, encoderParameters);
                var length = checked((int)frame.Length);
                System.Buffers.Binary.BinaryPrimitives.WriteInt32LittleEndian(header, length);
                output.Write(header);
                frame.Position = 0;
                frame.CopyTo(output);
                output.Flush();

                nextFrame += frameDuration;
                var delay = nextFrame - timer.Elapsed;
                if (delay > TimeSpan.Zero) Thread.Sleep(delay);
                else nextFrame = timer.Elapsed;
            }
        }
        catch (IOException)
        {
            return 0;
        }
    }

    private sealed class CaptureSlot : IDisposable
    {
        public Bitmap Bitmap { get; }
        public Graphics Graphics { get; }

        public CaptureSlot(int width, int height)
        {
            Bitmap = new Bitmap(width, height, PixelFormat.Format24bppRgb);
            Graphics = Graphics.FromImage(Bitmap);
        }

        public void Dispose()
        {
            Graphics.Dispose();
            Bitmap.Dispose();
        }
    }

    private static int RunParallelNative(int sourceX, int sourceY, int width, int height, int fps, int quality, ImageCodecInfo jpegCodec)
    {
        var workerCount = Math.Clamp(Environment.ProcessorCount / 2, 2, 6);
        var slotCount = workerCount + 2;
        var available = new ConcurrentQueue<CaptureSlot>();
        using var ready = new BlockingCollection<CaptureSlot>(slotCount);
        using var cancellation = new CancellationTokenSource();
        using var output = Console.OpenStandardOutput();
        var outputLock = new object();
        var slots = new List<CaptureSlot>(slotCount);
        for (var index = 0; index < slotCount; index++)
        {
            var slot = new CaptureSlot(width, height);
            slots.Add(slot);
            available.Enqueue(slot);
        }

        var workers = Enumerable.Range(0, workerCount).Select(_ => Task.Run(() =>
        {
            using var encoderParameters = new EncoderParameters(1);
            encoderParameters.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, quality);
            foreach (var slot in ready.GetConsumingEnumerable())
            {
                try
                {
                    using var frame = new MemoryStream(384 * 1024);
                    slot.Bitmap.Save(frame, jpegCodec, encoderParameters);
                    var length = checked((int)frame.Length);
                    var header = new byte[4];
                    System.Buffers.Binary.BinaryPrimitives.WriteInt32LittleEndian(header, length);
                    lock (outputLock)
                    {
                        if (cancellation.IsCancellationRequested) continue;
                        output.Write(header);
                        frame.Position = 0;
                        frame.CopyTo(output);
                        output.Flush();
                    }
                }
                catch (IOException)
                {
                    cancellation.Cancel();
                }
                finally
                {
                    available.Enqueue(slot);
                }
            }
        })).ToArray();

        var frameDuration = TimeSpan.FromSeconds(1d / fps);
        var timer = Stopwatch.StartNew();
        var nextFrame = timer.Elapsed;
        try
        {
            while (!cancellation.IsCancellationRequested)
            {
                if (available.TryDequeue(out var slot))
                {
                    CaptureDesktop(slot.Graphics, sourceX, sourceY, width, height);
                    DrawCursor(slot.Graphics, sourceX, sourceY);
                    if (!ready.TryAdd(slot)) available.Enqueue(slot);
                }
                nextFrame += frameDuration;
                var delay = nextFrame - timer.Elapsed;
                if (delay > TimeSpan.Zero) Thread.Sleep(delay);
                else nextFrame = timer.Elapsed;
            }
        }
        finally
        {
            ready.CompleteAdding();
            Task.WaitAll(workers);
            foreach (var slot in slots) slot.Dispose();
        }
        return 0;
    }

    private static void CaptureDesktop(Graphics destinationGraphics, int sourceX, int sourceY, int width, int height)
    {
        var screenDc = GetDC(0);
        if (screenDc == 0) throw new System.ComponentModel.Win32Exception(Marshal.GetLastWin32Error(), "无法取得桌面设备上下文");
        var destinationDc = destinationGraphics.GetHdc();
        try
        {
            if (!BitBlt(destinationDc, 0, 0, width, height, screenDc, sourceX, sourceY, SrcCopy | CaptureBlt))
                throw new System.ComponentModel.Win32Exception(Marshal.GetLastWin32Error(), "桌面 BitBlt 采集失败");
        }
        finally
        {
            destinationGraphics.ReleaseHdc(destinationDc);
            ReleaseDC(0, screenDc);
        }
    }

    private static int ReadInt(string[] args, string name, int fallback)
    {
        var index = Array.FindIndex(args, item => item.Equals(name, StringComparison.OrdinalIgnoreCase));
        return index >= 0 && index + 1 < args.Length && int.TryParse(args[index + 1], out var value) ? value : fallback;
    }

    private static void DrawCursor(Graphics graphics, int sourceX, int sourceY)
    {
        var cursorInfo = new CursorInfo { Size = Marshal.SizeOf<CursorInfo>() };
        if (!GetCursorInfo(ref cursorInfo) || cursorInfo.Flags != CursorShowing || cursorInfo.Cursor == 0) return;
        var hotspotX = 0;
        var hotspotY = 0;
        if (GetIconInfo(cursorInfo.Cursor, out var iconInfo))
        {
            hotspotX = iconInfo.HotspotX;
            hotspotY = iconInfo.HotspotY;
            if (iconInfo.MaskBitmap != 0) DeleteObject(iconInfo.MaskBitmap);
            if (iconInfo.ColorBitmap != 0) DeleteObject(iconInfo.ColorBitmap);
        }
        var dc = graphics.GetHdc();
        try
        {
            DrawIconEx(dc, cursorInfo.ScreenPosition.X - sourceX - hotspotX, cursorInfo.ScreenPosition.Y - sourceY - hotspotY,
                cursorInfo.Cursor, 0, 0, 0, 0, DiNormal);
        }
        finally
        {
            graphics.ReleaseHdc(dc);
        }
    }
}

internal sealed class SingleThreadSynchronizationContext : SynchronizationContext, IDisposable
{
    private readonly BlockingCollection<(SendOrPostCallback Callback, object? State)> queue = new();

    public override void Post(SendOrPostCallback callback, object? state)
    {
        queue.Add((callback, state));
    }

    public static T Run<T>(Func<Task<T>> operation)
    {
        var previous = Current;
        using var context = new SingleThreadSynchronizationContext();
        SetSynchronizationContext(context);
        try
        {
            var task = operation();
            task.ContinueWith(
                _ => context.queue.CompleteAdding(),
                CancellationToken.None,
                TaskContinuationOptions.ExecuteSynchronously,
                TaskScheduler.Default);
            foreach (var work in context.queue.GetConsumingEnumerable())
            {
                work.Callback(work.State);
            }
            return task.GetAwaiter().GetResult();
        }
        finally
        {
            SetSynchronizationContext(previous);
        }
    }

    public void Dispose()
    {
        queue.Dispose();
    }
}
