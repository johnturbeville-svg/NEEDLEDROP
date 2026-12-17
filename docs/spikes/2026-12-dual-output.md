# Spike: dual output + lock-screen volume keys

Device: Samsung Galaxy Z Fold 8 Ultra — Android / One UI version: ____
Speaker (Bluetooth): ____   Headphones (USB-C or adapter): ____

Install `needledrop-spike.apk` (GitHub → Actions → latest `ci` run → Artifacts). Allow "install unknown apps" when asked.

## Test 1: list devices
Connect the Bluetooth speaker and the USB-C headphones, tap **1**. Paste the list here:

```
```

## Test 2: two outputs at once
Tap **2**. PASS = low tone only from the speaker AND high tone only in the headphones.

- Result (PASS / FAIL / what you heard): ____
- "actually routed to" lines from the screen: ____

## Test 3: volume keys with screen locked
Tap **3**. Press volume up/down unlocked; then lock, press a few times, unlock and read the log.

| Situation | Keys changed the 0–100 value? |
|---|---|
| Unlocked, unfolded | |
| Unlocked, folded (cover screen) | |
| Locked, unfolded | |
| Locked, folded | |

## Conclusion (filled in by Claude)
