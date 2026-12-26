# Reel Dial

Uses the dial on a CMF Buds Pro 2 case to control Instagram Reels on Android 8 or newer. No root.
Off until you switch it on. Even then it only takes the dial while Instagram is open and Bluetooth
audio is connected.

| Dial | In Instagram, when on |
|---|---|
| Press | next reel |
| Double press | like (double tap, so it never unlikes) |
| Triple press | previous reel |
| Turn | back or ahead 5% of the reel per click |
| Quick twist there and back | open comments; then turn, or double / triple press, to scroll them, and press to close |
| Hold | 2x on, hold again for off (optional, see below) |

## How it works

- `DialService` reads the dial. Presses are media buttons, so it keeps a media session and plays
  silence to receive them. Turns are volume changes, so it watches the volume and puts it back.
  It only runs while the dial is in use.
- `ReelService` is the accessibility service. It decides when to take the dial, finds the progress
  bar and touches the screen.
- `Finger` turns presses and turns into touches. `VolumeDial` turns volume changes into clicks.
  `Twist` spots the quick twist that opens comments, and
  `CommentSigns` works out how to tell that they're open. All four are plain Kotlin with unit tests.
- `HoldActivity` receives a hold. It is disabled until "Use press and hold for 2x" is on.
  When Reel Dial isn't in use, it passes the hold on to the normal assistant.

## Limits that come from the buds or Android

- The buds say when a hold starts but not when it ends, so 2x switches on and off.
- After a hold, Android ignores another for about 5 seconds. A click ends 2x at any time,
  by going to the next reel.
- The buds send at most about 3 turn clicks a second and wait to tell a press from a double press.
- The buds report a turn only as a volume change, so the volume moves one step for a moment before
  Reel Dial puts it back. Android also shows its volume slider, and an app can't hide it.
- If the buds won't go back to the old volume, Reel Dial stops using turns and leaves them to the
  volume. Double and triple presses still scroll comments. "Use turning" switches it on again.

## Build

    ./gradlew testDebugUnitTest assembleRelease

The debug build skips the Bluetooth check so it can be tested without the buds.

New versions only install over an old one if both are signed with the same key. The key isn't in
this repository. To use yours, put it in `app/` and create `keystore.properties` next to this file:

    storeFile=reel-dial.keystore
    storePassword=...
    keyAlias=...
    keyPassword=...

Without that file, the app is signed with your computer's Android debug key.
