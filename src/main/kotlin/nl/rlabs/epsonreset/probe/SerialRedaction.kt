package nl.rlabs.epsonreset.probe

import nl.rlabs.epsonreset.device.Serials

/**
 * Strikes a printer's serial number out of text bound for a public issue.
 *
 * Replacing the string is not enough, because the log carries packet dumps. There the serial is
 * hex pairs with an ASCII column beside them, usually broken over two rows, and a sweep reads it
 * out of the EEPROM one character per reply. All of those give it back to anyone who looks.
 */
object SerialRedaction {

    const val PLACEHOLDER = "[serial]"

    /** Shorter than this and replacing it would chew through ordinary hex. */
    private const val MIN_SERIAL = 6

    /** A row as [nl.rlabs.epsonreset.protocol.Executor.hexDump] writes it, indented or not. */
    private val DUMP_ROW = Regex("""^(\s*)((?:[0-9a-f]{2} ){1,16})( *) \| (.*)$""")

    /** An EEPROM read reply: four digits of address, two of value. */
    private val EEPROM_REPLY = Regex("""EE:([0-9A-F]{4})([0-9A-F]{2})""", RegexOption.IGNORE_CASE)

    private class Row(val line: Int, val indent: String, val padding: String, val ascii: String, val size: Int)

    /** One dumped packet, whole, so that a match can run over the end of a row. */
    private class Dump(val rows: List<Row>, bytes: List<Int>) {
        val text = String(CharArray(bytes.size) { bytes[it].toChar() })
        val struck = BooleanArray(bytes.size)
    }

    private class EepromByte(val dump: Dump, val at: IntRange, val value: Char)

    /** [text] without any of [serials], in any spelling either link would give them. */
    fun strike(text: String, serials: Collection<String?>): String {
        val spellings = spellingsOf(serials)
        if (spellings.isEmpty()) return text

        val lines = text.split('\n').toMutableList()
        val dumps = dumpsIn(lines)
        for (spelling in spellings) {
            dumps.forEach { strikeRuns(it, spelling) }
        }
        strikeEeprom(dumps, spellings)
        dumps.filter { dump -> dump.struck.any { it } }.forEach { render(it, lines) }

        return spellings.fold(lines.joinToString("\n")) { out, spelling ->
            out.replace(spelling, PLACEHOLDER, ignoreCase = true)
        }
    }

    /** The addresses in [values] that spell any of [serials], for output that lists bytes by address. */
    fun addresses(values: Map<Int, Int>, serials: Collection<String?>): Set<Int> =
        spellingsOf(serials).flatMapTo(mutableSetOf()) { spelling ->
            values.keys
                .filter { start ->
                    spelling.indices.all { i ->
                        values[start + i]?.toChar()?.equals(spelling[i], ignoreCase = true) == true
                    }
                }
                .flatMap { start -> spelling.indices.map { start + it } }
        }

    /** Longest first, so a spelling that contains another is struck whole. */
    private fun spellingsOf(serials: Collection<String?>): List<String> = serials.flatMap(Serials::readings)
        .filter { it.length >= MIN_SERIAL }
        .distinctBy { it.lowercase() }
        .sortedByDescending { it.length }

    private fun dumpsIn(lines: List<String>): List<Dump> {
        val dumps = mutableListOf<Dump>()
        var rows = mutableListOf<Row>()
        var bytes = mutableListOf<Int>()

        fun close() {
            if (rows.isNotEmpty()) dumps += Dump(rows, bytes)
            rows = mutableListOf()
            bytes = mutableListOf()
        }

        lines.forEachIndexed { index, line ->
            val match = DUMP_ROW.matchEntire(line.removeSuffix("\r"))
            if (match == null) {
                close()
                return@forEachIndexed
            }
            val (indent, hex, padding, ascii) = match.destructured
            val row = hex.trim().split(' ').map { it.toInt(16) }
            rows += Row(index, indent, padding, ascii, row.size)
            bytes += row
        }
        close()
        return dumps
    }

    private fun strikeRuns(dump: Dump, serial: String) {
        var at = dump.text.indexOf(serial, ignoreCase = true)
        while (at >= 0) {
            dump.struck.fill(true, at, at + serial.length)
            at = dump.text.indexOf(serial, at + 1, ignoreCase = true)
        }
    }

    /** Finds the serial spelled over consecutive addresses, whatever order they were read in. */
    private fun strikeEeprom(dumps: List<Dump>, spellings: List<String>) {
        val byAddress = dumps.flatMap { dump ->
            EEPROM_REPLY.findAll(dump.text).map { reply ->
                val value = reply.groups[2]!!
                reply.groupValues[1].toInt(16) to EepromByte(dump, value.range, value.value.toInt(16).toChar())
            }
        }.groupBy({ it.first }, { it.second })

        for (spelling in spellings) {
            for (start in byAddress.keys) {
                val found = spelling.mapIndexed { i, char ->
                    byAddress[start + i].orEmpty().filter { it.value.equals(char, ignoreCase = true) }
                }
                if (found.any { it.isEmpty() }) continue
                found.flatten().forEach { it.dump.struck.fill(true, it.at.first, it.at.last + 1) }
            }
        }
    }

    private fun render(dump: Dump, lines: MutableList<String>) {
        var offset = 0
        for (row in dump.rows) {
            val struck = dump.struck.copyOfRange(offset, offset + row.size)
            val hex = struck.indices.joinToString("") { i ->
                if (struck[i]) "** " else "%02x ".format(dump.text[offset + i].code)
            }
            // The column can be a character or two short: a log's trailing spaces get trimmed.
            val ascii = row.ascii.mapIndexed { i, char -> if (struck.getOrElse(i) { false }) '*' else char }
            lines[row.line] = row.indent + hex + row.padding + " | " + ascii.joinToString("")
            offset += row.size
        }
    }
}
