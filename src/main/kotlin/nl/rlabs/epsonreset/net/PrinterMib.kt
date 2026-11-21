package nl.rlabs.epsonreset.net

import nl.rlabs.epsonreset.i18n.UiText
import nl.rlabs.epsonreset.resources.Res
import nl.rlabs.epsonreset.resources.supply_level_some_remaining
import nl.rlabs.epsonreset.resources.supply_level_unknown
import nl.rlabs.epsonreset.resources.supply_level_unspecified
import nl.rlabs.epsonreset.resources.supply_type_cleaner_unit
import nl.rlabs.epsonreset.resources.supply_type_developer
import nl.rlabs.epsonreset.resources.supply_type_ink
import nl.rlabs.epsonreset.resources.supply_type_ink_cartridge
import nl.rlabs.epsonreset.resources.supply_type_ink_ribbon
import nl.rlabs.epsonreset.resources.supply_type_other
import nl.rlabs.epsonreset.resources.supply_type_photo_conductor
import nl.rlabs.epsonreset.resources.supply_type_raw
import nl.rlabs.epsonreset.resources.supply_type_toner
import nl.rlabs.epsonreset.resources.supply_type_toner_cartridge
import nl.rlabs.epsonreset.resources.supply_type_transfer_unit
import nl.rlabs.epsonreset.resources.supply_type_unknown
import nl.rlabs.epsonreset.resources.supply_type_waste_ink
import nl.rlabs.epsonreset.resources.supply_type_waste_toner
import nl.rlabs.epsonreset.resources.supply_type_waste_wax

/**
 * The standard Printer-MIB (RFC 3805), under `1.3.6.1.2.1.43`. It sits beside the private
 * [EpsonMib]: where the private path is firmware-specific and sometimes absent, these OIDs are the
 * ones every conforming printer answers. Two are worth reading — the lifetime page count, and the
 * supplies table that corroborates the ST2 ink block and the waste counter.
 *
 * Reading the supplies table is the one thing the app cannot do with a plain GET: it is columnar and
 * its row indices are the printer's own, so it has to be walked with [Snmp.walk] (GETNEXT).
 */
object PrinterMib {

    private val ROOT = listOf(1, 3, 6, 1, 2, 1, 43)

    /** `prtMarkerLifeCount` column — lifetime impressions. Read via GETNEXT so the row index is the
     *  printer's to choose. */
    val LIFE_COUNT_COLUMN = ROOT + listOf(10, 2, 1, 4)

    /** `prtMarkerSuppliesEntry` — one walk of this subtree yields every column of every supply. */
    val SUPPLIES_ENTRY = ROOT + listOf(11, 1, 1)

    /** `prtMarkerColorantValue` column — the colour name a supply's colorant index points at. */
    val COLORANT_VALUE = ROOT + listOf(12, 1, 1, 4)

    // prtMarkerSuppliesEntry column ids.
    private const val COL_COLORANT_INDEX = 3
    private const val COL_CLASS = 4
    private const val COL_TYPE = 5
    private const val COL_DESCRIPTION = 6
    private const val COL_MAX_CAPACITY = 8
    private const val COL_LEVEL = 9

    /** `prtMarkerSuppliesClassTC`: a receptacle is filled rather than consumed — i.e. waste. */
    private const val CLASS_RECEPTACLE = 4

    /** `prtMarkerSuppliesTypeTC` values, the inkjet-relevant subset. Unlisted codes show raw, the
     *  way [nl.rlabs.epsonreset.protocol.Status] treats unknown field types. */
    private val TYPES = mapOf(
        1 to Res.string.supply_type_other,
        2 to Res.string.supply_type_unknown,
        3 to Res.string.supply_type_toner,
        4 to Res.string.supply_type_waste_toner,
        5 to Res.string.supply_type_ink,
        6 to Res.string.supply_type_ink_cartridge,
        7 to Res.string.supply_type_ink_ribbon,
        8 to Res.string.supply_type_waste_ink,
        9 to Res.string.supply_type_photo_conductor,
        10 to Res.string.supply_type_developer,
        14 to Res.string.supply_type_waste_wax,
        18 to Res.string.supply_type_cleaner_unit,
        20 to Res.string.supply_type_transfer_unit,
        21 to Res.string.supply_type_toner_cartridge,
    )

