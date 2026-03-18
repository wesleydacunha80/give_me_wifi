# Give Me Wifi

Give Me Wifi is an experimental Android app for brute forcing Wi-Fi passwords in controlled, authorized environments.

It scans nearby WPA2 and WPA3 access points, lets you choose a target network, and then starts a foreground service that iterates zero-padded 8-digit numeric passwords until a connection succeeds or the run stops with an error.

The app uses Kotlin, Jetpack Compose, Shizuku, and hidden Android Wi-Fi APIs.

## What This Project Does

- Scans nearby Wi-Fi access points on a real Android device
- Shows network details such as signal, security mode, and BSSID
- Lets you select a WPA2 or WPA3 target network
- Brute forces zero-padded 8-digit numeric passwords starting at `00000000`
- Runs the password loop in a foreground service so progress stays visible
- Uses Shizuku-backed hidden Wi-Fi APIs to perform connect and disconnect operations
- Writes detailed logs to a file that can be pulled later with ADB

## Intended Use

This project is intended for:

- brute forcing Wi-Fi passwords on networks you own or are explicitly authorized to test
- password recovery in controlled environments where you know the search space is numeric
- Android and Shizuku experimentation around hidden Wi-Fi APIs
- device-specific Wi-Fi behavior research and debugging

This repository should be treated as an experimental security testing tool. It is not a general-purpose Wi-Fi utility app.

## How It Works

At a high level, the app does the following:

1. Uses standard Android Wi-Fi scan APIs to discover nearby networks
2. Lets you pick a supported WPA2 or WPA3 target
3. Starts a foreground service when you press `Start!`
4. Normalizes Wi-Fi state once at service startup
5. Uses hidden Android Wi-Fi APIs through Shizuku to attempt authentication with a numeric password
6. Listens for Wi-Fi broadcast events to classify each attempt as:
   - successful connection
   - authentication failure
   - fatal Wi-Fi or system error
7. Stops immediately when the correct password is found or when a fatal error occurs

The current password strategy is intentionally narrow: the app tries only zero-padded 8-digit numeric passwords.

## Requirements

You will need:

- A real Android device
- Android Studio or a working Android SDK + JDK setup
- Shizuku installed on the device
- Shizuku running and authorized for this app
- Location permission enabled for Wi-Fi scanning
- Notification permission enabled on Android 13+

Notes:

- The app currently supports WPA2 and WPA3 networks only
- Hidden Wi-Fi APIs can behave differently across Android versions and OEM builds
- Because the app actively changes Wi-Fi state, wireless ADB may be disrupted while testing
- This project is designed around Shizuku in `adb shell` mode

## Running The App

1. Install and start Shizuku on your Android device
2. Grant Shizuku permission to `Give Me Wifi`
3. Install the app on the device
4. Open the app and grant the requested permissions
5. Tap `Scan Nearby`
6. Select a WPA2 or WPA3 access point
7. Tap `Start!`
8. Follow progress on the status screen or in the foreground notification

The service status screen shows the current attempt, successful code when found, service state, and any last error returned by the hidden Wi-Fi path.

## Logs

The app writes a verbose log file for each run. The log is cleared when a new service run starts.

Log path on device:

`Android/data/com.example.givemewifi/files/logs/give-me-wifi.log`

Example pull command:

```bash
adb pull /sdcard/Android/data/com.example.givemewifi/files/logs/give-me-wifi.log
```

The log includes things like:

- service start and stop
- each code being tried
- hidden Wi-Fi API diagnostics
- Wi-Fi broadcast actions received
- authentication failures
- successful connections
- fatal errors and cleanup state

## Building With Gradle

From the repository root, build the debug APK with:

```bash
./gradlew assembleDebug
```

The generated APK will be at:

`app/build/outputs/apk/debug/app-debug.apk`

You can install it with ADB using:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

If you are building on macOS using Android Studio's bundled JDK and SDK, this works well:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_SDK_ROOT="$HOME/Library/Android/sdk"
./gradlew assembleDebug
```

## Opening In Android Studio

Open the repository root in Android Studio and let Gradle sync. The project already includes the Gradle wrapper, so Android Studio should import it normally.

## Project Status

This project is experimental and intentionally low-level. It is a Wi-Fi password brute-forcing tool built on top of hidden Android Wi-Fi APIs and Shizuku, so compatibility may vary across devices and vendors.

If something behaves unexpectedly on your device, pull the log file first. Most debugging work for this project starts there.

## License

This project is licensed under the MIT License. See `LICENSE` for details.
