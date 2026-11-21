package nl.rlabs.epsonreset.profile

import nl.rlabs.epsonreset.db.CounterSpec
import nl.rlabs.epsonreset.db.PrinterModel
import nl.rlabs.epsonreset.i18n.StatusText
import nl.rlabs.epsonreset.i18n.UiText
import nl.rlabs.epsonreset.net.PrinterMib
import nl.rlabs.epsonreset.protocol.Alignment
import nl.rlabs.epsonreset.protocol.CounterReader
import nl.rlabs.epsonreset.protocol.Executor
import nl.rlabs.epsonreset.protocol.FactoryReply
import nl.rlabs.epsonreset.protocol.Maintenance
import nl.rlabs.epsonreset.protocol.SequenceGenerator
import nl.rlabs.epsonreset.protocol.Status
import nl.rlabs.epsonreset.protocol.Transport

/**
 * Everything a printer may do its own way, in one place.
 *
 * This class *is* the generic behaviour: every hook delegates to the shared protocol code, so a
 * printer with no profile of its own behaves exactly as it always did. A printer, a series or a
 * whole product line that deviates gets a subclass overriding only what differs, and one line in
 * [PrinterProfiles]. Nothing else has to change, because the app asks the profile rather than the
 * protocol code directly.
 *
 * The five members are the five things that have been seen to differ between printers: how ink
 * levels are reported, how ink pad levels are reported, how errors are named and handled, how
 * maintenance jobs are run, and how the pad counters are reset.
 */
open class PrinterProfile {

    /** For logs and bug reports: which behaviour was in force. */
    open val name: String = "Generic"

    open val ink: InkLevels = InkLevels()
    open val pads: PadLevels = PadLevels()
    open val errors: ErrorHandling = ErrorHandling()
    open val maintenance: MaintenanceJobs = MaintenanceJobs()
    open val reset: PadReset = PadReset()

    /** Whether a standard-MIB supply deserves a warning: low for a consumable, full for a pad. */
    fun warns(supply: PrinterMib.Supply): Boolean = if (supply.isWaste) pads.isNearlyFull(supply) else ink.isLow(supply)

    /** How ink levels are read and judged. */
    open class InkLevels {
        /** The per-colour levels in the printer's own status block. */
        open fun fromStatus(report: Status.Report?): List<Status.InkLevel> = report?.inkLevels.orEmpty()

        open fun isLow(level: Status.InkLevel): Boolean = level.isLow

        open fun colourName(level: Status.InkLevel): UiText = StatusText.inkColour(level)

        /** A consumable from the standard supplies table, as a percentage left. */
        open fun percent(supply: PrinterMib.Supply): Int? = supply.percent

        open fun isLow(supply: PrinterMib.Supply): Boolean = supply.isWarn
    }

    /** How the ink pads (waste absorbers, maintenance boxes) are read and judged. */
    open class PadLevels {
        /** Which way a waste receptacle's standard-MIB level counts on this printer. */
        open val wasteLevelMeans: PrinterMib.LevelMeaning = PrinterMib.LevelMeaning.DEFAULT_FOR_WASTE

        /**
         * Applies this printer's reading of the supplies table. Called once, where a reading enters
         * the app, so everything downstream sees levels that already mean what this printer means.
         */
        open fun interpret(reading: PrinterMib.Reading?): PrinterMib.Reading? = reading?.copy(
            supplies = reading.supplies.map { if (it.isWaste) it.copy(levelMeans = wasteLevelMeans) else it },
        )

        /** A pad from the standard supplies table, as a percentage full. */
        open fun percentFull(supply: PrinterMib.Supply): Int? = supply.percent

        open fun isNearlyFull(supply: PrinterMib.Supply): Boolean = supply.isWarn

        /** The counter layout to use: the database's, unless this printer keeps its counters elsewhere. */
        open fun specs(model: PrinterModel, base: List<CounterSpec>): List<CounterSpec> = base

        /** Reads the EEPROM bytes behind the counters. */
        open fun read(
            transport: Transport,
            model: PrinterModel,
            specs: List<CounterSpec> = emptyList(),
            listener: CounterReader.Listener? = null,
            isCancelled: () -> Boolean = { false },
        ): CounterReader.Report = CounterReader.readAll(transport, model, specs, listener, isCancelled)

        /** Turns raw bytes into counter values and percentages. */
        open fun decode(
            readings: List<CounterReader.Reading>,
            specs: List<CounterSpec>,
        ): List<CounterReader.DecodedCounter> = CounterReader.decode(readings, specs)
    }

