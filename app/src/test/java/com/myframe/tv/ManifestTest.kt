package com.myframe.tv

import com.myframe.tv.data.ContentGuard
import com.myframe.tv.data.ManifestParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestTest {
    private fun item(id: String = "1", url: String = "https://example.org/a.jpg", licence: String = "CC0", kind: String = "landscape",
                     title: String = "Vale", w: Int = 1920, h: Int = 1049) =
        """{"id":"$id","title":"$title","artist":"A","year":"1867","source":"smithsonian","licence":"$licence","credit":"c","url":"$url","width":$w,"height":$h,"kind":"$kind"}"""

    private fun manifest(vararg items: String) = """{"version":1,"items":[${items.joinToString(",")}]}"""

    @Test fun readsAValidManifest() {
        val out = ManifestParser.parse(manifest(item("1"), item("2", kind = "abstract"), item("3", kind = "pattern")))
        assertEquals(listOf("1", "2", "3"), out.map { it.id })
    }

    @Test fun malformedEmptyOrWrongShapeGivesNothingAndNeverThrows() {
        for (bad in listOf("", "not json", "{", "[]", "{}", """{"items":5}""", """{"items":[1,2,"x"]}""", "null")) {
            assertTrue("'$bad'", ManifestParser.parse(bad).isEmpty())
        }
    }

    @Test fun unsafeOrIncompleteEntriesAreDropped() {
        val out = ManifestParser.parse(manifest(
            item("ok"),
            item("http", url = "http://example.org/a.jpg"),
            item("key", url = "https://api.example.org/a.jpg?api_key=SECRET"),
            item("wskey", url = "https://x.org/a.jpg?wskey=abc"),
            item("ccby", licence = "CC BY 4.0"),
            item("kind", kind = "portrait"),
            item("size", w = 0),
            item("notitle", title = ""),
        ))
        assertEquals(listOf("ok"), out.map { it.id })
    }

    @Test fun duplicateIdsFromTheSameSourceAreKeptOnce() {
        assertEquals(1, ManifestParser.parse(manifest(item("7"), item("7"))).size)
    }

    @Test fun publicDomainLicenceWordingsAreAccepted() {
        for (l in listOf("CC0", "cc0", "Public domain", "Public Domain Mark", "PD")) {
            assertEquals(l, 1, ManifestParser.parse(manifest(item(licence = l))).size)
        }
    }

    @Test fun contentGuardRefusesSensitiveOrOffBriefTitles() {
        for (t in listOf("Reclining Nude", "Bathers at Asnieres", "The Crucifixion", "Battle of Anghiari", "Portrait of a Man",
            "Self-Portrait", "Madonna and Child", "Saint Jerome", "Study for the Head", "A Sketch of Rome", "Massacre of the Innocents")) {
            assertFalse(t, ContentGuard.allowed(t, "Anyone"))
        }
        assertFalse(ContentGuard.allowed("Fine Landscape", "Portrait Painter"))
        for (t in listOf("Vale of Kashmir", "Wheat Field with Cypresses", "Composition VIII", "The Oxbow", "Stormy Sea")) {
            assertTrue(t, ContentGuard.allowed(t, "Robert S. Duncanson"))
        }
    }

    @Test fun jsonNullAndNonStringRequiredFieldsAreRejected() {
        val nulls = """{"id":null,"title":null,"artist":"A","year":"1","source":null,"licence":"CC0","credit":"c","url":"https://e.org/a.jpg","width":10,"height":10,"kind":"landscape"}"""
        assertTrue(ManifestParser.parse("""{"items":[$nulls]}""").isEmpty())
        val numbers = """{"id":5,"title":"T","artist":"A","year":"1","source":"s","licence":"CC0","credit":"c","url":"https://e.org/a.jpg","width":10,"height":10,"kind":"landscape"}"""
        assertTrue(ManifestParser.parse("""{"items":[$numbers]}""").isEmpty())
    }

    @Test fun malformedIsNullButValidEmptyIsEmpty() {
        for (bad in listOf("", "not json", "{", "[]", "{}", """{"items":5}""", "null")) {
            org.junit.Assert.assertNull("'$bad'", ManifestParser.parseOrNull(bad))
        }
        assertEquals(emptyList<Any>(), ManifestParser.parseOrNull("""{"version":1,"items":[]}"""))
    }

    @Test fun manifestFormatProblemIsClassifiedAsServerSideNotInternet() {
        assertEquals(com.myframe.tv.data.UpdateProblem.MUSEUMS_DOWN,
            com.myframe.tv.data.ArtUpdater.classify(com.myframe.tv.data.ArtUpdater.ManifestFormatException("x")))
        assertEquals(com.myframe.tv.data.UpdateProblem.NO_INTERNET,
            com.myframe.tv.data.ArtUpdater.classify(java.io.IOException("x")))
    }
}
