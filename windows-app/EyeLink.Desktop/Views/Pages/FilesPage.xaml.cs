using EyeLink.Desktop.ViewModels;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;

namespace EyeLink.Desktop.Views.Pages;

public partial class FilesPage : Page
{
    private readonly FileTransferViewModel _viewModel;

    public FilesPage(FileTransferViewModel viewModel)
    {
        InitializeComponent();
        _viewModel = viewModel;
        DataContext = viewModel;
        Loaded += async (_, _) => await viewModel.LoadAsync();
    }

    private void DropZone_DragOver(object sender, DragEventArgs e)
    {
        e.Effects = e.Data.GetDataPresent(DataFormats.FileDrop)
            ? DragDropEffects.Copy
            : DragDropEffects.None;
        e.Handled = true;
    }

    private void DropZone_DragEnter(object sender, DragEventArgs e)
    {
        if (sender is Border border)
            border.Background = (Brush)FindResource("PrimaryBrush") with { };
    }

    private void DropZone_DragLeave(object sender, DragEventArgs e)
    {
        if (sender is Border border)
            border.Background = (Brush)FindResource("SecondaryRegionBrush");
    }

    private void DropZone_Drop(object sender, DragEventArgs e)
    {
        DropZone_DragLeave(sender, e);
        if (!e.Data.GetDataPresent(DataFormats.FileDrop)) return;
        var files = (string[])e.Data.GetData(DataFormats.FileDrop);
        _viewModel.HandleFileDrop(files);
    }
}
