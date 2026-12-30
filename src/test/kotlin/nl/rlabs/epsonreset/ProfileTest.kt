package nl.rlabs.epsonreset

import nl.rlabs.epsonreset.db.PadGroup
import nl.rlabs.epsonreset.db.PrinterModel
import nl.rlabs.epsonreset.i18n.UiText
import nl.rlabs.epsonreset.i18n.resolveNow
import nl.rlabs.epsonreset.net.PrinterMib
import nl.rlabs.epsonreset.profile.PrinterProfile
import nl.rlabs.epsonreset.profile.PrinterProfiles
import nl.rlabs.epsonreset.profile.PrinterProfiles.Rule
import nl.rlabs.epsonreset.protocol.FakeTransport
import nl.rlabs.epsonreset.protocol.Status
import nl.rlabs.epsonreset.ui.OverviewReading
import java.io.File
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

private class Named(override val name: String) : PrinterProfile()

class ProfileRegistryTest {

    private val rules = listOf(
        Rule.line(Regex("^ET-")) { Named("line") },
        Rule.series("ET-2820") { Named("series") },
        Rule.model("ET-2825") { Named("model") },
        Rule.series("TS5300") { Named("ts5300") },
    )

    private fun nameFor(vararg names: String?) = PrinterProfiles.resolve(names.toList(), rules).name

    @Test
    fun `nothing is registered, so every printer is generic`() {
        assertSame(PrinterProfiles.generic, PrinterProfiles.resolve("ET-2825", "EPSON ET-2820 Series"))
        assertSame(PrinterProfiles.generic, PrinterProfiles.resolve(null, null))
    }

    @Test
    fun `the most specific rule wins whatever order they were registered in`() {
        assertEquals("model", nameFor("ET-2825"))
        assertEquals("series", nameFor("ET-2826"))
        assertEquals("line", nameFor("ET-4850"))
        assertEquals("Generic", nameFor("L3150"))
    }

    @Test
    fun `a series covers its numbered units and what the printer calls itself`() {
        assertEquals("series", nameFor("ET-2820"))
        assertEquals("series", nameFor(null, "EPSON ET-2820 Series"))
        assertEquals("ts5300", nameFor(null, "Canon TS5300 series"))
        // A different series one digit along is not swept in.
        assertEquals("line", nameFor("ET-2850"))
    }

    /** The database says the unit, the printer says the family: the unit's own rule still wins. */
    @Test
    fun `every known name is tried before a wider scope is considered`() {
        assertEquals("model", nameFor("ET-2825", "EPSON ET-2820 Series"))
        assertEquals("model", nameFor("EPSON ET-2820 Series", "ET-2825"))
    }

    @Test
    fun `one rule hands out one shared profile`() {
        assertSame(PrinterProfiles.resolve(listOf("ET-2825"), rules), PrinterProfiles.resolve(listOf("et-2825"), rules))
    }

    @Test
    fun `names are compared without maker, case or the word series`() {
        assertEquals("TS5300", PrinterProfiles.normalise("Canon TS5300 series"))
        assertEquals("ET-2820", PrinterProfiles.normalise(" epson et-2820 Series "))
        assertEquals("L3150", PrinterProfiles.normalise("L3150"))
    }
}

/** Each of the five areas, overridden on its own, changes what the app does — and nothing else. */
class ProfileOverrideTest {

    private val model = PrinterModel(
        name = "TEST-1",
        readKey = 0x1234,
        writeKey = "Testkey1",
        padGroups = listOf(PadGroup("Waste", "main", listOf(58, 59), listOf(0, 0))),
    )

    private fun overview(profile: PrinterProfile, status: Status.Report? = null, mib: PrinterMib.Reading? = null) =
        OverviewReading.create(
            targetId = "net:1",
            printerName = "TEST-1",
            linkKind = "Network",
            model = "TEST-1",
            refreshedAt = Instant.parse("2026-08-01T12:00:00Z"),
            connection = null,
            status = status,
            printerMib = mib,
            counters = null,
            specs = emptyList(),
            profile = profile,
        )

    private fun status(vararg fields: Status.Field) = Status.Report(fields.toList(), ByteArray(0))

    @Test
    fun `ink levels - a printer can judge low its own way`() {
        // One black tank at 30%: not low by the generic 20% rule.
        val report = status(Status.Field(Status.TYPE_INK, byteArrayOf(3, 0, 0, 30)))
        val cautious = object : PrinterProfile() {
            override val ink = object : InkLevels() {
                override fun isLow(level: Status.InkLevel) = level.percent <= 40
            }
        }

        assertTrue(overview(PrinterProfiles.generic, report).alerts.isEmpty())
        assertEquals("Black ink is low", overview(cautious, report).alerts.single().title.resolveNow())
    }

