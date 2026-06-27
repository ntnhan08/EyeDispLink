using EyeLink.Desktop.Core.Grpc;
using EyeLink.Desktop.Grpc.Proto;
using EyeLink.Desktop.Models;
using Google.Protobuf.WellKnownTypes;
using Grpc.Core;
using Microsoft.Extensions.Logging;
using System;
using System.Threading;
using System.Threading.Channels;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Input;
using WpfKeyEventArgs = System.Windows.Input.KeyEventArgs;
using WpfMouseEventArgs = System.Windows.Input.MouseEventArgs;
using WpfMouseWheelEventArgs = System.Windows.Input.MouseWheelEventArgs;

namespace EyeLink.Desktop.Features.RemoteControl;

/// <summary>
/// Captures WPF mouse/keyboard events and streams them to Android via gRPC ControlStream.
///
/// Coordinate normalization: all positions are [0.0, 1.0] relative to the viewer surface.
/// Right-click → long press.
/// Ctrl+scroll → pinch-to-zoom.
/// </summary>
public sealed class RemoteControlService : IAsyncDisposable
{
    private readonly GrpcChannelFactory _channelFactory;
    private readonly ILogger<RemoteControlService> _logger;

    // Bounded channel prevents memory buildup if gRPC stream is slow
    private readonly Channel<ControlEvent> _eventQueue =
        Channel.CreateBounded<ControlEvent>(new BoundedChannelOptions(256)
        {
            FullMode = BoundedChannelFullMode.DropOldest,
            SingleReader = true,
        });

    private string? _sessionToken;
    private string? _deviceId;
    private Task? _streamTask;
    private CancellationTokenSource? _cts;
    private FrameworkElement? _viewerSurface;
    private Device? _device;

    // Last known mouse position for move events
    private Point _lastMousePos;

    public RemoteControlService(
        GrpcChannelFactory channelFactory,
        ILogger<RemoteControlService> logger)
    {
        _channelFactory = channelFactory;
        _logger = logger;
    }

    /// <summary>
    /// Starts the control stream to the target device.
    /// Attaches input event handlers to the provided WPF element.
    /// </summary>
    public async Task StartAsync(
        Device device,
        FrameworkElement viewerSurface,
        CancellationToken ct = default)
    {
        _device = device;
        _sessionToken = device.SessionToken;
        _deviceId = device.Id;
        _viewerSurface = viewerSurface;

        _cts = CancellationTokenSource.CreateLinkedTokenSource(ct);

        AttachInputHandlers(viewerSurface);

        var channel = _channelFactory.GetChannel(device.Address, device.Port);
        var client = new ControlService.ControlServiceClient(channel);

        _streamTask = Task.Run(
            () => RunStreamLoopAsync(client, _cts.Token),
            _cts.Token
        );

        _logger.LogInformation("RemoteControl started for {name}", device.Name);
        await Task.CompletedTask;
    }

    public async Task StopAsync()
    {
        DetachInputHandlers();
        _cts?.Cancel();
        if (_streamTask is not null)
            await _streamTask.ConfigureAwait(false);
        _logger.LogInformation("RemoteControl stopped");
    }

    // ─── gRPC Stream Loop ────────────────────────────────────────────────────

    private async Task RunStreamLoopAsync(
        ControlService.ControlServiceClient client,
        CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            try
            {
                using var call = client.ControlStream(cancellationToken: ct);

                // Writer: dequeue events → gRPC stream
                var writeTask = Task.Run(async () =>
                {
                    await foreach (var ev in _eventQueue.Reader.ReadAllAsync(ct))
                    {
                        await call.RequestStream.WriteAsync(ev, ct);
                    }
                    await call.RequestStream.CompleteAsync();
                }, ct);

                // Reader: consume acks (for logging / latency metrics)
                await foreach (var ack in call.ResponseStream.ReadAllAsync(ct))
                {
                    if (!ack.Success)
                        _logger.LogWarning("ControlAck error: {err}", ack.Error);
                }

                await writeTask;
                break;  // Clean exit
            }
            catch (RpcException ex) when (ex.StatusCode == StatusCode.Cancelled)
            {
                break;
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch (Exception ex)
            {
                _logger.LogError(ex, "ControlStream error — retrying in 2s");
                await Task.Delay(2000, ct).ConfigureAwait(false);
            }
        }
    }

