package org.wordpress.android.port.editor

/**
 * Immutable undo/redo history stack for block editor edits.
 */
data class EditorHistory<T>(
    val undoStack: List<T> = emptyList(),
    val redoStack: List<T> = emptyList(),
    val maxEntries: Int = 50,
) {
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun record(previous: T): EditorHistory<T> {
        if (undoStack.lastOrNull() == previous) return this
        val nextUndo = (undoStack + previous).takeLast(maxEntries)
        return copy(undoStack = nextUndo, redoStack = emptyList())
    }

    fun undo(current: T): Pair<T, EditorHistory<T>>? {
        val target = undoStack.lastOrNull() ?: return null
        val nextHistory = copy(
            undoStack = undoStack.dropLast(1),
            redoStack = (redoStack + current).takeLast(maxEntries),
        )
        return target to nextHistory
    }

    fun redo(current: T): Pair<T, EditorHistory<T>>? {
        val target = redoStack.lastOrNull() ?: return null
        val nextHistory = copy(
            undoStack = (undoStack + current).takeLast(maxEntries),
            redoStack = redoStack.dropLast(1),
        )
        return target to nextHistory
    }

    fun clearRedo(): EditorHistory<T> = if (redoStack.isEmpty()) this else copy(redoStack = emptyList())

    fun clear(): EditorHistory<T> = copy(undoStack = emptyList(), redoStack = emptyList())
}
