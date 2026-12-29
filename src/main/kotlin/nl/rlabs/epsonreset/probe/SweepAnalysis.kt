package nl.rlabs.epsonreset.probe

import nl.rlabs.epsonreset.db.CounterSpec
import nl.rlabs.epsonreset.db.PrinterModel
import nl.rlabs.epsonreset.device.DetectedPrinter
import nl.rlabs.epsonreset.i18n.Strings
import nl.rlabs.epsonreset.resources.Res
import nl.rlabs.epsonreset.resources.sweep_waste_counter
import nl.rlabs.epsonreset.resources.sweep_why_limit_byte
import nl.rlabs.epsonreset.resources.sweep_why_plausible

/** Turns a raw address sweep into something a person can act on. */
object SweepAnalysis {

    /**
     * Best first. [CHANGED] outranks the rest because it is the only one that is an observation
     * rather than an inference: the bytes moved while the printer used ink.
     */
    enum class Confidence { CHANGED, FAMILY, LIKELY, WEAK }

    data class Candidate(
        val addresses: List<Int>,
        val value: Long?,
        val confidence: Confidence,
        val why: String,
        val description: String = Strings.get(Res.string.sweep_waste_counter),
    ) {
        val label: String get() = addresses.joinToString(", ") { "0x%02X".format(it) }
    }

    /** Epson's limit byte: reads back as 0x5E and is written back as 0x5E on reset. */
    const val LIMIT_BYTE = 0x5E

    /** Ranked candidates for [sweep], best first. */
    fun candidates(
        sweep: DeviceInspector.Sweep,
        siblings: List<PrinterModel> = emptyList(),
        specsFor: (PrinterModel) -> List<CounterSpec> = { emptyList() },
        /**
         * An earlier sweep of the same printer, taken before it printed or cleaned. Waste counters
         * are the bytes that rise with ink use, so whatever moved between the two is the answer the
         * other rankings can only guess at.
         */
        baseline: DeviceInspector.Sweep? = null,
    ): List<Candidate> {
        val values = sweep.values
        if (values.isEmpty()) return emptyList()

        val out = mutableListOf<Candidate>()
        val claimed = mutableSetOf<Int>()

        // 0. What moved since the baseline.
        if (baseline != null) {
            val before = baseline.values
            val moved = values.keys.sorted().filter { it in before && before[it] != values[it] }

            for (address in moved) {
                if (address in claimed) continue
                // A count's low byte moves long before its high byte does, so the neighbour above
                // belongs to it whether or not it changed — unless it is a limit byte.
                val next = address + 1
                val paired = next in values && next in before && next !in claimed && values[next] != LIMIT_BYTE
                val addresses = if (paired) listOf(address, next) else listOf(address)

                fun le(from: Map<Int, Int>) = addresses.withIndex().sumOf { (i, a) ->
                    from.getValue(a).toLong() shl
                        (8 * i)
                }
                val was = le(before)
                val now = le(values)

                claimed += addresses
                out += Candidate(
                    addresses = addresses,
                    value = now,
                    confidence = Confidence.CHANGED,
                    why = if (now > was) {
                        "rose from $was to $now between the two sweeps"
                    } else {
                        "changed from $was to $now between the two sweeps — it fell, so probably not a waste counter"
                    },
                )
            }
        }

        // 1. Family layouts, for the siblings whose addresses this printer actually answered.
        for (model in siblings) {
            for (spec in specsFor(model)) {
                if (spec.addresses.isEmpty()) continue
                if (!spec.addresses.all { it in values }) continue
                if (spec.addresses.any { it in claimed }) continue

                claimed += spec.addresses
                out += Candidate(
                    addresses = spec.addresses,
                    value = spec.decode(spec.addresses.associateWith { values[it] }),
                    confidence = Confidence.FAMILY,
                    why = "${model.name} shares this printer's read key and uses these addresses",
                    description = spec.description,
                )
            }
        }

        // 2 & 3. Adjacent pairs in the unclaimed remainder.
        val addresses = values.keys.sorted()
        for (address in addresses) {
            val next = address + 1
            if (address in claimed || next in claimed) continue
            if (next !in values) continue

            val lo = values.getValue(address)
            val hi = values.getValue(next)
            val value = (lo.toLong() and 0xFF) or ((hi.toLong() and 0xFF) shl 8)

            // A limit-byte pair is a boundary marker, not a counter.
            if (lo == LIMIT_BYTE && hi == LIMIT_BYTE) continue
            // Blank and saturated regions are unprogrammed EEPROM, not data.
            if (lo == 0x00 && hi == 0x00) continue
            if (lo == 0xFF || hi == 0xFF) continue
            // A counter's high byte is small — a real pad count doesn't reach five figures here.
            if (hi > 0x7F) continue
            if (value == 0L) continue

            val nearLimit = values[next + 1] == LIMIT_BYTE || values[address - 1] == LIMIT_BYTE
            claimed += address
            claimed += next
            out += Candidate(
                addresses = listOf(address, next),
                value = value,
                confidence = if (nearLimit) Confidence.LIKELY else Confidence.WEAK,
                why = if (nearLimit) {
                    Strings.get(Res.string.sweep_why_limit_byte)
                } else {
                    Strings.get(Res.string.sweep_why_plausible)
                },
            )
        }

        return out.sortedWith(compareBy({ it.confidence.ordinal }, { it.addresses.first() }))
    }

