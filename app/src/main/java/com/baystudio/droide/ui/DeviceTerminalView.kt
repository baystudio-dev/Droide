package com.baystudio.droide.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.AttributeSet
import android.view.ActionMode
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import com.baystudio.droide.core.DevicePtySessionHandle
import com.baystudio.droide.core.CodingKeyboardMode
import com.baystudio.droide.core.DeviceTerminalEmulator
import com.baystudio.droide.core.TerminalUiUpdateDispatcher
import com.baystudio.droide.core.DroideTerminalPalette
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalEmulator
import com.termux.view.TerminalRenderer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt








class DeviceTerminalView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs), DeviceTerminalEmulator.UiListener {

    private var session: DevicePtySessionHandle? = null
    private var model: DeviceTerminalEmulator? = null
    private var textSizeSp = NativeTerminalTextSize.DEFAULT_SP
    private var renderer = createRenderer()
    private var fontWidth = renderer.fontWidth
    private var lineSpacing = renderer.fontLineSpacing
    private var lineSpacingAndAscent = measureLineSpacingAndAscent()
    private var topRow = 0
    private var scrollRemainder = 0f
    private var selection: DeviceTerminalEmulator.Selection? = null
    private var actionMode: ActionMode? = null
    private var cursorVisible = true
    private var dispatchingTouchClick = false
    @Volatile private var screenGeneration = 0
    private val screenUpdates = TerminalUiUpdateDispatcher(
        schedule = { action ->
            val callback = Runnable(action)
            postOnAnimation(callback)
            val cancel = { removeCallbacks(callback); Unit }
            cancel
        },
        update = ::updateScreen,
    )
    private var appliedPalette: DroideTerminalPalette? = null
    private var terminalBackgroundColor = Color.BLACK
    internal var accessoryModifiers: AccessoryModifierController? = null
    private val codingKeyboard = CodingKeyboardController(terminal = true)
    private val keyboardActivation = TerminalKeyboardActivation()
    internal val imeOwner = TerminalImeOwner()
    private val mousePress = TerminalMousePress()
    private var lastMouseColumn = 1
    private var lastMouseRow = 1
    private var pendingAccent = 0

    private fun invalidateKeyboardInput() {
        imeOwner.invalidate()
        pendingAccent = 0
    }

    private fun invalidateInput() {
        invalidateKeyboardInput()
        val button = mousePress.takeButton() ?: return
        val terminal = model ?: return
        if (terminal.isMouseTrackingActive()) terminal.sendMouseEvent(button, lastMouseColumn, lastMouseRow, false)
    }

    fun applyKeyboardMode(mode: CodingKeyboardMode) = codingKeyboard.applyMode(this, mode)

