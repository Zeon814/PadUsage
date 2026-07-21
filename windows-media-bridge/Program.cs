using System.Collections.Concurrent;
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
