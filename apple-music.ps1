param(
    [ValidateSet('status', 'toggle', 'next', 'previous', 'artwork')]
    [string]$Action = 'status'
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.Runtime.WindowsRuntime

function Wait-WinRtOperation {
    param(
        [Parameter(Mandatory = $true)] $Operation,
        [Parameter(Mandatory = $true)] [Type] $ResultType
    )

    $asTask = [System.WindowsRuntimeSystemExtensions].GetMethods() |
        Where-Object {
            $_.Name -eq 'AsTask' -and
            $_.IsGenericMethod -and
            $_.GetParameters().Count -eq 1 -and
            $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
        } |
        Select-Object -First 1
    $task = $asTask.MakeGenericMethod($ResultType).Invoke($null, @($Operation))
    if (-not $task.Wait(5000)) { throw 'Windows media session timed out' }
    if ($task.IsFaulted) { throw $task.Exception }
    return $task.Result
}

function Write-State {
    param([hashtable] $Value)
    [Console]::WriteLine(($Value | ConvertTo-Json -Compress -Depth 4))
    [Console]::Out.Flush()
}

try {
    [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType = WindowsRuntime] | Out-Null
    [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties, Windows.Media.Control, ContentType = WindowsRuntime] | Out-Null
    [Windows.Storage.Streams.IRandomAccessStreamWithContentType, Windows.Storage.Streams, ContentType = WindowsRuntime] | Out-Null
    [Windows.Storage.Streams.IRandomAccessStream, Windows.Storage.Streams, ContentType = WindowsRuntime] | Out-Null
    [Windows.Storage.Streams.IInputStream, Windows.Storage.Streams, ContentType = WindowsRuntime] | Out-Null

    $manager = Wait-WinRtOperation `
        ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) `
        ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager])
    $session = $manager.GetSessions() |
        Where-Object { $_.SourceAppUserModelId -match 'AppleMusic' } |
        Select-Object -First 1

    if ($null -eq $session) {
        Write-State @{ available = $false; source = 'Apple Music'; playbackStatus = 'Closed' }
        [Environment]::Exit(0)
    }

    if ($Action -in @('toggle', 'next', 'previous')) {
        $operation = switch ($Action) {
            'toggle' { $session.TryTogglePlayPauseAsync() }
            'next' { $session.TrySkipNextAsync() }
            'previous' { $session.TrySkipPreviousAsync() }
        }
        $null = Wait-WinRtOperation $operation ([bool])
        Start-Sleep -Milliseconds 180
    }

    $properties = Wait-WinRtOperation `
        ($session.TryGetMediaPropertiesAsync()) `
        ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties])
    $playback = $session.GetPlaybackInfo()
    $timeline = $session.GetTimelineProperties()
    $controls = $playback.Controls
    $observedAtMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    $timelineUpdatedAtMs = $timeline.LastUpdatedTime.ToUnixTimeMilliseconds()
    $rawPositionMs = [math]::Round($timeline.Position.TotalMilliseconds)
    $durationMs = [math]::Round($timeline.EndTime.TotalMilliseconds)
    $livePositionMs = $rawPositionMs
    if ([string]$playback.PlaybackStatus -eq 'Playing' -and $timelineUpdatedAtMs -gt 0) {
        $livePositionMs += [math]::Max(0, $observedAtMs - $timelineUpdatedAtMs)
    }
    $livePositionMs = [math]::Min([math]::Max(0, $livePositionMs), [math]::Max(0, $durationMs))

    $artworkBase64 = $null
    $artworkContentType = $null
    if ($Action -eq 'artwork' -and $null -ne $properties.Thumbnail) {
        $randomStream = Wait-WinRtOperation `
            ($properties.Thumbnail.OpenReadAsync()) `
            ([Windows.Storage.Streams.IRandomAccessStreamWithContentType])
        $artworkContentType = [string]$randomStream.ContentType
        $getInput = [Windows.Storage.Streams.IRandomAccessStream].GetMethod('GetInputStreamAt')
        $winRtInput = $getInput.Invoke($randomStream, @([uint64]0))
        $asStream = [System.IO.WindowsRuntimeStreamExtensions].GetMethods() |
            Where-Object {
                $_.Name -eq 'AsStreamForRead' -and
                $_.GetParameters().Count -eq 1 -and
                $_.GetParameters()[0].ParameterType.Name -eq 'IInputStream'
            } |
            Select-Object -First 1
        $input = $asStream.Invoke($null, @($winRtInput))
        $memory = [System.IO.MemoryStream]::new()
        try {
            $input.CopyTo($memory)
            $artworkBase64 = [Convert]::ToBase64String($memory.ToArray())
        } finally {
            $memory.Dispose()
            $input.Dispose()
        }
    }

    Write-State @{
        available = $true
        source = 'Apple Music'
        sourceAppId = $session.SourceAppUserModelId
        title = [string]$properties.Title
        artist = [string]$properties.Artist
        album = [string]$properties.AlbumTitle
        trackNumber = [int]$properties.TrackNumber
        playbackStatus = [string]$playback.PlaybackStatus
        positionSeconds = [math]::Round($livePositionMs / 1000)
        durationSeconds = [math]::Round($durationMs / 1000)
        positionMs = [math]::Round($livePositionMs)
        durationMs = $durationMs
        rawPositionMs = $rawPositionMs
        observedAtMs = $observedAtMs
        timelineUpdatedAtMs = $timelineUpdatedAtMs
        canToggle = [bool]$controls.IsPlayPauseToggleEnabled
        canNext = [bool]$controls.IsNextEnabled
        canPrevious = [bool]$controls.IsPreviousEnabled
        artworkBase64 = $artworkBase64
        artworkContentType = $artworkContentType
    }
    [Environment]::Exit(0)
} catch {
    Write-State @{ available = $false; source = 'Apple Music'; playbackStatus = 'Unavailable'; error = $_.Exception.Message }
    [Environment]::Exit(0)
}
