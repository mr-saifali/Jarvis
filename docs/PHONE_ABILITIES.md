# Phone abilities that need no model request

These run from the deterministic planner in `brain/src/planner.mjs`, so they cost
zero tokens and work even when the model is rate-limited or its quota is gone.
Every phrase below is covered by `brain/test/abilities.test.mjs`, which also
asserts that no model request was made.

| Ability | Example phrases | Action sent to the phone |
| --- | --- | --- |
| Mute / unmute / vibrate | `phone mute karo`, `awaz band karo`, `awaz chalu karo`, `vibrate mode karo` | `set_volume` |
| Set volume | `volume 40%` | `set_volume` |
| Media control | `gaana chalao`, `music roko`, `agla gaana`, `pichla song` | `media_control` |
| Quick Settings / notifications | `quick settings kholo`, `notification panel kholo` | `open_quick_settings`, `open_notifications` |
| Home / Back | `home jao`, `back jao` | `navigate_home`, `navigate_back` |
| Clipboard | `clipboard me daalo meeting 5 baje` | `copy_clipboard` |
| Settings panels | `wifi ki setting kholo`, `bluetooth settings kholo`, `awaz ki settings kholo`, `battery settings kholo` | `open_settings` |
| Flashlight | `torch jalao`, `torch bujhao` | `set_flashlight` |
| Screenshot | `screenshot lo` | `take_screenshot` |
| Find phone | `phone bajao`, `phone dhundo` | `ring_phone` |
| Lock | `lock karo`, `screen lock karo` | `lock_screen` |
| Do Not Disturb | `dnd on`, `dnd off` | `set_dnd` |
| Alarm | `alarm lagao 7 baje`, `7 baje ka alarm` | `set_alarm` |
| Timer | `timer lagao 5 minute`, `5 minute ka timer` | `set_timer` |
| Calls | `call mom` | `make_call` |

Notes:

- A verb phrase is never read as a recipient: `phone mute karo` must not become a
  call. The planner rejects recipient words such as `mute`, `karo`, `band`.
- `open_settings` panels exist for Wi-Fi, Bluetooth, sound and battery. Android
  does not allow these toggles to be flipped silently, so MARCUS opens the panel
  and reports exactly that instead of pretending it changed the setting.
- Anything that sends a message or places a call stays approval-gated.