    private val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    private val inputMethodManager: InputMethodManager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val next = (textSizeSp * detector.scaleFactor).coerceIn(NativeTerminalTextSize.MIN_SP, NativeTerminalTextSize.MAX_SP)
            if (abs(next - textSizeSp) >= 0.2f) setTextSizeSp(next)
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (!canActivateTerminal()) return true
            val wasSelecting = selection != null
            clearSelection()
            if (!wasSelecting && e.x >= 0 && e.y >= lineSpacingAndAscent && e.x < width && e.y < height) {
                // Do not clamp a tap in the margin onto the last URL character.
                val column = (e.x / fontWidth.coerceAtLeast(1f)).toInt()
                val row = ((e.y - lineSpacingAndAscent) / lineSpacing.coerceAtLeast(1)).toInt() + topRow
                val terminal = model ?: return true
                if (terminal.isMouseTrackingActive()) {
                    // A touch tap is a click for a TUI, as on the native Termux surface.
                    // Drag gestures still reach onScroll for wheel/scrollback handling.
                    val (mouseColumn, mouseRow) = visibleCoordinates(e.x, e.y)
                    terminal.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, mouseColumn + 1, mouseRow + 1, true)
                    terminal.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, mouseColumn + 1, mouseRow + 1, false)
                    notifyTouchClick()
                    return true
                }
                terminal.linkAt(column, row)?.let { url ->
                    TerminalLinkOpener.open(context, url)
                    notifyTouchClick()
                    return true
                }
            }
            requestTerminalFocus(e)
            notifyTouchClick()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            val (column, row) = terminalCoordinates(e.x, e.y)
            selection = DeviceTerminalEmulator.Selection(column, row, column, row)
            invalidate()
            showSelectionActions()
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (selection != null) {
                val start = selection ?: return true
                val (column, row) = terminalCoordinates(e2.x, e2.y)
                selection = start.copy(endX = column, endY = row)
                invalidate()
                return true
            }
            scrollRemainder += distanceY
            val rowDelta = (scrollRemainder / lineSpacing.coerceAtLeast(1)).toInt()
            if (rowDelta != 0) {
                scrollRemainder -= rowDelta * lineSpacing
                scrollRows(rowDelta, e2)
            }
            return true
        }
    })

    private val cursorBlink = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || windowVisibility != VISIBLE) return
            cursorVisible = !cursorVisible
            model?.setCursorBlinkState(cursorVisible)
            postDelayed(this, 600L)
        }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        isVerticalScrollBarEnabled = true
        setBackgroundColor(terminalBackgroundColor)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    }

    fun applyTheme(palette: DroideTerminalPalette) {
        if (appliedPalette == palette) return
        appliedPalette = palette
        if (terminalBackgroundColor != palette.background) {
            terminalBackgroundColor = palette.background
            setBackgroundColor(terminalBackgroundColor)
        }
        invalidate()
    }

    fun attachSession(value: DevicePtySessionHandle) {
        if (session === value) {
            model?.setUiListener(this)
            updateTerminalSize()
            return
        }
        screenGeneration++
        keyboardActivation.cancel()
        invalidateInput()
        actionMode?.finish()
        actionMode = null
        model?.clearUiListener(this)
        session = value
        model = value.terminalEmulator
        model?.setUiListener(this)
        topRow = 0
        selection = null
        updateTerminalSize()
        restartActiveInput()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        screenUpdates.attach()
        model?.setUiListener(this)
        onTitleChanged(session?.terminalTitle?.value)
        removeCallbacks(cursorBlink)
        post(cursorBlink)
    }

    override fun onDetachedFromWindow() {
        screenGeneration++
        keyboardActivation.cancel()
        invalidateInput()
        screenUpdates.detach()
        removeCallbacks(cursorBlink)
        model?.clearUiListener(this)
        actionMode?.finish()
        actionMode = null
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            keyboardActivation.cancel()
            invalidateInput()
        }
        removeCallbacks(cursorBlink)
        if (isAttachedToWindow && visibility == VISIBLE) post(cursorBlink)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        // Keyboard focus can move while this view still owns an Android pointer gesture.
        if (!gainFocus) invalidateKeyboardInput()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) restartActiveInput() else invalidateInput()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isShown) restartActiveInput()
        else {
            keyboardActivation.cancel()
            invalidateInput()
        }
    }

    private fun restartActiveInput() {
        if (isFocused && hasWindowFocus() && canActivateTerminal() && inputMethodManager.isActive(this)) {
            inputMethodManager.restartInput(this)
        }
    }

    fun release() {
        screenGeneration++
        keyboardActivation.cancel()
        invalidateInput()
        screenUpdates.detach()
        removeCallbacks(cursorBlink)
        model?.clearUiListener(this)
        actionMode?.finish()
        actionMode = null
        model = null
        session = null
        accessoryModifiers = null
        onFocusChangeListener = null
    }

    override fun onScreenChanged() {
        screenUpdates.request()
    }

    private fun updateScreen() {
        if (!isAttachedToWindow) return
        val terminal = model ?: return
        val shift = terminal.consumeScrollCounter()
        val history = terminal.activeTranscriptRows()
        topRow = if (topRow < 0) (topRow - shift).coerceIn(-history, 0) else 0
        selection = selection?.clamp(terminal.columns(), history, terminal.rows())
        awakenScrollBars()
        invalidate()
    }

    override fun onTitleChanged(title: String?) {
        val generation = screenGeneration
        post {
            if (generation == screenGeneration && isAttachedToWindow) {
                contentDescription = title?.takeIf { it.isNotBlank() } ?: "Device Workstation terminal"
            }
        }
    }

    override fun onCopyTextRequested(text: String) {
        val generation = screenGeneration
        post {
            if (generation == screenGeneration && isAttachedToWindow) copyToClipboard(text)
        }
    }

    override fun onPasteRequested() {
        val generation = screenGeneration
        post {
            if (generation == screenGeneration && isAttachedToWindow) pasteFromClipboard()
        }
    }

    override fun onInputRejected(message: String) {
        val generation = screenGeneration
        post {
            if (generation == screenGeneration && isAttachedToWindow) {
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onBell() {
        val generation = screenGeneration
        post {
            if (generation == screenGeneration && isAttachedToWindow) {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(terminalBackgroundColor)
        model?.render(renderer, canvas, topRow, selection)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateTerminalSize()
    }

    override fun computeVerticalScrollRange(): Int {
        val terminal = model ?: return 1
        return terminal.activeTranscriptRows() + terminal.rows()
    }

    override fun computeVerticalScrollExtent(): Int = model?.rows() ?: 1

    override fun computeVerticalScrollOffset(): Int {
        val terminal = model ?: return 0
        return terminal.activeTranscriptRows() + topRow
    }

    override fun onCheckIsTextEditor(): Boolean = session != null

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val owner = session ?: return null
        val lease = imeOwner.connect(owner, { session }) { isFocused && hasWindowFocus() && canActivateTerminal() }
        val connection = NativeTerminalInputConnection.create(this, lease,
            commitToTerminal = { text ->
                writeImeText(TerminalImeProtocol.normalizeCommittedText(text))
                true
            },
            dispatchToTerminal = ::dispatchKeyEvent,
        )
        connection.literalInputAllowed = { (accessoryModifiers?.androidMetaState() ?: 0) == 0 }
        codingKeyboard.configure(connection, outAttrs, multiline = false)
        return connection
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        handleTerminalPasteKey(event, ::pasteFromClipboard) || super.dispatchKeyEvent(event)

    @Suppress("DEPRECATION")
    override fun onKeyMultiple(keyCode: Int, repeatCount: Int, event: KeyEvent): Boolean {
        codingKeyboard.handlePendingTerminalKey(event)?.let { return it }
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN && session != null && event.characters != null) {
            writeImeText(TerminalImeProtocol.normalizeCommittedText(event.characters))
            return true
        }
        return super.onKeyMultiple(keyCode, repeatCount, event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        codingKeyboard.handlePendingTerminalKey(event)?.let { return it }
        val terminal = model ?: return super.onKeyDown(keyCode, event)
        if (selection != null) clearSelection()
        if (event.isSystem && keyCode != KeyEvent.KEYCODE_ESCAPE) return super.onKeyDown(keyCode, event)

        val accessory = accessoryModifiers
        val control = event.isCtrlPressed || accessory?.isActive(AccessoryModifier.CTRL) == true
        val leftAlt = (event.metaState and KeyEvent.META_ALT_LEFT_ON) != 0 || accessory?.isActive(AccessoryModifier.ALT) == true
        val shift = event.isShiftPressed || accessory?.isActive(AccessoryModifier.SHIFT) == true
        var modifiers = 0
        if (control) modifiers = modifiers or KeyHandler.KEYMOD_CTRL
        if (event.isAltPressed || leftAlt) modifiers = modifiers or KeyHandler.KEYMOD_ALT
        if (shift) modifiers = modifiers or KeyHandler.KEYMOD_SHIFT
        if (event.isNumLockOn) modifiers = modifiers or KeyHandler.KEYMOD_NUM_LOCK

        // Leave Function-modified arrows to Android's hardware key map fallback.
        if (!event.isFunctionPressed) {
            if (pendingAccent != 0 && keyCode == KeyEvent.KEYCODE_DEL && (modifiers and KeyHandler.KEYMOD_NUM_LOCK.inv()) == 0) {
                pendingAccent = 0
                return true
            }
            terminal.keySequence(keyCode, modifiers)?.let {
                pendingAccent = 0
                writeText(it)
                accessory?.consumeArmed()
                return true
            }
        }

        var effectiveMetaState = event.metaState and KeyEvent.META_CTRL_MASK.inv()
        if ((event.metaState and KeyEvent.META_ALT_RIGHT_ON) == 0) {
            effectiveMetaState = effectiveMetaState and (KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON).inv()
        }
        if (shift) effectiveMetaState = effectiveMetaState or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        val unicode = event.getUnicodeChar(effectiveMetaState)
        if (unicode == 0) return super.onKeyDown(keyCode, event)
        val accent = if (control || leftAlt) 0 else pendingAccent
        if (unicode and KeyCharacterMap.COMBINING_ACCENT != 0) {
            if (accent != 0) writeCodePoint(accent, control, leftAlt)
            pendingAccent = unicode and KeyCharacterMap.COMBINING_ACCENT_MASK
        } else {
            pendingAccent = 0
            val combined = if (accent == 0) 0 else KeyCharacterMap.getDeadChar(accent, unicode)
            if (accent != 0 && combined == 0) writeCodePoint(accent, control, leftAlt)
            writeCodePoint(if (combined == 0) unicode else combined, control, leftAlt)
        }
        accessory?.consumeArmed()
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        codingKeyboard.handlePendingTerminalKey(event) ?: super.onKeyUp(keyCode, event)

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.consumeHorizontalTerminalWheel { button ->
                val terminal = model
                if (terminal != null && terminal.isMouseTrackingActive()) {
                    val (column, row) = visibleCoordinates(event.x, event.y)
                    terminal.sendMouseEvent(button, column + 1, row + 1, true)
                }
            }) return true
        if (event.isFromSource(InputDevice.SOURCE_MOUSE) && event.action == MotionEvent.ACTION_SCROLL) {
            val up = event.getAxisValue(MotionEvent.AXIS_VSCROLL) > 0f
            scrollRows(if (up) -3 else 3, event)
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) codingKeyboard.forgetTerminalReplay()
        scaleDetector.onTouchEvent(event)
        val terminal = model
        if (terminal != null && event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            val tracking = terminal.isMouseTrackingActive()
            val button = mousePress.buttonFor(event, tracking)
            if (tracking) {
                if (button != null) {
                    val (column, row) = visibleCoordinates(event.x, event.y)
                    lastMouseColumn = column + 1
                    lastMouseRow = row + 1
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            terminal.sendMouseEvent(button, lastMouseColumn, lastMouseRow, true)
                            requestFocus()
                        }
                        MotionEvent.ACTION_MOVE -> if (button == TerminalEmulator.MOUSE_LEFT_BUTTON &&
                            event.isButtonPressed(MotionEvent.BUTTON_PRIMARY)) {
                            terminal.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON_MOVED, lastMouseColumn, lastMouseRow, true)
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                            terminal.sendMouseEvent(button, lastMouseColumn, lastMouseRow, false)
                    }
                }
                return true
            }
        }
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun canActivateTerminal(): Boolean =
        isEnabled && isAttachedToWindow && isShown && windowVisibility == VISIBLE && model != null

    private fun notifyTouchClick() {
        // The coordinate-specific tap was already handled. Only publish its View click here;
        // opening a URL or clicking a TUI must not also summon the keyboard.
        val previous = dispatchingTouchClick
        dispatchingTouchClick = true
        try {
            performClick()
        } finally {
            dispatchingTouchClick = previous
        }
    }

    override fun performClick(): Boolean {
        if (!canActivateTerminal()) return false
        super.performClick()
        if (!dispatchingTouchClick && canActivateTerminal()) {
            // Accessibility/keyboard activation has no terminal cell coordinates.
            codingKeyboard.forgetTerminalReplay()
            clearSelection()
            requestTerminalFocus()
        }
        return true
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_CLICK && !canActivateTerminal()) return false
        return super.performAccessibilityAction(action, arguments)
    }

    private fun scrollRows(delta: Int, event: MotionEvent?) {
        if (delta == 0) return
        val terminal = model ?: return
        val steps = abs(delta).coerceAtMost(20)
        if (terminal.isMouseTrackingActive()) {
            val (column, visibleRow) = event?.let { visibleCoordinates(it.x, it.y) } ?: (0 to 0)
            val button = if (delta < 0) TerminalEmulator.MOUSE_WHEELUP_BUTTON else TerminalEmulator.MOUSE_WHEELDOWN_BUTTON
            repeat(steps) { terminal.sendMouseEvent(button, column + 1, visibleRow + 1, true) }
            return
        }
        if (terminal.isAlternateBufferActive()) {
            val keyCode = if (delta < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
            terminal.keySequence(keyCode, 0)?.let { sequence -> repeat(steps) { writeText(sequence) } }
            return
        }
        val history = terminal.activeTranscriptRows()
        topRow = (topRow + delta).coerceIn(-history, 0)
        awakenScrollBars()
        invalidate()
    }

    private fun writeImeText(text: String) {
        if (text.isNotEmpty()) pendingAccent = 0
        val accessory = accessoryModifiers
        if (accessory != null && (accessory.hasCtrlOrAlt() || accessory.isActive(AccessoryModifier.SHIFT))) {
            text.codePoints().forEach { codePoint ->
                writeCodePoint(
                    if (accessory.isActive(AccessoryModifier.SHIFT)) Character.toUpperCase(codePoint) else codePoint,
                    accessory.isActive(AccessoryModifier.CTRL),
                    accessory.isActive(AccessoryModifier.ALT),
                )
                accessory.consumeArmed()
            }
        } else {
            writeText(text)
        }
    }

    internal fun prepareAccessoryModifierChange(): Boolean = codingKeyboard.prepareTerminalExternalInput()

    internal fun sendAccessoryText(text: String) {
        if (text.isEmpty() || !codingKeyboard.prepareTerminalExternalInput()) return
        writeImeText(text)
        requestFocus()
    }

    internal fun sendAccessoryKey(keyCode: Int, forcedMetaState: Int = 0) {
        dispatchAccessoryKey(this, keyCode, forcedMetaState)
        requestFocus()
    }

    private fun writeText(text: String) {
        if (text.isEmpty()) return
        followLiveCursorForInput()
        cursorVisible = true
        model?.setCursorBlinkState(true)
        session?.writeRaw(text)
    }

     
    private fun followLiveCursorForInput() {
        if (topRow == 0) return
        topRow = 0
        awakenScrollBars()
        invalidate()
    }

    private fun writeCodePoint(original: Int, control: Boolean, alt: Boolean) {
        var codePoint = original
        if (control) {
            codePoint = when (codePoint) {
                in 'a'.code..'z'.code -> codePoint - 'a'.code + 1
                in 'A'.code..'Z'.code -> codePoint - 'A'.code + 1
                ' '.code, '2'.code -> 0
                '['.code, '3'.code -> 27
                '\\'.code, '4'.code -> 28
                ']'.code, '5'.code -> 29
                '^'.code, '6'.code -> 30
                '_'.code, '7'.code, '/'.code -> 31
                '8'.code -> 127
                else -> codePoint
            }
        }
        val value = String(Character.toChars(codePoint))
        writeText((if (alt) "\u001b" else "") + value)
    }

    private fun requestTerminalFocus(pointer: MotionEvent? = null) {
        val generation = screenGeneration
        keyboardActivation.activate(this, pointer) { generation == screenGeneration && canActivateTerminal() }
    }

    private fun pasteFromClipboard() {
        val target = model ?: return
        val generation = screenGeneration
        fun current() = generation == screenGeneration && target === model && canActivateTerminal() && hasWindowFocus()
        if (!current()) return
        runUiCatching(onError = { Toast.makeText(context, "Paste failed: ${it.message ?: "clipboard unavailable"}", Toast.LENGTH_SHORT).show() }) {
            val manager = clipboard ?: error("Clipboard unavailable")
            val clip = manager.primaryClip ?: return@runUiCatching
            if (clip.itemCount == 0) return@runUiCatching
            val text = clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
            if (text.isNotEmpty()) {
                if (!current() || !codingKeyboard.prepareTerminalExternalInput() || !current()) {
                    Toast.makeText(context, "Terminal changed; the whole paste was rejected", Toast.LENGTH_LONG).show()
                } else if (target.paste(text)) {
                    followLiveCursorForInput()
                }
            }
        }
    }

    private fun copySelection(): Boolean {
        val current = selection ?: return false
        val terminal = model ?: return false
        if (!copyToClipboard(terminal.selectedText(current))) return false
        clearSelection()
        return true
    }

    private fun copyToClipboard(text: String): Boolean =
        runUiCatching(onError = { Toast.makeText(context, "Copy failed; the selection is available to retry", Toast.LENGTH_LONG).show() }) {
            clipboard?.setPrimaryClip(ClipData.newPlainText("terminal", text)) ?: error("Clipboard unavailable")
            true
        } == true

    private fun selectAll() {
        val terminal = model ?: return
        selection = DeviceTerminalEmulator.Selection(
            startX = 0,
            startY = -terminal.activeTranscriptRows(),
            endX = terminal.columns() - 1,
            endY = terminal.rows() - 1,
        )
        invalidate()
    }

    private fun showSelectionActions() {
        val previousMode = actionMode
        actionMode = null
        previousMode?.finish()
        val target = model ?: return
        val owner = session ?: return
        val generation = screenGeneration
        var link: String? = null
        fun current() = generation == screenGeneration && target === model && owner === session &&
            isAttachedToWindow && isShown && hasWindowFocus()
        fun selectedLink(): String? = selection?.let(target::selectedLink)
        fun updateLink(menu: Menu): Boolean {
            val next = selectedLink()
            val changed = next != link
            link = next
            menu.findItem(NativeTerminalSelectionCallback.ACTION_COPY_LINK)?.isVisible = next != null
            menu.findItem(NativeTerminalSelectionCallback.ACTION_OPEN_LINK)?.isVisible = next != null
            return changed
        }
        actionMode = startActionMode(object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                if (!current()) return false
                menu.add(0, ACTION_COPY, 0, "Copy")
                menu.add(0, ACTION_PASTE, 1, "Paste")
                menu.add(0, ACTION_SELECT_ALL, 2, "Select all")
                menu.add(0, NativeTerminalSelectionCallback.ACTION_COPY_LINK, 0, "Copy link")
                menu.add(0, NativeTerminalSelectionCallback.ACTION_OPEN_LINK, 1, "Open link")
                updateLink(menu)
                return true
            }
            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = current() && updateLink(menu)
            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                if (!current()) return true
                when (item.itemId) {
                    NativeTerminalSelectionCallback.ACTION_COPY_LINK, NativeTerminalSelectionCallback.ACTION_OPEN_LINK -> {
                        val destination = link?.takeIf { it == selectedLink() } ?: return true
                        val success = if (item.itemId == NativeTerminalSelectionCallback.ACTION_COPY_LINK)
                            copyToClipboard(destination) else TerminalLinkOpener.open(context, destination)
                        if (!success) return true
                    }
                    ACTION_COPY -> if (!copySelection()) return true
                    ACTION_PASTE -> pasteFromClipboard()
                    ACTION_SELECT_ALL -> selectAll()
                    else -> return false
                }
                if (item.itemId != ACTION_SELECT_ALL) mode.finish()
                return true
            }
            override fun onDestroyActionMode(mode: ActionMode) {
                if (actionMode === mode) {
                    actionMode = null
                    selection = null
                    invalidate()
                }
            }
        })
    }

    private fun clearSelection() {
        selection = null
        actionMode?.finish()
        actionMode = null
        invalidate()
    }

    private fun terminalCoordinates(x: Float, y: Float): Pair<Int, Int> {
        val terminal = model ?: return 0 to 0
        val column = (x / fontWidth.coerceAtLeast(1f)).toInt().coerceIn(0, terminal.columns() - 1)
        val visibleRow = ((y - lineSpacingAndAscent) / lineSpacing.coerceAtLeast(1)).toInt().coerceIn(0, terminal.rows() - 1)
        val row = (visibleRow + topRow).coerceIn(-terminal.activeTranscriptRows(), terminal.rows() - 1)
        return column to row
    }

    private fun visibleCoordinates(x: Float, y: Float): Pair<Int, Int> {
        val terminal = model ?: return 0 to 0
        val column = (x / fontWidth.coerceAtLeast(1f)).toInt().coerceIn(0, terminal.columns() - 1)
        val row = ((y - lineSpacingAndAscent) / lineSpacing.coerceAtLeast(1)).toInt().coerceIn(0, terminal.rows() - 1)
        return column to row
    }

    private fun updateTerminalSize() {
        if (width <= 0 || height <= 0) return
        val columns = (width / fontWidth.coerceAtLeast(1f)).toInt().coerceAtLeast(2)
        val rows = (height / lineSpacing.coerceAtLeast(1)).coerceAtLeast(2)
        session?.resize(columns, rows)
    }

    private fun setTextSizeSp(value: Float) {
        textSizeSp = value
        renderer = createRenderer()
        fontWidth = renderer.fontWidth
        lineSpacing = renderer.fontLineSpacing
        lineSpacingAndAscent = measureLineSpacingAndAscent()
        topRow = 0
        updateTerminalSize()
        invalidate()
    }

    private fun textSizePx(): Int = nativeTerminalTextSizePixels(context, textSizeSp)
    private fun createPaint(): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = textSizePx().toFloat()
    }
    private fun createRenderer(): TerminalRenderer = TerminalRenderer(textSizePx(), Typeface.MONOSPACE)
    private fun measureLineSpacingAndAscent(): Int {
        val paint = createPaint()
        return ceil(paint.fontSpacing.toDouble()).toInt() + ceil(paint.ascent().toDouble()).toInt()
    }

    private fun DeviceTerminalEmulator.Selection.clamp(columns: Int, transcriptRows: Int, visibleRows: Int) = copy(
        startX = startX.coerceIn(0, columns - 1),
        startY = startY.coerceIn(-transcriptRows, visibleRows - 1),
        endX = endX.coerceIn(0, columns - 1),
        endY = endY.coerceIn(-transcriptRows, visibleRows - 1),
    )

    companion object {
        private const val ACTION_COPY = 1
        private const val ACTION_PASTE = 2
        private const val ACTION_SELECT_ALL = 3
    }
}
