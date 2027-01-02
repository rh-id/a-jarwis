# Jarwis

![Languages](https://img.shields.io/github/languages/top/rh-id/a-jarwis)
![Downloads](https://img.shields.io/github/downloads/rh-id/a-jarwis/total)
![GitHub release (by tag)](https://img.shields.io/github/downloads/rh-id/a-jarwis/latest/total)
![Release](https://img.shields.io/github/v/release/rh-id/a-jarwis)
![Android CI](https://github.com/rh-id/a-jarwis/actions/workflows/gradlew-build.yml/badge.svg)
![Release Build](https://github.com/rh-id/a-jarwis/actions/workflows/android-release.yml/badge.svg)
![Emulator Test](https://github.com/rh-id/a-jarwis/actions/workflows/android-emulator-test.yml/badge.svg)

The power of AI in the palm of my hands!

This is AI utility app for Android device, it basically uses AI model directly on-device to help on performing some tasks.  

## Features
### Face Blur
<ul>
    <li>Detect and add blur effect on people face and export the result to gallery</li>
    <li>Detect and select which face to be blurred and export the result to gallery</li>
</ul>

### Neural Style Transfer
<ul>
    <li>Select neural style transfer theme to apply to the image(s) and export the result to gallery.
        (Themes: Mosaic,Candy,Rain Princess,Udnie,Pointilism)
    </li>
</ul>

### Background Blur & Removal (Portrait Segmentation)
<ul>
    <li>Pick a photo and segment the human inside it with the on-device PP-HumanSeg model
        (downloaded on demand)</li>
    <li>Blur everything except the person for a bokeh/portrait effect</li>
    <li>Cut the person out with a fully transparent background</li>
    <li>Remove mode exports a PNG preserving the alpha channel; blur mode exports the usual JPEG</li>
</ul>

### Lens Blur (Depth-Aware Bokeh)
<ul>
    <li>A standalone home feature with its own tile: instead of a binary person cutout, a
        continuous monocular depth map (Depth Anything V2 Small, downloaded on demand) scales
        the blur per pixel across the whole image, so far content blurs progressively and near
        content stays sharp — no hard cutout edges around hair or glasses</li>
    <li>Pure depth on ANY photo, no person logic at all: landscapes, food, product shots and
        portraits all get the same natural depth falloff</li>
    <li>Adjustable blur strength (1..5) with a live preview; the saved full-resolution image
        reuses the cached depth map, so preview and save agree</li>
    <li>Exports JPEG; the depth model downloads on first use</li>
</ul>

### Remove Background (Subject Segmentation)
<ul>
    <li>A standalone home feature with its own tile and a dedicated single-image editor:
        the on-device IS-Net general-use model (downloaded on demand) segments the salient
        subject and everything else becomes fully transparent</li>
    <li>Finds the salient subject of any kind, not only people (unlike the portrait mode):
        a general-use salient-object segmenter in a remove-background-only editor with
        no mode toggle or strength slider</li>
    <li>Fixed 1024x1024 model input (aspect-distorting resize, no letterbox) producing a
        soft alpha mask; an interior-hardening pass re-solidifies translucent areas on
        low-contrast subjects (a white shirt against a white wall) so the old background
        does not bleed through</li>
    <li>A "no clear subject" gate leaves the image untouched and shows a notice, and the
        save/share export is skipped</li>
    <li>Exports PNG preserving transparency: the preview is segmented once at a downscaled
        resolution and the mask is rebuilt at full resolution on save/share</li>
    <li>The model (~171 MB) is downloaded from the official rembg GitHub release and verified
        against a pinned SHA-256 (upstream DIS model Apache-2.0, rembg ONNX conversion MIT);
        the segmentation processor is released when the editor closes (its inference retains
        a ~1 GB native workspace)</li>
</ul>

### Magic Eraser (Object Removal)
<ul>
    <li>Pick a photo and paint brush strokes over the object to remove, then press
        Detect object to segment it with the on-device EfficientSAM model
        (downloaded on demand)</li>
    <li>The segmented object is inpainted away with the on-device LaMa model so the
        background fills the hole</li>
    <li>Multiple erases per photo (adjust the strokes and re-detect, undo/redo/reset for
        the current marking), the full resolution result is rebuilt on save/share</li>
</ul>

### QR Code Censor
<ul>
    <li>Pick one or more photos and every detected QR code is outlined — tap a code to toggle
        its censor blur, then export the result to gallery</li>
    <li>Uses OpenCV's <code>QRCodeDetector</code> running in-box, so no AI model download is
        needed</li>
    <li>Reuses the face editor's blur controls: ellipse or square shape with strength 1..5
        (per-image <code>BlurConfig</code>)</li>
</ul>

### Photo Filters
<ul>
    <li>A standalone home feature with its own tile and a dedicated single-image editor:
        27 whole-image filters powered entirely by the in-box OpenCV modules — 26 effects
        plus an Original passthrough tile, no AI model download needed, everything works
        fully offline</li>
    <li>The photo-module five: Sketch (pencil sketch), Cartoon (stylization), Smooth
        (edge-preserving filter), Enhance (detail enhancement) and Denoise (non-local means
        colored denoising)</li>
    <li>Beauty and tone looks: Beauty (bilateral softening), Punch (CLAHE on the LAB
        lightness), Glow (Gaussian bloom), Comic (bilateral colors with adaptive-threshold
        ink edges) and Vintage (warm film curve over a mildly desaturated copy)</li>
    <li>A LUT family built on per-channel tables: Noir (S-curve black and white), Sepia,
        Posterize, Solarize, Auto (gray-world white balance + auto gamma) and Sharpen
        (unsharp mask)</li>
    <li>Fun effects: Pixel Art, Thermal (false color palettes), VHS (chroma shift, scanlines
        and grain), Anaglyph 3D (red/cyan channel shift), Dither (ordered Bayer dithering,
        halftone screen at the high strengths), Fisheye (barrel remap), Kaleido (mirrored
        wedge remap), Motion blur and Tilt-shift (sharp band with blurred ramps)</li>
    <li>HDR Tone applies a single-image ACES filmic tone curve, the exposure moves with the
        strength</li>
    <li>An "Original" tile resets to the untouched photo in one tap; every filter has a
        strength slider (1..5) with a live preview and a hold-to-compare peek of the
        unfiltered original</li>
    <li>The preview composites at a capped working resolution and the filter is re-applied
        at the full resolution on save/share; saves go through the common gallery path (JPEG,
        EXIF removed) and the feature is also reachable by sharing a single image into the
        app</li>
    <li>Measured runtimes on the api36_aosp EMULATOR (x86_64 — emulator numbers, NOT
        mid-range-device numbers; a real-device measurement is still pending): at 900x1200,
        Sketch 0.44 s, Cartoon 1.14 s, Smooth 0.37 s, Enhance 0.33 s, Denoise 0.88 s;
        Denoise ~3 s on a 1600x2400 full-resolution save; the LUT/simple filters run in tens
        of milliseconds</li>
</ul>

### QR Scanner
<ul>
    <li>Live camera scanning — frames are decoded in real time on-device using CameraX
        (Preview + ImageAnalysis) with an OpenCV-backed decoder, no AI model download needed</li>
    <li>Results accumulate in a list with per-line copy, "copy all" and tappable URL links,
        and can be shared</li>
    <li>A "scan from image" option decodes a QR code from an existing gallery photo</li>
</ul>

### AI Image Detector
<ul>
    <li>Pick an image and the app estimates how likely it was AI-generated with the
        on-device CommunityForensics DeepfakeDet-ViT model (~87 MB, downloaded on
        demand): the result card shows a confidence band (likely AI-generated /
        unclear / likely camera-original), the AI-generated percentage and a
        disclaimer that the estimate is never evidence</li>
    <li>The detector is deliberately conservative: stylized artwork and heavily
        edited photos can be misjudged in either direction and compressed or
        cropped images reduce reliability, so the result is always framed as a
        probabilistic estimate with the uncertainty stated up front (a known
        stylized-art blind spot was measured in the issue-#12 spike)</li>
    <li>"Check another image" re-picks in place and re-runs the analysis, the
        model is kept for the session and released when the page closes</li>
</ul>

### Photo Restore (Deblur)
<ul>
    <li>Pick a photo and deblur it with the on-device NAFNet model (downloaded on demand):
        a fast preview at a capped working resolution while editing, and tiled full-resolution
        processing on save so memory stays bounded</li>
    <li>64-bit devices only — the NAFNet forward memory footprint makes 32-bit unsafe, the
        feature is refused with a notice there</li>
    <li>Restore passes stack: a deblurred result can be restored again for stronger effect</li>
    <li>Long restores show a progress dialog with cancel, and completed restores support
        undo/redo in the editor — an undone restore is kept and re-applied without
        re-running the model</li>
</ul>

### Image Upscale (Super Resolution)
<ul>
    <li>Pick a photo and upscale it 4x with the on-device Swin2SR real-world super-resolution
        model (downloaded on demand), previewed at a RAM-tiered input resolution</li>
    <li>Full-resolution saves run the Swin2SR model through a tiled pass with blended
        seams so large photos stay memory-safe</li>
    <li>Stacks with Photo Restore: upscale a deblurred photo (or deblur an upscaled one) in
        the same editor</li>
    <li>Long upscale passes show a progress dialog with cancel, and completed upscales
        support undo/redo in the editor — an undone upscale is kept and re-applied without
        re-running the model</li>
</ul>

### Sketch (Neural Line Drawings)
<ul>
    <li>Pick a photo and turn it into a clean line drawing with the on-device DexiNed
        neural edge-detection model (~47 MB, downloaded on demand, MIT): detection runs
        ONCE per photo and all 40 presets are instant post-processing of the cached soft
        edge map, so switching styles never re-runs the network</li>
    <li>40 presets across the line-art / pencil / duotone / texture / source-blend /
        ink-color families from that ONE inference: binary ink lines and coloring pages,
        graphite and charcoal pencil shading, blueprint/sepia duotones, crosshatch,
        halftone and stipple contour screens, photo-blending color-pencil/comic/photo
        modes and six colored inks</li>
    <li>Threshold, line weight and invert controls with a live preview — the presets are
        starting points and every control overrides the preset per render</li>
    <li>Detection runs once at preview and the same cached edge map is reused at save,
        so preview and saved image agree (the Lens Blur precedent); output saved as PNG</li>
</ul>

### Image Utilities
<ul>
    <li>A standalone home feature with its own tile and a dedicated multi-image editor for
        the everyday fixes: compress, resize, convert, crop and rotate/straighten — no AI
        model download, everything runs on the in-box Android graphics encoders, fully
        offline</li>
    <li>Compress dials the encoder quality (seeded from the save-quality setting), Convert
        switches the output format between JPEG, PNG and WebP (lossy), an Auto format keeps
        each image's own format (JPEG and PNG stay themselves, everything else saves as
        JPEG)</li>
    <li>Resize takes a target width, height or percent; the other side derives from the
        image's ratio so nothing is distorted, and large downscales run through aliasing-free
        halving steps</li>
    <li>Crop is a freeform overlay with corner/edge handles, drag-to-move, aspect chips
        (Free / 1:1 / Original) and an apply-to-all; rotate turns in 90-degree steps with an
        optional apply-to-all — every op works on one image or the whole picked batch at
        once, with per-image undo/redo (bulk ops revert together)</li>
    <li>A size preview estimates the encoded file size and result dimension of every image
        BEFORE saving, updating live as the parameters change; sources larger than 4096 px
        are flagged and memory-capped decodes are reported as "result capped"</li>
    <li>Every op composes through one shared crop-then-rotate-then-resize pipeline so the
        preview always matches the saved result, saves go through the common gallery path
        with the correct file extension, and any re-encode strips the photo's metadata
        (EXIF) — privacy-positive by construction, and the save summary
        leaves the editor open so the batch can be tweaked and re-saved</li>
</ul>

### Settings & Theming
<ul>
    <li>Light / dark / follow-system theme, plus Material You dynamic colors (toggle, on by
        default on Android 12+)</li>
    <li>In-app settings page with a log viewer, open-source licenses list, version info, and
        a donations page</li>
    <li>Storage page for managing the downloaded AI models: every model is grouped by feature
        and listed with its on-disk size and last-used time, delete one model or all of
        them at once</li>
    <li>Re-download a deleted model from the same page with live progress; the page also
        serves as the app's Android "manage space" screen</li>
</ul>

### On-Demand AI Model Download
<ul>
    <li>AI models are not bundled with the app; when a feature is used for the first time, the
        required models are downloaded once over the internet from their official Hugging Face
        repositories, except IS-Net, which comes from the pinned rembg GitHub release
        (<code>ModelDownloadDialog</code> enqueues <code>ModelDownloadWorker</code>,
        which runs <code>ModelDownloader</code>)</li>
    <li>Each model is verified against the sha256 checksum reported by its source repository
        before use (downloads are resumable), and the download progress is streamed live to the
        UI via <code>ModelChangeNotifier</code> (RxJava)</li>
    <li>An internet connection is only needed for the initial download; afterwards all features
        work fully offline</li>
</ul>

## Architecture

The project follows a modular, layered architecture designed to separate concerns between the UI, business logic, and heavy ML processing.

### Modules

*   **`:app`**: The entry point. Contains all UI pages (home, the eight editors, QR scanner, AI detector), navigation registration, and the feature workflows.
*   **`:ml-engine`**: The core intelligence. Encapsulates the logic engines (`FaceEngine`, `STEngine`, `QREngine`, `PersonSegEngine`, `DepthEngine`, `SubjectSegEngine`, `MagicEraserEngine`, `AIDetectEngine`, `PhotoRestoreEngine`, `PhotoFiltersEngine`), the AI model catalog with on-demand model download from Hugging Face (except IS-Net, which comes from the pinned rembg GitHub release), and background workers (`WorkManager`).
*   **`:base`**: Shared infrastructure. Contains DI setup (`a-provider` modules), utilities (`FileHelper`, `ImageHelper`, `MediaHelper`), common UI components, and the navigation route constants.
*   **`:settings`**: In-app settings. Theme selection (light/dark/system, Material You dynamic colors), in-app log viewer, open-source licenses page (auto-generated at build time), version info, and a Storage page for managing the downloaded AI models (`ModelStorageManager` from `:ml-engine`, on which `:settings` depends).

### Key Libraries

*   **a-navigator**: Handles navigation between pages/activities.
*   **a-provider**: A lightweight Dependency Injection (DI) framework.
*   **StatefulView**: A framework for building state-aware UI components.
*   **RxAndroid (RxJava 3)**: Manages asynchronous events and threading in the UI layer.
*   **WorkManager**: Handles deferrable, guaranteed background work (on-demand AI model download).
*   **OpenCV**: Powers the on-device computer vision — face detection, QR code detection, portrait segmentation, style transfer, object segmentation/inpainting, image deblurring/upscaling, monocular depth estimation, subject segmentation and AI image detection (DNN).
*   **CameraX**: Powers the live QR scanner camera preview and frame analysis.

## Logic Flow & Patterns

Interactive ML runs synchronously inside state-aware **editor pages**; every heavy call runs via RxJava on the shared background executor behind a modal progress dialog, and **WorkManager** is used only for on-demand AI model download.

### High-Level Workflow

1.  **User Interaction**: The user picks image(s) in the UI (`HomePage`) and pushes them to an editor page (e.g., `FaceEditorPage`).
2.  **Interactive Editing**: The page calls the engine (e.g., `FaceEngine`) on a downscaled preview; each heavy call runs via RxJava on the shared background executor with a progress dialog as busy-guard.
3.  **Engine Execution**: The engine delegates to its cached processors (OpenCV DNN) — all heavy native work happens here.
4.  **Result**: The edited image is composited at full resolution and saved to the gallery on save/share.

### Diagram

```mermaid
sequenceDiagram
    participant UI as HomePage (UI)
    participant Page as FaceEditorPage
    participant Eng as FaceEngine
    participant ML as OpenCV/ML Model

    UI->>Page: push picked image(s)
    Page->>Eng: detectFace(preview) / blurFacesAt(full-res)
    Note over Page: RxJava Schedulers.from(executor), progress busy-guard
    Eng->>ML: detect/blur (cached FaceDetectorYN)
    ML-->>Eng: Result Bitmap
    Eng-->>Page: Result
    Page->>UI: Save to Gallery on save/share
```

### Deep Dive: Face Detection Flow

1.  **HomePage**: Pushes the picked image to `FaceEditorPage`.
2.  **FaceEditorPage**: Runs `FaceEngine.detectFace` on a downscaled preview; the user taps faces to toggle their blur, with per-image `BlurConfig` (ellipse/square + strength 1..5).
3.  **FaceEngine**: OpenCV's `FaceDetectorYN` (cached shared instance, input size set per call) finds the faces; `blurFaceCrop`/`blurFacesAt` apply the configured blur.
4.  **Save/Share**: The full-resolution composite runs on the background executor and is saved via `MediaHelper`; on page dispose the cached SFace/YuNet face models are released.

### Deep Dive: Neural Style Transfer (NST) Flow

1.  **HomePage**: Pushes the picked image(s) to `StyleEditorPage`.
2.  **StyleEditorPage**: Interactive editor showing each picked image with a row of style tiles (Mosaic, Candy, Rain Princess, Udnie, Pointilism). Tapping a style renders a live stylized preview of the image; missing style models are prompted for download on demand.
3.  **STEngine**: Applies the selected theme by delegating to the cached per-model-type `STProcessor` (OpenCV DNN) on a downscaled preview while editing, and at full resolution on save/share.
4.  **Save/Share**: Saves each stylized image to the gallery via `MediaHelper` or writes a temp JPEG for the Android share sheet.

### Deep Dive: Portrait Segmentation Flow

1.  **HomePage**: Checks `PERSON_SEG` model availability first (`HomeWorkflow` triggers the
    `ModelDownloadDialog` download on first use), then pushes the picked images to `PortraitEditorPage`.
2.  **PortraitEditorPage**: Interactive editor showing each picked image with a Blur/Remove mode
    toggle plus a strength slider (blur mode). Mask inference runs once per image; the result is
    engine-cached so mode/strength changes re-composite without re-running the model.
3.  **PersonSegEngine/PersonSegProcessor**: The PP-HumanSeg ONNX runs through OpenCV DNN
    (192x192 input); a soft person mask is derived from the two output channels, feathered at
    model resolution, then bilinear-upsampled so edges stay clean without haloing.
4.  **Effects**: Blur mode composites a Gaussian-blurred copy of the full image behind the person.
    Remove mode turns the mask into the alpha channel, exporting a **PNG** whose transparency
    survives the round trip.
5.  **Save/Share**: Saves each image to the gallery via `MediaHelper` (PNG in remove mode,
    JPEG in blur mode) or writes a temp file for the Android share sheet with the matching mime.

## Screenshots
<img src="https://github.com/rh-id/a-jarwis/blob/master/fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" height="512"/>
<img src="https://github.com/rh-id/a-jarwis/blob/master/fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" height="512"/>
<img src="https://github.com/rh-id/a-jarwis/blob/master/fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" height="512"/>
<img src="https://github.com/rh-id/a-jarwis/blob/master/fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" height="512"/>
<img src="https://github.com/rh-id/a-jarwis/blob/master/fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" height="512"/>
<img src="https://github.com/rh-id/a-jarwis/blob/master/fastlane/metadata/android/en-US/images/phoneScreenshots/6.png" height="512"/>

## Support this project
Consider donation to support this project
<table>
  <tr>
    <td><a href="https://teer.id/rh-id">https://teer.id/rh-id</a></td>
  </tr>
  <tr>
    <td><a href="https://opencode.ai/docs/console/go/#gift-go">https://opencode.ai/docs/console/go/#gift-go</a></td>
  </tr>
</table>

You can also gift an <a href="https://opencode.ai/docs/console/go/#gift-go">OpenCode Go</a> subscription (1, 3, 6, or 12 months, one-time, no auto-renewal) — it will be used for open source development of this app and my other open source apps. Send the gift to <code>rh-apps@proton.me</code> via the <a href="https://opencode.ai/console">OpenCode Console</a> (Billing → Gifts or the Go subscription page).
