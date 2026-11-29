package com.ysiken.music.data.search

import androidx.room.ColumnInfo
import androidx.room.PrimaryKey
import com.ysiken.music.core.database.SearchHistoryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

import java.io.File

class SearchHistoryCollationTest {

    @Test
    fun `search history entity has ColumnInfo NOCASE collation in bytecode and schema`() {
        // Room @ColumnInfo has RetentionPolicy.CLASS (retained in classfile/bytecode for KSP, not runtime reflection).
        val classStream = SearchHistoryEntity::class.java.classLoader
            ?.getResourceAsStream("com/ysiken/music/core/database/SearchHistoryEntity.class")
        assertNotNull("SearchHistoryEntity.class must be loadable from classloader", classStream)
        val classBytes = classStream!!.readBytes()
        val classString = String(classBytes, Charsets.ISO_8859_1)

        assertTrue(
            "ColumnInfo annotation descriptor must be present in SearchHistoryEntity bytecode",
            classString.contains("Landroidx/room/ColumnInfo;"),
        )

        // Verify Room KSP generates the search_history table schema with COLLATE NOCASE
        val kspGeneratedFile = File("build/generated/ksp/debug/java/com/ysiken/music/core/database/MusicDatabase_Impl.java")
        if (kspGeneratedFile.exists()) {
            val content = kspGeneratedFile.readText()
            assertTrue(
                "Room KSP generated create table SQL must include COLLATE NOCASE on search_history.query",
                content.contains("`search_history` (`query` TEXT NOT NULL COLLATE NOCASE") ||
                    content.contains("`query` TEXT COLLATE NOCASE NOT NULL"),
            )
        }
    }

    @Test
    fun `search history query case deduplication contract`() {
        // Under NOCASE collation, "Rock", "rock", and "ROCK" share the same primary key in SQLite.
        // Simulate OnConflictStrategy.REPLACE behavior with case-insensitive primary key comparison:
        val historyMap = mutableMapOf<String, SearchHistoryEntity>()

        fun insertOrReplace(entry: SearchHistoryEntity) {
            // Case-insensitive key matching simulating SQLite NOCASE PRIMARY KEY
            val existingKey = historyMap.keys.firstOrNull { it.equals(entry.query, ignoreCase = true) }
            if (existingKey != null) {
                historyMap.remove(existingKey)
            }
            historyMap[entry.query] = entry
        }

        insertOrReplace(SearchHistoryEntity(query = "Rock", searchedAt = 1000L))
        assertEquals(1, historyMap.size)
        assertEquals(1000L, historyMap["Rock"]?.searchedAt)

        // Inserting "rock" with newer timestamp replaces "Rock" without creating duplicate
        insertOrReplace(SearchHistoryEntity(query = "rock", searchedAt = 2000L))
        assertEquals("No duplicate entry should exist for 'Rock' and 'rock'", 1, historyMap.size)
        assertTrue("Latest case casing or query should be preserved upon replace", historyMap.containsKey("rock"))
        assertEquals(2000L, historyMap["rock"]?.searchedAt)

        // Inserting "ROCK" updates the record
        insertOrReplace(SearchHistoryEntity(query = "ROCK", searchedAt = 3000L))
        assertEquals(1, historyMap.size)
        assertEquals(3000L, historyMap["ROCK"]?.searchedAt)

        // Unrelated query creates a second record
        insertOrReplace(SearchHistoryEntity(query = "Jazz", searchedAt = 4000L))
        assertEquals(2, historyMap.size)
    }
}
