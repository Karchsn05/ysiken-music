package com.ysiken.music.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

class MigrationSchemaTest {

    private fun migration(name: String): Migration {
        val field = sequenceOf(MusicDatabase.Companion::class.java, MusicDatabase::class.java)
            .mapNotNull { cls ->
                runCatching { cls.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            }
            .firstOrNull() ?: throw AssertionError("$name is not defined")
        val owner = if (Modifier.isStatic(field.modifiers)) null else MusicDatabase.Companion
        return field.get(owner) as Migration
    }

    private fun statements(migration: Migration): List<String> {
        val sql = mutableListOf<String>()
        val handler = InvocationHandler { _, method, args ->
            if (method.name == "execSQL") sql += args?.firstOrNull().toString()
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                else -> null
            }
        }
        val db = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
            handler,
        ) as SupportSQLiteDatabase
        migration.migrate(db)
        return sql
    }

    @Test
    fun `legacy SQL column defaults match Room schema defaults`() {
        assertEquals(
            listOf("ALTER TABLE songs ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0"),
            statements(migration("MIGRATION_3_4")),
        )
        assertEquals(
            listOf("ALTER TABLE playlists ADD COLUMN autoDownload INTEGER NOT NULL DEFAULT 1"),
            statements(migration("MIGRATION_6_7")),
        )
        assertTrue(
            statements(migration("MIGRATION_9_10"))
                .contains("ALTER TABLE playlists ADD COLUMN customCoverPath TEXT DEFAULT NULL"),
        )
        assertEquals(
            listOf("ALTER TABLE songs ADD COLUMN autoDownloadEligible INTEGER NOT NULL DEFAULT 1"),
            statements(migration("MIGRATION_12_13")),
        )
    }

    @Test
    fun `11 to 12 migration replaces the unmodeled partial index and aligns Room indexes`() {
        val migration = migration("MIGRATION_11_12")
        assertEquals(11, migration.startVersion)
        assertEquals(12, migration.endVersion)
        val sql = statements(migration)
        assertEquals("DROP INDEX IF EXISTS idx_songs_recent", sql.first())
        assertTrue(sql.any { it == "CREATE INDEX IF NOT EXISTS idx_songs_recent ON songs (lastPlayedAt DESC)" })
        assertTrue(sql.any { it.contains("idx_playlist_songs_video_playlist") })
        assertTrue(sql.any { it.contains("idx_download_queue_status_createdAt") })
    }

    @Test
    fun `15 to 16 migration creates composite indexes on songs`() {
        val migration = migration("MIGRATION_15_16")
        assertEquals(15, migration.startVersion)
        assertEquals(16, migration.endVersion)
        val sql = statements(migration)
        assertTrue(sql.any { it == "CREATE INDEX IF NOT EXISTS index_songs_hidden_lastPlayed ON songs(hidden, lastPlayedAt)" })
        assertTrue(sql.any { it == "CREATE INDEX IF NOT EXISTS index_songs_hidden_downloaded ON songs(hidden, downloaded)" })
    }
}
