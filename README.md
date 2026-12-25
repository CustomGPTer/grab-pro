# Grab Pro 1.0.7: source code

Grab Pro is a free Android app that saves videos, music, pictures and files from the pages you visit, with its
own ad-blocking browser, subscriptions, an editor and an encrypted vault. No adverts, no analytics, no accounts.
Download the app at [torusapps.com/grab-pro](https://torusapps.com/grab-pro/).

This is the app's source code, published under the GNU General Public License version 3 (see LICENSE).

## Building

- Android SDK with platform 36 and build-tools 36, JDK 17 or later, Gradle 8.14.
- `gradle :app:assembleRelease`. Release signing reads `keystore.properties` (not included); without it, build
  `:app:assembleDebug`.
- `tools/build_filters.py` rebuilds the built-in blocking lists in `app/src/main/assets`.

## What's inside

- Kotlin and Jetpack Compose, minimum Android 10 (API 29), target Android 16 (API 36), 64-bit ARM.
- Download engine: yt-dlp with FFmpeg and aria2c, through
  [youtubedl-android](https://github.com/yausername/youtubedl-android) (GPL-3.0), and
  [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPL-3.0), which is tried first for
  the video sites it knows, with yt-dlp as the backup.
- Player: AndroidX Media3 (Apache-2.0) with the Jellyfin FFmpeg decoder, and libVLC for every other format.
- Blocking lists: built from EasyList and EasyPrivacy (GPL-3.0 / CC BY-SA 3.0) and the
  StevenBlack hosts list (MIT).
- Password strength: zxcvbn (MIT). Font: Manrope (SIL Open Font License, see `app/src/main/assets/licences`).
- Vault and app lock: Argon2id key wrapping and AES-GCM, with keys sealed by the phone's security chip.

Developed by Jonathan Jackson. Questions: hello@torusapps.com