    // ─── Input Event Handlers ────────────────────────────────────────────────

    private void AttachInputHandlers(FrameworkElement surface)
    {
        surface.MouseMove += OnMouseMove;
        surface.MouseDown += OnMouseDown;
        surface.MouseUp += OnMouseUp;
        surface.MouseWheel += OnMouseWheel;
        surface.KeyDown += OnKeyDown;
        surface.KeyUp += OnKeyUp;
        surface.Focusable = true;
    }

    private void DetachInputHandlers()
    {
        if (_viewerSurface is null) return;
        _viewerSurface.MouseMove -= OnMouseMove;
        _viewerSurface.MouseDown -= OnMouseDown;
        _viewerSurface.MouseUp -= OnMouseUp;
        _viewerSurface.MouseWheel -= OnMouseWheel;
        _viewerSurface.KeyDown -= OnKeyDown;
        _viewerSurface.KeyUp -= OnKeyUp;
        _viewerSurface = null;
    }

    private void OnMouseMove(object sender, WpfMouseEventArgs e)
    {
        if (_viewerSurface is null) return;
        var pos = NormalizePosition(e.GetPosition(_viewerSurface));
        if (Math.Abs(pos.X - _lastMousePos.X) < 0.002 &&
            Math.Abs(pos.Y - _lastMousePos.Y) < 0.002) return;  // Dead zone filter
        _lastMousePos = pos;

        EnqueueEvent(new ControlEvent
        {
            Touch = new TouchEvent
            {
                Action = TouchAction.TouchActionMove,
                X = (float)pos.X,
                Y = (float)pos.Y,
                PointerId = 0,
                Pressure = 0.5f,
            }
        });
    }

    private void OnMouseDown(object sender, MouseButtonEventArgs e)
    {
        if (_viewerSurface is null) return;
        (_viewerSurface as UIElement)?.Focus();
        var pos = NormalizePosition(e.GetPosition(_viewerSurface));

        if (e.ChangedButton == MouseButton.Right)
        {
            // Right-click = long press
            EnqueueEvent(new ControlEvent
            {
                Gesture = new GestureEvent
                {
                    Type = GestureType.GestureTypeLongPress,
                    Cx = (float)pos.X,
                    Cy = (float)pos.Y,
                }
            });
        }
        else
        {
            EnqueueEvent(new ControlEvent
            {
                Touch = new TouchEvent
                {
                    Action = TouchAction.TouchActionDown,
                    X = (float)pos.X,
                    Y = (float)pos.Y,
                    PointerId = 0,
                    Pressure = 1.0f,
                }
            });
        }
    }

    private void OnMouseUp(object sender, MouseButtonEventArgs e)
    {
        if (_viewerSurface is null || e.ChangedButton == MouseButton.Right) return;
        var pos = NormalizePosition(e.GetPosition(_viewerSurface));

        EnqueueEvent(new ControlEvent
        {
            Touch = new TouchEvent
            {
                Action = TouchAction.TouchActionUp,
                X = (float)pos.X,
                Y = (float)pos.Y,
                PointerId = 0,
            }
        });
    }

