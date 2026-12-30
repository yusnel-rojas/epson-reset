package nl.rlabs.epsonreset.usb

/**
 * Other software that holds a printer's USB interface, so the app's packets never reach the
 * firmware and every read comes back empty.
 */
object UsbHolders {

    /**
     * `ipp-usb` is the usual one: modern Linux desktops start it for any driverless-capable printer,
     * and it claims the interface for as long as the printer is plugged in. Stopping CUPS does not
     * release it. Issue #9 was an L3210 answering nothing at all for exactly this to be ruled out.
     */
    const val IPP_USB = "ipp-usb"

    /** The names of interface-holding daemons that are running, by default on this machine. */
    fun running(
        osName: String = System.getProperty("os.name").orEmpty(),
        commands: () -> Sequence<String> = ::processCommands,
    ): List<String> {
        if (!osName.contains("linux", ignoreCase = true)) return emptyList()
        return runCatching {
            commands()
                .map { it.substringAfterLast('/') }
                .filter { it == IPP_USB }
                .distinct()
                .toList()
        }.getOrDefault(emptyList())
    }

    /** What to tell someone whose printer answers nothing, or null when nothing here explains it. */
    fun advice(holders: List<String> = running()): String? = if (IPP_USB in holders) {
        "ipp-usb is running on this machine and holds the printer's USB interface, which by itself " +
            "produces exactly this silence. Stop it (sudo systemctl stop ipp-usb), unplug and " +
            "replug the printer, and read again."
    } else {
        null
    }

    private fun processCommands(): Sequence<String> {
        val out = mutableListOf<String>()
        ProcessHandle.allProcesses().forEach { handle -> handle.info().command().ifPresent { out += it } }
        return out.asSequence()
    }
}
