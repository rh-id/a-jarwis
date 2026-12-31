package m.co.rh.id.a_jarwis.base.provider.component.helper;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Set;
import java.util.UUID;

import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderValue;

/**
 * Class to provide files through this app
 */
public class FileHelper {
    private static final String TAG = FileHelper.class.getName();

    private final Context mAppContext;
    private final ProviderValue<ILogger> mLogger;
    private final File mLogFile;
    private final File mTempFileRoot;

    public FileHelper(Provider provider) {
        mAppContext = provider.getContext().getApplicationContext();
        mLogger = provider.lazyGet(ILogger.class);
        File cacheDir = mAppContext.getCacheDir();
        mLogFile = new File(cacheDir, "alogger/app.log");
        mTempFileRoot = new File(cacheDir, "/tmp");
        mTempFileRoot.mkdirs();
    }

    /**
     * Copy the content of the source file into the target file using a buffered stream.
     *
     * @param source file to copy from
     * @param target file to copy to (overwritten if it exists)
     * @throws IOException when failed to copy the file
     */
    public void copyFile(File source, File target) throws IOException {
        try (InputStream inputStream = new FileInputStream(source);
             OutputStream outputStream = new FileOutputStream(target)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = inputStream.read(buffer)) != -1) {
                outputStream.write(buffer, 0, read);
            }
        }
    }

    /**
     * Move the source file to the target file, creating the target parent directories first.
     * Falls back to copy and delete when an atomic rename is not possible
     * (e.g. when the source and the target are on different file systems).
     * The fallback copies into a sibling temporary file first and renames it to the
     * target only after the copy succeeded, so a mid-copy failure never leaves a
     * truncated target behind.
     *
     * @param source file to move
     * @param target destination file (replaced if it exists)
     * @throws IOException when failed to move the file
     */
    public void atomicMove(File source, File target) throws IOException {
        File parentFile = target.getParentFile();
        if (parentFile != null) {
            parentFile.mkdirs();
        }
        if (target.exists() && !target.delete()) {
            throw new IOException("Failed to delete old file: " + target.getAbsolutePath());
        }
        if (!source.renameTo(target)) {
            // the source may be the sibling "<target>.tmp", the copy temp must use a
            // different suffix to avoid colliding with the source path
            File copyTemp = new File(parentFile, target.getName() + ".copy");
            copyTemp.delete();
            try {
                copyFile(source, copyTemp);
            } catch (IOException e) {
                copyTemp.delete();
                throw e;
            }
            if (!copyTemp.renameTo(target)) {
                copyTemp.delete();
                throw new IOException("Failed to rename the copied file to: "
                        + target.getAbsolutePath());
            }
            source.delete();
        }
    }

    public File createTempFile() throws IOException {
        return createTempFile(UUID.randomUUID().toString());
    }

    /**
     * Create temporary file
     *
     * @param fileName file name for this file, a random uuid is used when null or empty
     * @return temporary file
     * @throws IOException when failed to create file
     */
    public File createTempFile(String fileName) throws IOException {
        File parent = new File(mTempFileRoot, UUID.randomUUID().toString());
        parent.mkdirs();
        String fName = fileName;
        if (fName == null || fName.isEmpty()) {
            fName = UUID.randomUUID().toString();
        }
        File tmpFile = new File(parent, fName);
        tmpFile.createNewFile();
        return tmpFile;
    }

    /**
     * Create a temporary file and copy the given content into it as a raw
     * buffered byte copy, so the copied bytes (and any EXIF) are identical to
     * the source.
     * <p>
     * When the copy fails, the partial temp file is deleted and its uuid
     * parent directory is removed when it is left empty (best effort, the
     * original exception is always rethrown unchanged). When the temp file
     * creation itself fails, no cleanup runs yet, so a single empty uuid
     * directory leaks until the next purge removes it (the purge also deletes
     * the empty uuid directories).
     *
     * @param fileName file name for this file, a random uuid is used when null or empty
     * @param content  content of the file to write to this temp file
     * @return temporary file
     * @throws IOException when failed to create or copy the file, also thrown
     * when the content resolver fails to open an input stream for the uri
     */
    public File createTempFile(String fileName, Uri content) throws IOException {
        File parent = new File(mTempFileRoot, UUID.randomUUID().toString());
        parent.mkdirs();
        String fName = fileName;
        if (fName == null || fName.isEmpty()) {
            fName = UUID.randomUUID().toString();
        }
        File tmpFile = new File(parent, fName);
        // when this fails no cleanup runs, the empty uuid dir stays behind for
        // the next purge (the purge also deletes the empty uuid dirs)
        tmpFile.createNewFile();

        if (content != null) {
            try {
                ContentResolver cr = mAppContext.getContentResolver();
                InputStream inputStream = cr.openInputStream(content);
                if (inputStream == null) {
                    throw new IOException("Failed to open input stream for uri: "
                            + content);
                }
                try (InputStream bufferedInputStream =
                             new BufferedInputStream(inputStream);
                     OutputStream bufferedOutputStream = new BufferedOutputStream(
                             new FileOutputStream(tmpFile))) {
                    byte[] buff = new byte[8192];
                    int b = bufferedInputStream.read(buff);
                    while (b != -1) {
                        // write only the bytes read so the last chunk never carries
                        // stale tail bytes from the previous iteration
                        bufferedOutputStream.write(buff, 0, b);
                        b = bufferedInputStream.read(buff);
                    }
                }
            } catch (Exception | OutOfMemoryError e) {
                // best effort cleanup of the partial copy, it must never mask
                // the original failure (all callers treat a failed temp copy
                // the same way, the file never escapes on failure)
                try {
                    tmpFile.delete();
                    File[] remaining = parent.listFiles();
                    if (remaining != null && remaining.length == 0) {
                        parent.delete();
                    }
                } catch (Throwable cleanupError) {
                    mLogger.get().e(TAG,
                            "Failed to clean up the partial temp file: "
                                    + tmpFile.getAbsolutePath(), cleanupError);
                }
                throw e;
            }
        }
        return tmpFile;
    }

    /**
     * Copy the given source image uri to a private cache temp file, a raw
     * buffered byte copy so the original quality and EXIF stay intact for
     * the save path. The original uri's extension is kept on the temp file
     * name only when it is a plausible one, the file name must stay a safe
     * single path segment.
     *
     * @param fileName  default file name for this file (e.g.
     *                  "&lt;prefix&gt;&lt;index&gt;.jpg"), its extension is replaced by the
     *                  source uri's extension when that one is plausible
     * @param sourceUri ephemeral source uri of the picked image
     * @return the created temp file or null when the copy failed
     * (the original uri keeps being used, same as before the copy existed)
     */
    public File copySourceToTempFile(String fileName, Uri sourceUri) {
        try {
            String lastSegment = sourceUri.getLastPathSegment();
            if (lastSegment != null) {
                int dotIndex = lastSegment.lastIndexOf('.');
                if (dotIndex >= 0) {
                    String extension = lastSegment.substring(dotIndex + 1);
                    // keep the original extension only when it is a plausible one,
                    // the file name must stay a safe single path segment
                    if (!extension.isEmpty() && extension.length() <= 4
                            && extension.matches("[A-Za-z0-9]+")) {
                        fileName = fileName.substring(0, fileName.lastIndexOf('.'))
                                + "." + extension;
                    }
                }
            }
            return createTempFile(fileName, sourceUri);
        } catch (Exception | OutOfMemoryError e) {
            mLogger.get().e(TAG, e.getMessage(), e);
            return null;
        }
    }

    /**
     * Find the NEWEST temp file whose name starts with the given prefix
     * (any uuid directory under the temp root), a raw lookup for a session
     * that needs to re-adopt its own earlier copy (e.g. a restored editor
     * whose restored snapshot still points at the ephemeral source uri
     * while the copy made from it still sits on disk). Best effort, any
     * failure returns null.
     *
     * @param fileNamePrefix file name prefix to match (the caller includes
     *                       the "." before the extension when the extension
     *                       must not be part of the match)
     * @return the newest matching file, or null when none exists
     */
    public File findTempFile(String fileNamePrefix) {
        try {
            File[] parentDirs = mTempFileRoot.listFiles();
            if (parentDirs == null) {
                return null;
            }
            File newest = null;
            for (File parentDir : parentDirs) {
                File[] files = parentDir.listFiles();
                if (files == null) {
                    continue;
                }
                for (File file : files) {
                    if (!file.getName().startsWith(fileNamePrefix)) {
                        continue;
                    }
                    if (newest == null || file.lastModified() > newest.lastModified()) {
                        newest = file;
                    }
                }
            }
            return newest;
        } catch (Exception | OutOfMemoryError e) {
            mLogger.get().e(TAG, "Failed to find a temp file with prefix: "
                    + fileNamePrefix, e);
            return null;
        }
    }

    public void clearLogFile() {
        if (mLogFile.exists()) {
            mLogFile.delete();
            try {
                mLogFile.createNewFile();
            } catch (Throwable throwable) {
                mLogger.get().e(TAG, "Failed to create new file for log", throwable);
            }
        }
    }

    public File getLogFile() {
        return mLogFile;
    }

    /**
     * Delete the temp files with the given file name prefix, best effort,
     * any failure is ignored.
     *
     * @param fileNamePrefix file name prefix of the temp files to be deleted
     */
    public void deleteTempFiles(String fileNamePrefix) {
        deleteTempFiles(fileNamePrefix, 0L);
    }

    /**
     * Delete the temp files with the given file name prefix whose last modified
     * time is older than the given max age, best effort, any failure is ignored.
     * A max age of 0 deletes every matching file, a positive max age keeps the
     * recent files (e.g. the source copies of a restored editor session).
     *
     * @param fileNamePrefix file name prefix of the temp files to be deleted
     * @param maxAgeMillis   maximum age of the files to be deleted in milliseconds
     */
    public void deleteTempFiles(String fileNamePrefix, long maxAgeMillis) {
        deleteTempFiles(fileNamePrefix, maxAgeMillis, null);
    }

    /**
     * Delete the temp files with the given file name prefix whose last modified
     * time is older than the given max age, best effort, any failure is ignored.
     * Files whose absolute path is in the given exclusion set are never deleted
     * (a live editor session's own files survive the purge even when they are
     * older than the cutoff).
     * <p>
     * A uuid directory left empty by the deletions is also removed (best
     * effort), a directory that still contains any file (recent, protected or
     * excluded) is kept, its temp paths may still be referenced by a persisted
     * navigator snapshot.
     *
     * @param fileNamePrefix file name prefix of the temp files to be deleted
     * @param maxAgeMillis   maximum age of the files to be deleted in milliseconds
     * @param excludePaths   absolute paths to never delete, may be null
     */
    public void deleteTempFiles(String fileNamePrefix, long maxAgeMillis,
                                Set<String> excludePaths) {
        long modifiedCutoff = System.currentTimeMillis() - maxAgeMillis;
        File[] parentDirs = mTempFileRoot.listFiles();
        if (parentDirs == null) {
            return;
        }
        for (File parentDir : parentDirs) {
            File[] files = parentDir.listFiles();
            if (files == null) {
                continue;
            }
            for (File file : files) {
                if (!file.getName().startsWith(fileNamePrefix)
                        || file.lastModified() >= modifiedCutoff) {
                    continue;
                }
                if (excludePaths != null
                        && excludePaths.contains(file.getAbsolutePath())) {
                    continue;
                }
                file.delete();
            }
            // remove the uuid dir only when the listing confirms it is now
            // empty, a null listing (io error) or any remaining file (recent,
            // protected or excluded) keeps the dir; File.delete() on a dir is
            // rmdir semantics, so a dir that gained a file in between also
            // survives this best effort call
            File[] remaining = parentDir.listFiles();
            if (remaining != null && remaining.length == 0) {
                parentDir.delete();
            }
        }
    }

    /**
     * Create an empty temporary image file under the temp root,
     * used as the backing for the image temp file creation on {@link ImageHelper}
     *
     * @param fileName file name for this file
     * @return temporary file
     * @throws IOException when failed to create file
     */
    public File createImageTempFile(String fileName) throws IOException {
        File parent = new File(mTempFileRoot, UUID.randomUUID().toString());
        parent.mkdirs();
        File tmpFile = new File(parent, fileName);
        tmpFile.createNewFile();
        return tmpFile;
    }
}
