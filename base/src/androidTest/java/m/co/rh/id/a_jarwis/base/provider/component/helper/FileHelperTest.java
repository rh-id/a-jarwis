package m.co.rh.id.a_jarwis.base.provider.component.helper;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import m.co.rh.id.alogger.AndroidLogger;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderModule;
import m.co.rh.id.aprovider.ProviderRegistry;

/**
 * Instrumented tests of the FileHelper temp file lifecycle (GitHub issue #16):
 * every temp file must live in its own uuid sub directory of the tmp root,
 * the purge must delete aged files together with the uuid directories they
 * leave empty, but never a directory that still holds a file (recent or
 * excluded temp paths may still be referenced by a persisted navigator
 * snapshot), and the uri copy variant must copy the source bytes exactly
 * while leaving no partial file or directory behind on a failure.
 * <p>
 * Every test uses a unique file name prefix so the tests never interfere
 * with each other or with real app temp files.
 */
@RunWith(AndroidJUnit4.class)
public class FileHelperTest {

    private static final long HOUR_MILLIS = 60L * 60L * 1000L;
    private static final long TWO_HOURS_MILLIS = 2L * HOUR_MILLIS;
    /**
     * Larger than two copy buffers (8192 bytes each) so the uri copy test
     * exercises several full buffer chunks plus a partial tail chunk
     */
    private static final int URI_COPY_SIZE = 25000;

    private static long sTestSequence;

    private static Provider mProvider;
    private static FileHelper mFileHelper;

    private Context mAppContext;
    private File mTmpRoot;

    @BeforeClass
    public static void beforeAnyTest() {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        mProvider = Provider.createProvider(appContext,
                new FileHelperTestProviderModule());
        mFileHelper = mProvider.get(FileHelper.class);
    }

    @AfterClass
    public static void afterAnyTest() {
        if (mProvider != null) {
            mProvider.dispose();
        }
    }

    @Before
    public void beforeEachTest() {
        mAppContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        mTmpRoot = new File(mAppContext.getCacheDir(), "/tmp");
        assertTrue("the tmp root must exist, it is created by the FileHelper"
                        + " constructor",
                mTmpRoot.isDirectory());
    }

    /**
     * A created temp file must use the requested name inside a canonical uuid
     * directory that lives directly in the tmp root (never in the tmp root
     * itself), the file and its (then empty) uuid dir are removed after the
     * assertions
     */
    @Test
    public void createTempFileProducesUuidDirLayout() throws IOException {
        String fileName = testPrefix() + "layout.bin";
        File tmpFile = mFileHelper.createTempFile(fileName);
        try {
            assertTrue("the temp file must exist", tmpFile.isFile());
            assertEquals("the temp file must use the requested name",
                    fileName, tmpFile.getName());
            File parentDir = tmpFile.getParentFile();
            assertNotNull("the temp file must have a parent dir", parentDir);
            assertNotEquals("the parent dir must not be the tmp root itself",
                    mTmpRoot.getAbsolutePath(), parentDir.getAbsolutePath());
            UUID parentUuid = UUID.fromString(parentDir.getName());
            assertEquals("the parent dir name must be a canonical uuid",
                    parentUuid.toString(), parentDir.getName());
            File parentParent = parentDir.getParentFile();
            assertNotNull("the uuid dir must have a parent", parentParent);
            assertEquals("the uuid dir must live directly in the tmp root",
                    mTmpRoot.getAbsolutePath(), parentParent.getAbsolutePath());
            System.out.println("FILE_HELPER_TEST: layout " + parentDir.getName()
                    + "/" + tmpFile.getName());
        } finally {
            tmpFile.delete();
            File parentDir = tmpFile.getParentFile();
            if (parentDir != null) {
                parentDir.delete();
            }
        }
    }

    /**
     * The purge must delete an aged temp file AND the uuid directory it
     * leaves empty, this is the fix for the unbounded directory accumulation
     * of GitHub issue #16
     */
    @Test
    public void purgeRemovesAgedFileAndItsEmptyUuidDir() throws IOException {
        String prefix = testPrefix();
        File agedFile = mFileHelper.createTempFile(prefix + "aged.bin");
        File parentDir = agedFile.getParentFile();
        try {
            assertTrue("setLastModified must work on the app cache file",
                    agedFile.setLastModified(
                            System.currentTimeMillis() - TWO_HOURS_MILLIS));

            mFileHelper.deleteTempFiles(prefix, HOUR_MILLIS);

            assertFalse("the aged temp file must be deleted", agedFile.exists());
            assertFalse("the uuid dir left empty by the purge must be deleted",
                    parentDir.exists());
        } finally {
            agedFile.delete();
            parentDir.delete();
        }
    }

