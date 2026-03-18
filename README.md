# Give Me Wifi

Give Me Wifi is an experimental Android app built with Kotlin and Jetpack Compose for testing nearby Wi-Fi networks and running a foreground connection loop with Shizuku-backed hidden Wi-Fi APIs.

The app can scan nearby access points, let you pick a WPA2 or WPA3 network, and then start a foreground service that tries numeric passphrases in sequence while showing live progress in the app and in the notification shade.

## What It Does

- Scans nearby Wi-Fi access points on a real Android device
- Shows available networks and basic details like signal, security mode, and BSSID
- Lets you select a WPA2 or WPA3 network and start a connection loop
- Runs the loop in a foreground service so progress stays visible while the app is backgrounded
- Uses Shizuku plus hidden Wi-Fi APIs for privileged connect/disconnect operations
- Writes detailed logs to a file that can be pulled later with ADB

## How It Works

At a high level, the app does the following:

1. Uses normal Android Wi-Fi scan APIs to discover nearby networks
2. Lets you choose a supported target network
3. Starts a foreground service when you press `Start!`
4. Uses Shizuku-backed hidden Wi-Fi APIs to attempt a connection
5. Listens for Wi-Fi broadcast events to determine whether the attempt:
   - connected successfully
   - failed due to authentication
   - failed due to another Wi-Fi or system error
6. Stops when the correct password is found or when a fatal error occurs

The current loop uses zero-padded numeric passwords starting at `00000000`.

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

## Running The App

1. Install and start Shizuku on your Android device
2. Grant Shizuku permission to `Give Me Wifi`
3. Install the app on the device
4. Open the app and grant the requested permissions
5. Tap `Scan Nearby`
6. Select a WPA2 or WPA3 access point
7. Tap `Start!`
8. Follow progress on the status screen or in the foreground notification

The service status screen shows the current attempt, service state, and any last error returned by the hidden Wi-Fi path.

## Logs

The app writes a verbose log file for each run. The log is cleared when a new service run starts.

Log path on device:

`Android/data/com.example.givemewifi/files/logs/give-me-wifi.log`

Example pull command:

```bash
adb pull /sdcard/Android/data/com.example.givemewifi/files/logs/give-me-wifi.log
```

The log includes things like:

- service start/stop
- each code being tried
- hidden Wi-Fi API diagnostics
- Wi-Fi broadcast actions received
- authentication failures
- connection success or fatal errors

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

This project is experimental and intentionally low-level. It relies on hidden Wi-Fi APIs and Shizuku, so compatibility may vary across devices and vendors.

If something behaves unexpectedly on your device, pull the log file first. Most debugging work for this project starts there.

## License

This project is licensed under the MIT License. See `LICENSE` for details.
