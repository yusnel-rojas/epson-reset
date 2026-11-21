package nl.rlabs.epsonreset.db

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.rlabs.epsonreset.AppPaths

/** Where a counter's [CounterSpec.max] came from, which decides how far it can be trusted. */
enum class MaxSource {
    /** Declared upstream or measured on this very model. */
    KNOWN,

    /**
     * Nobody measured this model. Two or more independently measured siblings — same counter
     * layout, same read key — agree on the figure, so it is shown as a guess and labelled as one.
     */
    ESTIMATED,
}

/** One waste counter: an ordered run of EEPROM addresses holding a single little-endian value. */
data class CounterSpec(
    val addresses: List<Int>,
    val description: String,
    val resetValues: List<Int> = emptyList(),
    val min: Int? = null,
    val max: Int? = null,
    val maxSource: MaxSource = MaxSource.KNOWN,
    /** The measured siblings an [MaxSource.ESTIMATED] maximum was borrowed from. */
    val estimatedFrom: List<String> = emptyList(),
    /** The largest value this counter has been seen to hold: the maximum is at least this. */
    val lowerBound: Int? = null,
) {
    /** True when [max] is a sibling's figure rather than this model's own. */
    val isEstimated: Boolean get() = max != null && maxSource == MaxSource.ESTIMATED

    /** The maximum only when it is this model's own — what "on file" means everywhere. */
    val knownMax: Int? get() = max.takeUnless { isEstimated }

    /**
     * True when the reset writes Epson's limit byte into this group: it is a counter and its
     * 0x5E boundary marker listed together, and the pair decodes to a number that is neither.
     */
    val mixesLimitByte: Boolean get() = resetValues.any { it == LIMIT_BYTE }

    /** Whether this run of addresses really is one integer. */
    val isSingleValue: Boolean get() = addresses.size <= MAX_COUNTER_BYTES

    /**
     * Assembles the counter's value from the bytes read at each address, least-significant first.
     */
    fun decode(bytes: Map<Int, Int?>): Long? {
        if (!isSingleValue) return null

        var value = 0L
        for ((i, address) in addresses.withIndex()) {
            val b = bytes[address] ?: return null
            value = value or ((b.toLong() and 0xFF) shl (8 * i))
        }
        return value
    }

    /** Percentage of the counter's limit, when this model actually declares one. */
    fun percentOf(value: Long): Double? {
        val limit = max?.takeIf { it > 0 } ?: return null
        return (value.toDouble() / limit.toDouble() * 100.0).coerceIn(0.0, 999.0)
    }

    /** `true` when the description marks this entry as guesswork. */
    val isUncertain: Boolean get() = description.contains("?")

    private companion object {
        /** A waste counter wider than 32 bits doesn't exist; beyond this it's not one value. */
        const val MAX_COUNTER_BYTES = 4

        const val LIMIT_BYTE = 0x5E
    }
}

