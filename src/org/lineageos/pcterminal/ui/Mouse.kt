package org.lineageos.pcterminal.ui

import android.util.Log
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import org.lineageos.pcterminal.core.terminal.KeyModifiers
import org.lineageos.pcterminal.core.terminal.MouseAction
import org.lineageos.pcterminal.core.terminal.MouseButton
import org.lineageos.pcterminal.core.terminal.MouseReport
import org.lineageos.pcterminal.core.terminal.MouseTracking
import org.lineageos.pcterminal.core.terminal.SelectionUnit
import org.lineageos.pcterminal.core.terminal.TerminalKey
import org.lineageos.pcterminal.core.terminal.TextPoint
import org.lineageos.pcterminal.core.terminal.TextSelection

private const val SCROLL_LINES = 3

/** Opt-in input log: `adb shell setprop log.tag.PcTerminalInput DEBUG` turns it on, `setprop ... ''` off. */
private const val INPUT_TAG = "PcTerminalInput"

private val BUTTONS: Map<MouseButton, (PointerButtons) -> Boolean> = mapOf(
    MouseButton.LEFT to { it.isPrimaryPressed },
    MouseButton.MIDDLE to { it.isTertiaryPressed },
    MouseButton.RIGHT to { it.isSecondaryPressed },
)

/** A single click selects by characters, a double click by words, a triple click by lines. */
private val CLICK_UNITS = listOf(SelectionUnit.CHARACTER, SelectionUnit.WORD, SelectionUnit.LINE)

/** Drag points fall on the nearest edge between cells; word and line points on the cell under the mouse. */
private val UNIT_COLUMNS: Map<SelectionUnit, (Float, Int) -> Int> = mapOf(
    SelectionUnit.CHARACTER to { x, cols -> x.roundToInt().coerceIn(0, cols) },
    SelectionUnit.WORD to { x, cols -> floor(x).toInt().coerceIn(0, cols - 1) },
    SelectionUnit.LINE to { x, cols -> floor(x).toInt().coerceIn(0, cols - 1) },
)

/**
 * One thing the wheel can do: [use] it when [matches]; lines > 0 is towards the newest output. [step] is how many
 * lines one unit of it moves (a wheel notch sent to the program moves [SCROLL_LINES]), so a touchpad scroll
 * hands it whole units only.
 */
private class WheelUse(
    val step: Int,
    val matches: (PointerEvent) -> Boolean,
    val use: (PointerInputChange, PointerEvent, Int) -> Unit,
)

/**
 * A touchpad's two-finger scroll as Compose hands it over: Compose turns the fake finger classified
 * `CLASSIFICATION_TWO_FINGER_SWIPE` into a mouse pointer with these event types, the distance in
 * [PointerInputChange.panOffset], instead of a press, moves and a release.
 */
private val PAN_TYPES = setOf(PointerEventType.PanStart, PointerEventType.PanMove, PointerEventType.PanEnd)

/** A touchpad's scroll, pinch and multi-finger swipe arrive as a fake finger with one of these classifications. */
private val TOUCHPAD_GESTURES = setOf(
    MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE,
    MotionEvent.CLASSIFICATION_MULTI_FINGER_SWIPE,
    MotionEvent.CLASSIFICATION_PINCH,
)

/** A touchpad gesture, not a finger on the screen: it presses no button and brings no on-screen keyboard. */
fun isTouchpadGesture(event: PointerEvent): Boolean = event.classification in TOUCHPAD_GESTURES

/** The Y distance of a touchpad scroll event and its batched samples, in pixels, positive towards the newest output. */
private fun readPanDistance(change: PointerInputChange): Float =
    change.historical.fold(change.panOffset.y) { sum, sample -> sum + sample.panOffset.y }

/** One line per pointer event when the input log is on, to see what the terminal receives. */
private fun logPointerEvent(event: PointerEvent) {
    if (!Log.isLoggable(INPUT_TAG, Log.DEBUG)) return
    val change = event.changes.firstOrNull()
    val motion = event.motionEvent
    Log.d(
        INPUT_TAG,
        "${event.type} classification=${event.classification} buttons=${motion?.buttonState} " +
            "pointer=${change?.type} pressed=${change?.pressed} pan=${change?.let(::readPanDistance)} " +
            "wheel=${change?.scrollDelta} action=${motion?.actionMasked} source=0x${motion?.source?.toString(16)} " +
            "tool=${motion?.getToolType(0)}",
    )
}

