package com.ysiken.music.di

import com.ysiken.music.core.network.ConnectivityPolicy
import com.ysiken.music.core.network.OfflineGateInterceptor
import com.ysiken.music.data.auth.SecureYouTubeSessionStorage
import com.ysiken.music.data.auth.YouTubeAccountApi
import com.ysiken.music.data.auth.YouTubeAccountInfoSource
import com.ysiken.music.data.auth.YouTubeAuthRepository
import com.ysiken.music.core.network.CookieHostGuardInterceptor
import com.ysiken.music.data.auth.YouTubeCookieInterceptor
import com.ysiken.music.data.auth.YouTubeSessionProvider
import com.ysiken.music.data.auth.YouTubeSessionStore
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

/**
 * InnerTube eşitleme çağrılarında kullanılan istemci. Oturum açıksa
 * [YouTubeCookieInterceptor] çerez + SAPISIDHASH ekler; oturum yoksa istek
 * anonim olarak geçer.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class YouTubeApiHttpClient

/**
 * Hesap menüsü/visitorData çözümlemesi için ayrı, çerezsiz istemci. Giriş
 * tamamlanmadan önce de ham çerezle çağrı yapılabilmesini sağlar.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class YouTubeAccountHttpClient

@Module
@InstallIn(SingletonComponent::class)
object YouTubeNetworkModule {

    @Provides
    @Singleton
    @YouTubeApiHttpClient
    fun provideYouTubeApiHttpClient(
        sessionProvider: YouTubeSessionProvider,
        connectivityPolicy: ConnectivityPolicy,
    ): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(OfflineGateInterceptor { connectivityPolicy.isOfflineNow() })
            .addInterceptor(YouTubeCookieInterceptor(sessionProvider))
            .addNetworkInterceptor(CookieHostGuardInterceptor())
            .build()

    @Provides
    @Singleton
    @YouTubeAccountHttpClient
    fun provideYouTubeAccountHttpClient(
        connectivityPolicy: ConnectivityPolicy,
    ): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(OfflineGateInterceptor { connectivityPolicy.isOfflineNow() })
            .addNetworkInterceptor(CookieHostGuardInterceptor())
            .build()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class YouTubeAuthBindingsModule {

    @Binds
    @Singleton
    abstract fun bindYouTubeSessionStore(
        impl: SecureYouTubeSessionStorage,
    ): YouTubeSessionStore

    @Binds
    @Singleton
    abstract fun bindYouTubeSessionProvider(
        impl: YouTubeAuthRepository,
    ): YouTubeSessionProvider

    @Binds
    @Singleton
    abstract fun bindYouTubeAccountInfoSource(
        impl: YouTubeAccountApi,
    ): YouTubeAccountInfoSource
}
