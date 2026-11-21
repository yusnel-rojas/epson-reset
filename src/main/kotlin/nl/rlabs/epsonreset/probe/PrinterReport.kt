package nl.rlabs.epsonreset.probe

import nl.rlabs.epsonreset.db.Calibration
import java.net.URLEncoder

/**
 * The report for a printer the app could not handle: not in the database, or in it and silent.
 *
 * The log already is a bug report, for someone who knows to copy it. This is the same evidence laid
 * out for the two questions those reports actually raise — *what is this printer* and *how far did
 * the conversation get* — with an issue form to put it in, so "it doesn't reset my model" arrives
 * with the descriptor, the status block and the first read that went unanswered attached.
 */
object PrinterReport {

    /** One address the app asked for and what came back; null when nothing did. */
    data class Read(val address: Int, val value: Int?)

    data class Context(
        val appVersion: String,
        val platform: String,
        val usb: String,
        /** The descriptor verbatim — the one string that names a printer the database lacks. */
        val descriptor: String? = null,
        val manufacturer: String? = null,
        val productId: String? = null,
        val link: String? = null,
        val accessNote: String? = null,
        /** IEEE 1284 device ID fields as the printer gave them. */
        val deviceId: Map<String, String> = emptyMap(),
        /** What the printer called itself on its other link, when it has one. */
        val crossCheckedAs: String? = null,
        val reportedModel: String? = null,
        val firmware: String? = null,
        val selectedModel: String? = null,
        val matchConfidence: String? = null,
        val familyCandidates: List<String> = emptyList(),
        /** Database entries nearest in name, when the printer matched nothing. */
        val nearestModels: List<String> = emptyList(),
        val opened: Boolean? = null,
        val answered: Boolean? = null,
        val reach: String? = null,
        val refusal: String? = null,
        val failure: String? = null,
        val state: String? = null,
        val error: String? = null,
        /** Raw ST2 fields, name to hex. */
        val statusFields: List<Pair<String, String>> = emptyList(),
        val reads: List<Read> = emptyList(),
        val readError: String? = null,
        val simulated: Boolean = false,
        /** Raw serials to strike from everything below; a public issue has no use for them. */
        val serials: List<String> = emptyList(),
        val log: String = "",
    )

    /** The one-line account of what is wrong, as far as the evidence goes. */
    fun headline(context: Context): String = when {
        context.descriptor == null && context.link == null ->
            "No printer was selected when this was written."

        context.opened == false ->
            "The printer was found but the connection could not be opened."

        context.selectedModel == null && context.matchConfidence == "NONE" ->
            "The printer names itself `${context.descriptor}`, which matches nothing in the database."

        context.reads.isNotEmpty() && context.reads.none { it.value != null } && !context.simulated ->
            "The model matched, and every one of ${context.reads.size} counter reads went unanswered."

        context.reads.any { it.value == null } && !context.simulated ->
            "${context.reads.count { it.value == null }} of ${context.reads.size} counter reads went unanswered."

        context.answered == false ->
            "The connection opened and the printer answered nothing on it."

        else -> "Nothing in the readings below is an outright failure; the description says what went wrong."
    }

