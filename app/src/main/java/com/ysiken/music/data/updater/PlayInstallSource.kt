package com.ysiken.music.data.updater

import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * P1-3 (release-readiness): Uygulamanın hangi kanaldan kurulduğunu çözer.
 * Play Store (`com.android.vending`) kurulumlarında GitHub APK self-update
 * Play politikasına ("Play dışından çalıştırılabilir kod indirme") takılır;
 * updater bu durumda tamamen kapatılır (kontrol + indirme). Sideload
 * kurulumlarında GitHub kanalı olduğu gibi çalışmaya devam eder.
 *
 * Arayüz yerine somut `@Inject` sınıf: Hilt bunu modül bağlaması
 * gerektirmeden kendisi kurabilir (`di/` dokunulmaz). Birim testleri
 * sınıfı subclass edip [installerPackageName] değerini ezebilir.
 */
@Singleton
open class PlayInstallSource @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    /**
     * Uygulamayı kuran mağaza paketi; `com.android.vending` = Play Store,
     * null/boş = sideload. API 30+ `getInstallSourceInfo` önceliklidir;
     * `installingPackageName` boş dönerse `initiatingPackageName`'e düşülür
     * (cihaz aktarımı/OTA senaryolarında kurucu boşken başlatıcı Play olur).
     */
    open fun installerPackageName(): String? {
        val packageName = context.packageName
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val source = context.packageManager.getInstallSourceInfo(packageName)
                source.installingPackageName ?: source.initiatingPackageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(packageName)
            }
        }.getOrNull()
    }

    /** true = Play Store'dan kuruldu → GitHub self-update kanalı kapalı. */
    fun isInstalledFromPlay(): Boolean =
        installerPackageName() == PLAY_INSTALLER_PACKAGE

    companion object {
        const val PLAY_INSTALLER_PACKAGE = "com.android.vending"
    }
}