    /**
     * The purge must keep a recent temp file and its uuid directory
     */
    @Test
    public void purgeKeepsRecentFileAndItsDir() throws IOException {
        String prefix = testPrefix();
        File recentFile = mFileHelper.createTempFile(prefix + "recent.bin");
        File parentDir = recentFile.getParentFile();
        try {
            mFileHelper.deleteTempFiles(prefix, HOUR_MILLIS);

            assertTrue("the recent temp file must be kept", recentFile.isFile());
            assertTrue("the uuid dir of the kept temp file must be kept",
                    parentDir.isDirectory());
        } finally {
            recentFile.delete();
            parentDir.delete();
        }
    }

    /**
     * The core guard against breaking the persisted navigator snapshot
     * restore: when a purge only removes one of the two files inside the
     * same uuid dir (the aged one), the dir must be kept as long as it
     * still holds the recent one
     */
    @Test
    public void purgeKeepsDirThatStillHoldsARecentFile() throws IOException {
        String prefix = testPrefix();
        File agedFile = mFileHelper.createTempFile(prefix + "aged.bin");
        File parentDir = agedFile.getParentFile();
        // a second, recent file inside the same uuid dir, e.g. the kept
        // source copy of a restored editor session
        File recentFile = new File(parentDir, prefix + "recent.bin");
        assertTrue(recentFile.createNewFile());
        try {
            assertTrue("setLastModified must work on the app cache file",
                    agedFile.setLastModified(
                            System.currentTimeMillis() - TWO_HOURS_MILLIS));

            mFileHelper.deleteTempFiles(prefix, HOUR_MILLIS);

            assertFalse("the aged temp file must be deleted", agedFile.exists());
            assertTrue("the recent temp file must be kept", recentFile.isFile());
            assertTrue("the uuid dir must be kept while it still holds the"
                            + " recent file",
                    parentDir.isDirectory());
            File[] remaining = parentDir.listFiles();
            assertNotNull("the kept dir must stay listable", remaining);
            assertEquals("the kept dir must hold exactly the recent file",
                    1, remaining.length);
            assertEquals("the kept dir must hold exactly the recent file",
                    recentFile.getName(), remaining[0].getName());
        } finally {
            recentFile.delete();
            parentDir.delete();
        }
    }

    /**
     * An excluded (protected) aged temp file must be kept together with its
     * uuid directory
     */
    @Test
    public void excludePathsKeepsFileAndItsDir() throws IOException {
        String prefix = testPrefix();
        File excludedFile = mFileHelper.createTempFile(prefix + "excluded.bin");
        File parentDir = excludedFile.getParentFile();
        try {
            assertTrue("setLastModified must work on the app cache file",
                    excludedFile.setLastModified(
                            System.currentTimeMillis() - TWO_HOURS_MILLIS));
            Set<String> excludePaths = new HashSet<>();
            excludePaths.add(excludedFile.getAbsolutePath());

            mFileHelper.deleteTempFiles(prefix, HOUR_MILLIS, excludePaths);

            assertTrue("the excluded temp file must be kept",
                    excludedFile.isFile());
            assertTrue("the uuid dir of the excluded temp file must be kept",
                    parentDir.isDirectory());
        } finally {
            excludedFile.delete();
            parentDir.delete();
        }
    }

    /**
     * The uri copy variant must produce a byte identical copy of the source
     * (the pattern is larger than the copy buffers so several full chunks
     * plus a partial tail chunk are exercised), the copy and its (then
     * empty) uuid dir are removed after the assertions
     */
    @Test
    public void createTempFileFromUriCopiesSourceBytesExactly()
            throws IOException {
        byte[] sourceBytes = new byte[URI_COPY_SIZE];
        new Random(42).nextBytes(sourceBytes);
        File sourceFile = File.createTempFile(testPrefix() + "uri_src_",
                ".bin", mAppContext.getCacheDir());
        try (OutputStream outputStream = new FileOutputStream(sourceFile)) {
            outputStream.write(sourceBytes);
        }
        File tmpFile = null;
        try {
            tmpFile = mFileHelper.createTempFile(testPrefix() + "copied.bin",
                    Uri.fromFile(sourceFile));
            assertTrue("the copied temp file must exist", tmpFile.isFile());
            assertEquals("the copy must keep the full source size",
                    URI_COPY_SIZE, tmpFile.length());
            assertArrayEquals("the copied bytes must be identical to the"
                            + " source",
                    sourceBytes, readAllBytes(tmpFile));
            System.out.println("FILE_HELPER_TEST: uri copy of " + URI_COPY_SIZE
                    + " bytes is byte identical");
        } finally {
            if (tmpFile != null) {
                tmpFile.delete();
                File parentDir = tmpFile.getParentFile();
                if (parentDir != null) {
                    parentDir.delete();
                }
            }
            sourceFile.delete();
        }
    }

