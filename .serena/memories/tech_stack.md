# Tech Stack

## Build
- Gradle 9.6.0 (wrapper), AGP 9.4.1, Groovy DSL build files, version catalog `gradle/libs.versions.toml`
- JDK 17 required (CI uses adoptium 17); compileSdk/targetSdk 37; minSdk 21
- App identity: `m.co.rh.id.a_jarwis`; versionCode/versionName live in `app/build.gradle` (not catalog)
- Release signing only via CI env vars: `SIGNING_KEY` (base64 keystore), `ALIAS`, `KEY_STORE_PASSWORD`, `KEY_PASSWORD`

## Language
- Java 17 (app/base/settings). EXCEPTION: `:ml-engine` uses source/target Java 1.8 — deliberate, don't "upgrade" blindly.
- Core-library desugaring (`desugar_jdk_libs` 2.1.5) enabled in ALL FOUR modules.

## Key libraries (all via catalog)
- In-house (JitPack `com.github.rh-id`): a-provider v0.0.27 (DI), a-navigator v0.0.76 + a-navigator-extension-dialog, a-logger v0.0.4, rx-utils v0.0.3, concurrent-utils v0.0.4 (WeightedThreadPool)
- RxJava 3.1.12 / RxAndroid 3.0.2; WorkManager 2.10.5 (on-demand init); Material 1.13.0
- CameraX 1.4.2 (core/camera2/lifecycle/view, `:app` only — the live QR scanner; NO ML Kit)
- AndroidX appcompat/material/constraintlayout/drawerlayout/recyclerview/exifinterface; leakcanary-plumber 2.14
- Test: androidx.test-junit + androidx.test.runner 1.7.0 (the runner MUST stay declared explicitly in :base/:ml-engine androidTest — espresso-core used to provide it transitively until #48 removed espresso; without the explicit line the instrumentation crashes with ClassNotFoundException and connectedCheck silently reports 0 tests while exiting 0), work-testing (androidTest only); zxing core 3.5.3 is `androidTestImplementation` in `:ml-engine` ONLY (test oracle for the QR-censor effectiveness tests — must never reach the shipped APK)

## ML stack
- OpenCV 5.1.0 official Android AAR from Maven Central (`org.opencv:opencv:5.1.0`, catalog entry `libs.opencv`), consumed by `:ml-engine` directly; no local module (previously vendored 4.8.0 SDK — removed 2026-09)
- ONNX models are NOT in the APK — downloaded on demand (opaque String model ids from the engine facade accessors; the `MLEngineInstance.ModelType` catalog enum is nested PACKAGE-PRIVATE, `ModelDownloader` via `ModelDownloadWorker` resolve ids internally) into `filesDir/ml-engine/engine/**`; legacy bundled `nst_*_9.onnx` files are renamed in place by `MLEngineInstance.migrateLegacyIfNeeded` (ModelCatalog was absorbed into `MLEngineInstance` as private statics `isAvailable`/`getModelFile` + the legacy NST rename; the former `fromTheme` is STEngine's private `modelTypeForTheme`); model availability is checked through the engine facades (the app boundary speaks String ids: `MLEngineInstance.isModelAvailable(String)` + `displayNameFor`/`displaySizeFor`)
- Run via OpenCV `FaceDetectorYN`/`FaceRecognizerSF` and DNN (`STProcessor`, `PersonSegProcessor`, `DepthProcessor`, EfficientSAM/LaMa/AI-detect processors); processors cached per ModelType by `MLEngineInstance`
- `AIImageDetectProcessor` runs the AI_IMAGE_DETECT model: 384x384 input (shortest-edge resize 440 + center crop, CLIP-normalized), single logit → pFake = sigmoid(logit); an unparseable graph fails fast with the IllegalStateException contract at construction (readNetFromONNX returns an EMPTY net as its silent failure form; the guard lives in the shared `NetProcessor` base constructor which all 9 DNN processors extend — the old classic-engine silent-fallback claim is stale since the 5.1.0 migration)
- `DepthProcessor` runs DEPTH_ESTIMATION (Depth Anything V2 Small fp32 ~99MB): aspect-preserving lower-bound ≥518/multiple-of-14 bicubic input, manual ImageNet normalization, 3-D (1,H,W) output blob extracted via reshape (NEVER imagesFromBlob/bulk n-dim get), disparity-like map normalized to 0..1 closeness + post-resize clamp — full facts in `ml-engine/core`
- QR features (censor/scanner) use the in-box `org.opencv.objdetect.QRCodeDetector` — no model file at all

## CI (.github/workflows)
- `gradlew-build.yml`: `./gradlew build` on push/PR → master
- `android-emulator-test.yml`: `connectedCheck`, matrix api-level 26/31 on `ubuntu-latest` (KVM, emulator-runner v2.38, plain script — no heap hacks); failing jobs upload the connected test reports as artifacts (`androidTest-results-<api>`)
- `android-release.yml`: on tag `v*` → build, GitHub Release with debug+release APKs + `app/build/changelog.txt` (generated from fastlane changelog, see `task_completion`)
