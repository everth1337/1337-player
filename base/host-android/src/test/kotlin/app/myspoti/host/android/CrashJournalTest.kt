package app.myspoti.host.android

import app.myspoti.host.android.CrashJournal.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CrashJournalTest {
    private val dir = Files.createTempDirectory("crashes").toFile()

    @Test fun theLastFiveStay() {
        (1L..7L).forEach { CrashJournal.add(dir, it * 1000, Kind.CRASH, "crash $it") }
        File(dir, "notes.txt").writeText("not an entry")
        assertEquals(listOf(7000L, 6000L, 5000L, 4000L, 3000L), CrashJournal.list(dir).map { it.at })
        CrashJournal.clear(dir)
        assertTrue(CrashJournal.list(dir).isEmpty())
        assertTrue(File(dir, "notes.txt").exists())
    }

    @Test fun theMemoryIsAddedToTheCrashItBelongsTo() {
        CrashJournal.add(dir, 100_000, Kind.CRASH, "stack")
        CrashJournal.add(dir, 101_000, Kind.FREEZE, "trace")
        assertTrue(CrashJournal.complete(dir, 100_900, Kind.CRASH, "memory 300 MB"))
        assertFalse(CrashJournal.complete(dir, 500_000, Kind.CRASH, "memory"))
        assertEquals("stack\nmemory 300 MB\n", CrashJournal.list(dir).first { it.kind == Kind.CRASH }.text)
    }

    @Test fun theNewestIsShownInFullAndMasked() {
        CrashJournal.add(dir, 1000, Kind.NATIVE, "o1\no2\no3")
        CrashJournal.add(dir, 2000, Kind.CRASH, "n1 secret\n\nn2\nn3")
        val lines = CrashJournal.render(CrashJournal.list(dir), 3, 1) { it.replace("secret", "***") }.lines()
        assertTrue(lines[0].endsWith(" crash")); assertEquals(listOf("  n1 ***", "  n2", "  n3"), lines.subList(1, 4))
        assertTrue(lines[4].endsWith(" native")); assertEquals("  o1", lines[5]); assertEquals("", lines[6])
    }

    @Test fun onlyWhatWentWrongIsNoted() {
        // ApplicationExitInfo: 3 low memory, 4 crash, 5 native crash, 6 not responding, 10 closed by the user.
        assertEquals(Kind.CRASH, LastExit.journalKind(4, 400))
        assertEquals(Kind.NATIVE, LastExit.journalKind(5, 400))
        assertEquals(Kind.FREEZE, LastExit.journalKind(6, 100))
        assertEquals(Kind.MEMORY, LastExit.journalKind(3, 125))
        assertEquals(null, LastExit.journalKind(3, 400))
        assertEquals(null, LastExit.journalKind(10, 100))
    }
}
