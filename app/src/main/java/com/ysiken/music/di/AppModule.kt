package com.ysiken.music.di

import android.content.Context
import com.ysiken.music.BuildConfig
import com.ysiken.music.core.database.DownloadQueueDao
import com.ysiken.music.core.database.FollowedArtistDao
import com.ysiken.music.core.database.LibraryDao
import com.ysiken.music.core.database.LyricsDao
import com.ysiken.music.core.database.MusicDatabase
import com.ysiken.music.core.database.RecognitionHistoryDao
import com.ysiken.music.core.database.SearchHistoryDao
import com.ysiken.music.core.network.ConnectivityPolicy
import com.ysiken.music.core.network.OfflineGateInterceptor
import com.ysiken.music.core.network.config.AssetBaselineConfigSource
import com.ysiken.music.core.network.config.FileRemoteConfigStore
import com.ysiken.music.core.network.config.InnertubeConfigLoader
import com.ysiken.music.core.network.config.OkHttpRemoteConfigFetcher
import com.ysiken.music.data.repository.DownloadRepositoryImpl
import com.ysiken.music.data.repository.LibraryRepositoryImpl
import com.ysiken.music.data.repository.MusicRepositoryImpl
import com.ysiken.music.domain.repository.DownloadRepository
import com.ysiken.music.domain.repository.LibraryRepository
import com.ysiken.music.domain.repository.MusicRepository
import com.ysiken.music.core.network.ConnectivityNetworkMonitor
import com.ysiken.music.core.network.NetworkMonitor
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

/** App-lifetime scope for work that must outlive any ViewModel. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object CoroutineModule {

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
}

@Module
@InstallIn(SingletonComponent::class)
object InnertubeConfigModule {

    /**
     * Faz 4a — Remote config yükleyicisinin üretim bağlantıları:
     * jsDelivr/raw GitHub CDN + dosya LKG + APK baseline.
     *
     * `isOffline` kapısı sayesinde uçak modunda hiç ağ denemesi yapılmaz,
     * doğrudan baseline'a düşülür.
     */
    @Provides
    @Singleton
    fun provideInnertubeConfigLoader(
        @ApplicationContext context: Context,
        connectivityPolicy: ConnectivityPolicy,
    ): InnertubeConfigLoader {
        val http = OkHttpRemoteConfigFetcher.defaultClient().newBuilder()
            .addInterceptor(OfflineGateInterceptor { connectivityPolicy.isOfflineNow() })
            .build()
        return InnertubeConfigLoader(
            fetcher = OkHttpRemoteConfigFetcher(http),
            store = FileRemoteConfigStore.forContext(context),
            baselineSource = AssetBaselineConfigSource(context),
            appVersionCode = BuildConfig.VERSION_CODE.toLong(),
            isOffline = { connectivityPolicy.isOfflineNow() },
        )
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): MusicDatabase =
        // MusicDatabase.build: migration'ları ve destructive-fallback YOKLUĞUNU garanti eder.
        com.ysiken.music.core.database.MusicDatabase.build(context)

    @Provides
    fun provideLibraryDao(db: MusicDatabase): LibraryDao = db.libraryDao()

    @Provides
    fun provideSearchHistoryDao(db: MusicDatabase): SearchHistoryDao = db.searchHistoryDao()

    @Provides
    fun provideRecognitionHistoryDao(db: MusicDatabase): RecognitionHistoryDao = db.recognitionHistoryDao()

    @Provides
    fun provideFollowedArtistDao(db: MusicDatabase): FollowedArtistDao = db.followedArtistDao()

    @Provides
    fun provideLyricsDao(db: MusicDatabase): LyricsDao = db.lyricsDao()

    @Provides
    fun provideDownloadQueueDao(db: MusicDatabase): DownloadQueueDao = db.downloadQueueDao()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindMusicRepository(impl: MusicRepositoryImpl): MusicRepository

    @Binds
    @Singleton
    abstract fun bindLibraryRepository(impl: LibraryRepositoryImpl): LibraryRepository

    @Binds
    @Singleton
    abstract fun bindDownloadRepository(impl: DownloadRepositoryImpl): DownloadRepository

    @Binds
    @Singleton
    abstract fun bindNetworkMonitor(impl: ConnectivityNetworkMonitor): NetworkMonitor

}
