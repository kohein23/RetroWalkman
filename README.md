# Retro Walkman

80s cassette-player style music player for Android (Kotlin, min SDK 24, target 35).

## Build
Push to GitHub; `.github/workflows/build.yml` runs `gradle assembleDebug` and uploads the APK.
Locally: JDK 17, Android SDK 35 and Gradle 8.10.2, then `gradle assembleDebug`.
The wrapper jar and `gradlew` scripts are not included; run `gradle wrapper` to create them.

## Use
- Tap a song to play. Hold a song to add it to a playlist (or remove it inside one). Hold a playlist to delete it.
- REW / FF: tap for 10 s, hold to wind.
- Drag the orange dial up/right or down/left for volume.
