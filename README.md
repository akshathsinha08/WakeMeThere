# Wake Me There

An Android app that wakes you up before your stop. Built for overnight train, bus and flight journeys.

## How it works
1. Tap the map to drop a pin on your destination.
2. Pick a mode: Train, Flight, Bus / Car, or Custom.
3. Tap **Start alarm** and lock your phone.
4. The app tracks your live GPS and speed, estimates your arrival time, and rings a loud alarm with a spoken message and vibration, even through headphones, before you arrive.

## Why time-based alerts?
A fixed radius doesn't work across travel modes. A train at 100 km/h covers 5 km in about 3 minutes, so the alert uses **estimated time to arrival** (with a distance radius as a backup).

## Tech
- Kotlin, Android foreground service
- Google Fused Location Provider
- OpenStreetMap via osmdroid (no paid map APIs)
- Android Text-to-Speech and alarm audio stream

## Install
1. Download the APK from the [Releases](../../releases) page.
2. Allow installs from your browser/file app when asked, then install.
3. Allow **Precise location** and notifications.
4. Turn off battery optimization for the app (Settings → Apps → WakeMeThere → Battery → Unrestricted), or your phone may stop it while the screen is off.

## Status
Early version, tested on my own phone. Please keep a normal alarm as backup. Bug reports with your phone model are very welcome.


## Author
Akshath Sinha, first-year B.Tech CSE student at ITER, SOA.