    private val WASTE_TYPES = setOf(4, 8, 14)

    /** Consumable ink: type 5 ink, 6 inkCartridge, 7 inkRibbon. The standard MIB's echo of the ST2
     *  ink block — and the part to leave out when that block is already on screen. */
    private val INK_CONSUMABLE_TYPES = setOf(5, 6, 7)

    /** A consumable at or below this percent is flagged low. Waste receptacles use the opposite end. */
    private const val LOW_THRESHOLD = 20

    /** A waste receptacle this full is flagged, mirroring the low-ink warning at the other extreme. */
    private const val WASTE_FULL_THRESHOLD = 80

    /** Which way a supply's level counts. */
    enum class LevelMeaning {
        /** What is left: ink in a tank, or room in a receptacle. */
        REMAINING,

        /** What has gone: how full a receptacle already is. */
        USED,

        ;

        companion object {
            /**
             * What a waste receptacle's level means unless a printer's profile says otherwise: how
             * full it is, which is how this app has always shown a maintenance box. RFC 3805
             * defines the level as "the remaining space" instead, so a printer found to follow the
             * letter of it gets a profile that says [REMAINING].
             */
            val DEFAULT_FOR_WASTE = USED
        }
    }

    /** One row of `prtMarkerSuppliesTable`, decoded. */
    data class Supply(
        val index: Int,
        val description: String,
        val classCode: Int?,
        val typeCode: Int?,
        val level: Int?,
        val maxCapacity: Int?,
        val colour: String?,
        /**
         * How a waste receptacle's [level] is to be read. A printer's profile sets this where the
         * reading enters the app — see [nl.rlabs.epsonreset.profile.PrinterProfile.PadLevels].
         * Ignored for a consumable, whose level is always what is left.
         */
        val levelMeans: LevelMeaning = LevelMeaning.DEFAULT_FOR_WASTE,
    ) {
        val isWaste: Boolean get() = classCode == CLASS_RECEPTACLE || typeCode in WASTE_TYPES

        /** A plain colour ink — what the ST2 ink block already reports, so the redundant row when it
         *  is on screen. Waste and anything else (transfer units, etc.) stay, being additive. */
        val isInkConsumable: Boolean get() = !isWaste && typeCode in INK_CONSUMABLE_TYPES

        /** The type as a word, or the raw code when it isn't one this app names. */
        val typeLabel: UiText?
            get() = typeCode?.let { code ->
                TYPES[code]?.let { UiText.of(it) } ?: UiText.of(Res.string.supply_type_raw, code)
            }

        /**
         * The level as the printer sent it, as a percentage of capacity — or null when either
         * value is one of the MIB's negative sentinels (`-1` other, `-2` unknown, `-3`
         * some-remaining) or capacity is not a real maximum.
         */
        val levelPercent: Int?
            get() {
                val l = level ?: return null
                val max = maxCapacity ?: return null
                if (l < 0 || max <= 0) return null
                return (l * 100 / max).coerceIn(0, 100)
            }

        /**
         * The figure worth showing: how much of a consumable is left, or how full a receptacle is.
         * For a receptacle whose level is the room [LevelMeaning.REMAINING], that is the
         * complement of what the printer sent.
         */
        val percent: Int?
            get() = levelPercent?.let { if (isWaste && levelMeans == LevelMeaning.REMAINING) 100 - it else it }

        /** What a level says when it can't be a percentage. */
        val levelNote: UiText?
            get() = when (level) {
                -1 -> UiText.of(Res.string.supply_level_unspecified)
                -2 -> UiText.of(Res.string.supply_level_unknown)
                -3 -> UiText.of(Res.string.supply_level_some_remaining)
                else -> null
            }

        /** A consumable running low, or a waste receptacle running full — the value worth a warning. */
        val isWarn: Boolean
            get() = percent?.let { if (isWaste) it >= WASTE_FULL_THRESHOLD else it <= LOW_THRESHOLD } == true
    }

