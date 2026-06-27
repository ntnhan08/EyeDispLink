using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using EyeLink.Desktop.Features.Streaming;
using EyeLink.Desktop.Models;
using EyeLink.Desktop.Services;
using Microsoft.Extensions.Logging;
using SIPSorcery.Net;
using SIPSorceryMedia.Abstractions;
using System;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace EyeLink.Desktop.ViewModels;

public sealed partial class StreamViewModel : ObservableObject, IAsyncDisposable
{
    private readonly StreamingService _streamingService;
    private readonly DeviceStorageService _storage;
    private readonly ILogger<StreamViewModel> _logger;
    private CancellationTokenSource _cts = new();

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(StreamButtonLabel))]
    private bool _isStreaming;

    [ObservableProperty] private WriteableBitmap? _frameBitmap;
    [ObservableProperty] private string _connectionStatus = "Not connected";
    [ObservableProperty] private string _streamQuality = "—";
    [ObservableProperty] private double _latencyMs;
    [ObservableProperty] private int _currentFps;
    [ObservableProperty] private int _currentBitrateKbps;
    [ObservableProperty] private bool _isBusy;
    [ObservableProperty] private Device? _connectedDevice;

    public string StreamButtonLabel => IsStreaming ? "Stop Stream" : "Start Stream";

    private long _frameCount;
    private DateTime _lastFpsTime = DateTime.UtcNow;

    public StreamViewModel(
        StreamingService streamingService,
        DeviceStorageService storage,
        ILogger<StreamViewModel> logger)
    {
        _streamingService = streamingService;
        _storage = storage;
        _logger = logger;

        _streamingService.OnFrameReceived += OnFrameReceived;
        _streamingService.OnConnectionStateChanged += OnConnectionStateChanged;
    }

    public async Task LoadAsync()
    {
        var devices = await _storage.GetAllDevicesAsync();
        ConnectedDevice = devices.Count > 0 ? devices[0] : null;
        ConnectionStatus = ConnectedDevice is not null
            ? $"Ready — {ConnectedDevice.Name}"
            : "No paired device";
    }

    [RelayCommand(CanExecute = nameof(CanToggleStream))]
    private async Task ToggleStreamAsync()
    {
        if (IsStreaming)
            await StopStreamAsync();
        else
            await StartStreamAsync();
    }

    private bool CanToggleStream() => ConnectedDevice is not null && !IsBusy;

    private async Task StartStreamAsync()
    {
        if (ConnectedDevice is null) return;
        IsBusy = true;
        ConnectionStatus = "Starting stream…";

        try
        {
            _cts = new CancellationTokenSource();
            var config = new StreamConfig();
            await _streamingService.StartAsync(ConnectedDevice, config, _cts.Token);
            IsStreaming = true;
            ConnectionStatus = $"Streaming from {ConnectedDevice.Name}";
            _logger.LogInformation("Stream started");
        }
        catch (Exception ex)
        {
            ConnectionStatus = $"Failed: {ex.Message}";
            _logger.LogError(ex, "Stream start failed");
        }
        finally
        {
            IsBusy = false;
        }
    }

    private async Task StopStreamAsync()
    {
        IsBusy = true;
        _cts.Cancel();

        try
        {
            await _streamingService.StopAsync();
            IsStreaming = false;
            ConnectionStatus = ConnectedDevice is not null
                ? $"Ready — {ConnectedDevice.Name}"
                : "Stopped";
            FrameBitmap = null;
            _logger.LogInformation("Stream stopped");
        }
        catch (Exception ex)
        {
            _logger.LogError(ex, "Stream stop error");
        }
        finally
        {
            IsBusy = false;
        }
    }

    // ─── Frame handling ───────────────────────────────────────────────────────

    private void OnFrameReceived(RawImage frame)
    {
        Application.Current?.Dispatcher.InvokeAsync(() =>
        {
            try
            {
                // Create or resize bitmap to match frame dimensions
                if (FrameBitmap is null
                    || FrameBitmap.PixelWidth != frame.Width
                    || FrameBitmap.PixelHeight != frame.Height)
                {
                    FrameBitmap = new WriteableBitmap(
                        frame.Width, frame.Height,
                        96, 96,
                        PixelFormats.Bgr24,
                        null
                    );
                }

                FrameBitmap.Lock();
                try
                {
                    // Copy raw BGR24 bytes directly into bitmap back buffer
                    int stride = frame.Width * 3;
                    FrameBitmap.WritePixels(
                        new Int32Rect(0, 0, frame.Width, frame.Height),
                        frame.Sample ?? [],
                        stride, 0
                    );
                    FrameBitmap.AddDirtyRect(new Int32Rect(0, 0, frame.Width, frame.Height));
                }
                finally
                {
                    FrameBitmap.Unlock();
                }

                UpdateFpsCounter();
            }
            catch (Exception ex)
            {
                _logger.LogWarning(ex, "Frame render error");
            }
        }, System.Windows.Threading.DispatcherPriority.Render);
    }

    private void OnConnectionStateChanged(RTCPeerConnectionState state)
    {
        Application.Current?.Dispatcher.Invoke(() =>
        {
            ConnectionStatus = state switch
            {
                RTCPeerConnectionState.connected     => $"● Streaming from {ConnectedDevice?.Name}",
                RTCPeerConnectionState.disconnected  => "⚠ Stream disconnected",
                RTCPeerConnectionState.failed        => "✗ Connection failed",
                RTCPeerConnectionState.closed        => "Stream closed",
                RTCPeerConnectionState.@new          => "Initialising…",
                RTCPeerConnectionState.connecting    => "Connecting…",
                _                                    => state.ToString(),
            };

            if (state is RTCPeerConnectionState.failed or RTCPeerConnectionState.closed)
            {
                IsStreaming = false;
            }
        });
    }

    private void UpdateFpsCounter()
    {
        _frameCount++;
        var elapsed = (DateTime.UtcNow - _lastFpsTime).TotalSeconds;
        if (elapsed >= 1.0)
        {
            CurrentFps = (int)(_frameCount / elapsed);
            _frameCount = 0;
            _lastFpsTime = DateTime.UtcNow;
        }
    }

    public async ValueTask DisposeAsync()
    {
        _streamingService.OnFrameReceived -= OnFrameReceived;
        _streamingService.OnConnectionStateChanged -= OnConnectionStateChanged;
        _cts.Cancel();
        await _streamingService.DisposeAsync();
        _cts.Dispose();
    }
}