    /** How the printer's status and errors are read and put into words. */
    open class ErrorHandling {
        /** Asks the printer for its status block over an open command channel. */
        open fun readStatus(transport: Transport, listener: CounterReader.Listener? = null): Status.Report? =
            CounterReader.readStatus(transport, listener)

        /** Decodes a status block obtained some other way, such as over SNMP. */
        open fun parseStatus(reply: ByteArray): Status.Report? = Status.parse(reply)

        /** An error code in the interface language, for the screen. */
        open fun describe(code: Int): UiText = StatusText.error(code)

        /** The same in plain English, for command-line output and bug reports. */
        open fun describePlain(code: Int): String = Status.describeError(code)

        /** Why the printer is not idle, or null when it is. */
        open fun busy(report: Status.Report): UiText? = StatusText.busy(report)

        /** The printer's refusal of a command, in words, or null when the reply is not a refusal. */
        open fun explainRefusal(reply: ByteArray): String? = FactoryReply.explain(reply)

        /** Why a maintenance job should not start now, or null when the printer is ready. */
        open fun maintenanceBlockedReason(status: Status.Report?): String? = Maintenance.blockedReason(status)
    }

    /** How nozzle checks, cleaning cycles and head alignment are run. */
    open class MaintenanceJobs {
        /** The jobs this printer offers. */
        open val operations: List<Maintenance.Operation> = Maintenance.Operation.entries

        open fun controlPacket(operation: Maintenance.Operation): ByteArray = Maintenance.packetFor(operation)

        open fun remoteParameters(operation: Maintenance.Operation): List<Int> =
            Maintenance.remoteParametersOf(operation)

        open fun remoteSequence(
            operation: Maintenance.Operation,
            parameters: List<Int> = remoteParameters(operation),
        ): ByteArray = Maintenance.remoteSequenceFor(operation, parameters)

        /** Runs one job the way that performs it, as print data in remote mode. */
        open fun run(
            connection: Maintenance.Connection,
            operation: Maintenance.Operation,
            parameters: List<Int> = remoteParameters(operation),
            listener: Maintenance.Listener? = null,
            precheck: Boolean = true,
        ): Maintenance.Result = Maintenance.runInRemoteMode(connection, operation, parameters, listener, precheck)

        /** Sends one job on the command channel instead — parsed by the printer, not always acted on. */
        open fun runOnControlChannel(
            transport: Transport,
            operation: Maintenance.Operation,
            listener: Maintenance.Listener? = null,
        ): Maintenance.Result = Maintenance.run(transport, operation, listener)

        open fun alignmentPatterns(): ByteArray = Alignment.patterns()

        open fun alignmentChoices(picks: Map<Int, Int>): ByteArray = Alignment.choices(picks)

        open fun alignmentSave(): ByteArray = Alignment.save()
    }

    /** How the pad counters are written back to zero. */
    open class PadReset {
        /** The full reset: channel setup, then one write per counter address. */
        open fun sequence(model: PrinterModel): List<ByteArray> = SequenceGenerator.generate(model)

        /** The same for an arbitrary set of `address to value` pairs, which is what a restore sends. */
        open fun writes(model: PrinterModel, writes: List<Pair<Int, Int>>): List<ByteArray> =
            SequenceGenerator.generateWrites(model, writes)

        /** One read of one address — carries the read key and no write key. */
        open fun readPacket(model: PrinterModel, address: Int): ByteArray =
            SequenceGenerator.readPacket(model.readKey, address)

        /** Retries and pacing. */
        open val options: Executor.Options = Executor.Options()

        /** The printer's "written" reply. */
        open fun isWriteAccepted(ack: ByteArray): Boolean = Executor.isWriteOkAck(ack)

        /** The printer's "refused, wrong key" reply. A rejected write aborts the run. */
        open fun isWriteRejected(ack: ByteArray): Boolean = Executor.isWriteNgAck(ack)

        /** Sends a sequence, requiring this printer's acknowledgement for every write. */
        open fun execute(
            transport: Transport,
            sequence: List<ByteArray>,
            listener: Executor.Listener? = null,
            isCancelled: () -> Boolean = { false },
            /** Overridden by simulations, which have no hardware to pace themselves for. */
            options: Executor.Options = this.options,
        ): Executor.Result = Executor.execute(
            transport = transport,
            sequence = sequence,
            options = options,
            listener = listener,
            isCancelled = isCancelled,
            isWriteAccepted = ::isWriteAccepted,
            isWriteRejected = ::isWriteRejected,
        )

        /** Whether the new counter values only take effect after the printer is switched off and on. */
        open val needsPowerCycle: Boolean = true
    }
}
