package m.co.rh.id.a_jarwis.ml_engine.model;

/**
 * Thrown by the engine pipelines when the caller's {@link CancelledCheck}
 * reports cancellation: the consumer (e.g. a disposed editor page) is gone
 * and the pipeline aborted before the next native run. This is NOT a
 * pipeline failure — consumers must treat it as a silent abort, not an
 * error (no toast, no retry): the caller withdrew its interest, exactly the
 * ModelDownloadCancelledException contract of the download path. It extends
 * RuntimeException because the pipelines run inside RxJava callables: a
 * disposed subscription never delivers it, RxJava routes it to
 * RxJavaPlugins.onError instead — the app-scoped error handler installed in
 * MainApplication recognizes it there (directly or wrapped inside an
 * UndeliverableException) and swallows it, so a cancel never reaches the
 * uncaught exception handler as a crash.
 */
public class PipelineCancelledException extends RuntimeException {

    public PipelineCancelledException(String message) {
        super(message);
    }
}