/** Where the buttons held now go: the program, or the terminal's own selection, menu and paste. */
private interface MouseTarget {
    fun onPress(button: MouseButton, change: PointerInputChange, event: PointerEvent)
    fun onRelease(button: MouseButton, change: PointerInputChange, event: PointerEvent)
    fun onMove(change: PointerInputChange, event: PointerEvent)
}

/**
 * The mouse in one terminal. While the program asks for mouse reports (vim, htop, mc) its buttons, moves and
 * wheel go to the program, unless Shift is held, as in other terminals. Otherwise the left button selects
 * (double click: words, triple click: lines), the right one opens the menu, the middle one pastes the last
 * selection and the wheel scrolls back (on the alternate screen, where there is no history, it sends arrows).
 * A touchpad's two-finger scroll does what the wheel does, one line per line height the fingers move.
 */
class MouseHandler(private val state: TerminalViewState, private val metrics: CellMetrics, doubleClickMs: Long) {
    private val session = state.session
    private val clicks = ClickCounter(doubleClickMs)
    private val program = ProgramMouse()
    private val selection = SelectionMouse()
    private var held = emptySet<MouseButton>()
    private var target: MouseTarget = selection

    /** Lines of the current touchpad scroll not yet handed to a [WheelUse]. */
    private var panLines = 0f

    /** Ordered: the first use of the wheel that matches takes the turn. */
    private val wheels = listOf(
        WheelUse(SCROLL_LINES, ::isForProgram, ::sendWheel),
        WheelUse(1, { session.isAlternateScreen }) { _, _, lines -> sendArrows(lines) },
        WheelUse(1, { true }) { _, _, lines -> state.scrollBy(-lines) },
    )

    fun onPointerEvent(event: PointerEvent) {
        logPointerEvent(event)
        val change = event.changes.firstOrNull() ?: return
        if (event.type == PointerEventType.Scroll) return onWheel(change, event)
        if (event.type in PAN_TYPES) return onPan(change, event)
        // Pinches and multi-finger swipes: their fake finger is no click and no selection.
        if (isTouchpadGesture(event)) return
        val pressed = findPressed(change, event)
        if (held.isEmpty()) target = if (isForProgram(event)) program else selection
        val previous = held
        held = pressed
        (pressed - previous).forEach { target.onPress(it, change, event) }
        (previous - pressed).forEach { target.onRelease(it, change, event) }
        if (event.type == PointerEventType.Move) target.onMove(change, event)
    }

    /** Mouse buttons by their state; a finger on a touch screen counts as the left button. */
    private fun findPressed(change: PointerInputChange, event: PointerEvent): Set<MouseButton> {
        if (change.type == PointerType.Touch) return if (change.pressed) setOf(MouseButton.LEFT) else emptySet()
        return BUTTONS.filterValues { it(event.buttons) }.keys
    }

    private fun isForProgram(event: PointerEvent): Boolean =
        session.mouseTracking != MouseTracking.NONE && !event.keyboardModifiers.isShiftPressed

    private fun onWheel(change: PointerInputChange, event: PointerEvent) {
        val lines = (change.scrollDelta.y * SCROLL_LINES).roundToInt()
        if (lines == 0) return
        wheels.first { it.matches(event) }.use(change, event, lines)
    }

    /**
     * A touchpad's two-finger scroll: PanStart begins it, each PanMove carries the distance moved since the
     * last one (per batched sample, not accumulated), PanEnd closes it with none.
     */
    private fun onPan(change: PointerInputChange, event: PointerEvent) {
        if (event.type == PointerEventType.PanStart) panLines = 0f
        panLines += readPanDistance(change) / metrics.height
        val wheel = wheels.first { it.matches(event) }
        val units = (panLines / wheel.step).toInt()
        if (units == 0) return
        panLines -= units * wheel.step
        wheel.use(change, event, units * wheel.step)
    }

    /** One wheel button press per notch, down for a positive [lines]. */
    private fun sendWheel(change: PointerInputChange, event: PointerEvent, lines: Int) {
        val button = if (lines > 0) MouseButton.WHEEL_DOWN else MouseButton.WHEEL_UP
        val (row, col) = findCell(change.position)
        repeat((abs(lines) / SCROLL_LINES).coerceAtLeast(1)) {
            session.sendMouse(MouseReport(MouseAction.PRESS, button, row, col, readModifiers(event)))
        }
    }

    private fun sendArrows(lines: Int) {
        val key = if (lines > 0) TerminalKey.DOWN else TerminalKey.UP
        repeat(abs(lines)) { session.sendKey(key, KeyModifiers.NONE) }
    }

