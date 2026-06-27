using EyeLink.Desktop.Models;
using Makaretu.Dns;
using Microsoft.Extensions.Logging;
using System;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Runtime.CompilerServices;
using System.Threading;
using System.Threading.Tasks;

namespace EyeLink.Desktop.Core.Network;

/// <summary>
/// Discovers EyeDispLink Android devices on the local network via mDNS.
/// Uses Makaretu.Dns.Multicast for cross-platform mDNS support.
/// </summary>
public sealed class MdnsDiscoverer : IAsyncDisposable
{
    private readonly ILogger<MdnsDiscoverer> _logger;
    private const string ServiceType = "_eyelink._tcp";
    private const string LocalDomain = "_eyelink._tcp.local";
    private const int DefaultGrpcPort = 50051;

    private MulticastService? _mdns;
    private ServiceDiscovery? _serviceDiscovery;
    private readonly Dictionary<string, DiscoveredDevice> _discovered = new();
    private readonly object _lock = new();

    public MdnsDiscoverer(ILogger<MdnsDiscoverer> logger) => _logger = logger;

    /// <summary>
    /// Yields the full current list of discovered devices whenever it changes.
    /// Cancelling the token stops discovery.
    /// </summary>
    public async IAsyncEnumerable<IReadOnlyList<DiscoveredDevice>> DiscoverAsync(
        [EnumeratorCancellation] CancellationToken ct = default)
    {
        _mdns = new MulticastService();
        _serviceDiscovery = new ServiceDiscovery(_mdns);

        var tcs = new TaskCompletionSource<IReadOnlyList<DiscoveredDevice>>(
            TaskCreationOptions.RunContinuationsAsynchronously);

        _serviceDiscovery.ServiceInstanceDiscovered += (_, e) =>
        {
            _logger.LogDebug("mDNS discovered: {name}", e.ServiceInstanceName);
            // Resolve details
        };

        _mdns.NetworkInterfaceDiscovered += (_, _) =>
        {
            _serviceDiscovery.QueryServiceInstances(ServiceType);
        };

        _mdns.AnswerReceived += (_, e) =>
        {
            ProcessAnswer(e.Message, tcs);
        };

        _mdns.Start();
        _serviceDiscovery.QueryServiceInstances(ServiceType);
        _logger.LogInformation("mDNS discovery started for {type}", ServiceType);

        try
        {
            while (!ct.IsCancellationRequested)
            {
                // Re-query every 5 seconds
                var delay = Task.Delay(5_000, ct);
                var changed = tcs.Task;

                var completed = await Task.WhenAny(delay, changed);

                if (completed == changed)
                {
                    // Reset for next change
                    tcs = new TaskCompletionSource<IReadOnlyList<DiscoveredDevice>>(
                        TaskCreationOptions.RunContinuationsAsynchronously);

                    lock (_lock)
                        yield return _discovered.Values.ToList();
                }
                else
                {
                    // Periodic refresh query
                    _serviceDiscovery.QueryServiceInstances(ServiceType);
                }
            }
        }
        finally
        {
            _mdns.Stop();
            _logger.LogInformation("mDNS discovery stopped");
        }
    }

    private void ProcessAnswer(Message message, TaskCompletionSource<IReadOnlyList<DiscoveredDevice>> tcs)
    {
        bool changed = false;

        // Extract SRV + A records to build device entries
        var srvRecords = message.Answers
            .OfType<SRVRecord>()
            .Where(r => r.Name.ToString().Contains(ServiceType))
            .ToList();

        var aRecords = message.AdditionalRecords
            .OfType<ARecord>()
            .ToList();

        var txtRecords = message.AdditionalRecords
            .OfType<TXTRecord>()
            .ToList();

        foreach (var srv in srvRecords)
        {
            var instanceName = srv.Name.ToString().Split('.')[0];
            var port = srv.Port > 0 ? srv.Port : DefaultGrpcPort;

            // Find IP from A records
            var aRecord = aRecords.FirstOrDefault(a =>
                a.Name.ToString().Equals(srv.Target.ToString(), StringComparison.OrdinalIgnoreCase));

            if (aRecord is null) continue;

            var address = aRecord.Address.ToString();

            // Find device_id from TXT records
            var txt = txtRecords.FirstOrDefault(t =>
                t.Name.ToString().Contains(instanceName));

            var deviceId = instanceName;
            if (txt is not null)
            {
                var deviceIdEntry = txt.Strings
                    .FirstOrDefault(s => s.StartsWith("device_id=", StringComparison.OrdinalIgnoreCase));
                if (deviceIdEntry is not null)
                    deviceId = deviceIdEntry["device_id=".Length..];
            }

            var device = new DiscoveredDevice(
                Name: instanceName,
                Address: address,
                Port: port,
                DeviceId: deviceId,
                DiscoveredAt: DateTimeOffset.UtcNow
            );

            lock (_lock)
            {
                _discovered[deviceId] = device;
                changed = true;
            }

            _logger.LogDebug("Resolved device: {id} @ {addr}:{port}", deviceId, address, port);
        }

        if (changed)
            tcs.TrySetResult([.. _discovered.Values]);
    }

    public ValueTask DisposeAsync()
    {
        _serviceDiscovery?.Dispose();
        _mdns?.Stop();
        _mdns = null;
        return ValueTask.CompletedTask;
    }
}
