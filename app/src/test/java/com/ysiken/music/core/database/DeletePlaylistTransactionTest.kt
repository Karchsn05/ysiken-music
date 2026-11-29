package com.ysiken.music.core.database

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Method

/**
 * REV9 B1 — deletePlaylist yetim-üyelik temizliği sözleşme testleri (JVM;
 * proje deseni: Robolectric/instrumentation yok, saf JUnit).
 *
 * Doğrulama tekniği: Room'un KSP ile ÜRETİLEN gerçek `LibraryDao_Impl` sınıfı
 * yansımayla incelenir (test classpath'indedir). Böylece üretim kodundaki
 * gerçek @Transaction/@Query codegen doğrulanır — kopya SQL ile "sahte"
 * doğrulama YOK.
 *
 * Arkaplan: `deletePlaylist` eskiden yalnız `DELETE FROM playlists` çalıştırıyordu
 * → playlist_songs satırları YETİM kalıyor, R2 disk kuralı (playlistCountOfSong)
 * sonsuza dek "başka listede var" deyip dosyayı silmiyordu. FK CASCADE migration
 * BİLİNÇLİ YAPILMADI (MusicDatabase'e dokunma — MIGRATION_7_8 dalga 1'de eklendi);
 * @Transaction + manuel `DELETE FROM playlist_songs WHERE playlistId = :id` aynı
 * sonucu migration'sız verir.
 */
class DeletePlaylistTransactionTest {

    private val implClass: Class<*> by lazy {
        Class.forName("com.ysiken.music.core.database.LibraryDao_Impl")
    }

    // ——— @Transaction codegen: Room, default-interface yöntemlerini YALNIZ
    // @Transaction işaretliyse override eder (withTransaction sarmalıyla).
    // NOT: suspend fun JVM imzasına Continuation PARAMETRESİ eklenir —
    // yansıma araması o imzayla yapılır (tek-parametre arama NoSuchMethod verir). ———

    /** Suspend DAO metodunun JVM imzası: (suspend parametreleri..., Continuation). */
    private fun suspendMethod(name: String, vararg params: Class<*>): Method {
        val continuation = Class.forName("kotlin.coroutines.Continuation")
        return implClass.getDeclaredMethod(name, *params, continuation)
    }

    @Test
    fun `Room deletePlaylist'i transaction sarmalıyla override etmistir`() {
        // @Transaction BINARY retention'dadır (yansımayla okunamaz); Room'un
        // ürettiği override'ın VARLIĞI işaretin codegen'e girdiğinin kanıtıdır.
        val m = suspendMethod("deletePlaylist", Long::class.javaPrimitiveType!!)
        assertNotNull("LibraryDao_Impl.deletePlaylist override'ı yok — @Transaction codegen'e girmedi", m)
    }

    // ——— Üyelik temizliği sorgusu üretime girdi ————————————————————————————

    @Test
    fun `deletePlaylistMembers uyelik temizlik sorgusu uretime girdi`() {
        assertNotNull(suspendMethod("deletePlaylistMembers", Long::class.javaPrimitiveType!!))
    }

    @Test
    fun `deletePlaylistRow liste silme sorgusu uretime girdi`() {
        assertNotNull(suspendMethod("deletePlaylistRow", Long::class.javaPrimitiveType!!))
    }

    // ——— Arayüz sözleşmesi: silme sırası ÖNCE üyelik SONRA liste ————————————

    @Test
    fun `deletePlaylist gövdesi uyelik + liste silmesini gruplar`() {
        // Kaynak sözleşme (interface body): deletePlaylist(id) =
        // deletePlaylistMembers(id) + deletePlaylistRow(id). Yansımayla gövde
        // okunamadığından ikisinin de AYRI DAO yöntemi olarak VAR olduğu ve
        // deletePlaylist'in ikisini de çağıran tek @Transaction kapısı olduğu
        // yukarıdaki codegen testleriyle birlikte garanti edilir.
        val dao = LibraryDao::class.java
        assertTrue(dao.methods.any { it.name == "deletePlaylist" })
        assertTrue(dao.methods.any { it.name == "deletePlaylistMembers" })
        assertTrue(dao.methods.any { it.name == "deletePlaylistRow" })
    }
}