    private void OnMouseWheel(object sender, WpfMouseWheelEventArgs e)
    {
        if (_viewerSurface is null) return;
        var pos = NormalizePosition(e.GetPosition(_viewerSurface));
        var isCtrlHeld = (Keyboard.Modifiers & ModifierKeys.Control) != 0;

        if (isCtrlHeld)
        {
            // Ctrl+scroll = pinch zoom
            var scale = e.Delta > 0 ? 1.2f : 0.8f;
            EnqueueEvent(new ControlEvent
            {
                Gesture = new GestureEvent
                {
                    Type = GestureType.GestureTypePinch,
                    Cx = (float)pos.X,
                    Cy = (float)pos.Y,
                    Scale = scale,
                }
            });
        }
        else
        {
            // Normal scroll
            var delta = e.Delta / 120f;  // Normalize to scroll units
            EnqueueEvent(new ControlEvent
            {
                Scroll = new ScrollEvent
                {
                    X = (float)pos.X,
                    Y = (float)pos.Y,
                    DeltaX = 0f,
                    DeltaY = delta,
                }
            });
        }
    }

    private void OnKeyDown(object sender, WpfKeyEventArgs e)
    {
        e.Handled = true;

        // Intercept system actions
        var systemEvent = MapSystemKey(e.Key);
        if (systemEvent is not null)
        {
            EnqueueEvent(new ControlEvent { System = systemEvent });
            return;
        }

        EnqueueEvent(new ControlEvent
        {
            Key = new KeyEvent
            {
                Action = KeyAction.KeyActionDown,
                KeyCode = MapKey(e.Key),
                MetaState = GetMetaState(),
            }
        });
    }

    private void OnKeyUp(object sender, WpfKeyEventArgs e)
    {
        e.Handled = true;
        EnqueueEvent(new ControlEvent
        {
            Key = new KeyEvent
            {
                Action = KeyAction.KeyActionUp,
                KeyCode = MapKey(e.Key),
                MetaState = GetMetaState(),
            }
        });
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private void EnqueueEvent(ControlEvent ev)
    {
        ev.DeviceId = _deviceId ?? string.Empty;
        ev.SessionToken = _sessionToken ?? string.Empty;
        ev.Timestamp = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        _eventQueue.Writer.TryWrite(ev);
    }

    private static Point NormalizePosition(Point p) =>
        new(Math.Clamp(p.X, 0, 1), Math.Clamp(p.Y, 0, 1));

    private static int GetMetaState()
    {
        int meta = 0;
        if ((Keyboard.Modifiers & ModifierKeys.Shift) != 0) meta |= 0x1;   // META_SHIFT_ON
        if ((Keyboard.Modifiers & ModifierKeys.Control) != 0) meta |= 0x1000; // META_CTRL_ON
        if ((Keyboard.Modifiers & ModifierKeys.Alt) != 0) meta |= 0x02;    // META_ALT_ON
        return meta;
    }

    private static SystemEvent? MapSystemKey(Key key) => key switch
    {
        Key.Escape => new SystemEvent { Action = SystemAction.SystemActionBack },
        Key.LWin or Key.RWin => new SystemEvent { Action = SystemAction.SystemActionHome },
        Key.Tab when (Keyboard.Modifiers & ModifierKeys.Alt) != 0
            => new SystemEvent { Action = SystemAction.SystemActionRecents },
        _ => null,
    };

    /// <summary>
    /// Maps WPF Key to Android KeyEvent keyCode.
    /// Only common keys needed — full mapping in production would use a full lookup table.
    /// </summary>
    private static int MapKey(Key key) => key switch
    {
        Key.Back => 67,
        Key.Enter => 66,
        Key.Space => 62,
        Key.Tab => 61,
        Key.Delete => 112,
        Key.Left => 21,
        Key.Right => 22,
        Key.Up => 19,
        Key.Down => 20,
        Key.Home => 3,
        Key.End => 123,
        Key.PageUp => 92,
        Key.PageDown => 93,
        Key.VolumeUp => 24,
        Key.VolumeDown => 25,
        >= Key.A and <= Key.Z => (int)key - (int)Key.A + 29,  // KEYCODE_A = 29
        >= Key.D0 and <= Key.D9 => (int)key - (int)Key.D0 + 7, // KEYCODE_0 = 7
        _ => 0,
    };

    public async ValueTask DisposeAsync()
    {
        await StopAsync();
        _cts?.Dispose();
    }
}
