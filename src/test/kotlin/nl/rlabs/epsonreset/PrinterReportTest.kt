package nl.rlabs.epsonreset

import nl.rlabs.epsonreset.db.CounterSpecs
import nl.rlabs.epsonreset.db.PrinterDatabase
import nl.rlabs.epsonreset.device.DeviceMatcher
import nl.rlabs.epsonreset.probe.DeviceInspector
import nl.rlabs.epsonreset.probe.PrinterReport
import nl.rlabs.epsonreset.probe.SerialRedaction
import nl.rlabs.epsonreset.probe.SweepAnalysis
import nl.rlabs.epsonreset.protocol.Executor
import nl.rlabs.epsonreset.usb.UsbHolders
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a report about an unsupported or silent printer carries, and what finds its neighbours. */
class PrinterReportTest {

    private val db by lazy {
        val text = assertNotNull(
            PrinterDatabase::class.java.getResourceAsStream(CounterSpecs.PRINTER_DATA)
                ?.bufferedReader()?.use { it.readText() },
        )
        PrinterDatabase.parse(text)
    }

    private val base = PrinterReport.Context(
        appVersion = "1.0.4",
        platform = "Linux 6.17 (amd64), Java 21",
        usb = "libusb loaded",
    )

    /** Issue #20, as it should have arrived. */
    @Test
    fun `a printer the database lacks is reported with its descriptor and its nearest names`() {
        val neighbours = DeviceMatcher.nearest("EPSON L3350 Series", db)
        assertTrue(neighbours.isNotEmpty())
        assertTrue(neighbours.all { it.name.startsWith("L3") }, neighbours.joinToString { it.name })

        val context = base.copy(
            descriptor = "EPSON L3350 Series",
            link = "USB (bus 1.4)",
            matchConfidence = "NONE",
            nearestModels = neighbours.map { it.name },
        )

        assertContains(PrinterReport.headline(context), "matches nothing in the database")
        assertContains(PrinterReport.report(context), "Nearest names in the database: ${neighbours.first().name}")
    }

    @Test
    fun `a printer the database has needs no neighbours`() {
        assertTrue(DeviceMatcher.nearest("EPSON L3250 Series", db).isEmpty())
        assertTrue(DeviceMatcher.nearest(null, db).isEmpty())
        assertTrue(DeviceMatcher.nearest("Generic Printer", db).isEmpty())
    }

    @Test
    fun `the neighbours' read keys are tried before the popular ones`() {
        val neighbours = DeviceMatcher.nearest("EPSON L3350 Series", db)
        val keys = DeviceInspector.candidateKeys(db, neighbours.map { it.readKey })

        assertEquals(neighbours.first().readKey, keys.first())
        assertEquals(
            DeviceInspector.candidateKeys(db).toSet(),
            keys.toSet(),
            "preferring a key must not add or lose one",
        )
        assertEquals(keys.size, keys.distinct().size)
    }

    /** Issue #9, as it should have arrived. */
    @Test
    fun `total silence on a matched model is the headline`() {
        val context = base.copy(
            descriptor = "EPSON L3210 Series",
            selectedModel = "L3210",
            matchConfidence = "EXACT",
            opened = true,
            answered = false,
            reads = (48..51).map { PrinterReport.Read(it, null) },
        )

        assertContains(PrinterReport.headline(context), "every one of 4 counter reads went unanswered")
        assertContains(PrinterReport.report(context), "0030=--")
    }

    @Test
    fun `a simulated read is never passed off as the printer's`() {
        val context = base.copy(descriptor = "x", reads = listOf(PrinterReport.Read(48, 0x19)), simulated = true)

        val report = PrinterReport.report(context)
        assertContains(report, "simulation")
        assertFalse(report.contains("0030=19"))
    }

    @Test
    fun `the serial is struck out of the report and of the log inside it`() {
        val context = base.copy(
            descriptor = "EPSON ET-2820 Series",
            deviceId = mapOf("MDL" to "ET-2820 Series", "SERN" to "X8HZ123456"),
            serials = listOf("X8HZ123456"),
            log = "12:00:01  [TRACE] @BDC ST2 ... X8HZ123456 ...",
        )

        val report = PrinterReport.report(context)
        assertFalse(report.contains("X8HZ123456"))
        assertContains(report, "[serial]")
        assertContains(report, "ET-2820 Series")
    }

    @Test
    fun `the serial is struck out of a packet dump, across the row break`() {
        val packet = "@BDC ST2\r\n....X8HZ123456 tail".toByteArray(Charsets.ISO_8859_1)
        val log = "12:00:01  [TRACE] [IN]  status\n${Executor.hexDump(packet)}\n12:00:02  [INFO] done"

        val report = PrinterReport.report(base.copy(serials = listOf("X8HZ123456"), log = log))
        val rows = report.lines().filter { " | " in it }

        assertEquals(2, rows.size)
        assertEquals(10, rows.sumOf { row -> row.substringBefore(" | ").split(' ').count { it == "**" } })
        assertEquals("@BDC ST2......********** tail".length, rows.sumOf { it.substringAfter(" | ").length })
        assertFalse(report.contains("58 38"))
        assertFalse(rows.any { "X8" in it || "456" in it })
        assertContains(report, "40 42 44 43 20 53 54 32")
        assertContains(report, "[INFO] done")
    }

