package com.ysiken.music.ui.hifi

/**
 * PERFORMANS (perf-audit PF-VK-READY): VK token'ı artık constructor'da değil,
 * `SettingsRepository`'nin IO hazırlığında yükleniyor; cold start'ta
 * `settings.value.vkToken` hazırlık bitene kadar null'dır.
 *
 * Bu kapı, token gerektiren çağrıları hazırlık tamamlanana kadar bekletir ve
 * isteği YALNIZ kullanılabilir token varken, tam olarak bir kez çalıştırır.
 * Fail-closed: token yok/boşsa [block] hiç çağrılmaz (boş token ile istek atılmaz).
 */
internal sealed class VkTokenOutcome<out T> {
    /** Token hazırdı; [value] tek seferlik isteğin sonucudur. */
    data class Success<T>(val value: T) : VkTokenOutcome<T>()

    /** Hazırlık bitti ama kullanılabilir token yok — istek ATILMADI. */
    data object TokenMissing : VkTokenOutcome<Nothing>()
}

/**
 * [awaitToken] (üretimde `SettingsRepository::awaitVkToken`) VK hazırlığını
 * bekler; dönen token boş değilse [block] tam olarak bir kez çağrılır.
 *
 * İptal edilebilirlik korunur: çağıran coroutine iptal edilirse `join`
 * iptal edilir, istek atılmaz ve [block] çalışmaz.
 */
internal suspend fun <T> withVkToken(
    awaitToken: suspend () -> String?,
    block: suspend (String) -> T,
): VkTokenOutcome<T> {
    val token = awaitToken()
    if (token.isNullOrBlank()) return VkTokenOutcome.TokenMissing
    return VkTokenOutcome.Success(block(token))
}
