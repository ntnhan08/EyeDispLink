using CommunityToolkit.Mvvm.ComponentModel;
using System;
using System.Collections.Generic;

namespace EyeLink.Desktop.ViewModels;

public sealed partial class SettingsViewModel : ObservableObject
{
    // ─── Connection ───────────────────────────────────────────────────────────
    [ObservableProperty] private int    _grpcPort    = 50051;
    [ObservableProperty] private string _stunServer  = "stun:stun.l.google.com:19302";
    [ObservableProperty] private string _turnServer  = string.Empty;

    // ─── Streaming ────────────────────────────────────────────────────────────
    [ObservableProperty] private string _selectedResolution = "1280x720";
    [ObservableProperty] private int    _selectedFps        = 30;
    [ObservableProperty] private int    _selectedBitrate    = 2000;

    // ─── Security ─────────────────────────────────────────────────────────────
    [ObservableProperty] private bool _requirePinEachSession = false;
    [ObservableProperty] private int  _sessionTimeoutHours   = 168;

    // ─── Options lists ────────────────────────────────────────────────────────
    public List<string> ResolutionOptions { get; } = ["1280x720", "1920x1080", "2560x1440"];
    public List<int>    FpsOptions        { get; } = [24, 30, 60];
    public List<int>    BitrateOptions    { get; } = [500, 1000, 2000, 4000, 8000];

    public string DotNetVersion { get; } =
        $".NET {Environment.Version.Major}.{Environment.Version.Minor}.{Environment.Version.Build}";
}