    fun report(context: Context, withLog: Boolean = true): String = redact(context) {
        appendLine("# Printer report")
        appendLine()
        appendLine(headline(context))
        appendLine()

        appendLine("## Environment")
        appendLine()
        appendLine("- Epson Reset: ${context.appVersion}")
        appendLine("- Platform: ${context.platform}")
        appendLine("- USB: ${context.usb}")
        appendLine()

        appendLine("## What the printer says it is")
        appendLine()
        line("Descriptor", context.descriptor)
        line("Manufacturer", context.manufacturer)
        line("USB product ID", context.productId)
        line("Link", context.link)
        line("Access note", context.accessNote)
        line("On its other link", context.crossCheckedAs)
        line("Names itself", context.reportedModel)
        line("Firmware", context.firmware)
        for ((key, value) in context.deviceId) {
            if (key.uppercase() !in SERIAL_KEYS) line("Device ID `$key`", value)
        }
        appendLine()

        appendLine("## What the app took it for")
        appendLine()
        appendLine("- Model: ${context.selectedModel?.let { "`$it`" } ?: "none"}")
        line("Match", context.matchConfidence?.lowercase()?.replace('_', ' '))
        if (context.familyCandidates.isNotEmpty()) {
            appendLine("- The name is a family whose members differ: ${context.familyCandidates.joinToString(", ")}")
        }
        if (context.nearestModels.isNotEmpty()) {
            appendLine("- Nearest names in the database: ${context.nearestModels.joinToString(", ")}")
        }
        appendLine()

        appendLine("## How far the connection got")
        appendLine()
        appendLine("- Opened: ${yesNo(context.opened)}")
        appendLine("- Answered: ${yesNo(context.answered)}")
        line("Reach", context.reach?.lowercase()?.replace('_', ' '))
        line("Refused with", context.refusal)
        line("Failed with", context.failure)
        line("State", context.state)
        line("Error", context.error)
        appendLine()

        if (context.statusFields.isNotEmpty()) {
            appendLine("| ST2 field | bytes |")
            appendLine("|---|---|")
            for ((name, hex) in context.statusFields) appendLine("| $name | `$hex` |")
            appendLine()
        }

        appendLine("## Counter reads")
        appendLine()
        when {
            context.reads.isEmpty() -> appendLine("None attempted.")
            context.simulated -> appendLine("The last read was a simulation, so it says nothing about the printer.")
            else -> {
                val answered = context.reads.count { it.value != null }
                appendLine("$answered of ${context.reads.size} addresses answered.")
                context.readError?.let { appendLine("Stopped with: $it") }
                appendLine()
                appendLine("```")
                for (chunk in context.reads.chunked(8)) {
                    appendLine(
                        chunk.joinToString("  ") { read ->
                            "%04X=%s".format(read.address, read.value?.let { "%02X".format(it) } ?: "--")
                        },
                    )
                }
                appendLine("```")
            }
        }

        if (withLog && context.log.isNotBlank()) {
            appendLine()
            appendLine("## Log")
            appendLine()
            appendLine("<details><summary>Application log, packet trace included</summary>")
            appendLine()
            appendLine("```")
            appendLine(context.log.trimEnd())
            appendLine("```")
            appendLine()
            appendLine("</details>")
        }
    }

    private fun StringBuilder.line(label: String, value: String?) {
        if (!value.isNullOrBlank()) appendLine("- $label: `$value`")
    }

    private fun yesNo(value: Boolean?) = when (value) {
        true -> "yes"
        false -> "no"
        null -> "not tested"
    }

    /**
     * Strikes the serial out of the finished text rather than out of each field, because the log is
     * where it actually turns up — in a descriptor dump, in an `@BDC ST2` trace — and that is text
     * this object did not write.
     */
    private fun redact(context: Context, build: StringBuilder.() -> Unit): String {
        var text = buildString(build)
        for (serial in context.serials.map { it.trim() }.filter { it.length >= MIN_SERIAL }.distinct()) {
            text = text.replace(serial, "[serial]")
        }
        return text
    }

    private val SERIAL_KEYS = setOf("SERN", "SN", "SERIALNUMBER")

    /** Shorter than this and replacing it would chew through ordinary hex. */
    private const val MIN_SERIAL = 6

    const val TEMPLATE = "printer-report.yml"

    /** A prefilled issue, shedding the log and then the report until the URL fits. */
    fun submission(context: Context): Calibration.Submission {
        val name = context.reportedModel ?: context.descriptor ?: context.selectedModel ?: "unknown printer"
        val base = "${Calibration.ISSUE_BASE}?template=${encode(TEMPLATE)}" +
            "&title=${encode("Printer report: $name")}&printer=${encode(name)}"

        for (text in listOf(report(context), report(context, withLog = false))) {
            val url = "$base&report=${encode(text)}"
            if (url.length <= Calibration.MAX_URL) return Calibration.Submission(url, prefilled = true)
        }
        return Calibration.Submission(base, prefilled = false)
    }

    private fun encode(text: String): String = URLEncoder.encode(text, Charsets.UTF_8)
}
