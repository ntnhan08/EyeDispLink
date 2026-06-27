using EyeLink.Desktop.ViewModels;
using System.Windows.Controls;

namespace EyeLink.Desktop.Views.Pages;

public partial class DevicesPage : Page
{
    private readonly PairingViewModel _viewModel;

    public DevicesPage(PairingViewModel viewModel)
    {
        InitializeComponent();
        _viewModel = viewModel;
        DataContext = viewModel;
        Loaded += async (_, _) => await viewModel.LoadAsync();
    }
}
