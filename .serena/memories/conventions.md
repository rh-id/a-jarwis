# Conventions

## Serena memories are version-controlled here
- `.serena/` (project.yml + memories/**) IS tracked and committed in a-jarwis — include memory updates in the feature commit that produced them (precedent: dc23be6 and earlier feature commits each updated .serena/memories). Never add `.serena/` to the root `.gitignore`; the inner `.serena/.gitignore` (Serena-managed) already handles what must stay untracked

## Naming / style
- Instance fields prefixed `m` (mLogger, mProvider, mFaceEngine); `private static final String TAG = "<ClassName>"` in every class that logs
- Private constructor + static util methods for helpers; `Routes`-style constant holders use private ctor
- Sparse javadoc, English; no comments unless non-obvious

## DI (a-provider) — strict patterns
- Services take `Provider` in constructor and pull deps from it; never pass deps manually
- Registration verbs: `registerLazy` (cheap singletons: engines, helpers), `registerAsync` (heavy init: MLEngineInstance, ILogger, WorkManager, RxDisposer), `registerPool` (per-instance: IStatefulViewProvider→StatefulViewProvider), `ProviderValue`/`provider.lazyGet` for deferred heavy deps
- Every module has its own `ProviderModule` (`BaseProviderModule`, `MLEngineProviderModule`, ...); new service ⇒ register in the owning module; composition root is `:app` `AppProviderModule`

## UI (a-navigator StatefulView)
- Pages extend `StatefulView<Activity>`; implement `RequireComponent<Provider>` and pull deps in `provideComponent()` via `IStatefulViewProvider`
- `@NavInject` fields (transient) for INavigator and child SVs; view fields transient; only serializable *state* fields survive recreation (editor pages: one `SerialBehaviorSubject<EditorState>` of only-Serializable fields)
- `createView()` inflates layout from module R; shared app bar = `AppBarSV`
- Navigation: add route constant to `:base` `Routes`, register factory in `NavigatorProvider` navMap; pass data via Serializable param classes in `app/ui/page/nav/param` (`UriList`, `SelectedChoice`)
- Single navigator activity (`MainActivity`, ALL configChanges declared; `ManageSpaceActivity` is the sole second activity, outside the navigator) — never add setContentView or fragment transactions
- Back handling (a-navigator v0.0.76 contract): pages implementing `NavOnBackPressed` return `NavBackPressResult` — `pop()` = navigator pops, `noPop()` = swallowed, `null` = default pop. The navigator owns the pop; returning `null` where old code "did nothing" is a BUG (it now pops). Pages that swallow back in some paths (drawer open, double-back-to-exit, busy-guard, discard dialog) must return `noPop()` explicitly
- Editor pages: shared private `handleBack()` returns `NavBackPressResult` with TWO callers — `onBackPressed` delegates the return value; the toolbar UP arrow lambda consumes it (`if (result != null && result.shouldPop()) mNavigator.pop()`). Keep each page's busy-guard condition intact (Face/QrCensor `isWorking()`, Style `mIsRendering || isWorking()`, MagicEraser/Portrait/LensBlur/PhotoRestore/BackgroundRemoval `mProgressDialog.isWorking()`)
- Overlay/matrix pitfall (issue #42 CropOverlayView): `Matrix.pre*` PREPENDS on the POINT's side — `preTranslate(viewOffset)` executes BEFORE the scale and throws the whole normalized↔view mapping off-screen (the drawn frame and every touch hit-test land thousands of px away, silently); outward view offsets are `postTranslate`. Overlay matrices must be re-pushed on every generation change (view layout, displayed bitmap, fit/zoom) and gated (`ZoomPanController.isFitCurrent()`), and a null state rect must still drive a WORKING display rect or the overlay is untouchable
- Predictive back: `MainActivity` holds one `OnBackPressedCallback` that forwards `BackEventCompat` → `NavBackEvent` (started/progressed/cancelled) and syncs its enabled state from `navigator.shouldInterceptBack()` via a `NavOnRouteChangedListener` (removed in onDestroy — navigator is application-scoped); manifest has `android:enableOnBackInvokedCallback="true"`. Any new activity needing the navigator must replicate this wiring (reference: a-navigator example `AppCompatExampleActivity`)

## Async
- RxJava3: page-scoped `mRxDisposer.add("<unique key>", ...)` with `Schedulers.from(mExecutorService)` for executor work (see FaceEditorPage/StyleEditorPage); dispose via `RxDisposer`
- App-wide threads from Provider: `ExecutorService` (WeightedThreadPool, maxWeight 5), `ScheduledExecutorService`; never create raw threads/executors ad hoc
- Bitmaps: `recycle()` when done; cropping via `ImageHelper.cropBitmap`

## Background work (WorkManager) — model download only
- WorkManager is ONLY `ModelDownloadWorker`: unique-per-model (`ExistingWorkPolicy.KEEP`), network-constrained, retry/backoff; UI observes via `ModelDownloadDialog` + `ModelChangeNotifier` hot flows
- Interactive ML features run synchronously in the editor pages (FaceEditorPage/StyleEditorPage) on `Schedulers.from(mExecutorService)` with a modal progress dialog as busy-guard — no background workers, no command layer
- Cancellable long operations: every `EditorProgressDialog.show` passes the 4-arg cancel Runnable — checkpoint-backed pipelines use a FRESH per-pipeline `AtomicBoolean` (engine lambda `() -> mIsDisposed || flag.get()`; cancel click = set flag + hide, NEVER dispose-first — the delivered `PipelineCancelledException` drives the silent restore), checkpoint-less ops dispose-only; rethrow `PipelineCancelledException` UNWRAPPED before every generic catch (else cancels surface as wrong failure toasts or degraded committed state)
- Undo/redo: `ui/component/UndoRedoStacks<T extends Serializable>`; new committed ops CLEAR the redo stack; stacks persist inside the serializable EditorState and need BOTH a field initializer AND a `readObject` guard (deserialization skips initializers — missing initializer = fresh-page NPE, live-caught); batch-id coordinated pops for multi-image bulk ops (see `mem:app/core`)

## Logging
- Always `ILogger` from Provider (composite: Logcat + file + toast); logs stay locale-stable (English or ids — NEVER localized resource strings, e.g. StoragePage logs `entry.modelId`, ModelDownloader logs the English `getDisplayName()`)
- User-visible strings live per-module: each of `:app`/`:settings`/`:ml-engine` carries its own `values` + 10 locale dirs (de, et, fr, in, is, it, nb, nn, rm, zh); `:base` has NO strings.xml (a stale `base.R.string` claim circulated historically — wrong). MissingTranslation lint is FATAL on incomplete locales (CI gate). Log messages must not use localized resources

## ML models
- Downloaded on demand into `filesDir/ml-engine/engine/**` (opaque String model ids produced ONLY by the engine facade accessors; the `MLEngineInstance.ModelType` enum is nested PACKAGE-PRIVATE, the internal catalog key — `ModelDownloader` via `ModelDownloadWorker` resolves ids internally); never bundled in the APK; legacy `nst_*_9.onnx` files are renamed in place by `MLEngineInstance.migrateLegacyIfNeeded` (ModelCatalog was absorbed into `MLEngineInstance` as private statics `isAvailable`/`getModelFile` + the legacy NST rename; the former `fromTheme` is STEngine's private `modelTypeForTheme`); access models only through the engine facades (FaceEngine/STEngine/PersonSegEngine/DepthEngine/SubjectSegEngine/MagicEraserEngine/AIDetectEngine/PhotoRestoreEngine), which call the PACKAGE-PRIVATE `MLEngineInstance.isModelAvailable(ModelType)` directly — MLEngineInstance's public surface is `isModelAvailable(String)` + `displayNameFor(Context,String)`/`displaySizeFor(String)`. UI model/feature names are RESOURCE-DRIVEN since #49: `ModelType` carries `@StringRes mNameRes` (`getDisplayNameRes()`), the ml-engine res tree holds `model_name_*` ×15 + `feature_label_*` ×9 in all 11 locales, `ModelStorageManager.featureLabelFor` (instance method) resolves via app context; the English `getDisplayName()` constants are LOGS/EXCEPTIONS-ONLY (never UI). Adding a model ⇒ new enum entry AND `model_name_*` (+ `feature_label_*` if new feature) in all 11 locale files or lint fails
