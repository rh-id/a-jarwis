package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import android.os.Build;

import androidx.work.WorkInfo;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;

/**
 * Provider component surfacing WHY the system interrupted a model download:
 * WorkManager records the stop reason on the {@link WorkInfo} (API 31+,
 * {@code getStopReason} is {@code @RequiresApi(31)}), and a system stop is
 * the realistic interruption path — the system stops the worker and puts
 * the work back to ENQUEUED with a stop reason and EMPTY output data
 * (e.g. a Wi-Fi drop mid-transfer reports CONSTRAINT_CONNECTIVITY), so
 * neither the worker's result nor the failure output ever carries the
 * reason. {@link #logStopReason} feeds those reasons into the in-app log
 * viewer ({@link ILogger}), deduplicated per model id so the repeated
 * refreshes of the storage page / download dialog log the same stop only
 * once; a terminal download event must call {@link #clear(String)} so a
 * later identical stop logs again.
 * SENTINEL CONTRACT: the "work was not stopped" marker is
 * {@link WorkInfo#STOP_REASON_NOT_STOPPED} (-256) — it must NEVER be
 * compared against a literal 0.
 */
public final class ModelDownloadStopReasonLogger {
    private static final String TAG = "ModelDownloadStopReasonLogger";

    /**
     * Last stop reason logged per model id (null entry = nothing logged
     * yet), the dedup guard of {@link #logStopReason} against log spam on
     * repeated refreshes observing the same stop
     */
    private final Map<String, Integer> mLastLoggedStopReasons =
            new ConcurrentHashMap<>();

    private final ILogger mLogger;

    public ModelDownloadStopReasonLogger(Provider provider) {
        mLogger = provider.get(ILogger.class);
    }

    /**
     * Stop reason of the given WorkInfo, safe on every API level:
     * {@code getStopReason} only exists since Android 12 (API 31), below it
     * the sentinel {@link WorkInfo#STOP_REASON_NOT_STOPPED} is answered
     * (older systems report no stop reasons at all)
     *
     * @param workInfo the WorkInfo to read
     * @return the recorded stop reason or {@link WorkInfo#STOP_REASON_NOT_STOPPED}
     */
    public int stopReasonOf(WorkInfo workInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return WorkInfo.STOP_REASON_NOT_STOPPED;
        }
        return workInfo.getStopReason();
    }

    /**
     * Human readable constant-suffix name of the given stop reason (e.g.
     * "CONSTRAINT_CONNECTIVITY"), for the log line and the dialog failure
     * text. Unmapped values (future system additions) degrade to
     * "UNKNOWN_&lt;reason&gt;" so the reason value is never lost
     *
     * @param reason a stop reason as returned by {@link #stopReasonOf(WorkInfo)}
     * @return the constant-suffix name of the reason
     */
    public String stopReasonName(int reason) {
        switch (reason) {
            case WorkInfo.STOP_REASON_UNKNOWN:
                return "UNKNOWN";
            case WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT:
                return "FOREGROUND_SERVICE_TIMEOUT";
            case WorkInfo.STOP_REASON_CANCELLED_BY_APP:
                return "CANCELLED_BY_APP";
            case WorkInfo.STOP_REASON_PREEMPT:
                return "PREEMPT";
            case WorkInfo.STOP_REASON_TIMEOUT:
                return "TIMEOUT";
            case WorkInfo.STOP_REASON_DEVICE_STATE:
                return "DEVICE_STATE";
            case WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW:
                return "CONSTRAINT_BATTERY_NOT_LOW";
            case WorkInfo.STOP_REASON_CONSTRAINT_CHARGING:
                return "CONSTRAINT_CHARGING";
            case WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY:
                return "CONSTRAINT_CONNECTIVITY";
            case WorkInfo.STOP_REASON_CONSTRAINT_DEVICE_IDLE:
                return "CONSTRAINT_DEVICE_IDLE";
            case WorkInfo.STOP_REASON_CONSTRAINT_STORAGE_NOT_LOW:
                return "CONSTRAINT_STORAGE_NOT_LOW";
            case WorkInfo.STOP_REASON_QUOTA:
                return "QUOTA";
            case WorkInfo.STOP_REASON_BACKGROUND_RESTRICTION:
                return "BACKGROUND_RESTRICTION";
            case WorkInfo.STOP_REASON_APP_STANDBY:
                return "APP_STANDBY";
            case WorkInfo.STOP_REASON_USER:
                return "USER";
            case WorkInfo.STOP_REASON_SYSTEM_PROCESSING:
                return "SYSTEM_PROCESSING";
            case WorkInfo.STOP_REASON_ESTIMATED_APP_LAUNCH_TIME_CHANGED:
                return "ESTIMATED_APP_LAUNCH_TIME_CHANGED";
            default:
                return "UNKNOWN_" + reason;
        }
    }

    /**
     * Log the stop reason of the given model download WorkInfo (if any):
     * a non-stopped WorkInfo (the sentinel, never a literal 0) is silently
     * skipped, the same reason observed again for the same model is
     * deduplicated so the repeated refreshes of the storage page / download
     * dialog never spam the log. Call once per observed WorkInfo on every
     * refresh path that already holds it. Reasons are written through the
     * {@link ILogger} resolved once in the constructor (the in-app log
     * viewer's source).
     *
     * @param modelId  opaque model id of the observed download work
     * @param workInfo the WorkInfo carrying (or not) the stop reason
     */
    public void logStopReason(String modelId, WorkInfo workInfo) {
        int reason = stopReasonOf(workInfo);
        if (reason == WorkInfo.STOP_REASON_NOT_STOPPED) {
            return;
        }
        Integer lastLogged = mLastLoggedStopReasons.get(modelId);
        if (lastLogged != null && lastLogged == reason) {
            return;
        }
        mLastLoggedStopReasons.put(modelId, reason);
        mLogger.i(TAG, "Model " + modelId + " download stopped by system: "
                + stopReasonName(reason) + " (" + reason + ")");
    }

    /**
     * Reset the per-model dedup state, to be called on the terminal
     * download events (success/failure) so a later identical stop of a new
     * download attempt logs again
     *
     * @param modelId opaque model id whose dedup state is dropped
     */
    public void clear(String modelId) {
        mLastLoggedStopReasons.remove(modelId);
    }
}