    @Test
    fun `the serial is struck out of the EEPROM replies that spell it`() {
        val serial = "X8HZ123456"
        val log = serial.withIndex().joinToString("\n") { (i, char) ->
            val reply = "@BDC PS\r\nEE:%04X%02X;".format(0x644 + i, char.code)
            "12:00:01  [TRACE] [IN]  reply\n" + Executor.hexDump(reply.toByteArray(Charsets.ISO_8859_1))
        }
        val other = "12:00:02  [TRACE] [IN]  reply\n" + Executor.hexDump("EE:003058;".toByteArray())

        val out = SerialRedaction.strike("$log\n$other", listOf(serial))

        assertEquals(20, out.split(Regex("""[ \n]""")).count { it == "**" })
        // The same value at an address outside the serial is a reading, and stays.
        assertContains(out, "EE:003058;")
    }

    @Test
    fun `a serial the descriptor half-encodes is struck in both spellings`() {
        val out = SerialRedaction.strike(
            "usb 515745523031323345\nstatus qwer012345",
            listOf("515745523031323345"),
        )
        assertEquals("usb [serial]\nstatus [serial]", out)
    }

    @Test
    fun `text without a known serial is left exactly as it was`() {
        val log = "[IN]  reply\n${Executor.hexDump("EE:003058; ".toByteArray())}\n"
        assertEquals(log, SerialRedaction.strike(log, listOf("X8HZ123456")))
        assertEquals(log, SerialRedaction.strike(log, listOf(null, "", "EE:00")))
    }

    @Test
    fun `the issue link sheds the log before it sheds the report`() {
        val context = base.copy(descriptor = "EPSON L3350 Series", log = "trace ".repeat(4000))

        val submission = PrinterReport.submission(context)
        assertTrue(submission.prefilled)
        assertTrue(submission.url.length <= 6000)
        assertContains(submission.url, "template=printer-report.yml")
        assertFalse(submission.url.contains("trace+trace"))
    }

    // ---------------------------------------------------------------- differential sweep

    private fun sweep(values: Map<Int, Int>) = DeviceInspector.Sweep(0x364A, values.keys.sorted(), values)

    @Test
    fun `bytes that rose between two sweeps outrank every inference`() {
        val before = sweep(mapOf(0x10 to 0x40, 0x11 to 0x01, 0x30 to 0x19, 0x31 to 0x0F, 0x32 to 0x5E))
        val after = sweep(mapOf(0x10 to 0x40, 0x11 to 0x01, 0x30 to 0x2A, 0x31 to 0x0F, 0x32 to 0x5E))

        val found = SweepAnalysis.candidates(after, baseline = before)
        val first = found.first()

        assertEquals(SweepAnalysis.Confidence.CHANGED, first.confidence)
        assertEquals(listOf(0x30, 0x31), first.addresses)
        assertEquals(0x0F2AL, first.value)
        assertContains(first.why, "rose from ${0x0F19} to ${0x0F2A}")

        // The pair that did not move is still offered, on the old, weaker grounds.
        assertTrue(
            found.any {
                it.addresses == listOf(0x10, 0x11) && it.confidence != SweepAnalysis.Confidence.CHANGED
            },
        )
    }

    @Test
    fun `a byte that fell is reported as changed but not as a counter`() {
        val before = sweep(mapOf(0x40 to 0x09, 0x41 to 0x00))
        val after = sweep(mapOf(0x40 to 0x03, 0x41 to 0x00))

        assertContains(SweepAnalysis.candidates(after, baseline = before).first().why, "it fell")
    }

    @Test
    fun `without a baseline nothing is claimed to have changed`() {
        val only = sweep(mapOf(0x30 to 0x19, 0x31 to 0x0F))
        assertTrue(SweepAnalysis.candidates(only).none { it.confidence == SweepAnalysis.Confidence.CHANGED })
    }

    // ---------------------------------------------------------------- held interfaces

    @Test
    fun `ipp-usb is named when it is running on linux, and only there`() {
        val commands = { sequenceOf("/usr/sbin/cupsd", "/usr/sbin/ipp-usb") }

        assertEquals(listOf("ipp-usb"), UsbHolders.running("Linux", commands))
        assertTrue(UsbHolders.running("Mac OS X", commands).isEmpty())
        assertTrue(UsbHolders.running("Linux") { sequenceOf("/usr/sbin/cupsd") }.isEmpty())

        assertContains(assertNotNull(UsbHolders.advice(listOf("ipp-usb"))), "systemctl stop ipp-usb")
        assertNull(UsbHolders.advice(emptyList()))
    }
}
