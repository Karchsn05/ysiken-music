package com.ysiken.music.di

import com.ysiken.music.data.sync.PlaylistMappingStore
import com.ysiken.music.data.sync.RoomSyncLocalStore
import com.ysiken.music.data.sync.SharedPreferencesPlaylistMappingStore
import com.ysiken.music.data.sync.SyncLocalStore
import com.ysiken.music.data.sync.YouTubeMusicApi
import com.ysiken.music.data.sync.YouTubeMusicApiClient
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Faz 5b — senkronizasyon motorunun üretim bağlantıları. */
@Module
@InstallIn(SingletonComponent::class)
abstract class SyncModule {

    @Binds
    @Singleton
    abstract fun bindYouTubeMusicApi(impl: YouTubeMusicApiClient): YouTubeMusicApi

    @Binds
    @Singleton
    abstract fun bindSyncLocalStore(impl: RoomSyncLocalStore): SyncLocalStore

    @Binds
    @Singleton
    abstract fun bindPlaylistMappingStore(
        impl: SharedPreferencesPlaylistMappingStore,
    ): PlaylistMappingStore
}
