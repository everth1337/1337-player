package com.music.spotui.ui.components

import com.music.spotui.data.local.ArtistGenres
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackSectionsTest {
    @Test fun anArtistFoundByNameOrAliasGetsItsRecognizedGenres() {
        val source = JSONArray("""
            [
              {"id":"1","name":"Fixture Artist","tags":[
                  {"name":"j-pop","count":7},{"name":"vocaloid","count":2},
                  {"name":"pop","count":3},{"name":"j-rock","count":0},{"name":"made-up-tag","count":20}
              ]},
              {"id":"2","name":"Equal Name","tags":[{"name":"rock","count":9}]},
              {"id":"3","name":"Equal Name","tags":[{"name":"j-pop","count":3}]},
              {"id":"4","name":"Missing Name Collective","tags":[{"name":"pop","count":3}]},
              {"id":"5","name":"\u7c73\u6d25\u7384\u5e2b","aliases":[{"name":"Kenshi Yonezu"}],"tags":[{"name":"j-pop","count":4}]},
              {"id":"6","name":"Guns N\u2019 Roses","tags":[{"name":"hard rock","count":5}]}
            ]
        """.trimIndent())
        val genres = ArtistGenres.classify(
            listOf("FIXTURE ARTIST", "Equal Name", "Missing Name", "Kenshi Yonezu", "Guns N' Roses"), source)
        assertEquals(listOf("J-pop", "Pop"), genres["fixture artist"])
        // Two artists of the same name: the best known one (most tag votes), not "no genre".
        assertEquals(listOf("Rock"), genres["equal name"])
        // Not found: null, so it is not kept and the next lookup tries it again.
        assertEquals(null, genres["missing name"])
        assertTrue(genres.containsKey("missing name"))
        assertEquals(listOf("J-pop"), genres["kenshi yonezu"])
        assertEquals(listOf("Rock"), genres["guns n' roses"])
    }

    @Test fun aChosenSectionSurvivesSavingAndRestoring() {
        val section = TrackSection(SectionKind.GENRE, "R&B / Soul")
        val scope = androidx.compose.runtime.saveable.SaverScope { true }
        val saved = with(TrackSectionSaver) { scope.save(section) }!!
        assertEquals(section, TrackSectionSaver.restore(saved))
        assertEquals(null, with(TrackSectionSaver) { scope.save(null) })
    }

    @Test fun genreAndArtistSectionsIncludeOnlyTheirMembers() {
        val tags = mapOf("fixture artist" to listOf("J-pop", "Pop"))
        assertTrue(TrackSection(SectionKind.GENRE, "J-pop").matches("Fixture Artist, Guest", "Album", tags))
        assertFalse(TrackSection(SectionKind.GENRE, "Rock").matches("Fixture Artist", "Album", tags))
        assertTrue(TrackSection(SectionKind.GENRE, "").matches("Unclassified", "Album", tags))
        assertTrue(TrackSection(SectionKind.ARTIST, "Guest").matches("Fixture Artist, Guest", "Album", tags))
        assertTrue(TrackSection(SectionKind.ALBUM, "Album").matches("Fixture Artist", "Album", tags))
    }
}