    /**
     * A `counters-overlay.json` the user can drop next to the database cache to make the app treat
     * these addresses as this model's counters.
     */
    fun overlayJson(modelName: String, candidates: List<Candidate>): String {
        val counters = candidates.joinToString(",\n") { c ->
            val addr = c.addresses.joinToString(", ")
            """        { "addr": [$addr], "desc": "${c.description}" }"""
        }
        return """
            {
              "groups": [
                {
                  "models": ["$modelName"],
                  "counters": [
            $counters
                  ]
                }
              ]
            }
        """.trimIndent()
    }

    /**
     * A report to attach to an issue, without the printer's serial: [serials] and the device's own
     * are struck from the text, and from the sweep where the EEPROM spells them.
     */
    fun report(
        device: DetectedPrinter?,
        sweep: DeviceInspector.Sweep,
        candidates: List<Candidate>,
        keyResults: List<DeviceInspector.KeyResult> = emptyList(),
        serials: List<String> = emptyList(),
    ): String {
        val known = serials + listOfNotNull(device?.serial)
        val struck = SerialRedaction.addresses(sweep.values, known)
        // A candidate's value is its bytes, so one lying over the serial would give part of it back.
        val shown = candidates.filter { candidate -> candidate.addresses.none { it in struck } }
        return SerialRedaction.strike(reportText(device, sweep, shown, keyResults, struck), known)
    }

    private fun reportText(
        device: DetectedPrinter?,
        sweep: DeviceInspector.Sweep,
        candidates: List<Candidate>,
        keyResults: List<DeviceInspector.KeyResult>,
        struck: Set<Int>,
    ): String = buildString {
        appendLine("# Epson waste counter probe")
        appendLine()
        appendLine("Collected with Epson Reset's device inspector. **Read-only** — no EEPROM write")
        appendLine("was sent, so these are observations, not a verified reset layout.")
        appendLine()

        appendLine("## Device")
        appendLine()
        if (device != null) {
            appendLine("- Product: `${device.displayName}`")
            device.manufacturer?.let { appendLine("- Manufacturer: `$it`") }
            appendLine("- USB PID: `${device.pidHex}`")
        } else {
            appendLine("- (no device details captured)")
        }
        appendLine("- Read key used: `0x%04X`".format(sweep.readKey))
        appendLine()

        if (keyResults.isNotEmpty()) {
            appendLine("## Read keys tried")
            appendLine()
            appendLine("| key | answered | family |")
            appendLine("|---|---|---|")
            for (k in keyResults.take(10)) {
                appendLine("| `${k.hex}` | ${k.hits}/${k.probes} | ${k.exampleModels.joinToString(", ")} |")
            }
            appendLine()
            if (keyResults.count { it.answered } > 1) {
                appendLine("> More than one key answered, which suggests this firmware does not")
                appendLine("> validate the read key. Treat the sweep, not the key, as the finding.")
                appendLine()
            }
        }

        appendLine("## Candidate counters")
        appendLine()
        if (candidates.isEmpty()) {
            appendLine("None identified.")
        } else {
            appendLine("| addresses | value | confidence | basis |")
            appendLine("|---|---|---|---|")
            for (c in candidates) {
                appendLine("| ${c.label} | ${c.value ?: "—"} | ${c.confidence.name.lowercase()} | ${c.why} |")
            }
        }
        appendLine()

        appendLine("## Full sweep")
        appendLine()
        appendLine("${sweep.answered} of ${sweep.total} addresses answered.")
        if (struck.isNotEmpty()) appendLine("`**` marks the printer's serial number, struck out.")
        appendLine()
        appendLine("```")
        appendLine(dump(sweep, struck))
        appendLine("```")
    }

    /** 16-column dump of the sweep; `--` marks an address that did not answer, `**` one in [struck]. */
    fun dump(sweep: DeviceInspector.Sweep, struck: Set<Int> = emptySet()): String {
        if (sweep.requested.isEmpty()) return "(nothing swept)"
        val lo = sweep.requested.min()
        val hi = sweep.requested.max()

        return buildString {
            var row = lo - (lo % 16)
            while (row <= hi) {
                append("%04X  ".format(row))
                for (col in 0 until 16) {
                    val address = row + col
                    append(
                        when {
                            address !in sweep.requested -> "   "
                            address in struck -> "** "
                            else -> sweep.values[address]?.let { "%02X ".format(it) } ?: "-- "
                        },
                    )
                }
                appendLine()
                row += 16
            }
        }.trimEnd()
    }
}
