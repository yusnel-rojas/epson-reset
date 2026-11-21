# Printer profiles

Most printers behave alike, and the app treats them alike. A **profile** is where one printer, one
series or one whole product line is allowed to differ — without an `if` in the shared code.

`profile/PrinterProfile.kt` is the generic behaviour: every hook in it delegates to the shared
protocol code. A printer that deviates gets a subclass overriding only what is different, plus one
line in `profile/PrinterProfiles.kt`. Nothing else changes, because the screens and the command-line
tools ask the profile rather than the protocol code.

## What can differ

| Area | Member | Hooks |
|---|---|---|
| Ink levels | `ink` | `fromStatus`, `isLow`, `colourName`, `percent` |
| Ink pad levels | `pads` | `wasteLevelMeans`, `interpret`, `percentFull`, `isNearlyFull`, `specs`, `read`, `decode` |
| Errors | `errors` | `readStatus`, `parseStatus`, `describe`, `describePlain`, `busy`, `explainRefusal`, `maintenanceBlockedReason` |
| Maintenance jobs | `maintenance` | `operations`, `controlPacket`, `remoteParameters`, `remoteSequence`, `run`, `runOnControlChannel`, `alignmentPatterns` / `Choices` / `Save` |
| Pad reset | `reset` | `sequence`, `writes`, `readPacket`, `options`, `isWriteAccepted`, `isWriteRejected`, `execute`, `needsPowerCycle` |

## Adding one

Write the class. Override the area, and inside it only the hook that differs:

```kotlin
/** Reports a maintenance box's level as the room left in it, not as how full it is. */
class Et2820Series : PrinterProfile() {
    override val name = "ET-2820 series"

    override val pads = object : PadLevels() {
        override val wasteLevelMeans = PrinterMib.LevelMeaning.REMAINING
    }
}
```

Register it in `PrinterProfiles.RULES`:

```kotlin
private val RULES: List<Rule> = listOf(
    Rule.series("ET-2820") { Et2820Series() },
)
```

That is all. A profile can extend another profile, so a series inherits its line's behaviour and a
model its series'.

## Which profile a printer gets

| Rule | Matches |
|---|---|
| `Rule.model("ET-2825")` | that exact model |
| `Rule.series("ET-2820")` | names that extend it, and names differing only in the final digit — ET-2820 … ET-2829, or anything calling itself "ET-2820 Series" |
| `Rule.line(Regex("^ET-"))` | a whole product line, by pattern |

The most specific rule wins: model, then series, then line, then generic. Two names are tried — the
database model and what the printer calls itself — and both are tried at each scope before a wider
one is considered, so a unit's own rule is not lost because the printer reported its family name.
Names are compared without the maker, without case, and without a trailing "series".

The rule list ships empty. Every printer is generic until one is shown not to be.

## Keeping the seam whole

`ProfileSeamTest` fails when a file under `ui/` calls the protocol objects directly
(`SequenceGenerator.generate`, `Executor.execute`, `Maintenance.runInRemoteMode`,
`StatusText.error`, `CounterReader.readAll`, …), since such a call would ignore the printer's
profile. Three places stay generic on purpose, because they run before any model is known: the D4
handshake in `probe/DeviceInspector`, discovery, and the refusal note inside `net/SnmpTransport`.
