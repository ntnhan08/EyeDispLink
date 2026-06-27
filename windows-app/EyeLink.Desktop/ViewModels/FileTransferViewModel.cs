using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using EyeLink.Desktop.Features.FileTransfer;
using EyeLink.Desktop.Models;
using EyeLink.Desktop.Services;
using Microsoft.Extensions.Logging;
using Microsoft.Win32;
using System;
using System.Collections.ObjectModel;
using System.IO;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;

namespace EyeLink.Desktop.ViewModels;

public sealed class TransferItem : ObservableObject
{
    public string Id { get; init; } = string.Empty;
    public string FileName { get; init; } = string.Empty;
    public long TotalBytes { get; init; }
    public TransferDirection Direction { get; init; }

    private long _bytesTransferred;
    public long BytesTransferred
    {
        get => _bytesTransferred;
        set
        {
            SetProperty(ref _bytesTransferred, value);
            OnPropertyChanged(nameof(Progress));
            OnPropertyChanged(nameof(ProgressText));
        }
    }

    private TransferState _state = TransferState.Pending;
    public TransferState State
    {
        get => _state;
        set
        {
            SetProperty(ref _state, value);
            OnPropertyChanged(nameof(StateDisplay));
        }
    }

    private string? _error;
    public string? Error { get => _error; set => SetProperty(ref _error, value); }

    public double Progress => TotalBytes == 0 ? 0 : (double)BytesTransferred / TotalBytes;
    public string ProgressText => $"{FormatBytes(BytesTransferred)} / {FormatBytes(TotalBytes)}";
    public string StateDisplay => State.ToString();
    public string DirectionIcon => Direction == TransferDirection.Send ? "↑" : "↓";

    private static string FormatBytes(long b) => b switch
    {
        >= 1_073_741_824 => $"{b / 1_073_741_824.0:F1} GB",
        >= 1_048_576     => $"{b / 1_048_576.0:F1} MB",
        >= 1_024         => $"{b / 1_024.0:F1} KB",
        _                => $"{b} B",
    };
}

public sealed partial class FileTransferViewModel : ObservableObject, IDisposable
{
    private readonly FileTransferService _fileService;
    private readonly DeviceStorageService _storage;
    private readonly ILogger<FileTransferViewModel> _logger;
    private CancellationTokenSource _cts = new();

    [ObservableProperty] private ObservableCollection<TransferItem> _transfers = [];
    [ObservableProperty] private Device? _connectedDevice;
    [ObservableProperty] private string _saveDirectory = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "EyeDispLink");
    [ObservableProperty] private string _statusMessage = string.Empty;
    [ObservableProperty] private bool _isBusy;

    public FileTransferViewModel(
        FileTransferService fileService,
        DeviceStorageService storage,
        ILogger<FileTransferViewModel> logger)
    {
        _fileService = fileService;
        _storage = storage;
        _logger = logger;

        _fileService.OnProgressChanged += OnProgressChanged;
        _fileService.OnTransferCompleted += OnTransferCompleted;
        _fileService.OnTransferFailed += OnTransferFailed;
    }

    public async Task LoadAsync()
    {
        var devices = await _storage.GetAllDevicesAsync();
        ConnectedDevice = devices.Count > 0 ? devices[0] : null;
        Directory.CreateDirectory(SaveDirectory);
    }

    // ─── Send ─────────────────────────────────────────────────────────────────

    [RelayCommand(CanExecute = nameof(CanSend))]
    private async Task SendFileAsync()
    {
        var dlg = new OpenFileDialog
        {
            Title = "Select file to send",
            Multiselect = false,
            Filter = "All files|*.*",
        };

        if (dlg.ShowDialog() != true) return;
        if (ConnectedDevice is null) return;

        var item = new TransferItem
        {
            Id = Guid.NewGuid().ToString(),
            FileName = Path.GetFileName(dlg.FileName),
            TotalBytes = new FileInfo(dlg.FileName).Length,
            Direction = TransferDirection.Send,
            State = TransferState.InProgress,
        };

        Transfers.Add(item);
        StatusMessage = $"Sending {item.FileName}…";

        try
        {
            await _fileService.SendFileAsync(dlg.FileName, ConnectedDevice, _cts.Token);
        }
        catch (OperationCanceledException)
        {
            item.State = TransferState.Cancelled;
        }
        catch (Exception ex)
        {
            item.State = TransferState.Failed;
            item.Error = ex.Message;
            StatusMessage = $"Failed: {ex.Message}";
            _logger.LogError(ex, "Send file error");
        }
    }

    private bool CanSend() => ConnectedDevice is not null && !IsBusy;

    // ─── Drop handler (called from view code-behind) ──────────────────────────

    public void HandleFileDrop(string[] filePaths)
    {
        if (ConnectedDevice is null)
        {
            StatusMessage = "No connected device";
            return;
        }

        foreach (var path in filePaths)
        {
            if (!File.Exists(path)) continue;
            var item = new TransferItem
            {
                Id = Guid.NewGuid().ToString(),
                FileName = Path.GetFileName(path),
                TotalBytes = new FileInfo(path).Length,
                Direction = TransferDirection.Send,
                State = TransferState.InProgress,
            };
            Transfers.Add(item);
            _ = Task.Run(() => _fileService.SendFileAsync(path, ConnectedDevice, _cts.Token));
        }
    }

    // ─── Change save dir ─────────────────────────────────────────────────────

    [RelayCommand]
    private void ChangeSaveDirectory()
    {
        var dlg = new System.Windows.Forms.FolderBrowserDialog
        {
            Description = "Select folder to save received files",
            SelectedPath = SaveDirectory,
        };
        if (dlg.ShowDialog() == System.Windows.Forms.DialogResult.OK)
            SaveDirectory = dlg.SelectedPath;
    }

    // ─── Clear completed ─────────────────────────────────────────────────────

    [RelayCommand]
    private void ClearCompleted()
    {
        for (int i = Transfers.Count - 1; i >= 0; i--)
        {
            if (Transfers[i].State is TransferState.Completed or TransferState.Cancelled)
                Transfers.RemoveAt(i);
        }
    }

    // ─── Progress callbacks ───────────────────────────────────────────────────

    private void OnProgressChanged(string fileId, long done, long total)
    {
        Application.Current?.Dispatcher.Invoke(() =>
        {
            foreach (var t in Transfers)
            {
                if (t.Id == fileId)
                {
                    t.BytesTransferred = done;
                    break;
                }
            }
        });
    }

    private void OnTransferCompleted(string fileId)
    {
        Application.Current?.Dispatcher.Invoke(() =>
        {
            foreach (var t in Transfers)
            {
                if (t.Id == fileId)
                {
                    t.State = TransferState.Completed;
                    t.BytesTransferred = t.TotalBytes;
                    StatusMessage = $"✓ {t.FileName} complete";
                    break;
                }
            }
        });
    }

    private void OnTransferFailed(string fileId, string error)
    {
        Application.Current?.Dispatcher.Invoke(() =>
        {
            foreach (var t in Transfers)
            {
                if (t.Id == fileId)
                {
                    t.State = TransferState.Failed;
                    t.Error = error;
                    StatusMessage = $"✗ {t.FileName}: {error}";
                    break;
                }
            }
        });
    }

    public void Dispose()
    {
        _fileService.OnProgressChanged -= OnProgressChanged;
        _fileService.OnTransferCompleted -= OnTransferCompleted;
        _fileService.OnTransferFailed -= OnTransferFailed;
        _cts.Cancel();
        _cts.Dispose();
    }
}