    /** What the standard MIB reports. Null fields simply weren't answered by this printer. */
    data class Reading(val lifeCount: Long?, val supplies: List<Supply>) {
        val isEmpty: Boolean get() = lifeCount == null && supplies.isEmpty()
    }

    /**
     * Reads the lifetime page count and the supplies table over SNMP. Returns null when the printer
     * answers none of it — many do; the standard MIB is not universal — so the caller can just show
     * nothing.
     */
    fun read(host: String, community: String = "public", port: Int = Snmp.PORT, timeoutMs: Int = 2000): Reading? {
        val lifeCount = lifeCount(host, community, port, timeoutMs)
        val supplies = supplies(host, community, port, timeoutMs)

        val reading = Reading(lifeCount, supplies)
        return reading.takeUnless { it.isEmpty }
    }

    /** The first (and, on these printers, only) `prtMarkerLifeCount` row. */
    private fun lifeCount(host: String, community: String, port: Int, timeoutMs: Int): Long? =
        when (val next = Snmp.getNext(host, LIFE_COUNT_COLUMN, community, timeoutMs, port = port)) {
            is Snmp.Next.Ok -> if (next.oid.startsWith(LIFE_COUNT_COLUMN)) Snmp.intOf(next.value) else null
            else -> null
        }

    private fun supplies(host: String, community: String, port: Int, timeoutMs: Int): List<Supply> {
        val cells = Snmp.walk(host, SUPPLIES_ENTRY, community, timeoutMs, port = port)
        if (cells.isEmpty()) return emptyList()

        val colours = colorants(host, community, port, timeoutMs)

        // Each OID past the entry prefix is [column, deviceIndex, supplyIndex]. Bucket by the row's
        // full index so two supplies never merge, and remember its trailing sub-identifier for display.
        val rows = LinkedHashMap<List<Int>, MutableMap<Int, Snmp.Next.Ok>>()
        for (cell in cells) {
            val tail = cell.oid.drop(SUPPLIES_ENTRY.size)
            if (tail.size < 2) continue
            val column = tail.first()
            val rowKey = tail.drop(1)
            rows.getOrPut(rowKey) { mutableMapOf() }[column] = cell
        }

        return rows.map { (rowKey, columns) ->
            val colorantIndex = columns[COL_COLORANT_INDEX]?.let { Snmp.intOf(it.value).toInt() }
            Supply(
                index = rowKey.last(),
                description = columns[COL_DESCRIPTION]?.let { string(it.value) }.orEmpty(),
                classCode = columns[COL_CLASS]?.let { Snmp.intOf(it.value).toInt() },
                typeCode = columns[COL_TYPE]?.let { Snmp.intOf(it.value).toInt() },
                level = columns[COL_LEVEL]?.let { Snmp.intOf(it.value).toInt() },
                maxCapacity = columns[COL_MAX_CAPACITY]?.let { Snmp.intOf(it.value).toInt() },
                colour = colorantIndex?.let { colours[it] },
            )
        }
    }

    /** Colorant index → colour name, keyed by the colorant table's trailing sub-identifier. */
    private fun colorants(host: String, community: String, port: Int, timeoutMs: Int): Map<Int, String> =
        Snmp.walk(host, COLORANT_VALUE, community, timeoutMs, port = port).associate { cell ->
            cell.oid.last() to string(cell.value)
        }

    private fun string(bytes: ByteArray): String = bytes.toString(Charsets.ISO_8859_1).trim()

    private fun List<Int>.startsWith(prefix: List<Int>): Boolean =
        size >= prefix.size && subList(0, prefix.size) == prefix
}
