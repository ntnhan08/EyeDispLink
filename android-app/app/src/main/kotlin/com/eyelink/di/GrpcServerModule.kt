package com.eyelink.di

import com.eyelink.core.crypto.CryptoManager
import com.eyelink.core.grpc.*
import com.eyelink.core.webrtc.ScreenCaptureSession
import com.eyelink.domain.repository.DeviceRepository
import com.eyelink.domain.repository.FileTransferRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object GrpcServerModule {

    @Provides
    @Singleton
    fun providePairingServiceImpl(
        cryptoManager: CryptoManager,
        deviceRepository: DeviceRepository,
    ): PairingServiceImpl = PairingServiceImpl(cryptoManager, deviceRepository)

    @Provides
    @Singleton
    fun provideStreamingServiceImpl(): StreamingServiceImpl = StreamingServiceImpl()

    @Provides
    @Singleton
    fun provideControlServiceImpl(): ControlServiceImpl = ControlServiceImpl()

    @Provides
    @Singleton
    fun provideFileTransferServiceImpl(
        cryptoManager: CryptoManager,
        fileTransferRepository: FileTransferRepository,
    ): FileTransferServiceImpl = FileTransferServiceImpl(cryptoManager, fileTransferRepository)

    @Provides
    @Singleton
    fun provideSystemServiceImpl(): SystemServiceImpl = SystemServiceImpl()

    @Provides
    @Singleton
    fun provideEyeLinkGrpcServer(
        pairingServiceImpl: PairingServiceImpl,
        streamingServiceImpl: StreamingServiceImpl,
        controlServiceImpl: ControlServiceImpl,
        fileTransferServiceImpl: FileTransferServiceImpl,
        systemServiceImpl: SystemServiceImpl,
        screenCaptureSession: ScreenCaptureSession,
    ): EyeLinkGrpcServer {
        // Wire live stream stats: ScreenCaptureSession → StreamingServiceImpl.currentStatus
        screenCaptureSession.streamStatusCallback = { isStreaming, width, height, fps, bitrate ->
            streamingServiceImpl.currentStatus = com.eyelink.grpc.proto.streamStatus {
                this.isStreaming = isStreaming
                if (isStreaming) {
                    actualWidth = width
                    actualHeight = height
                    actualFps = fps
                    actualBitrate = bitrate
                }
            }
        }

        return EyeLinkGrpcServer(
            pairingServiceImpl,
            streamingServiceImpl,
            controlServiceImpl,
            fileTransferServiceImpl,
            systemServiceImpl,
        )
    }
}
