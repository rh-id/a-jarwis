package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import static org.junit.Assert.assertEquals;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectStreamConstants;

import m.co.rh.id.a_jarwis.ml_engine.model.BlurConfig;

/**
 * Instrumented test of the {@link BlurConfig} censor style field, which will
 * execute on an Android device. No provider/engine setup is needed: the
 * config is a plain Serializable model, the tests pin the default/normalize
 * behavior and the legacy snapshot compatibility (the released 2.4.0
 * snapshots serialize no style field, a missing int field deserializes as 0
 * which STYLE_BLUR deliberately is).
 *
 * @see <a href="http://d.android.com/tools/testing">Testing documentation</a>
 */
@RunWith(AndroidJUnit4.class)
public class BlurConfigTest {

    @Test
    public void defaultCtor_styleIsBlur() {
        BlurConfig config = new BlurConfig();
        assertEquals(BlurConfig.STYLE_BLUR, config.getStyle());
    }

    @Test
    public void twoArgCtor_styleIsBlur() {
        BlurConfig config = new BlurConfig(BlurConfig.SHAPE_SQUARE,
                BlurConfig.STRENGTH_MAX);
        assertEquals(BlurConfig.STYLE_BLUR, config.getStyle());
    }

    @Test
    public void threeArgCtor_unknownStyleNormalizesToBlur() {
        BlurConfig config = new BlurConfig(BlurConfig.SHAPE_ELLIPSE,
                BlurConfig.STRENGTH_DEFAULT, 7);
        assertEquals(BlurConfig.STYLE_BLUR, config.getStyle());
    }

    @Test
    public void normalize_unknownStyleFallsBackToBlur() {
        BlurConfig config = new BlurConfig();
        config.setStyle(999);
        config.normalize();
        assertEquals(BlurConfig.STYLE_BLUR, config.getStyle());
    }

    @Test
    public void copyCtor_preservesNonDefaultStyle() {
        BlurConfig config = new BlurConfig(BlurConfig.SHAPE_SQUARE,
                BlurConfig.STRENGTH_MAX, BlurConfig.STYLE_PIXELATE);
        BlurConfig copy = new BlurConfig(config);
        assertEquals(BlurConfig.STYLE_PIXELATE, copy.getStyle());
        assertEquals(config, copy);
    }

    /**
     * The legacy snapshot linchpin: a released 2.4.0-era BlurConfig has only
     * the mShape/mStrength fields, so its hand-written serialized byte form
     * (the released class shape: SC_SERIALIZABLE descriptor with two int
     * fields, serialVersionUID 1, the raw field values, serialized by a
     * class that defined only a readObject, no writeObject) must deserialize
     * with the new class and normalize the missing style field to STYLE_BLUR
     * instead of failing.
     * The bytes are assembled through a plain DataOutputStream: the stream
     * tokens AND the field values must reach the stream unframed, an
     * ObjectOutputStream's extended write methods would wrap each of them
     * in a TC_BLOCKDATA record (which makes readObject fail) and a
     * TC_BLOCKDATA-framed value record under the SC_SERIALIZABLE-only flags
     * would decode as garbage (the reader reads the values raw).
     */
    @Test
    public void deserialize_legacySnapshotWithoutStyleField_fallsBackToBlur()
            throws IOException, ClassNotFoundException {
        int shape = BlurConfig.SHAPE_SQUARE;
        int strength = BlurConfig.STRENGTH_MAX;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            // stream header
            out.writeShort(ObjectStreamConstants.STREAM_MAGIC);
            out.writeShort(ObjectStreamConstants.STREAM_VERSION);
            // TC_OBJECT + the released class descriptor (no style field)
            out.writeByte(ObjectStreamConstants.TC_OBJECT);
            out.writeByte(ObjectStreamConstants.TC_CLASSDESC);
            out.writeUTF("m.co.rh.id.a_jarwis.ml_engine.model.BlurConfig");
            out.writeLong(1L);
            out.writeByte(ObjectStreamConstants.SC_SERIALIZABLE);
            out.writeShort(2);
            out.writeByte('I');
            out.writeUTF("mShape");
            out.writeByte('I');
            out.writeUTF("mStrength");
            out.writeByte(ObjectStreamConstants.TC_ENDBLOCKDATA);
            // no superclass descriptor beyond Object
            out.writeByte(ObjectStreamConstants.TC_NULL);
            // the raw class data of the released snapshot
            out.writeInt(shape);
            out.writeInt(strength);
        }
        try (ObjectInputStream in = new ObjectInputStream(
                new ByteArrayInputStream(bytes.toByteArray()))) {
            BlurConfig restored = (BlurConfig) in.readObject();
            assertEquals(shape, restored.getShape());
            assertEquals(strength, restored.getStrength());
            assertEquals("a legacy snapshot without the style field must keep "
                    + "the blur behavior it was saved with",
                    BlurConfig.STYLE_BLUR, restored.getStyle());
        }
    }
}
