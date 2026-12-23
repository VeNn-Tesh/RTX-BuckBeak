# RTX BuckBeak

Unofficial community companion app for the **TVS Apache RTX 300** (Android 12+, arm64).

> Not affiliated with or endorsed by TVS Motor Company.

## Key Features
- **Android Auto on the RTX 300 cluster** — auto-wakes on ignition, streams steady 9 fps (or 15 fps) over Wi-Fi with the phone screen off, no-audio passthrough so music/calls stay on Bluetooth intercoms or earbuds.
- **Pre-Flight Check startup intro (5.5 s)** — live `ODO`, `FUEL`, `RANGE`, `TYRES`, and `BATTERY` checks with green/yellow/red status marks and a split-shutter wipe into Android Auto.
- **Customizable AA overlays** — live `416×320` crop editor, vertical RPM edge bar, big 1-decimal floating stat widget, and interactive Cluster Demo mockup.
- **Handlebar controls & safety** — instant Play/Pause (`Hold Down`), Next (`Hold ENT`), Previous (`Hold Return`), 6-row Recent Calls list (`Hold Return ×2`), indicator left-on reminder (beep + voice + flashing cluster banner), and service/temp/tyre/battery alerts.
- **Ride Calendar & Refuel Tracking** — monthly ride/refuel calendar, full-screen Day Page with speed-synced multi-ride map replay, per-day and per-ride `km/L`, eco-speed-colored Ride Reports, and full-screen Refuel Details.
- **Dash & Export** — live/last-saved bike vitals, `Since refuel` / `Avg since refuel` / `Last refuel`, parked GPS pin, one-zip data export, and shareable debug logs.

## Build Setup
1. Open the project in Android Studio (JDK 17, `compileSdk 35`, `minSdk 31`).
2. `app/sage-debug.keystore` is gitignored — either provide your own keystore in `app/build.gradle` or switch `debug` back to Android Studio's default debug signing config.
3. Optional keys (Ola Maps, Google Navigation SDK) are entered in **Settings** at runtime and stored only in `SharedPreferences` — no API keys are checked into this repo.
4. Build with `:app:assembleDebug`.

## First-Time Phone Setup
1. Allow Bluetooth, Nearby Wi-Fi, Notifications, and Location prompts.
2. **Settings → Auto connect → Pair bike** and **Allow GPS → Allow all the time**.
3. **Settings → Calls and music** → grant Phone & Notification access.
4. **Settings → Tools & Diagnostics → Battery: Unrestricted**.
5. In **Android Auto** settings: tap **Version** 10 times → `⋮` → **Start head unit server** (repeat after a phone reboot). Turn off *Start music automatically* if riding without a Bluetooth headset.
6. Match **Service reminder**, **Tyre low PSI**, and **Engine temp check** to your bike.

## Note on `identity_pw.p12`
The head-unit TLS certificate (`app/src/main/assets/identity_pw.p12`) is only used locally to handshake with Android Auto's developer head unit server on `127.0.0.1:5277`. Verify licensing/redistribution rules before publishing any public repo or release.