    /**
     * Copying from a missing source file must throw an IOException (the
     * content resolver cannot open it) and leave no partial temp file and no
     * partial uuid dir behind
     */
    @Test
    public void createTempFileFromMissingSourceThrowsAndCleansUp() {
        String prefix = testPrefix();
        String fileName = prefix + "missing_source.bin";
        Uri missingSourceUri = Uri.fromFile(new File(mAppContext.getCacheDir(),
                "nonexistent_" + System.nanoTime() + ".bin"));
        List<String> dirsBefore = tmpRootDirNames();

        Throwable thrown = assertThrows(IOException.class,
                () -> mFileHelper.createTempFile(fileName, missingSourceUri));
        System.out.println("FILE_HELPER_TEST: missing source failed with: "
                + thrown);

        assertNoLeftoverTempFile(fileName, dirsBefore);
    }

    /**
     * Copying from an unresolvable content uri (unknown authority) must
     * throw an IOException and leave no partial temp file and no partial
     * uuid dir behind
     */
    @Test
    public void createTempFileFromUnresolvableUriThrowsAndCleansUp() {
        String prefix = testPrefix();
        String fileName = prefix + "unresolvable.bin";
        Uri unresolvableUri = Uri.parse("content://" + prefix
                + System.nanoTime() + ".missing.authority/no_file.bin");
        List<String> dirsBefore = tmpRootDirNames();

        Throwable thrown = assertThrows(IOException.class,
                () -> mFileHelper.createTempFile(fileName, unresolvableUri));
        System.out.println("FILE_HELPER_TEST: unresolvable uri failed with: "
                + thrown);

        assertNoLeftoverTempFile(fileName, dirsBefore);
    }

    /**
     * Builds a unique per test file name prefix so tests never interfere
     * with each other or with real app temp files
     */
    private static String testPrefix() {
        return "fh_test_" + System.nanoTime() + "_" + (++sTestSequence) + "_";
    }

    /**
     * Reads the whole file with plain stream code, no API level dependent
     * convenience method
     */
    private static byte[] readAllBytes(File file) throws IOException {
        try (InputStream inputStream = new FileInputStream(file);
             ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = inputStream.read(buffer)) != -1) {
                outputStream.write(buffer, 0, read);
            }
            return outputStream.toByteArray();
        }
    }

    /**
     * The uuid dir names of the tmp root at a point in time
     */
    private List<String> tmpRootDirNames() {
        File[] dirs = mTmpRoot.listFiles();
        List<String> names = new ArrayList<>();
        if (dirs != null) {
            for (File dir : dirs) {
                names.add(dir.getName());
            }
        }
        return names;
    }

    /**
     * Asserts a failed createTempFile(uri) call left nothing behind: no file
     * with the attempted name under any uuid dir of the tmp root (the
     * partial copy must have been deleted by the failure cleanup) and no new
     * uuid dir either (the empty partial dir must have been removed too)
     */
    private void assertNoLeftoverTempFile(String fileName,
                                          List<String> dirsBefore) {
        File[] dirsNow = mTmpRoot.listFiles();
        assertNotNull("the tmp root must stay listable", dirsNow);
        Set<String> dirNamesBefore = new HashSet<>(dirsBefore);
        Set<String> dirNamesNow = new HashSet<>();
        for (File dir : dirsNow) {
            dirNamesNow.add(dir.getName());
            File[] children = dir.listFiles();
            if (children == null) {
                // not a listable dir, nothing temp-like to check here
                continue;
            }
            for (File child : children) {
                assertFalse("a failed temp copy must not leave the partial"
                                + " file behind: " + child.getAbsolutePath(),
                        fileName.equals(child.getName()));
            }
        }
        assertEquals("a failed temp copy must not leave a new uuid dir"
                        + " behind", dirNamesBefore, dirNamesNow);
    }

    /**
     * Registers only the components this test needs: the logger first (the
     * FileHelper constructor resolves it, the BaseProviderModule registers it
     * before the helpers for the same reason), then the same helper
     * registration the BaseProviderModule performs
     */
    private static class FileHelperTestProviderModule implements ProviderModule {

        @Override
        public void provides(ProviderRegistry providerRegistry,
                             Provider provider) {
            providerRegistry.register(ILogger.class,
                    () -> new AndroidLogger(ILogger.VERBOSE));
            providerRegistry.register(FileHelper.class,
                    () -> new FileHelper(provider));
        }

        @Override
        public void dispose(Provider provider) {
            // nothing to dispose
        }
    }
}