/** Per-model counter layouts, from the bundled `printers.json` plus an optional user overlay. */
class CounterSpecs private constructor(
    private val byModel: Map<String, List<CounterSpec>>,
    val overlayLoaded: Boolean,
    val overlayError: String? = null,
) {
    val modelCount: Int get() = byModel.size

    /** Every model the layout data knows, lowercased. Some aren't in the reset database at all. */
    val modelNames: Set<String> get() = byModel.keys

    operator fun get(model: String): List<CounterSpec>? = byModel[model.lowercase()]

    /**
     * These layouts with one more calibration layered on, for a maximum measured in this session.
     */
    fun withCalibration(text: String): CounterSpecs {
        val merged = LinkedHashMap(byModel)
        applyCalibrations(merged, text)
        return CounterSpecs(merged, overlayLoaded, overlayError)
    }

    /** Every address any counter for this model touches, in declaration order, de-duplicated. */
    fun addressesFor(model: String): List<Int> = get(model)?.flatMap { it.addresses }?.distinct() ?: emptyList()

    companion object {
        /**
         * The one data file the app carries. Spliced at build time from the per-source files in
         * `data/` — see the `generatePrinterData` task — so its sections are those files verbatim.
         */
        const val PRINTER_DATA = "/printers.json"

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        private fun resource(name: String): String? =
            CounterSpecs::class.java.getResourceAsStream(name)?.bufferedReader()?.use { it.readText() }

        /** Bundled layouts and calibrations, ignoring any user overlay. */
        fun loadBundled(): CounterSpecs {
            val data = resource(PRINTER_DATA)
                ?: return CounterSpecs(emptyMap(), overlayLoaded = false)

            val merged = LinkedHashMap(parseGroups(data))
            applyCalibrations(merged, data)
            return CounterSpecs(merged, overlayLoaded = false)
        }

        fun load(): CounterSpecs {
            val data = resource(PRINTER_DATA)
                ?: return CounterSpecs(emptyMap(), overlayLoaded = false)

            val merged = LinkedHashMap<String, List<CounterSpec>>()
            merged.putAll(parseGroups(data))
            applyCalibrations(merged, data)

            // A user overlay is additive and overriding — later wins, so a corrected model
            // replaces the bundled entry outright rather than merging counter-by-counter.
            var overlayLoaded = false
            var overlayError: String? = null
            val file = AppPaths.counterOverlay
            if (file.isFile) {
                runCatching { parseGroups(file.readText()) }
                    .onSuccess {
                        merged.putAll(it)
                        overlayLoaded = true
                    }
                    .onFailure { overlayError = it.message ?: it.toString() }
            }

            return CounterSpecs(merged, overlayLoaded, overlayError)
        }

        /** One `calibrations.json` entry, reduced to what the layering needs. */
        private data class Entry(
            val models: List<String>,
            val maxima: Map<List<Int>, Int>,
            val bounds: Map<List<Int>, Int>,
        )

        private fun addressed(array: JsonArray?, field: String): Map<List<Int>, Int> = array?.mapNotNull { m ->
            val obj = m as? JsonObject ?: return@mapNotNull null
            val addr = (obj["addr"] as? JsonArray)?.map { it.jsonPrimitive.int } ?: return@mapNotNull null
            val value = obj[field]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: return@mapNotNull null
            addr to value
        }?.toMap().orEmpty()

        private fun entries(root: JsonObject): List<Entry> =
            (root["calibrations"] as? JsonArray).orEmpty().mapNotNull { element ->
                val entry = element as? JsonObject ?: return@mapNotNull null
                val models = (entry["models"] as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: return@mapNotNull null
                Entry(
                    models = models,
                    maxima = addressed(entry["maxima"] as? JsonArray, "max"),
                    bounds = addressed(entry["bounds"] as? JsonArray, "atLeast"),
                )
            }

        /** model (lowercased) -> read key, when [root] is the whole `printers.json`. */
        private fun readKeys(root: JsonObject): Map<String, Int> =
            (root["models"] as? JsonObject).orEmpty().mapNotNull { (name, value) ->
                val key = (value as? JsonObject)?.get("rkey")?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                key?.let { name.lowercase() to it }
            }.toMap()

        /**
         * Layers measured maxima onto already-parsed layouts, matching on the address list — then
         * lower bounds, then the estimates the measurements support between them. The order is the
         * precedence: a model's own figure is never replaced by a sibling's.
         */
        fun applyCalibrations(target: MutableMap<String, List<CounterSpec>>, text: String) {
            val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            val entries = entries(root)

            for (entry in entries) {
                for (model in entry.models) {
                    val key = model.lowercase()
                    val existing = target[key] ?: continue
                    target[key] = existing.map { spec ->
                        val max = entry.maxima[spec.addresses]
                        val bound = entry.bounds[spec.addresses]
                        spec.copy(
                            max = max ?: spec.max,
                            maxSource = if (max != null) MaxSource.KNOWN else spec.maxSource,
                            estimatedFrom = if (max != null) emptyList() else spec.estimatedFrom,
                            lowerBound = listOfNotNull(spec.lowerBound, bound).maxOrNull(),
                        )
                    }
                }
            }

            applyEstimates(target, entries, readKeys(root))
        }

        /**
         * Fills a missing maximum from measured siblings, where the evidence is more than one
         * printer: at least [MIN_AGREEING] separate entries, on models with this exact counter
         * layout **and** read key, giving the same figure — and no reading on file from that family
         * that went past it. One entry is one measurement however many SKUs it names.
         *
         * Without read keys (a session calibration, an overlay) nothing is estimated: a shared
         * layout alone is what `calibrations.json` already declines to generalise from.
         */
        private fun applyEstimates(
            target: MutableMap<String, List<CounterSpec>>,
            entries: List<Entry>,
            readKeys: Map<String, Int>,
        ) {
            if (readKeys.isEmpty()) return

            fun family(model: String): Pair<List<List<Int>>, Int>? {
                val key = readKeys[model] ?: return null
                val layout = target[model]?.map { it.addresses } ?: return null
                return layout to key
            }

            // (family, addr) -> one vote per entry, and the largest reading seen without a maximum.
            val votes = LinkedHashMap<Pair<Any, List<Int>>, MutableList<Pair<String, Int>>>()
            val bounds = HashMap<Pair<Any, List<Int>>, Int>()

            for (entry in entries) {
                val families = entry.models.mapNotNull { m -> family(m.lowercase())?.let { it to m } }
                    .distinctBy { it.first }
                for ((family, label) in families) {
                    for ((addr, max) in entry.maxima) {
                        votes.getOrPut(family to addr) { mutableListOf() } += label to max
                    }
                    for ((addr, bound) in entry.bounds) {
                        bounds.merge(family to addr, bound, ::maxOf)
                    }
                }
            }

            val agreed = votes.filter { (key, cast) ->
                cast.size >= MIN_AGREEING &&
                    cast.map { it.second }.distinct().size == 1 &&
                    (bounds[key] ?: 0) <= cast.first().second
            }
            if (agreed.isEmpty()) return

            for (model in target.keys.toList()) {
                val family = family(model) ?: continue
                val specs = target.getValue(model)
                if (specs.none { it.max == null && (family to it.addresses) in agreed }) continue

                target[model] = specs.map { spec ->
                    val cast = agreed[family to spec.addresses]
                    if (spec.max != null || cast == null) {
                        spec
                    } else {
                        spec.copy(
                            max = cast.first().second,
                            maxSource = MaxSource.ESTIMATED,
                            estimatedFrom = cast.map { it.first },
                        )
                    }
                }
            }
        }

        /** How many separate measurements it takes before a sibling's maximum is offered as a guess. */
        const val MIN_AGREEING = 2

        fun parseGroups(text: String): Map<String, List<CounterSpec>> {
            val root = json.parseToJsonElement(text).jsonObject
            val groups = root["groups"] as? JsonArray ?: return emptyMap()

            val out = LinkedHashMap<String, List<CounterSpec>>()
            for (element in groups) {
                val group = element as? JsonObject ?: continue
                val models = (group["models"] as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    ?: continue

                val counters = (group["counters"] as? JsonArray)
                    ?.mapNotNull { parseCounter(it as? JsonObject ?: return@mapNotNull null) }
                    ?: continue
                if (counters.isEmpty()) continue

                for (model in models) out[model.lowercase()] = counters
            }
            return out
        }

        private fun parseCounter(obj: JsonObject): CounterSpec? {
            val addresses = (obj["addr"] as? JsonArray)?.map { it.jsonPrimitive.int } ?: return null
            if (addresses.isEmpty()) return null

            return CounterSpec(
                addresses = addresses,
                description = obj["desc"]?.jsonPrimitive?.contentOrNull ?: "Waste counter",
                resetValues = (obj["reset"] as? JsonArray)?.map { it.jsonPrimitive.int } ?: emptyList(),
                min = (obj["min"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.toIntOrNull(),
                max = (obj["max"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.toIntOrNull(),
            )
        }

        /** Template written on demand so the overlay format is discoverable without docs. */
        fun overlayTemplate(): String = """
            {
              "groups": [
                {
                  "models": ["MY-MODEL"],
                  "counters": [
                    { "addr": [48, 49], "desc": "Waste counter", "max": 8450 },
                    { "addr": [50, 51], "desc": "Waste counter (platen)" }
                  ]
                }
              ]
            }
        """.trimIndent()
    }
}
