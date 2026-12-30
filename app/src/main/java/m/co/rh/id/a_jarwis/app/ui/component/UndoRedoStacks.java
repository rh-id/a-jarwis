package m.co.rh.id.a_jarwis.app.ui.component;

import java.io.Serializable;
import java.util.ArrayDeque;

/**
 * Serializable undo/redo stack pair for an editor page's
 * {@code Serializable} state object: both deques are persisted with the
 * state, so an undone entry survives a process death and the navigator
 * snapshot along with the rest of the editor state (the generic bound
 * keeps every element serializable too). Entries pushed with
 * {@link #pushUndo(Object)} pop in LIFO order from
 * {@link #popUndo()}; a popped undo entry moves to the redo stack with
 * {@link #pushRedo(Object)} and comes back with {@link #popRedo()}, and
 * {@link #clearRedo()} implements the standard editor semantics where a
 * newly committed edit invalidates the redo branch. A page may use only
 * one half (e.g. a stroke redo stack whose undo stack is the live stroke
 * list itself). Java deserialization does not run the constructor, an
 * older snapshot without this field stays null — the owning state's
 * {@code readObject} must re-create it (see the editor pages' states).
 *
 * @param <T> element type, must be Serializable to live inside a
 *            persisted editor state
 */
public class UndoRedoStacks<T extends Serializable> implements Serializable {
    private static final long serialVersionUID = 1L;

    private final ArrayDeque<T> mUndoStack = new ArrayDeque<>();
    private final ArrayDeque<T> mRedoStack = new ArrayDeque<>();

    /**
     * Push an entry onto the undo stack (the newest undo)
     */
    public void pushUndo(T entry) {
        mUndoStack.push(entry);
    }

    /**
     * Pop the newest undo entry.
     *
     * @return the entry or null when the stack is empty
     */
    public T popUndo() {
        return mUndoStack.pollFirst();
    }

    /**
     * @return the newest undo entry without popping it, null when empty
     */
    public T peekUndo() {
        return mUndoStack.peekFirst();
    }

    /**
     * Push an undone entry onto the redo stack (the newest redo)
     */
    public void pushRedo(T entry) {
        mRedoStack.push(entry);
    }

    /**
     * Pop the newest redo entry (the one to re-apply).
     *
     * @return the entry or null when the stack is empty
     */
    public T popRedo() {
        return mRedoStack.pollFirst();
    }

    /**
     * @return the newest redo entry without popping it, null when empty
     */
    public T peekRedo() {
        return mRedoStack.peekFirst();
    }

    /**
     * Discard every redo entry (a new commit invalidates the redo branch)
     */
    public void clearRedo() {
        mRedoStack.clear();
    }

    /**
     * @return number of entries on the undo stack
     */
    public int undoSize() {
        return mUndoStack.size();
    }

    /**
     * @return number of entries on the redo stack
     */
    public int redoSize() {
        return mRedoStack.size();
    }

    /**
     * @return true when {@link #popUndo()} has an entry
     */
    public boolean canUndo() {
        return !mUndoStack.isEmpty();
    }

    /**
     * @return true when {@link #popRedo()} has an entry
     */
    public boolean canRedo() {
        return !mRedoStack.isEmpty();
    }
}