    /** The screen cell under [position], inside the screen. */
    private fun findCell(position: Offset): Pair<Int, Int> =
        findRow(position).coerceIn(0, session.rows - 1) to floor(position.x / metrics.width).toInt().coerceIn(0, session.cols - 1)

    private fun findRow(position: Offset): Int = floor(position.y / metrics.height).toInt()

    private fun readModifiers(event: PointerEvent): KeyModifiers = event.keyboardModifiers.let {
        KeyModifiers(shift = it.isShiftPressed, alt = it.isAltPressed, ctrl = it.isCtrlPressed)
    }

    /** Reports to the program: presses, releases and, when it asked, moves to another cell. */
    private inner class ProgramMouse : MouseTarget {
        private var lastCell: Pair<Int, Int>? = null

        override fun onPress(button: MouseButton, change: PointerInputChange, event: PointerEvent) =
            send(MouseAction.PRESS, button, change, event)

        override fun onRelease(button: MouseButton, change: PointerInputChange, event: PointerEvent) =
            send(MouseAction.RELEASE, button, change, event)

        override fun onMove(change: PointerInputChange, event: PointerEvent) {
            val cell = findCell(change.position)
            if (cell == lastCell) return
            val button = held.firstOrNull()
            send(if (button == null) MouseAction.MOVE else MouseAction.DRAG, button, change, event)
        }

        private fun send(action: MouseAction, button: MouseButton?, change: PointerInputChange, event: PointerEvent) {
            val cell = findCell(change.position)
            lastCell = cell
            session.sendMouse(MouseReport(action, button, cell.first, cell.second, readModifiers(event)))
        }
    }

    /** The terminal's own use: select with the left button, the menu on the right one, paste with the middle one. */
    private inner class SelectionMouse : MouseTarget {
        private val presses: Map<MouseButton, (PointerInputChange, PointerEvent) -> Unit> = mapOf(
            MouseButton.LEFT to ::onLeftPress,
            MouseButton.RIGHT to { change, _ -> state.menuPosition = change.position },
            MouseButton.MIDDLE to { _, _ -> state.pastePrimary() },
        )

        override fun onPress(button: MouseButton, change: PointerInputChange, event: PointerEvent) {
            presses[button]?.invoke(change, event)
        }

        /** Ctrl+click opens a hyperlink, as in other terminals; any other click starts a selection. */
        private fun onLeftPress(change: PointerInputChange, event: PointerEvent) {
            val (row, col) = findCell(change.position)
            if (event.keyboardModifiers.isCtrlPressed && state.openLink(row, col)) return
            startSelection(change)
        }

        override fun onRelease(button: MouseButton, change: PointerInputChange, event: PointerEvent) {
            if (button == MouseButton.LEFT) state.finishSelection()
        }

        override fun onMove(change: PointerInputChange, event: PointerEvent) {
            if (MouseButton.LEFT !in held) return
            val current = state.selection ?: return
            scrollPastEdge(change.position)
            state.selection = current.moveFocus(findPoint(change.position, current.unit))
        }

        private fun startSelection(change: PointerInputChange) {
            val count = clicks.count(change.uptimeMillis, findCell(change.position))
            val unit = CLICK_UNITS[count - 1]
            val point = findPoint(change.position, unit)
            state.selection = TextSelection(point, point, unit, session.isAlternateScreen)
        }

        /** Dragging above or below the terminal scrolls the history one line per move. */
        private fun scrollPastEdge(position: Offset) {
            val row = findRow(position)
            if (row < 0) state.scrollBy(1)
            if (row >= session.rows) state.scrollBy(-1)
        }

        private fun findPoint(position: Offset, unit: SelectionUnit): TextPoint {
            val row = findRow(position).coerceIn(0, session.rows - 1)
            val col = UNIT_COLUMNS.getValue(unit)(position.x / metrics.width, session.cols)
            return TextPoint(session.findLineNumber(row, state.scrollOffset), col)
        }
    }
}

/** Counts presses on the same cell within the double click time: 1, 2, 3, then 1 again. */
private class ClickCounter(private val timeoutMs: Long) {
    private var count = 0
    private var lastTime = 0L
    private var lastCell: Pair<Int, Int>? = null

    fun count(time: Long, cell: Pair<Int, Int>): Int {
        val isRepeat = time - lastTime <= timeoutMs && cell == lastCell
        count = if (isRepeat) count % CLICK_UNITS.size + 1 else 1
        lastTime = time
        lastCell = cell
        return count
    }
}
