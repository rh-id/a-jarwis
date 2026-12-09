# Fastlane Metadata

This directory contains store listing metadata following the [fastlane supply](https://docs.fastlane.tools/actions/supply/) structure for Google Play.

## Directory Structure

```
fastlane/
└── metadata/
    └── android/
        ├── en-US/                                 # English (US) — source locale
        │   ├── title.txt                          # App title (max 30 characters)
        │   ├── short_description.txt              # Short description (max 80 characters)
        │   ├── full_description.txt               # Full store listing description
        │   ├── images/
        │   │   ├── featureGraphic.png             # Feature graphic (1024x500)
        │   │   ├── icon.png                       # App icon (512x512)
        │   │   └── phoneScreenshots/              # Phone screenshots
        │   └── changelogs/
        │       └── {versionCode}.txt              # Per-version release notes
        ├── de-DE/                                 # German
        ├── et/                                    # Estonian
        ├── fr-FR/                                 # French
        ├── id/                                    # Indonesian
        ├── is-IS/                                 # Icelandic
        ├── it-IT/                                 # Italian
        ├── nb-NO/                                 # Norwegian Bokmål
        ├── nn-NO/                                 # Norwegian Nynorsk
        ├── rm/                                    # Romansh
        └── zh-CN/                                 # Chinese (Simplified)
```

## Locale Content Policy

- **Descriptions** (`short_description.txt`, `full_description.txt`): translated per locale.
- **Changelogs**: translated into each locale's language.
- **Images**: `icon.png` and `featureGraphic.png` are identical copies of the en-US images; `phoneScreenshots/` are captured per locale in that locale's language (see Screenshots).
- **AI-generated assets**: any AI-generated store asset (image or text) must be disclosed/marked as AI-generated per store policy. The current screenshots are raw emulator captures and the feature graphic/icon are composed from own assets, so none of the shipped assets are AI-generated.

## Screenshots

Each locale ships 6 phone screenshots (1080×1920, raw emulator captures):

1. `1.png` — Home screen with the 10-tile feature grid
2. `2.png` — Blur Face editor: face detected (red box) and blurred
3. `3.png` — Neural Style Transfer editor with Mosaic applied
4. `4.png` — Remove Background: ISNet subject cutout result
5. `5.png` — AI Image Detector: on-device AI-generated-probability score card
6. `6.png` — Photo Restore: NAFNet deblur result

Shots 1/2/3/4/5 are captured on the API 26 Pixel AVD; shot 6 on a 64-bit AVD (Photo Restore requires 64-bit devices).

Capture method per locale: switch the Android system locale (Settings provider
`system_locales` + zygote restart, requires `adb root`), then drive the app
(Blur Face → pick `/sdcard/Pictures/face_sample.jpg`; Apply Neural Style
Transfer → pick `style_sample.jpg` → Mosaic tile) and take `adb exec-out
screencap -p` captures after each screen settles. Copy each locale's results
into its `images/phoneScreenshots/`. Locale tags must be BCP47 with dashes
(e.g. `de-DE`, not `de_DE`, which silently fails), and a short delay is needed
between the settings write and the framework restart.

## How Changelogs Work

Changelog files are named by `versionCode` (e.g., `15.txt` corresponds to `versionCode 15` in `app/build.gradle`). The Gradle build (`app/build.gradle`) copies `metadata/android/en-US/changelogs/{versionCode}.txt` to `app/build/changelog.txt` for the in-app changelog.

## How to Update for a New Release

1. Bump `versionCode` and `versionName` in `app/build.gradle`
2. Create a new changelog file: `metadata/android/en-US/changelogs/{newVersionCode}.txt`
3. Copy the new changelog file into every other locale's `changelogs/` folder, translated into that locale's language
4. Update `full_description.txt` or `short_description.txt` if features have changed, and translate the change into every locale
5. Replace screenshots in `images/phoneScreenshots/` if the UI has changed, and copy them to every locale

## References

- [fastlane supply documentation](https://docs.fastlane.tools/actions/supply/)
- [fastlane Android setup guide](https://docs.fastlane.tools/getting-started/android/setup/)
- Original reference: https://gitlab.com/-/snippets/1895688
