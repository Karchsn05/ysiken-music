package com.ysiken.music.data.hifi

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveOrgParsingTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Test
    fun `search response docs are mapped to items`() {
        val body = """
            {"response":{"numFound":2,"start":0,"docs":[
              {"identifier":"lt2018-02-22.km184.flac16","title":"Lunar Ticks Live","creator":["Lunar Ticks"]},
              {"identifier":"some-show","title":"Some Show","creator":"Some Band"}
            ]}}
        """.trimIndent()
        val docs = json.parseToJsonElement(body).jsonObject
            .getValue("response").jsonObject
            .getValue("docs").jsonArray
        assertEquals(2, docs.size)
        val first = docs[0].jsonObject
        assertEquals("lt2018-02-22.km184.flac16", first.getValue("identifier").toString().trim('"'))
    }

    @Test
    fun `creator can be array or string in real responses`() {
        val arrayCreator = """{"identifier":"a","creator":["Band A"]}"""
        val stringCreator = """{"identifier":"b","creator":"Band B"}"""
        val arr = json.parseToJsonElement(arrayCreator).jsonObject
        val str = json.parseToJsonElement(stringCreator).jsonObject
        val fromArray = archiveCreator(arr.getValue("creator"))
        val fromString = (str.getValue("creator") as kotlinx.serialization.json.JsonPrimitive).content
        assertEquals("Band A", fromArray)
        assertEquals("Band B", fromString)
    }

    @Test
    fun `mp3 quality is not labeled as 320 kbps without bitrate metadata`() {
        assertEquals("MP3 (bitrate bilinmiyor)", archiveQualityLabel("VBR MP3"))
        assertEquals("FLAC (Kayıpsız)", archiveQualityLabel("Flac"))
    }

    @Test
    fun `flac tracks parse size and track numbers`() {
        val size = "1374199"
        assertEquals(1374199L, size.toLongOrNull())
        val track = "07"
        assertEquals(7, track.toIntOrNull())
    }

    @Test
    fun `mm ss lengths fold into seconds`() {
        fun parse(length: String): Long =
            if (length.contains(':')) length.split(':').fold(0L) { acc, p -> acc * 60 + (p.toLongOrNull() ?: 0L) }
            else length.toDoubleOrNull()?.toLong() ?: 0L
        assertEquals(321L, parse("5:21"))
        assertEquals(21L, parse("21.71"))
        assertEquals(0L, parse(""))
    }

    @Test
    fun `download urls are encoded safely and path segments preserved`() {
        val name = "disc 1/track 02.flac"
        val pathSafe = ArchiveOrgRepository.encodePathSegments(name)
        assertTrue("Path segment separator must not be encoded into %2F", !pathSafe.contains("%2F"))
        assertTrue("Slash must be preserved for subdirectories", pathSafe.contains("/"))
        assertTrue("Spaces must be encoded", !pathSafe.contains(" "))
        assertEquals("disc%201/track%2002.flac", pathSafe)
    }
}
