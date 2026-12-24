package dev.nquangit.corestra.ui.scenario;

import java.util.ArrayDeque;
import java.util.Deque;

/** Bounded undo/redo snapshots with one step for a continuous field edit. */
final class ScenarioHistory<T> {
    private final int limit;
    private final Deque<T> undo = new ArrayDeque<>();
    private final Deque<T> redo = new ArrayDeque<>();
    private String typingKey;

    ScenarioHistory(int limit) {
        this.limit = Math.max(1, limit);
    }

    void record(T before, String key, boolean typing) {
        if (!(typing && key != null && key.equals(typingKey))) {
            undo.addLast(before);
            while (undo.size() > limit) undo.removeFirst();
        }
        typingKey = typing ? key : null;
        redo.clear();
    }

    T undo(T current) {
        if (undo.isEmpty()) return current;
        redo.addLast(current);
        typingKey = null;
        return undo.removeLast();
    }

    T redo(T current) {
        if (redo.isEmpty()) return current;
        undo.addLast(current);
        typingKey = null;
        return redo.removeLast();
    }

    boolean canUndo() { return !undo.isEmpty(); }
    boolean canRedo() { return !redo.isEmpty(); }
    void clear() { undo.clear(); redo.clear(); typingKey = null; }
}
