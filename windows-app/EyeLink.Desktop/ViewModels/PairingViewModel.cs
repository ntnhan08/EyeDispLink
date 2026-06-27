using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using EyeLink.Desktop.Features.Pairing;
using EyeLink.Desktop.Models;
using EyeLink.Desktop.Services;
using Microsoft.Extensions.Logging;
using System;
using System.Collections.ObjectModel;
using System.Threading;
using System.Threading.Tasks;

namespace EyeLink.Desktop.ViewModels;

public sealed partial class PairingViewModel : ObservableObject, IDisposable
{
    private readonly PairingService _pairingService;
    private readonly DeviceStorageService _storage;
    private readonly ILogger<PairingViewModel> _logger;
    private CancellationTokenSource _cts = new();

    [ObservableProperty] private ObservableCollection<DiscoveredDevice> _discoveredDevices = [];
    [ObservableProperty] private ObservableCollection<Device> _pairedDevices = [];
    [ObservableProperty] private DiscoveredDevice? _selectedDiscovered;
    [ObservableProperty] private Device? _selectedPaired;
    [ObservableProperty] private string _manualIp = string.Empty;
    [ObservableProperty] private string _manualPort = "50051";
    [ObservableProperty] private string _pinInput = string.Empty;
    [ObservableProperty] private bool _isPinDialogOpen;
    [ObservableProperty] private bool _isBusy;
    [ObservableProperty] private string _statusMessage = string.Empty;
    [ObservableProperty] private bool _isError;

    private DiscoveredDevice? _pendingPairDevice;

    public PairingViewModel(
        PairingService pairingService,
        DeviceStorageService storage,
        ILogger<PairingViewModel> logger)
    {
        _pairingService = pairingService;
        _storage = storage;
        _logger = logger;
    }

    public async Task LoadAsync()
    {
        var devices = await _storage.GetAllDevicesAsync();
        PairedDevices.Clear();
        foreach (var d in devices) PairedDevices.Add(d);
        StartDiscovery();
    }

    // ─── Discovery ────────────────────────────────────────────────────────────

    [RelayCommand]
    private void StartDiscovery()
    {
        _cts.Cancel();
        _cts = new CancellationTokenSource();
        _ = Task.Run(() => RunDiscoveryLoopAsync(_cts.Token));
    }

    private async Task RunDiscoveryLoopAsync(CancellationToken ct)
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

    // ─── Pair from discovered ─────────────────────────────────────────────────

    [RelayCommand]
    private void RequestPair(DiscoveredDevice device)
    {
        _pendingPairDevice = device;
        PinInput = string.Empty;
        StatusMessage = $"Enter the 6-digit PIN shown on {device.Name}";
        IsError = false;
        IsPinDialogOpen = true;
    }

    [RelayCommand(CanExecute = nameof(CanConfirmPin))]
    private async Task ConfirmPinAsync()
    {
        if (_pendingPairDevice is null) return;

        IsBusy = true;
        IsPinDialogOpen = false;
        IsError = false;
        StatusMessage = $"Pairing with {_pendingPairDevice.Name}…";

        try
        {
            var device = await _pairingService.PairAsync(_pendingPairDevice, PinInput, _cts.Token);
            App.Current.Dispatcher.Invoke(() =>
            {
                PairedDevices.Add(device);
                StatusMessage = $"✓ Paired with {device.Name}";
            });
            _logger.LogInformation("Paired: {name}", device.Name);
        }
        catch (AppError.PairingError ex)
        {
            StatusMessage = $"Pairing failed: {ex.Message}";
            IsError = true;
        }
        catch (Exception ex)
        {
            StatusMessage = $"Error: {ex.Message}";
            IsError = true;
            _logger.LogError(ex, "Pairing error");
        }
        finally
        {
            IsBusy = false;
            _pendingPairDevice = null;
        }
    }

    private bool CanConfirmPin() => PinInput.Length == 6 && !IsBusy;

    [RelayCommand]
    private void CancelPin()
    {
        IsPinDialogOpen = false;
        _pendingPairDevice = null;
        PinInput = string.Empty;
    }

    // ─── Manual IP connect ────────────────────────────────────────────────────

    [RelayCommand(CanExecute = nameof(CanConnectManual))]
    private void ConnectManual()
    {
        var port = int.TryParse(ManualPort, out var p) ? p : 50051;
        var device = new DiscoveredDevice(
            Name: ManualIp,
            Address: ManualIp,
            Port: port,
            DeviceId: Guid.NewGuid().ToString(),
            DiscoveredAt: DateTimeOffset.UtcNow
        );
        RequestPair(device);
    }

    private bool CanConnectManual() =>
        !string.IsNullOrWhiteSpace(ManualIp) && !IsBusy;

    // ─── Revoke ───────────────────────────────────────────────────────────────

    [RelayCommand]
    private async Task RevokeAsync(Device device)
    {
        await _pairingService.RevokePairingAsync(device, _cts.Token);
        App.Current.Dispatcher.Invoke(() => PairedDevices.Remove(device));
        StatusMessage = $"Removed {device.Name}";
    }

    // ─── PIN input change ─────────────────────────────────────────────────────

    partial void OnPinInputChanged(string value)
    {
        // Strip non-digits, max 6 chars
        var clean = string.Empty;
        foreach (var c in value)
            if (char.IsDigit(c) && clean.Length < 6) clean += c;

        if (clean != value) PinInput = clean;
        ConfirmPinCommand.NotifyCanExecuteChanged();
    }

    public void Dispose()
    {
        _cts.Cancel();
        _cts.Dispose();
    }
}
