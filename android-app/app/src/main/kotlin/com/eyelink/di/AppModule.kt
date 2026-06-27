package com.eyelink.di

import android.content.Context
import androidx.room.Room
import com.eyelink.core.crypto.CryptoManager
import com.eyelink.core.grpc.GrpcChannelFactory
import com.eyelink.core.grpc.SessionTokenInterceptor
import com.eyelink.core.network.MdnsAdvertiser
import com.eyelink.core.network.MdnsDiscovery
import com.eyelink.data.local.DeviceDao
import com.eyelink.data.local.EyeLinkDatabase
import com.eyelink.data.local.FileTransferDao
import com.eyelink.data.repository.DeviceRepositoryImpl
import com.eyelink.data.repository.DiscoveryRepositoryImpl
import com.eyelink.data.repository.FileTransferRepositoryImpl
import com.eyelink.data.repository.SettingsRepositoryImpl
import com.eyelink.domain.repository.DeviceRepository
import com.eyelink.domain.repository.DiscoveryRepository
import com.eyelink.domain.repository.FileTransferRepository
import com.eyelink.domain.repository.SettingsRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): EyeLinkDatabase =
        Room.databaseBuilder(
            context,
            EyeLinkDatabase::class.java,
            "eyelink.db",
        )
            .fallbackToDestructiveMigration() // Phase 1: dev mode; replace with Migration in release
            .build()

    @Provides
    fun provideDeviceDao(db: EyeLinkDatabase): DeviceDao = db.deviceDao()

    @Provides
    fun provideFileTransferDao(db: EyeLinkDatabase): FileTransferDao = db.fileTransferDao()
}

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideSessionTokenInterceptor(): SessionTokenInterceptor = SessionTokenInterceptor()

    @Provides
    @Singleton
    fun provideGrpcChannelFactory(): GrpcChannelFactory = GrpcChannelFactory()

    @Provides
    @Singleton
    fun provideMdnsDiscovery(@ApplicationContext context: Context): MdnsDiscovery =
        MdnsDiscovery(context)

    @Provides
    @Singleton
    fun provideMdnsAdvertiser(@ApplicationContext context: Context): MdnsAdvertiser =
        MdnsAdvertiser(context)

    @Provides
    @Singleton
    fun provideCryptoManager(): CryptoManager = CryptoManager()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindDeviceRepository(impl: DeviceRepositoryImpl): DeviceRepository

    @Binds
    @Singleton
    abstract fun bindDiscoveryRepository(impl: DiscoveryRepositoryImpl): DiscoveryRepository

    @Binds
    @Singleton
    abstract fun bindFileTransferRepository(impl: FileTransferRepositoryImpl): FileTransferRepository

    @Binds
    @Singleton
    abstract fun bindSettingsRepository(impl: SettingsRepositoryImpl): SettingsRepository
}
