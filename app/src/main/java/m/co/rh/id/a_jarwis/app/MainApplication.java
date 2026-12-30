package m.co.rh.id.a_jarwis.app;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.StrictMode;

import androidx.annotation.NonNull;
import androidx.work.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import m.co.rh.id.a_jarwis.app.provider.AppProviderModule;
import m.co.rh.id.a_jarwis.app.provider.NavigatorProvider;
import m.co.rh.id.a_jarwis.base.BaseApplication;
import m.co.rh.id.a_jarwis.base.BuildConfig;
import m.co.rh.id.a_jarwis.ml_engine.model.PipelineCancelledException;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.anavigator.component.INavigator;
import m.co.rh.id.aprovider.Provider;

public class MainApplication extends BaseApplication implements Configuration.Provider {

    private static final String TAG = "MainApplication";

    private Provider mProvider;

    @Override
    public void onCreate() {
        super.onCreate();
        /**
         * Debug-only StrictMode instrumentation for the issue #19 main-thread
         * blocking audit (AI-detect gate blocking main ~131ms, main-thread
         * OpenCV native load). The QR stack now guarantees the native load
         * stays off-main by design: the QREngine facade resolves
         * MLEngineInstance strictly before its first OpenCV call and the
         * async instance constructor runs OpenCVLoader.initLocal() off the
         * main thread, so a StrictMode violation there can only be a
         * regression, never the sanctioned flow. The policy is applied
         * TWICE on purpose: ActivityThread.handleBindApplication wraps
         * callApplicationOnCreate in allowThreadDiskWrites and restores the
         * pre-onCreate (lax) thread policy in a finally block, so a policy
         * set only inside onCreate is wiped before any later main-thread work
         * runs and would never fire. Re-applying the same policy from the
         * first main-Looper task (the post below runs after onCreate
         * returns) makes the policy stick for the whole process lifetime, so
         * violations then surface in logcat with the stack that caused them
         * (validated on an API 26 emulator). The VmPolicy is process-global,
         * a single set inside onCreate is enough for it.
         */
        if (BuildConfig.DEBUG) {
            final StrictMode.ThreadPolicy threadPolicy = new StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .detectCustomSlowCalls()
                    .penaltyLog()
                    .build();
            StrictMode.setThreadPolicy(threadPolicy);
            new Handler(Looper.getMainLooper()).post(() ->
                    StrictMode.setThreadPolicy(threadPolicy));
            StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects()
                    .detectActivityLeaks()
                    .penaltyLog()
                    .build());
        }
        mProvider = Provider.createProvider(this, new AppProviderModule(this));
        /**
         * Global RxJava error handler, installed ONCE at startup. UNDELIVERABLE
         * ERROR PATH: an engine pipeline (e.g. the magic eraser erase/replay)
         * runs inside an RxJava callable on a background executor; when the
         * page is disposed while the pipeline still runs, the engine's
         * CancelledCheck aborts it with PipelineCancelledException — but the
         * subscription is already disposed, so RxJava can NOT deliver the
         * throwable through onError. RxJava3 instead routes it to
         * RxJavaPlugins.onError, which wraps it into an UndeliverableException
         * and — with NO handler set — hands it to the current thread's
         * uncaught exception handler: our crash handler below would kill the
         * process for what is only a user cancel. The handler here therefore
         * recognizes a PipelineCancelledException (delivered directly, or as
         * the cause of the UndeliverableException wrapper), logs it and
         * swallows it. This ALSO covers the pre-existing MagicEraserEngine
         * disposed-consumer abort, whose cancel exception hit exactly this
         * undeliverable path before the handler existed. Any OTHER error
         * keeps today's default behavior: forward it to the current thread's
         * uncaught exception handler (the crash handler below), which is what
         * RxJava's built-in default does when no handler is set.
         */
        RxJavaPlugins.setErrorHandler(throwable -> {
            if (throwable instanceof PipelineCancelledException
                    || isUndeliverablePipelineCancel(throwable)) {
                mProvider.get(ILogger.class).i(TAG,
                        "Rx pipeline cancelled (undeliverable, swallowed): "
                                + throwable.getMessage());
                return;
            }
            Thread currentThread = Thread.currentThread();
            Thread.UncaughtExceptionHandler uncaughtHandler =
                    currentThread.getUncaughtExceptionHandler();
            if (uncaughtHandler != null) {
                uncaughtHandler.uncaughtException(currentThread, throwable);
            } else {
                System.exit(99);
            }
        });
        final Thread.UncaughtExceptionHandler defaultExceptionHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            mProvider.get(ILogger.class)
                    .e("MainApplication", "App crash: " + throwable.getMessage(), throwable);
            mProvider.dispose();
            if (defaultExceptionHandler != null) {
                defaultExceptionHandler.uncaughtException(thread, throwable);
            } else {
                System.exit(99);
            }
        });
    }

    @Override
    public Provider getProvider() {
        return mProvider;
    }

    /**
     * @return true when the given throwable IS a PipelineCancelledException
     * or its cause chain (typically an UndeliverableException wrapper around
     * the engine abort) contains one — i.e. a cancel abort that no longer
     * had a subscribed consumer to receive it. The walk is bounded so a
     * (pathological) self-referencing cause chain cannot loop forever.
     */
    private static boolean isUndeliverablePipelineCancel(Throwable throwable) {
        Throwable current = throwable;
        for (int depth = 0; current != null && depth < 32; depth++) {
            if (current instanceof PipelineCancelledException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    public INavigator getNavigator(Activity activity) {
        return mProvider.get(NavigatorProvider.class).getNavigator(activity);
    }

    @NonNull
    @Override
    public Configuration getWorkManagerConfiguration() {
        return new Configuration.Builder()
                .setMinimumLoggingLevel(android.util.Log.INFO)
                .setExecutor(mProvider.get(ScheduledExecutorService.class))
                .setTaskExecutor(mProvider.get(ExecutorService.class))
                .build();
    }
}