    @Test
    fun `ink pad levels - a printer can count its waste level the other way`() {
        val raw = PrinterMib.Reading(null, listOf(PrinterMib.Supply(1, "Absorber", 4, 8, 88, 100, null)))
        val countsRoomLeft = object : PrinterProfile() {
            override val pads = object : PadLevels() {
                override val wasteLevelMeans = PrinterMib.LevelMeaning.REMAINING
            }
        }

        val generic = PrinterProfiles.generic.pads.interpret(raw)!!.supplies.single()
        val overridden = countsRoomLeft.pads.interpret(raw)!!.supplies.single()

        assertEquals(88, generic.percent)
        assertTrue(PrinterProfiles.generic.warns(generic))
        assertEquals(12, overridden.percent)
        assertFalse(countsRoomLeft.warns(overridden))
        assertTrue(overview(countsRoomLeft, mib = countsRoomLeft.pads.interpret(raw)).alerts.isEmpty())
    }

    @Test
    fun `errors - a printer can name its own error codes`() {
        val report = status(Status.Field(Status.TYPE_ERROR, byteArrayOf(0x10)))
        val canon = object : PrinterProfile() {
            override val errors = object : ErrorHandling() {
                override fun describe(code: Int) = UiText.raw("support code 5B00")
            }
        }

        val detail = overview(canon, report).alerts.first().detail.resolveNow()

        assertTrue("support code 5B00" in detail, detail)
        assertFalse("5B00" in overview(PrinterProfiles.generic, report).alerts.first().detail.resolveNow())
    }

    @Test
    fun `maintenance - a printer can offer fewer jobs and send them differently`() {
        val noDeepClean = object : PrinterProfile() {
            override val maintenance = object : MaintenanceJobs() {
                override val operations = super.operations.take(1)
                override fun remoteSequence(
                    operation: nl.rlabs.epsonreset.protocol.Maintenance.Operation,
                    parameters: List<Int>,
                ) = byteArrayOf(1, 2, 3)
            }
        }
        val first = PrinterProfiles.generic.maintenance.operations.first()

        assertEquals(listOf(first), noDeepClean.maintenance.operations)
        assertEquals(listOf<Byte>(1, 2, 3), noDeepClean.maintenance.remoteSequence(first).toList())
        assertTrue(PrinterProfiles.generic.maintenance.remoteSequence(first).size > 3)
    }

    @Test
    fun `pad reset - a printer can acknowledge writes its own way`() {
        // The fake answers ":42:OK;". A printer that confirms with something else has not confirmed.
        val strict = object : PrinterProfile() {
            override val reset = object : PadReset() {
                override val options = nl.rlabs.epsonreset.protocol.Executor.Options(1, 0, 0)
                override fun isWriteAccepted(ack: ByteArray) = false
            }
        }
        val quick = nl.rlabs.epsonreset.protocol.Executor.Options(interPacketDelayMs = 0, retryDelayMs = 0)

        val generic = PrinterProfiles.generic.reset
        val accepted = generic.execute(FakeTransport(), generic.sequence(model), options = quick)
        val refused = strict.reset.execute(FakeTransport(), strict.reset.sequence(model))

        assertTrue(accepted.success)
        assertEquals(2, accepted.writesAcknowledged)
        assertFalse(refused.success)
        assertEquals(0, refused.writesAcknowledged)
    }
}

/**
 * The seam only works while the app goes through it. Screens and view-model code that call the
 * protocol objects directly would silently ignore a printer's profile, so they are not allowed to.
 */
class ProfileSeamTest {

    private val forbidden = listOf(
        Regex("""SequenceGenerator\.generate"""),
        Regex("""Executor\.execute\("""),
        Regex("""Maintenance\.(run|runInRemoteMode|blockedReason|packetFor|remoteSequenceFor)\("""),
        Regex("""StatusText\.(error|busy|inkColour)\("""),
        Regex("""Status\.(parse|describeError)\("""),
        Regex("""CounterReader\.(readAll|readStatus|decode)\("""),
        Regex("""FactoryReply\.explain\("""),
        Regex("""\.inkLevels\b"""),
        Regex("""\.isWarn\b"""),
    )

    @Test
    fun `nothing under ui reaches past the profile`() {
        val ui = File("src/main/kotlin/nl/rlabs/epsonreset/ui")
        assertTrue(ui.isDirectory, "run from the project root: ${ui.absolutePath}")

        val offences = ui.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                val code = line.substringBefore("//")
                if (code.trimStart().startsWith("*") ||
                    code.trimStart().startsWith("import ")
                ) {
                    return@mapIndexedNotNull null
                }
                forbidden.firstOrNull { it.containsMatchIn(code) }?.let { "${file.name}:${i + 1}  ${line.trim()}" }
            }
        }.toList()

        assertTrue(offences.isEmpty(), "ask the printer's profile instead:\n" + offences.joinToString("\n"))
    }
}
