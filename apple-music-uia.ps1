param(
    [ValidateSet('status', 'toggle', 'next', 'previous', 'artwork')]
    [string]$Action = 'status',
    [switch]$DebugElements
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName UIAutomationClient
Add-Type -AssemblyName UIAutomationTypes
Add-Type -AssemblyName System.Drawing
Add-Type @'
using System;
using System.Runtime.InteropServices;
public static class PadUsageNativeWindow {
    [StructLayout(LayoutKind.Sequential)]
    public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }
    public delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);
    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    public static extern IntPtr FindWindow(string className, string windowName);
    [DllImport("user32.dll")]
    public static extern bool EnumWindows(EnumWindowsProc callback, IntPtr lParam);
    [DllImport("user32.dll")]
    public static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint processId);
    [DllImport("user32.dll")]
    public static extern bool IsWindowVisible(IntPtr hWnd);
    [DllImport("user32.dll")]
    public static extern bool GetWindowRect(IntPtr hWnd, out RECT rect);
    [DllImport("user32.dll")]
    public static extern bool PrintWindow(IntPtr hWnd, IntPtr hdc, uint flags);
}
'@

function Write-JsonAndExit {
    param([hashtable]$Value)
    [Console]::WriteLine(($Value | ConvertTo-Json -Compress -Depth 5))
    [Console]::Out.Flush()
    [Environment]::Exit(0)
}

function Find-ByAutomationId {
    param(
        [System.Windows.Automation.AutomationElementCollection]$Elements,
        [string]$AutomationId
    )
    foreach ($element in $Elements) {
        if ($element.Current.AutomationId -eq $AutomationId) { return $element }
    }
    return $null
}

