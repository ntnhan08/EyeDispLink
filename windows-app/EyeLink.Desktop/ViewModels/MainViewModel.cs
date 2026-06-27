using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using EyeLink.Desktop.Features.Pairing;
using EyeLink.Desktop.Features.Streaming;
using EyeLink.Desktop.Models;
using EyeLink.Desktop.Services;
using Microsoft.Extensions.Logging;
using System;
using System.Collections.ObjectModel;
using System.Threading;
using System.Threading.Tasks;

namespace EyeLink.Desktop.ViewModels;

public sealed partial class MainViewModel : ObservableObject, IDisposable
{
    private readonly PairingService _pairingService;
    private readonly StreamingService _streamingService;
    private readonly DeviceStorageService _deviceStorage;
    private readonly ILogger<MainViewModel> _logger;
    private CancellationTokenSource _cts = new();

    // ─── Navigation event ─────────────────────────────────────────────────────

    /// <summary>Raised when the user picks a nav item. Shell subscribes to drive Frame.</summary>
    public event Action<string>? OnNavigationRequested;

    [RelayCommand]
    private void Navigate(string page) => OnNavigationRequested?.Invoke(page);

    // ─── Observable state ────────────────────────────────────────────────────

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(IsConnected), nameof(IsStreaming), nameof(StatusText))]
    private ConnectionState _connectionState = new ConnectionState.Disconnected();

    [ObservableProperty] private ObservableCollection<DiscoveredDevice> _discoveredDevices = [];
    [ObservableProperty] private ObservableCollection<Device> _pairedDevices = [];
    [ObservableProperty] private Device? _selectedDevice;
    [ObservableProperty] private string _manualIpInput = string.Empty;
    [ObservableProperty] private bool _isBusy;
    [ObservableProperty] private string _errorMessage = string.Empty;

    public bool IsConnected   => ConnectionState is ConnectionState.Connected or ConnectionState.Streaming;
    public bool IsStreaming    => ConnectionState is ConnectionState.Streaming;
    public bool IsDisconnected => ConnectionState is ConnectionState.Disconnected;

    public string StatusText => ConnectionState switch
    {
        ConnectionState.Disconnected   => "Not connected",
        ConnectionState.Discovering    => "Discovering devices…",
        ConnectionState.Pairing p      => $"Pairing with {p.DeviceName}…",
        ConnectionState.Connected c    => $"Connected: {c.Device.Name}",
        ConnectionState.Streaming s    => $"Streaming: {s.Device.Name}",
        ConnectionState.Reconnecting r => $"Reconnecting ({r.Attempt}/{r.MaxAttempts})…",
        ConnectionState.Error err      => $"Error: {err.Message}",
        _                              => string.Empty,
    };

    public MainViewModel(
        PairingService pairingService,
        StreamingService streamingService,
        DeviceStorageService deviceStorage,
        ILogger<MainViewModel> logger)
    {
        _pairingService = pairingService;
        _streamingService = streamingService;
        _deviceStorage = deviceStorage;
        _logger = logger;
    }

    public async Task InitializeAsync()
    {
        await LoadPairedDevicesAsync();
        ConnectionState = new ConnectionState.Discovering();
        _ = Task.Run(() => RunDiscoveryAsync(_cts.Token));
    }

    private async Task RunDiscoveryAsync(CancellationToken ct)
    {
        await foreach (var deviceList in _pairingService.DiscoverDevicesAsync(ct))
        {
            App.Current.Dispatcher.Invoke(() =>
            {
                DiscoveredDevices.Clear();
                foreach (var d in deviceList) DiscoveredDevices.Add(d);
            });
        }
    }

    private async Task LoadPairedDevicesAsync()
    {
        var devices = await _deviceStorage.GetAllDevicesAsync();
        App.Current.Dispatcher.Invoke(() =>
        {
            PairedDevices.Clear();
            foreach (var d in devices) PairedDevices.Add(d);
            SelectedDevice = devices.Count > 0 ? devices[0] : null;
        });
    }

    public void Dispose()
    {
        _cts.Cancel();
        _cts.Dispose();
    }
}
