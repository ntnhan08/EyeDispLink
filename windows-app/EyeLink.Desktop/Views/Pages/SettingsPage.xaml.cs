using EyeLink.Desktop.ViewModels;
using System.Windows.Controls;

namespace EyeLink.Desktop.Views.Pages;

public partial class SettingsPage : Page
{
    public SettingsPage(SettingsViewModel viewModel)
    {
        InitializeComponent();
        DataContext = viewModel;
    }
}
