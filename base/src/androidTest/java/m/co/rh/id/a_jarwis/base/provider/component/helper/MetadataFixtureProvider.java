package m.co.rh.id.a_jarwis.base.provider.component.helper;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Minimal test ContentProvider of {@link ImageHelperMetadataTest}: serves a
 * fixture file from the test cache dir through a plain content uri whose
 * unredacted bridge CANNOT apply (a non-MediaProvider authority with no
 * media uri), so the granted-but-not-ensured fallback path is exercised
 * against a source the plain read still opens (declared in the androidTest
 * manifest, never exported).
 */
public class MetadataFixtureProvider extends ContentProvider {

    static final String AUTHORITY = "m.co.rh.id.a_jarwis.base.test.metadatafixture";

    /**
     * Fixed file name the provider serves, the test writes its fixture to
     * this path before reading it through the content uri
     */
    static final String FIXTURE_FILE_NAME = "metadata_fixture_bridge.jpg";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        File fixtureFile = new File(getContext().getCacheDir(),
                FIXTURE_FILE_NAME);
        return ParcelFileDescriptor.open(fixtureFile,
                ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    public String getType(Uri uri) {
        return "image/jpeg";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        return 0;
    }
}
