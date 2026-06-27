using EyeLink.Desktop.Features.RemoteControl;
using EyeLink.Desktop.ViewModels;
using Microsoft.Extensions.DependencyInjection;
using System;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;

namespace EyeLink.Desktop.Views.Pages;

public partial class StreamPage : Page
{
    private readonly StreamViewModel _viewModel;
    private readonly RemoteControlService _remoteControl;
    private bool _controlAttached;

    public StreamPage(StreamViewModel viewModel, RemoteControlService remoteControl)
    {
        InitializeComponent();
        _viewModel = viewModel;
        _remoteControl = remoteControl;
        DataContext = viewModel;

        Loaded += async (_, _) =>
        {
            await viewModel.LoadAsync();
        };

        // Attach remote control when stream starts
        _viewModel.PropertyChanged += (_, e) =>
        {
            if (e.PropertyName == nameof(StreamViewModel.IsStreaming))
                OnStreamingChanged(_viewModel.IsStreaming);
        };
    }

    private async void OnStreamingChanged(bool isStreaming)
    {
        if (isStreaming && !_controlAttached && _viewModel.ConnectedDevice is not null)
        {
            await _remoteControl.StartAsync(
                _viewModel.ConnectedDevice,
                ViewerBorder
            );
            _controlAttached = true;
            ViewerBorder.Focus();
        }
        else if (!isStreaming && _controlAttached)
        {
            await _remoteControl.StopAsync();
            _controlAttached = false;
        }
    }

    // ─── Input event routing to RemoteControlService ─────────────────────────
    // These are here to satisfy XAML event binding; RemoteControlService handles
    // all the actual logic via its own attached handlers after StartAsync.

    private void Viewer_MouseMove(object sender, MouseEventArgs e) { }
    private void Viewer_MouseDown(object sender, MouseButtonEventArgs e) { }
    private void Viewer_MouseUp(object sender, MouseButtonEventArgs e) { }
    private void Viewer_MouseWheel(object sender, MouseWheelEventArgs e) { }
    private void Viewer_KeyDown(object sender, KeyEventArgs e) { }
    private void Viewer_KeyUp(object sender, KeyEventArgs e) { }

    // ─── Drag & drop file handling ────────────────────────────────────────────

    private void Viewer_DragOver(object sender, DragEventArgs e)
    {
        e.Effects = e.Data.GetDataPresent(DataFormats.FileDrop)
            ? DragDropEffects.Copy
            : DragDropEffects.None;
        e.Handled = true;
    }

    private void Viewer_Drop(object sender, DragEventArgs e)
    {
        if (!e.Data.GetDataPresent(DataFormats.FileDrop)) return;
        var files = (string[])e.Data.GetData(DataFormats.FileDrop);

        // Route to FileTransferViewModel
        var ftVm = (Application.Current as App)?
            .Services?.GetService<FileTransferViewModel>();
        ftVm?.HandleFileDrop(files);
    }
}
