package com.ysiken.music.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/**
 * REV9 Görev K-1 (F-1a) — MIGRATION_7_8 SAF SQL-doğrulama testleri (JVM;
 * proje deseni: Robolectric/instrumentation yok, saf JUnit).
 *
 * KULLANICI KARARI (dokunulmaz): "Bir playlist varsayılan olarak oto indirme
 * YAPMAYACAK." MIGRATION_6_7 mevcut satırları `autoDownload DEFAULT 1` ile
 * yazmıştı; MIGRATION_7_8 bu veriyi 0'a çeker. Şema DEĞİŞMEZ (Room her
 * INSERT'e açık değer yazar; SQLite kolon default'u dokunulabilir) — bu
 * yüzden migration YALNIZ tek bir UPDATE çalıştırmalıdır; tablo-recreate
 * (DROP/CREATE) YASAKTIR ve test bunu pin'ler.
 *
 * Doğrulama tekniği: `Migration.migrate(SupportSQLiteDatabase)` gerçek
 * migration NESNESİ üzerinde, android.framework'e ihtiyaç duymadan
 * çalıştırılır — SupportSQLiteDatabase arayüzünün dinamik proxy'si execSQL
 * çağrılarını kaydeder. Böylece ÜRETİM kodundaki gerçek SQL string'i
 * doğrulanır (kopya SQL ile "sahte" doğrulama YOK).
 */
class Migration78Test {

    /** Companion'daki private migration alanını yansıma ile okur. */
    private fun migration(name: String): Migration {
        val field = sequenceOf(MusicDatabase.Companion::class.java, MusicDatabase::class.java)
            .mapNotNull { cls ->
                runCatching { cls.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            }
            .firstOrNull() ?: throw AssertionError("$name MusicDatabase companion'ında tanımlı değil")
        val owner = if (Modifier.isStatic(field.modifiers)) null else MusicDatabase.Companion
        return field.get(owner) as Migration
    }

    /** Migration'ın gerçekten çalıştırdığı SQL deyimlerini yakalar. */
    private fun executedSql(migration: Migration): List<String> {
        val recorded = mutableListOf<String>()
        val handler = InvocationHandler { _, method, args ->
            if (method.name == "execSQL") {
                recorded += args?.firstOrNull()?.toString().orEmpty()
            }
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                java.lang.Double.TYPE -> 0.0
                java.lang.Short.TYPE -> 0.toShort()
                java.lang.Byte.TYPE -> 0.toByte()
                java.lang.Character.TYPE -> ' '
                else -> null
            }
        }
        val db = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
            handler,
        ) as SupportSQLiteDatabase
        migration.migrate(db)
        return recorded
    }

    // ——— Sürüm aralığı: tam 7 → 8 ————————————————————————————————————————

    @Test
    fun `MIGRATION_7_8 sürüm aralığı 7'den 8'e tanımlıdır`() {
        val migration = migration("MIGRATION_7_8")
        assertEquals(7, migration.startVersion)
        assertEquals(8, migration.endVersion)
    }

    // ——— Gövde: tek UPDATE, veri 0'a çekilir, recreate YOK ————————————————

    @Test
    fun `MIGRATION_7_8 tüm playlistlerin oto-indirmesini kapatır`() {
        val sql = executedSql(migration("MIGRATION_7_8"))
        assertEquals(listOf("UPDATE playlists SET autoDownload = 0"), sql)
    }

    @Test
    fun `MIGRATION_7_8 şemaya dokunmaz - DROP veya CREATE içeren deyim çalıştırmaz`() {
        val sql = executedSql(migration("MIGRATION_7_8"))
        assertTrue(sql.isNotEmpty())
        sql.forEach { statement ->
            val upper = statement.uppercase()
            assertFalse("DROP yasak: $statement", upper.contains("DROP"))
            assertFalse("CREATE yasak: $statement", upper.contains("CREATE"))
            assertFalse("ALTER yasak: $statement", upper.contains("ALTER"))
        }
    }

    // ——— MIGRATION_6_7 dokunulmamış (eski kurulumların kolonu) —————————————

    @Test
    fun `MIGRATION_6_7 sütun eklemesi değişmeden kalır`() {
        val sql = executedSql(migration("MIGRATION_6_7"))
        assertEquals(
            listOf("ALTER TABLE playlists ADD COLUMN autoDownload INTEGER NOT NULL DEFAULT 1"),
            sql,
        )
    }

    // ——— Entity Kotlin default'u: KAPALI ———————————————————————————————————

    @Test
    fun `PlaylistEntity varsayılanı oto-indirme KAPALIDIR`() {
        val entity = PlaylistEntity(name = "deneme", createdAt = 0L)
        assertFalse(entity.autoDownload)
    }
}
