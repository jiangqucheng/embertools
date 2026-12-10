# embertools

A modular, **no-root** toolkit for reclaiming Amazon Fire tablets: replace the
launcher, strip Amazon apps, block ads, stop forced updates. ADB only; no
bootloader unlock, no `/system` changes.

> **Status: early, tested on exactly one device** (Fire HD 10 2019 / KFMAWI,
> Fire OS 7.3.3.1). It targets **Fire OS 7** (Android 9). Everything else is
> untested; see [Help wanted](#help-wanted).

## Why

Fire Toolbox is Windows-only and closed; Fire-Tools is effectively unmaintained
and its launcher method no longer works on current Fire OS 7. embertools' headline
trick: it makes a third-party launcher the **instant** default on locked Fire OS 7
by registering a tiny helper as the device's *assistant*, which grants it the
same "launch over anything" exemption assistants get. That sidesteps the 5-second
post-Home app-switch lock that makes every LauncherHijack-style tool feel broken.

## Install

```bash
git clone https://github.com/OWNER/embertools && cd embertools
pipx install .        # or: pip install --user .
```

Requirements on your computer:
- `adb` (Android platform-tools) on PATH
- a JDK 17+ (only for mods that build a helper APK, e.g. `launcher_swap`).
  The Android build-tools are downloaded automatically into `~/.embertools/`.

On the tablet: Settings, Device Options, Developer Options, **USB debugging** on.

## Use

CLI (primary):

```bash
python3 main.py list                  # what's available for your tablet
python3 main.py apply                 # interactive picker
python3 main.py apply launcher_swap --launcher nova --reboot
python3 main.py apply ota_block debloat private_dns keyboard --yes
python3 main.py status
python3 main.py revert                # interactive: pick what to undo
python3 main.py revert all
python3 main.py install path/to/app.apk path/to/splits.apkm
```

(If installed with `pipx`/`pip`, the `embertools` command is equivalent to
`python3 main.py`.)

GUI (work in progress):

```bash
python3 main.py --ui                  # opens the GUI in a window
```

`launcher_swap` downloads the launcher for you if it isn't installed
(open-source ones from F-Droid, others from APKPure). You can also install it
yourself first from the Play Store or APKMirror.

## Mods

Built and tested against Fire OS 7 (Fire HD 10 2019).

| mod | what it does | risk |
|---|---|---|
| `ota_block` | block automatic Fire OS updates (**run first**) | medium |
| `debloat` | disable Prime Video, Alexa, Silk, Kindle, lock-screen ads, ... | low |
| `private_dns` | system-wide ad/tracker blocking via Private DNS | low |
| `launcher_swap` | third-party launcher as instant default (builds a helper APK) | low |
| `keyboard` | install a real keyboard (HeliBoard, FlorisBoard, ..., or Gboard), set it default, fix the stray iWnn CJK setup | low |

Every mod is idempotent and has `revert`. State is tracked per device in
`~/.embertools/state/<serial>.json` and mirrored to the tablet.

Mods may implement `verify(ctx)` for a post-apply hardware self-check;
`launcher_swap` uses it to press Home and confirm the target launcher appears.

`install` is also available from the CLI and GUI for regular APKs, split-APK
archives (`.apkm` / `.xapk` / `.apks`), and directory batches.

## How `launcher_swap` works

1. A small `AccessibilityService` starts your launcher whenever the Fire launcher
   comes forward.
2. The helper is also set as `voice_interaction_service`. Android's
   `VoiceInteractionManagerService` then adds its uid to
   `ActivityManagerService.mAllowAppSwitchUids`, exempting it from
   `APP_SWITCH_DELAY_TIME` (the 5s lock after Home). Redirect drops from ~4.5s to
   ~150ms; the Fire launcher never renders.

On the tablet, the helper keeps an ongoing notification, **Home → _launcher_**:

- Tap it to open the **Home picker**, which lists every installed app that
  registers a Home screen (a launcher, or e.g. Home Assistant in launcher mode)
  and the stock **Amazon launcher**. The picker is also in the app drawer.
- **Every switch asks for a password**, set on the tablet before the first
  switch (salted PBKDF2; 5 wrong tries lock it for 60 s). While the Amazon
  launcher is the target the redirect stands aside.
- Expand the notification for **Back to _previous launcher_**, the way out if
  the current Home app misbehaves; it asks for the password too. The
  notification shade still opens over full-screen apps.
- If the target can't be started (uninstalled, say), Home falls back to the
  previous launcher instead of staying on the Fire launcher.
- **It recovers when the helper is killed.** On a low-memory tablet the
  system can kill the Home app and the helper together (or restart
  system_server); the Fire launcher is then in front by the time the helper is
  back. When it reconnects, and whenever the Fire launcher is in front and
  changes (Home pressed on it, say), the helper brings the target back.
- **Keep in front** (a picker row and a notification action) is for a Home app
  used as a kiosk, e.g. a Home Assistant dashboard: while it is on, any other
  app that comes to the front is replaced by the target within a few seconds
  (a 2 s check backs up the window events). The notification shade, system
  and permission dialogs, the keyboard and the picker stay usable. Turning it
  off asks for the password. It is off by default, since a launcher's job is
  to open other apps.
- **It repairs itself after a Fire OS update.** An update resets the two
  settings the redirect needs, which sends Home back to the Fire launcher.
  `apply` grants the helper `WRITE_SECURE_SETTINGS` (`pm grant`), so it puts
  them back at boot and whenever the picker opens. Without that grant the
  picker says what is off: it links to Accessibility settings to turn the
  service back on (under Services, at the bottom), and says to re-run `apply`
  for the assistant role, which only ADB can set.

Over ADB nothing needs the password, which is the way back if it is forgotten,
even from a full-screen Home app:

- `apply launcher_swap --launcher <pkg>/<activity>` switches Home at once: a
  target set with `apply` wins over a choice made on the tablet. Any `apply`
  also turns off **Keep in front**.
- `adb shell pm clear <helper>` deletes the password (and the tablet-side
  choices; Android also drops the accessibility service on clear), then re-run
  `apply launcher_swap`.

`am start -n <helper>/<helper>.PickerActivity --es pick <pkg>/<activity>` opens
the password prompt for one launcher.

Side effects: the long-press-Home / assist gesture does nothing while active; a
Fire OS update resets the settings (the helper puts them back, see above; or
re-run the mod). `revert` clears everything
and uninstalls the helper.

Helper source: [`shared/launcher_swap/helper/`](embertools/shared/launcher_swap/helper).
No APK is shipped; it's built on your machine (Gradle-free: aapt2 + javac + d8 +
apksigner, with a persistent debug key so rebuilds stay `install -r`-compatible).
The helper's package name is **randomised per machine** (`~/.embertools/helper_id`)
so a manufacturer launcher blacklist has no fixed name to match. Its label is
generic ("Device Assistant"); its one drawer entry is the Home picker.

