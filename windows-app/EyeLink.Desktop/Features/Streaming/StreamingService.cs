using EyeLink.Desktop.Core.Grpc;
using EyeLink.Desktop.Grpc.Proto;
using EyeLink.Desktop.Models;
using Grpc.Core;
using Microsoft.Extensions.Logging;
using SIPSorcery.Net;
using SIPSorceryMedia.Abstractions;
using System;
using System.Threading;
using System.Threading.Tasks;

namespace EyeLink.Desktop.Features.Streaming;

/// <summary>
/// Manages the WebRTC PeerConnection for receiving Android screen video.
///
/// Flow:
/// 1. Create RTCPeerConnection
/// 2. Send SDP offer to Android via gRPC
/// 3. Receive SDP answer from Android via gRPC
/// 4. Trickle ICE candidates bidirectionally
/// 5. Receive H.264 video frames → fire OnFrameReceived
/// </summary>
public sealed class StreamingService : IAsyncDisposable
{
    private readonly GrpcChannelFactory _channelFactory;
    private readonly ILogger<StreamingService> _logger;

    private RTCPeerConnection? _pc;
    private CancellationTokenSource? _cts;
    private Task? _signalingTask;

    // ─── Events ───────────────────────────────────────────────────────────────

    /// <summary>Fired on the thread pool when a decoded video frame arrives.</summary>
    public event Action<RawImage>? OnFrameReceived;

    /// <summary>Fired when connection state changes.</summary>
    public event Action<RTCPeerConnectionState>? OnConnectionStateChanged;

    public StreamingService(
        GrpcChannelFactory channelFactory,
        ILogger<StreamingService> logger)
    {
        _channelFactory = channelFactory;
        _logger = logger;
    }

    // ─── Start/Stop ───────────────────────────────────────────────────────────

    public async Task StartAsync(Device device, StreamConfig config, CancellationToken ct = default)
    {
        if (_pc is not null) throw new InvalidOperationException("Already streaming");

        _cts = CancellationTokenSource.CreateLinkedTokenSource(ct);

        _pc = CreatePeerConnection(config);
        _signalingTask = Task.Run(() => RunSignalingAsync(device, _cts.Token), _cts.Token);

        _logger.LogInformation("Streaming session started for {name}", device.Name);
        await Task.CompletedTask;
    }

    public async Task StopAsync()
    {
        _cts?.Cancel();

        if (_signalingTask is not null)
        {
            try { await _signalingTask.WaitAsync(TimeSpan.FromSeconds(5)); }
            catch (OperationCanceledException) { }
            catch (TimeoutException) { }
        }

        _pc?.Close("user requested stop");
        _pc?.Dispose();
        _pc = null;
        _cts?.Dispose();
        _cts = null;

        _logger.LogInformation("Streaming stopped");
    }

    // ─── WebRTC Setup ─────────────────────────────────────────────────────────

    private RTCPeerConnection CreatePeerConnection(StreamConfig config)
    {
        var rtcConfig = new RTCConfiguration
        {
            iceServers =
            [
                new RTCIceServer { urls = "stun:stun.l.google.com:19302" },
                new RTCIceServer { urls = "stun:stun1.l.google.com:19302" },
            ],
        };

        var pc = new RTCPeerConnection(rtcConfig);

        // Register H.264 video receiver
        var videoDecoder = new VideoDecoderEndPoint();
        var videoTrack = new MediaStreamTrack(videoDecoder.GetVideoSourceFormats(), MediaStreamStatusEnum.RecvOnly);
        pc.addTrack(videoTrack);

        videoDecoder.OnVideoSinkDecodedSampleFaster += (rawImage) =>
            OnFrameReceived?.Invoke(rawImage);

        pc.OnVideoFrameReceived += (ep, timestamp, frame, format) =>
            videoDecoder.GotVideoFrame(ep, timestamp, frame, format);

        pc.onconnectionstatechange += state =>
        {
            _logger.LogDebug("WebRTC state: {state}", state);
            OnConnectionStateChanged?.Invoke(state);
        };

        pc.onicecandidate += candidate =>
        {
            _logger.LogDebug("ICE candidate: {mid}", candidate.sdpMid);
            // Relay via gRPC handled in signaling loop
        };

        return pc;
    }

    // ─── Signaling ────────────────────────────────────────────────────────────

