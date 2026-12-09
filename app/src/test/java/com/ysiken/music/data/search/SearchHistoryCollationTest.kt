package com.ysiken.music.data.search

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.ysiken.music.core.database.SearchHistoryDao
import com.ysiken.music.core.database.SearchHistoryEntity
import com.ysiken.music.testutil.ProjectPaths
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

import java.io.File

@RunWith(RobolectricTestRunner::class)
class SearchHistoryCollationTest {

    private lateinit var database: SearchHistoryTestDb
    private lateinit var dao: SearchHistoryDao

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            SearchHistoryTestDb::class.java,
        ).allowMainThreadQueries().build()
        dao = database.dao()
    }

    @After
    fun tearDown() {
        database.close()
    }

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

        // Room KSP generates the search_history table schema with COLLATE NOCASE.
        // The schema artifact is the source of truth here: unlike the generated
        // KSP file below, it must exist, so this test can never pass silently
        // when neither file is available.
        val schemaFile = ProjectPaths.appFile(
            "schemas/com.ysiken.music.core.database.MusicDatabase/16.json",
        )
        assertTrue(
            "Room schema artifact for MusicDatabase v16 must exist at $schemaFile",
            schemaFile.isFile,
        )
        val schemaContent = schemaFile.readText()
        val searchHistoryStart = schemaContent.indexOf("\"tableName\": \"search_history\"")
        assertTrue(
            "Room schema artifact must contain the search_history table definition",
            searchHistoryStart >= 0,
        )
        val searchHistorySection = schemaContent.substring(
            searchHistoryStart,
            minOf(schemaContent.length, searchHistoryStart + 1000),
        )
        assertTrue(
            "Room schema artifact must declare COLLATE NOCASE on search_history.query",
            searchHistorySection.contains("`query` TEXT NOT NULL COLLATE NOCASE") ||
                searchHistorySection.contains("\"collate\": \"NOCASE\""),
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
    fun `real DAO deduplicates search history case-insensitively via NOCASE primary key`() = runBlocking {
        dao.insert(SearchHistoryEntity(query = "Rock", searchedAt = 1000L))
        assertEquals(
            listOf(SearchHistoryEntity(query = "Rock", searchedAt = 1000L)),
            dao.history().first(),
        )

        // NOCASE primary key: "rock" is the same key as "Rock", so REPLACE
        // updates the single row instead of creating a duplicate.
        dao.insert(SearchHistoryEntity(query = "rock", searchedAt = 2000L))
        assertEquals(
            listOf(SearchHistoryEntity(query = "rock", searchedAt = 2000L)),
            dao.history().first(),
        )

        dao.insert(SearchHistoryEntity(query = "ROCK", searchedAt = 3000L))
        assertEquals(
            listOf(SearchHistoryEntity(query = "ROCK", searchedAt = 3000L)),
            dao.history().first(),
        )

        // An unrelated query creates a second row; history() is newest first.
        dao.insert(SearchHistoryEntity(query = "Jazz", searchedAt = 4000L))
        assertEquals(
            listOf(
                SearchHistoryEntity(query = "Jazz", searchedAt = 4000L),
                SearchHistoryEntity(query = "ROCK", searchedAt = 3000L),
            ),
            dao.history().first(),
        )
    }
}

@Database(
    entities = [SearchHistoryEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class SearchHistoryTestDb : RoomDatabase() {
    abstract fun dao(): SearchHistoryDao
}
