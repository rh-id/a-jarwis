# Jarwis — Project Core

On-device Android AI utility app (GitHub `rh-id/a-jarwis`, branch `master`). Features: face blur, neural style transfer (5 themes), portrait mode (PP-HumanSeg background blur/remove), QR censor editor + live QR scanner, Magic Eraser (EfficientSAM+LaMa object removal), AI image detector (CommunityForensics), Photo Restore (NAFNet deblur + Swin2SR 4x upscale, 64-bit only), manual redact brush, Photo Filters (26 no-download OpenCV effects + Original passthrough), metadata cleaner (EXIF summary + lossless strip + honest GPS states), image utilities (no-download compress/resize/convert/crop/rotate multi-image editor with a size preview, issue #42), editor-wide undo/redo and cancellable long operations (every editor progress dialog offers cancel, redo next to undo in all editors with an edit history), settings/theming (Material You dynamic colors). Package root `m.co.rh.id.a_jarwis` (app sources live under the `.app` subpackage `m.co.rh.id.a_jarwis.app...`; Gradle namespaces unchanged).

## Module graph (dependency direction)
- `:app` → `:base`, `:settings`, `:ml-engine` (UI entry, interactive editor pages)
- `:ml-engine` → `:base` (engines + WorkManager workers; OpenCV comes from the official Maven AAR, not a module)
- `:settings` → `:base`, `:ml-engine` (settings pages; ModelStorageManager for on-demand model download/storage UI)
- `:base` → nothing in-repo (shared infra; exposes a-provider/a-navigator/etc via `api`)

## Non-obvious invariants
- Pure Java (no Kotlin sources). minSdk 21, compileSdk 37 / app targetSdk 37, JDK 17; core-library desugaring (desugar_jdk_libs 2.1.5) enabled in ALL four modules (`:ml-engine` stays Java 1.8, see `tech_stack`).
- Two activities: `MainActivity` (singleTop, all `configChanges` declared) + `ManageSpaceActivity` (`android:manageSpaceActivity` target, storage-clearing entry) — navigation is NOT fragments/intents: a-navigator `StatefulView` pages, routes in `:base` `Routes.java`, factories registered in `NavigatorProvider`.
- DI = a-provider. Composition root: `AppProviderModule` (registers Base/Rx/Settings/MLEngine modules; NavigatorProvider registered LAST intentionally).
- ML runs synchronously in the ten editor pages (`FaceEditorPage`/`StyleEditorPage`/`PortraitEditorPage`/`LensBlurEditorPage`/`MagicEraserEditorPage`/`QRCensorEditorPage`/`PhotoRestoreEditorPage`/`BackgroundRemovalEditorPage`/`RedactEditorPage`/`PhotoFilterEditorPage`) plus `AIDetectPage` on the shared background executor with a progress-dialog busy-guard, and per-frame in `QRScannerPage` on its dedicated single-thread analyzer executor; WorkManager is only for on-demand model download (`ModelDownloadWorker`). Never run ML on main thread. Model gates (`ModelDownloadDialog` via HomeWorkflow; per-style in StyleEditorPage): FACE_DETECT (blur), NST, PERSON_SEG (portrait), EFFICIENT_SAM+LAMA (magic eraser), AI_IMAGE_DETECT (AI detect), NAFNET_DEBLUR (photo-restore deblur, gated by HomeWorkflow + the 64-bit check), SWIN2SR_UPSCALE (upscale, gated by PhotoRestoreEditorPage), DEPTH_ESTIMATION (Lens Blur — a STANDALONE whole-image home feature, restructured OUT of the portrait editor by the issue-#6 product decision; gated by HomeWorkflow before the pick, LensBlurEditorPage has no in-page gate, NO PP-HumanSeg involvement); QR features, Redact, and Photo Filters need NO model (in-box OpenCV).
- WorkManager initialized on-demand (`Configuration.Provider` on app; default initializer removed in manifest).
- Long de-facto invariants: no unit tests (androidTest only, need emulator); no lint/format config.

## Where to go next
- Module details: `app/core` (pages/editors/navigation), `base/core` (provider modules, helpers), `ml-engine/core` (engines, models, model download), `settings/core`, `ml-engine/opencv` (OpenCV integration)
- Versions/libs: `tech_stack`; code style/patterns: `conventions`; commands: `suggested_commands`; done-checklist: `task_completion`
