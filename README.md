<h1><img src="docs/images/logo.svg" alt="" width="56" valign="middle" /> Epson Reset — Free Waste Ink Counter Reset</h1>

[![Build & package](https://github.com/yusnel-rojas/epson-reset/actions/workflows/build.yml/badge.svg)](https://github.com/yusnel-rojas/epson-reset/actions/workflows/build.yml)
[![Platforms](https://img.shields.io/badge/platforms-macOS%20%7C%20Windows%20%7C%20Linux-lightgrey)](#requirements)

A free, open-source desktop app for reading and resetting Epson waste ink pad counters on
Windows, macOS and Linux. Read your printer's counters, back up the values and reset the counters
your model supports, with an explicit confirmation before writing.

## Download

[**Download Epson Reset and view installation details on rlabs.nl**](https://rlabs.nl/projects/epson-reset/)
· [Latest GitHub release and all downloads](https://github.com/yusnel-rojas/epson-reset/releases/latest)

| Platform | Download |
|---|---|
| macOS, Apple Silicon | [DMG installer](https://github.com/yusnel-rojas/epson-reset/releases/latest/download/EpsonReset-macos-arm64.dmg) |
| Windows, x64 | [EXE installer](https://github.com/yusnel-rojas/epson-reset/releases/latest/download/EpsonReset-windows-x64.exe) · [Portable ZIP](https://github.com/yusnel-rojas/epson-reset/releases/latest/download/EpsonReset-windows-x64-portable.zip) |
| Linux, x86_64 | [AppImage](https://github.com/yusnel-rojas/epson-reset/releases/latest/download/EpsonReset-x86_64.AppImage) · [DEB package](https://github.com/yusnel-rojas/epson-reset/releases/latest/download/EpsonReset-linux-x64.deb) |
| Linux, arm64 | [AppImage](https://github.com/yusnel-rojas/epson-reset/releases/latest/download/EpsonReset-aarch64.AppImage) · [DEB package](https://github.com/yusnel-rojas/epson-reset/releases/latest/download/EpsonReset-linux-arm64.deb) |

Open the installer for your system; no Java or Gradle installation is needed for a packaged build.
USB connections on macOS and Linux need libusb; see [Requirements](#requirements).

## Features

<img src="docs/images/screenshot-01.png" alt="The main printer screen with an ET-2820 and its ET-2825 model in the app-wide target chip" width="900" />

- **Finds your printer** — on USB, or on the network over SNMP, which reports the exact model
- **Identifies it** — against a database of 1588 models, browsable in the app before you plug anything in
- **Reads the waste ink counters** — decoded values and raw EEPROM bytes under Overview → Counter details
- **Shows a printer overview** — status, ink, supplies, lifetime pages and counter coverage in one read-only refresh
- **Remembers their trend** — Overview → History charts live reads and projects a measured maximum
- **Resets them under Maintenance** — each write checked for the printer's `:42:OK;` acknowledgement
- **Backs up first** — the bytes a live run is about to overwrite are saved, and can be compared and restored
- **Simulate reset** — the whole sequence against a simulated EEPROM, touching no hardware
- **Inspect** — read-only probing of a printer that isn't in the database, to work out its counter layout
- **Hex trace of every packet** — in the log panel, copied to the clipboard in one click for a bug report

## Before you use this

A waste ink counter is the printer's own record of how much ink its absorbent pad has soaked up.
Resetting that counter does not empty the pad. The ink is still in there, and a pad at the end of
its life still needs replacing — otherwise the ink eventually ends up somewhere you did not choose.

**Using this is entirely your decision and entirely your risk.** Whatever follows from it — an
overflowing pad, ink on the desk, a printer that stops working, a warranty the manufacturer
declines to honour — is yours to carry. The software comes with no warranty of any kind and no
promise that it does the right thing on your printer, and nobody who wrote it is accountable for
what happens to your hardware. Sections 15 and 16 of the [licence](LICENSE) say the same in legal
terms.

If that is not a trade you want to make, choose **Simulate reset**: it writes nothing.

## Printer compatibility

The database identifies **1588 Epson models**. Some entries have no reset addresses; others cover
only the platen pad and cannot clear a maintenance box. Browse the
[model compatibility matrix](https://rlabs.nl/projects/epson-reset/models/) or the app's **Models**
tab to check each entry's read, reset, decoding and percentage capabilities before connecting.
See [Counter database](docs/counter-database.md) for how those capabilities are derived.

Capabilities depend on the exact model, firmware and connection. For example, ET-2825 firmware
05.24 refuses counter reads and resets over the network and needs USB for those operations.
[Network printers](docs/network-printers.md) explains firmware refusals and connection options.

## Getting started

1. Install the app and connect your printer over USB, or select a printer on the same network.
2. Check the target model against the model printed on your printer. Resolve any series shortlist
   before continuing.
3. Read the counters under **Overview** and check the model's reset coverage.
4. In **Maintenance**, use **Simulate reset** from the reset button's menu to preview the sequence
   without writing to hardware. Its values are simulated, not a reading from your printer.
5. After servicing the physical waste ink pad as needed, choose **Save current, then reset** and
   review the target and confirmation. The app saves a backup before the first write and stops if
   that backup cannot be saved.
6. Follow the result in the app. After a successful reset, power the printer off and on, then read
   the counters again. [Troubleshooting](docs/troubleshooting.md) covers refusals and partial results.

You can browse the database and simulate a reset without connecting a printer.

## Requirements

Nothing, for a network printer — no driver, no library, no wrestling with the OS for the interface.
What a network printer will *let* you do varies; see [Network printers](docs/network-printers.md).

USB support differs by platform. On **Windows there is nothing to install and nothing to unbind** —
the app talks to the printer through the driver Windows already installed when you plugged it in, so
the printer stays a normal printer. On macOS and Linux USB needs libusb-1.0, and the OS print
subsystem has to let go of the printer first:

| | Library | Releasing the printer |
|---|---|---|
| Windows | none — uses the printer's own Windows driver | none — nothing to unbind, printing still works |
| macOS | `brew install libusb` | Remove it under System Settings → Printers & Scanners |
| Debian/Ubuntu | `sudo apt install libusb-1.0-0` | Automatic, or stop CUPS |

On macOS/Linux, without the library the app still runs — network printers, the database browser and
dry runs all work — but USB detection is off. Details and remedies:
[USB connections](docs/usb-connection.md) and [Troubleshooting](docs/troubleshooting.md).

## Safety

Resetting and simulating are separate actions. **Simulate reset** writes nothing;
**Save current, then reset** asks for confirmation naming the target printer before saving a backup
and writing. Reads carry no write key, so sampling counters is safe even against a mismatched
model — and the Inspect tab can't write at all.

A rejected write (`:42:NG;`) means the key doesn't match the model, and aborts the run rather than
hammering the EEPROM. Many models keep only the platen counter in EEPROM, so a reset leaves the
waste box counter alone and the box still needs servicing; the UI says so before you write. A
successful reset needs a power cycle to take effect.

Before the first write of any live run, the app saves the bytes that run is about to overwrite —
[Backup and recovery](docs/backup-and-restore.md).

Whether a reset can happen over the network is the printer's decision, not a setting — see
[the write gate](docs/network-printers.md#the-write-gate). Where a printer refuses, the app says
which refusal it was rather than failing obscurely.

Protocol findings, firmware-specific behaviour and recovery details are recorded in
[Field notes](docs/field-notes.md).

## Build from source

For development, run the app with Gradle:

```bash
./gradlew run
```

For UI development, start the app with Compose Hot Reload instead:

```bash
./gradlew hotRun --auto
```

Saving a Kotlin file recompiles and reloads the affected UI while keeping compatible state. Use the
hot-reload toolbar's reset/restart action after changes to startup, USB/network transports or other
long-lived resources.

Build an installer for the machine you're on (dmg / exe / deb):

```bash
./gradlew packageDistributionForCurrentOS
```

Linux releases also include portable x86_64 and arm64 AppImages, which run without installation.
The headless self-check, USB and network probes and restore tool are in
[Command line](docs/command-line.md).

## Documentation

[**docs/**](docs/README.md) — the technical detail behind all of the above.

| | |
|---|---|
| [Troubleshooting](docs/troubleshooting.md) | Where things usually stop, in order — starting with the printer the OS won't let go of |
| [Field notes](docs/field-notes.md) | What worked and what didn't against real hardware, including the wrong turn that damaged a printer |
| [Network printers](docs/network-printers.md) | SNMP identity, the command passthrough, the write gate, refusals, `netProbe` |
| [USB connections](docs/usb-connection.md) | libusb, claiming the interface, per-platform remedies |
| [Backup and recovery](docs/backup-and-restore.md) | Snapshots, comparison, restoring, where a restore may land |
| [Counter history](docs/counter-history.md) | The local live-read journal, fill rates, reset handling and projections |
| [Counter database](docs/counter-database.md) | The two data files, model capabilities, overlays, resyncing |
| [Measuring a maximum](docs/calibration.md) | Where a percentage comes from, and how to contribute one |
| [Printers not in the database](docs/inspect.md) | The read-only Inspect tab |
| [Preferences](docs/preferences.md) | `preferences.json`, window placement, history recording, the update check |
| [Command line](docs/command-line.md) | The headless tasks behind the window: `diagnose`, `restore`, the probes |
| [Architecture](docs/architecture.md) · [Implementation notes](docs/implementation-notes.md) · [Tests](docs/testing.md) · [Formatting](docs/formatting.md) · [Builds and releases](docs/releases.md) | Working on the app itself |

## Credits

**Protocol** — ported from [RxNaison/Epson-Waste-Reset](https://github.com/RxNaison/Epson-Waste-Reset)
(C++, [Apache-2.0](LICENSES/Apache-2.0.txt)). The packet framing, the key handling and the reset
sequence all come from there.

**Printer data** — from [reinkpy](https://codeberg.org/atufi/reinkpy) (AGPL-3.0), whose maintainers
have collected counter layouts and write keys for far more models than any one household could test.
A [scheduled workflow](.github/workflows/sync-printer-data.yml) re-fetches their `epson.toml` every
month, converts it into the two JSON files this app ships, runs the test suite and a dry run against
the result, and opens a pull request listing the models that moved — so the database keeps up with
theirs without anyone hand-editing it. See [Counter database](docs/counter-database.md).
