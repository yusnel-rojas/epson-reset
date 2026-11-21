# Documentation

Technical documentation for [Epson Reset](../README.md). The README covers what the app is and how
to run it; everything below is the detail behind it.

## Using it

| Page | What's in it |
|---|---|
| [Troubleshooting](troubleshooting.md) | Where things usually stop, in order: opening the app, seeing the printer, reading it, resetting it |
| [USB connections](usb-connection.md) | libusb, claiming the interface away from the print subsystem, per-platform remedies |
| [Network printers](network-printers.md) | SNMP identity, the command passthrough, the write gate, refusals, discovery, `netProbe` |
| [Backup and recovery](backup-and-restore.md) | Snapshots, the Snapshots tab, comparison, restoring, where a restore is allowed to land |
| [Counter history](counter-history.md) | The local live-read journal, fill rates, reset handling and maximum projections |
| [Maintenance operations](maintenance.md) | Nozzle check and head cleaning — the one path that *fills* the pad, what is proven about it, and how to ask a printer |
| [Preferences](preferences.md) | `preferences.json`, window placement, counter-history recording, the update check |
| [Command line](command-line.md) | The headless tasks behind the window: `diagnose`, `restore`, the probes |

## The data

| Page | What's in it |
|---|---|
| [Counter database](counter-database.md) | one file per source under `data/`, spliced into the one the app loads; where the maxima come from, model capabilities, overlays, resyncing |
| [Measuring a maximum](calibration.md) | Where a percentage comes from, the measurement form, submitting one, merging one |
| [Printers not in the database](inspect.md) | The read-only Inspect tab: key discovery, EEPROM sweep, candidate ranking, export |

## Working on it

| Page | What's in it |
|---|---|
| [Field notes](field-notes.md) | **What worked and what didn't against real hardware** — including the wrong turn that damaged a printer, and what is still unproven |
| [Architecture](architecture.md) | Source layout, the `Transport` seam |
| [Printer profiles](printer-profiles.md) | Where one printer, series or line is allowed to differ: ink and pad levels, errors, maintenance jobs, the reset — and how to add an override |
| [Implementation notes](implementation-notes.md) | The rules and traps the code depends on — protocol framing, the status block, SNMP, DNS-SD, the inspector's read-only guarantee |
| [Tests](testing.md) | What the suite covers, and the harder cases worth knowing about |
| [Formatting](formatting.md) | ktlint, the git hooks and how to install them, the two names the formatter may not change |
| [Builds and releases](releases.md) | CI, packaging per platform, cutting a release, signing |
