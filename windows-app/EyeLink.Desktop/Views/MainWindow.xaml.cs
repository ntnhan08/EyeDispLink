using EyeLink.Desktop.ViewModels;
using EyeLink.Desktop.Views.Pages;
using Microsoft.Extensions.DependencyInjection;
using System;
using System.Windows;

namespace EyeLink.Desktop.Views;

public partial class MainWindow : Window
{
    private readonly MainViewModel _viewModel;
    private readonly IServiceProvider _services;

    public MainWindow(MainViewModel viewModel, IServiceProvider services)
    {
        InitializeComponent();
        _viewModel = viewModel;
        _services = services;
        DataContext = viewModel;

        // Wire navigation command
        viewModel.OnNavigationRequested += NavigateTo;

        // Load initial page
        NavigateTo("devices");

        Loaded += async (_, _) => await viewModel.InitializeAsync();
        Closed += (_, _) => viewModel.Dispose();
    }

    private void NavigateTo(string page)
    {
        object? content = page switch
        {
            "devices"  => _services.GetRequiredService<DevicesPage>(),
            "stream"   => _services.GetRequiredService<StreamPage>(),
            "files"    => _services.GetRequiredService<FilesPage>(),
            "settings" => _services.GetRequiredService<SettingsPage>(),
            _ => null,
        };

        if (content is not null)
            ContentFrame.Navigate(content);
    }
}
