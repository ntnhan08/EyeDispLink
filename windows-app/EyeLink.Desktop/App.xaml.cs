using EyeLink.Desktop.Core.Grpc;
using EyeLink.Desktop.Core.Network;
using EyeLink.Desktop.Features.FileTransfer;
using EyeLink.Desktop.Features.Pairing;
using EyeLink.Desktop.Features.RemoteControl;
using EyeLink.Desktop.Features.Streaming;
using EyeLink.Desktop.Services;
using EyeLink.Desktop.ViewModels;
using EyeLink.Desktop.Views;
using EyeLink.Desktop.Views.Pages;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;
using System;
using System.Windows;

namespace EyeLink.Desktop;

public partial class App : Application
{
    private ServiceProvider? _serviceProvider;

    /// <summary>Exposed so views can resolve services directly (e.g. StreamPage).</summary>
    public IServiceProvider? Services => _serviceProvider;

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);

        var services = new ServiceCollection();
        ConfigureServices(services);
        _serviceProvider = services.BuildServiceProvider();

        // Global exception handlers
        AppDomain.CurrentDomain.UnhandledException += (_, args) =>
        {
            var logger = _serviceProvider.GetRequiredService<ILogger<App>>();
            logger.LogCritical(args.ExceptionObject as Exception, "Unhandled AppDomain exception");
        };

        DispatcherUnhandledException += (_, args) =>
        {
            var logger = _serviceProvider.GetRequiredService<ILogger<App>>();
            logger.LogError(args.Exception, "Unhandled Dispatcher exception");
            args.Handled = true;
        };

        var mainWindow = _serviceProvider.GetRequiredService<MainWindow>();
        mainWindow.Show();
    }

    private static void ConfigureServices(IServiceCollection services)
    {
        // Logging
        services.AddLogging(builder =>
        {
#if DEBUG
            builder.AddDebug().SetMinimumLevel(LogLevel.Debug);
#else
            builder.SetMinimumLevel(LogLevel.Warning);
#endif
        });

        // Core infrastructure (singletons — shared across the app lifetime)
        services.AddSingleton<GrpcChannelFactory>();
        services.AddSingleton<MdnsDiscoverer>();
        services.AddSingleton<CryptoService>();
        services.AddSingleton<DeviceStorageService>();

        // Feature services (singletons — stateful, manage connections)
        services.AddSingleton<PairingService>();
        services.AddSingleton<StreamingService>();
        services.AddSingleton<RemoteControlService>();
        services.AddSingleton<FileTransferService>();

        // ViewModels (transient — fresh per navigation)
        services.AddTransient<MainViewModel>();
        services.AddTransient<PairingViewModel>();
        services.AddTransient<StreamViewModel>();
        services.AddTransient<FileTransferViewModel>();
        services.AddTransient<SettingsViewModel>();

        // Pages (transient — re-created on navigate)
        services.AddTransient<DevicesPage>();
        services.AddTransient<StreamPage>();
        services.AddTransient<FilesPage>();
        services.AddTransient<SettingsPage>();

        // Shell
        services.AddSingleton<MainWindow>();
    }

    protected override void OnExit(ExitEventArgs e)
    {
        _serviceProvider?.Dispose();
        base.OnExit(e);
    }
}