## Contributing

**Anyone can submit a new mod via a pull request.** A mod is a directory under
`embertools/shared/<name>/` with a `mod.py` defining a `MOD` (see any existing
mod and [`docs/DESIGN.md`](docs/DESIGN.md)). Keep it idempotent, reversible, and
stdlib-only; declare which models it supports.

**Test it on a real tablet** (`apply`, check `status`, `revert`, check `status`
again), and say so in the PR with your model and Fire OS version. If you couldn't
test it on hardware, that's fine, but the PR title must start with
`[needs testing]` and say what's unverified, so it isn't merged blind.

**Adding a device:** add it to
[`embertools/models/registry.py`](embertools/models/registry.py) (keyed by the
real `ro.product.model`), then add its code to the `supported` list of the mods
you've **verified** on it. Device-specific mods go in
`embertools/models/<CODE>/<mod>/mod.py` and override the shared one of the same
name. [`AGENTS.md`](AGENTS.md) has the exact `Meta` / registry format and the
rule against widening `supported` to "make it match": don't.

If you use a coding agent to prepare a PR, see [`AGENTS.md`](AGENTS.md). The
agent must walk you through exactly what it's submitting before opening it.

## Help wanted

**This has been tested on one tablet.** If you have any other Fire tablet, please
try the mods and report back. Most of the work is running a few commands and
saying what happened; you don't need to write code:

```bash
python3 main.py list                       # does it detect your model?
python3 main.py apply debloat --yes        # then: status, revert, status
python3 main.py apply private_dns --yes    # same
python3 main.py apply keyboard --keyboard heliboard   # same
python3 main.py apply launcher_swap --launcher <yours> --reboot   # Fire OS 7
```

Then open an issue (or a PR adding your device to
[`registry.py`](embertools/models/registry.py) and the mods' `supported` lists)
with your model, Fire OS version, and what worked or broke.

- **Most wanted:** other Fire OS 7 devices (Fire HD 8 2018/2020, Fire 7 2019,
  Fire HD 10 2021). The launcher method should port there with little or no
  change.
- **Also wanted:** Fire OS 5 and 6 (2015-2018 tablets). `launcher_swap` isn't
  needed there (`pm disable-user com.amazon.firelauncher` still works), but the
  other mods should, and a simpler legacy launcher mod would be easy to add.
- **Fire OS 8** (2022+): unknown. Android 11 changed background-activity rules
  and adds a "restricted setting" gate on accessibility services. Reports
  welcome.

Used Fire tablets are $10-15 on Marketplace or free in Buy Nothing groups.

## Disclaimer

You own your tablet; this only uses documented ADB and Android APIs. But you can
still soft-brick a Fire tablet by disabling the wrong system package; `revert`
and, worst case, a factory reset are your safety nets. No warranty.