try {
    $process = Get-Process -Name AppleMusic -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -eq $process) {
        Write-JsonAndExit @{ available = $false; source = 'Apple Music UI'; playbackStatus = 'Closed' }
    }

    $windowHandle = [IntPtr]::Zero
    $topLevelWindows = [System.Collections.Generic.List[IntPtr]]::new()
    $callback = [PadUsageNativeWindow+EnumWindowsProc]{
        param([IntPtr]$handle, [IntPtr]$parameter)
        $topLevelWindows.Add($handle)
        return $true
    }
    $null = [PadUsageNativeWindow]::EnumWindows($callback, [IntPtr]::Zero)
    $transportCondition = [System.Windows.Automation.PropertyCondition]::new(
        [System.Windows.Automation.AutomationElement]::AutomationIdProperty,
        'TransportBar'
    )
    foreach ($handle in $topLevelWindows) {
        try {
            $candidate = [System.Windows.Automation.AutomationElement]::FromHandle($handle)
            $transport = $candidate.FindFirst([System.Windows.Automation.TreeScope]::Descendants, $transportCondition)
            if ($null -ne $transport) {
                $windowHandle = $handle
                break
            }
        } catch { }
    }
    if ($windowHandle -eq [IntPtr]::Zero) {
        Write-JsonAndExit @{ available = $false; source = 'Apple Music UI'; playbackStatus = 'Unavailable'; error = 'Apple Music window not found' }
    }
    $root = [System.Windows.Automation.AutomationElement]::FromHandle($windowHandle)
    $all = $root.FindAll(
        [System.Windows.Automation.TreeScope]::Descendants,
        [System.Windows.Automation.Condition]::TrueCondition
    )

    if ($DebugElements) {
        $items = foreach ($element in $all) {
            $id = $element.Current.AutomationId
            if ($id -match 'LCD|TransportControl|ScrollingText|Thumbnail') {
                $patterns = @()
                foreach ($pattern in @(
                    [System.Windows.Automation.RangeValuePattern]::Pattern,
                    [System.Windows.Automation.InvokePattern]::Pattern,
                    [System.Windows.Automation.TogglePattern]::Pattern
                )) {
                    $value = $null
                    if ($element.TryGetCurrentPattern($pattern, [ref]$value)) {
                        $patterns += $pattern.ProgrammaticName
                    }
                }
                $range = $null
                $rangeInfo = $null
                if ($element.TryGetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern, [ref]$range)) {
                    $rangeInfo = @{
                        value = $range.Current.Value
                        minimum = $range.Current.Minimum
                        maximum = $range.Current.Maximum
                    }
                }
                @{
                    id = $id
                    name = $element.Current.Name
                    type = $element.Current.ControlType.ProgrammaticName
                    patterns = $patterns
                    range = $rangeInfo
                }
            }
        }
        Write-JsonAndExit @{ available = $true; elements = @($items) }
    }

    $playPause = Find-ByAutomationId $all 'TransportControl_PlayPauseStop'
    $previous = Find-ByAutomationId $all 'TransportControl_SkipBack'
    $next = Find-ByAutomationId $all 'TransportControl_SkipForward'
    $scrubber = Find-ByAutomationId $all 'LCDScrubber'
    $textElements = @($all | Where-Object { $_.Current.AutomationId -eq 'ScrollingText' })

    if ($null -eq $playPause -or $null -eq $scrubber -or $textElements.Count -lt 2) {
        Write-JsonAndExit @{
            available = $false
            source = 'Apple Music UI'
            playbackStatus = 'Unavailable'
            error = 'Apple Music transport controls are not available'
        }
    }

    if ($Action -in @('toggle', 'next', 'previous')) {
        $target = switch ($Action) {
            'toggle' { $playPause }
            'previous' { $previous }
            'next' { $next }
        }
        if ($null -ne $target) {
            $invoke = $null
            if ($target.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern, [ref]$invoke)) {
                $invoke.Invoke()
                Start-Sleep -Milliseconds 220
            }
        }
        $all = $root.FindAll(
            [System.Windows.Automation.TreeScope]::Descendants,
            [System.Windows.Automation.Condition]::TrueCondition
        )
        $playPause = Find-ByAutomationId $all 'TransportControl_PlayPauseStop'
        $previous = Find-ByAutomationId $all 'TransportControl_SkipBack'
        $next = Find-ByAutomationId $all 'TransportControl_SkipForward'
        $scrubber = Find-ByAutomationId $all 'LCDScrubber'
        $textElements = @($all | Where-Object { $_.Current.AutomationId -eq 'ScrollingText' })
    }

    if ($Action -eq 'artwork') {
        $thumbnail = Find-ByAutomationId $all 'ThumbnailHoverGrid'
        if ($null -eq $thumbnail) { throw 'Apple Music artwork element was not found' }
        $windowRect = [PadUsageNativeWindow+RECT]::new()
        if (-not [PadUsageNativeWindow]::GetWindowRect($windowHandle, [ref]$windowRect)) {
            throw 'Unable to read Apple Music window bounds'
        }
        $width = $windowRect.Right - $windowRect.Left
        $height = $windowRect.Bottom - $windowRect.Top
        $bitmap = [System.Drawing.Bitmap]::new($width, $height, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
        $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
        try {
            $deviceContext = $graphics.GetHdc()
            try {
                if (-not [PadUsageNativeWindow]::PrintWindow($windowHandle, $deviceContext, 2)) {
                    throw 'Apple Music window capture failed'
                }
            } finally {
                $graphics.ReleaseHdc($deviceContext)
            }
            $bounds = $thumbnail.Current.BoundingRectangle
            $left = [math]::Max(0, [math]::Round($bounds.Left - $windowRect.Left))
            $top = [math]::Max(0, [math]::Round($bounds.Top - $windowRect.Top))
            $cropWidth = [math]::Min([math]::Round($bounds.Width), $width - $left)
            $cropHeight = [math]::Min([math]::Round($bounds.Height), $height - $top)
            if ($cropWidth -lt 8 -or $cropHeight -lt 8) { throw 'Apple Music artwork bounds are empty' }
            $crop = $bitmap.Clone(
                [System.Drawing.Rectangle]::new($left, $top, $cropWidth, $cropHeight),
                [System.Drawing.Imaging.PixelFormat]::Format32bppArgb
            )
            try {
                $memory = [System.IO.MemoryStream]::new()
                try {
                    $crop.Save($memory, [System.Drawing.Imaging.ImageFormat]::Png)
                    Write-JsonAndExit @{
                        available = $true
                        source = 'Apple Music UI'
                        transport = 'UIAutomation'
                        artworkContentType = 'image/png'
                        artworkBase64 = [Convert]::ToBase64String($memory.ToArray())
                    }
                } finally { $memory.Dispose() }
            } finally { $crop.Dispose() }
        } finally {
            $graphics.Dispose()
            $bitmap.Dispose()
        }
    }

    $range = $null
    if (-not $scrubber.TryGetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern, [ref]$range)) {
        throw 'Apple Music progress slider has no range value'
    }

    $buttonName = [string]$playPause.Current.Name
    $pauseLabel = ([char]0x6682).ToString() + ([char]0x505C).ToString()
    $isPlaying = $buttonName.Contains($pauseLabel) -or $buttonName -match 'Pause'
    $positionMs = [math]::Round($range.Current.Value * 1000)
    $durationMs = [math]::Round($range.Current.Maximum * 1000)
    $observedAtMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()

    Write-JsonAndExit @{
        available = $true
        source = 'Apple Music UI'
        transport = 'UIAutomation'
        title = [string]$textElements[0].Current.Name
        artist = [string]$textElements[1].Current.Name
        album = ''
        playbackStatus = $(if ($isPlaying) { 'Playing' } else { 'Paused' })
        positionSeconds = [math]::Floor($positionMs / 1000)
        durationSeconds = [math]::Floor($durationMs / 1000)
        positionMs = $positionMs
        durationMs = $durationMs
        rawPositionMs = $positionMs
        observedAtMs = $observedAtMs
        timelineUpdatedAtMs = $observedAtMs
        canToggle = $null -ne $playPause
        canNext = $null -ne $next
        canPrevious = $null -ne $previous
    }
} catch {
    Write-JsonAndExit @{ available = $false; source = 'Apple Music UI'; playbackStatus = 'Unavailable'; error = $_.Exception.Message }
}
