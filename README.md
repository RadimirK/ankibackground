# Anki Background

[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](app/build.gradle.kts)
[![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white)](app/src/main/java/com/ankibackground)

An Android app for reviewing Anki cards by ear. Listen to a prompt, reveal the answer, then grade it with the volume buttons while your screen stays off. FSRS-6 schedules the next review.

[Руководство на русском](docs/guide.md) · [Report an issue](https://github.com/RadimirK/ankibackground/issues)

![Library, answer card, and settings in Anki Background](docs/screenshots/interface.png)

## Features

- Use the volume buttons to reveal, grade, or replay a card. Short presses and long presses can be mapped separately.
- Study offline with deck recordings or speech generated on your device. Start as soon as the first eligible card is ready.
- Set daily limits, FSRS parameters, learning steps, and audio field order for each deck.
- Import existing review history from compatible Anki exports. Back up decks, schedules, settings, and audio to a ZIP file.

## Supported decks

The importer supports these note types. Bring your own `.apkg` export.

| Deck | Prompt | Answer |
| --- | --- | --- |
| DE1K v1.0.1 | German word | English definitions, then a German example |
| MvJ Kaishi 1.5 (MvJ Listening) | Japanese word and example | Recorded English explanation |

If your export contains only `collection.anki21b`, export it again with Anki’s older-version compatibility option enabled.

## Getting started

With JDK 17 or 21, Android SDK Platform 35, and a connected Android 8.0+ device with USB debugging enabled:

```sh
git clone https://github.com/RadimirK/ankibackground.git
cd ankibackground
./gradlew :app:installDebug
```

1. Open the app and tap **Choose .apkg file** to import a supported deck.
2. **Kaishi** comes with recorded audio. For **DE1K**, install an offline English voice in Android’s text-to-speech settings, then open **Settings → Audio**, tap **Check voices**, and choose **Prepare offline audio**.
3. Tap **Start session**. For screen-off controls, enable **Use volume keys during sessions** under **Settings → Hardware volume keys** and grant the accessibility permission. By default, volume up reveals the answer or grades it **Good**, volume down grades it **Again**, and holding either button replays the audio.

## Development

The app uses Kotlin, Jetpack Compose, Room, and Media3. Run the unit tests and build a debug APK with the Gradle wrapper:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`. For more checks, see the [import and queue tests](docs/guide.md#проверки) and the [device testing guide](docs/device-tests-1.0.6.md) (both in Russian).