    private async Task RunSignalingAsync(Device device, CancellationToken ct)
    {
        var pc = _pc ?? throw new InvalidOperationException("PeerConnection not initialised");

        var channel = _channelFactory.GetChannel(device.Address, device.Port);
        var stub = new StreamingService.StreamingServiceClient(channel);

        try
        {
            // Step 1: Request Android to generate an offer
            // (Android is the sender — it creates the offer)
            _logger.LogDebug("Waiting for SDP offer from Android...");

            var answerPollTask = PollForOfferAsync(stub, device, pc, ct);
            await answerPollTask;
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            _logger.LogDebug("Signaling cancelled");
        }
        catch (RpcException ex) when (ex.StatusCode == StatusCode.Cancelled)
        {
            _logger.LogDebug("gRPC signaling stream cancelled");
        }
        catch (Exception ex)
        {
            _logger.LogError(ex, "Signaling error");
            OnConnectionStateChanged?.Invoke(RTCPeerConnectionState.failed);
        }
    }

    private async Task PollForOfferAsync(
        StreamingService.StreamingServiceClient stub,
        Device device,
        RTCPeerConnection pc,
        CancellationToken ct)
    {
        // Poll for Android SDP offer (Android initiates as sender)
        RTCSessionDescriptionInit? offer = null;

        for (int attempt = 0; attempt < 30 && !ct.IsCancellationRequested; attempt++)
        {
            await Task.Delay(1_000, ct);

            try
            {
                var sdpMsg = await stub.ReceiveSDPAsync(
                    new Empty(),
                    cancellationToken: ct
                );

                if (sdpMsg.SdpType == "offer")
                {
                    offer = new RTCSessionDescriptionInit
                    {
                        type = RTCSdpType.offer,
                        sdp = sdpMsg.Sdp,
                    };
                    _logger.LogDebug("Received SDP offer from Android");
                    break;
                }
            }
            catch (RpcException ex) when (ex.StatusCode == StatusCode.NotFound)
            {
                continue; // No offer yet
            }
        }

        if (offer is null)
        {
            _logger.LogError("No SDP offer received within timeout");
            return;
        }

        // Set remote description
        pc.setRemoteDescription(offer);

        // Create answer
        var answer = pc.createAnswer();
        await pc.setLocalDescription(answer);

        // Send answer to Android
        await stub.SendSDPAsync(new SDPMessage
        {
            DeviceId = Environment.MachineName,
            SessionToken = device.SessionToken,
            SdpType = "answer",
            Sdp = answer.sdp ?? string.Empty,
        }, cancellationToken: ct);

        _logger.LogInformation("SDP answer sent to Android ✓");

        // Start ICE exchange bidirectional stream
        await RunIceExchangeAsync(stub, device, pc, ct);
    }

    private async Task RunIceExchangeAsync(
        StreamingService.StreamingServiceClient stub,
        Device device,
        RTCPeerConnection pc,
        CancellationToken ct)
    {
        using var iceStream = stub.ICEExchange(cancellationToken: ct);

        // Send local ICE candidates as they're discovered
        pc.onicecandidate += async candidate =>
        {
            try
            {
                await iceStream.RequestStream.WriteAsync(new ICECandidate
                {
                    DeviceId = Environment.MachineName,
                    SessionToken = device.SessionToken,
                    Candidate = candidate.candidate,
                    SdpMid = candidate.sdpMid ?? string.Empty,
                    SdpMlineIndex = candidate.sdpMLineIndex ?? 0,
                }, ct);
            }
            catch (Exception ex)
            {
                _logger.LogWarning(ex, "Failed to send ICE candidate");
            }
        };

        // Receive remote ICE candidates
        await foreach (var candidate in iceStream.ResponseStream.ReadAllAsync(ct))
        {
            pc.addIceCandidate(new RTCIceCandidateInit
            {
                candidate = candidate.Candidate,
                sdpMid = candidate.SdpMid,
                sdpMLineIndex = (ushort)candidate.SdpMlineIndex,
            });
            _logger.LogDebug("Added remote ICE candidate: {mid}", candidate.SdpMid);
        }
    }

    public ValueTask DisposeAsync()
    {
        _pc?.Dispose();
        _cts?.Dispose();
        return ValueTask.CompletedTask;
    }
}
