package com.eyelink.features.remotecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Point
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.eyelink.grpc.proto.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private const val TAG = "EyeLinkAccessibility"
private const val GESTURE_DURATION_MS = 50L
private const val LONG_PRESS_DURATION_MS = 500L

/**
 * AccessibilityService that translates gRPC ControlEvent into real Android gestures.
 *
 * Registration: must be enabled in Android Settings → Accessibility.
 * The service runs in the main process; gesture injection is non-blocking via callback.
 */
class EyeLinkAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    // Singleton-style access so ConnectionService can push events to us
    companion object {
        private val _isEnabled = MutableStateFlow(false)
        val isEnabled: StateFlow<Boolean> = _isEnabled

        @Volatile
        private var instance: EyeLinkAccessibilityService? = null

        /**
         * Dispatches a control event to the running service.
         * No-op if accessibility is not enabled.
         */
        fun dispatch(event: ControlEvent): Boolean {
            val service = instance ?: return false
            service.handleEvent(event)
            return true
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isEnabled.value = true
        Log.d(TAG, "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        // Not inspecting UI events — only injecting gestures
    }

    override fun onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        _isEnabled.value = false
        Log.d(TAG, "Accessibility service destroyed")
    }

    private fun handleEvent(event: ControlEvent) {
        when (event.eventCase) {
            ControlEvent.EventCase.TOUCH -> handleTouch(event.touch)
            ControlEvent.EventCase.KEY -> handleKey(event.key)
            ControlEvent.EventCase.SCROLL -> handleScroll(event.scroll)
            ControlEvent.EventCase.GESTURE -> handleGesture(event.gesture)
            ControlEvent.EventCase.SYSTEM -> handleSystem(event.system)
            else -> Log.w(TAG, "Unknown event case: ${event.eventCase}")
        }
    }

    private fun handleTouch(touch: TouchEvent) {
        val displaySize = getDisplaySize()
        val x = (touch.x * displaySize.x).coerceIn(0f, displaySize.x.toFloat())
        val y = (touch.y * displaySize.y).coerceIn(0f, displaySize.y.toFloat())

        when (touch.action) {
            TouchAction.TOUCH_ACTION_DOWN, TouchAction.TOUCH_ACTION_UP -> {
                val path = Path().apply { moveTo(x, y) }
                val stroke = GestureDescription.StrokeDescription(
                    path,
                    0L,
                    GESTURE_DURATION_MS,
                )
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                dispatchGesture(gesture, null, null)
            }

            TouchAction.TOUCH_ACTION_MOVE -> {
                // Move events are batched — handled by swipe logic in handleGesture
                val path = Path().apply { moveTo(x, y) }
                val stroke = GestureDescription.StrokeDescription(path, 0L, GESTURE_DURATION_MS)
                dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
            }

            else -> {}
        }
    }

    private fun handleKey(key: KeyEvent) {
        when (key.action) {
            KeyAction.KEY_ACTION_MULTIPLE -> {
                // Text input: paste via performGlobalAction is not reliable;
                // inject character-by-character using InputMethodService fallback
                injectText(key.text)
            }

            KeyAction.KEY_ACTION_DOWN, KeyAction.KEY_ACTION_UP -> {
                val androidKeyCode = key.keyCode
                val ev = android.view.KeyEvent(
                    System.currentTimeMillis(),
                    System.currentTimeMillis(),
                    if (key.action == KeyAction.KEY_ACTION_DOWN)
                        android.view.KeyEvent.ACTION_DOWN
                    else
                        android.view.KeyEvent.ACTION_UP,
                    androidKeyCode,
                    0,
                    key.metaState,
                )
                // Use reflection to access injectInputEvent (available in Accessibility context)
                runCatching {
                    val clazz = Class.forName("android.hardware.input.InputManager")
                    val method = clazz.getMethod(
                        "injectInputEvent",
                        android.view.InputEvent::class.java,
                        Int::class.java,
                    )
                    val im = clazz.getMethod("getInstance").invoke(null)
                    method.invoke(im, ev, 0)
                }.onFailure {
                    Log.w(TAG, "Key injection fallback failed", it)
                }
            }

            else -> {}
        }
    }

    private fun handleScroll(scroll: ScrollEvent) {
        val displaySize = getDisplaySize()
        val startX = (scroll.x * displaySize.x).coerceIn(0f, displaySize.x.toFloat())
        val startY = (scroll.y * displaySize.y).coerceIn(0f, displaySize.y.toFloat())

        // Convert scroll delta to swipe gesture (invert Y for natural scroll)
        val endX = (startX - scroll.deltaX * displaySize.x * 0.3f)
            .coerceIn(0f, displaySize.x.toFloat())
        val endY = (startY - scroll.deltaY * displaySize.y * 0.3f)
            .coerceIn(0f, displaySize.y.toFloat())

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 150L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun handleGesture(gesture: GestureEvent) {
        when (gesture.type) {
            GestureType.GESTURE_TYPE_LONG_PRESS -> {
                val displaySize = getDisplaySize()
                val x = (gesture.cx * displaySize.x).coerceIn(0f, displaySize.x.toFloat())
                val y = (gesture.cy * displaySize.y).coerceIn(0f, displaySize.y.toFloat())
                val path = Path().apply { moveTo(x, y) }
                val stroke = GestureDescription.StrokeDescription(
                    path, 0L, LONG_PRESS_DURATION_MS
                )
                dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
            }

            GestureType.GESTURE_TYPE_PINCH -> {
                // Pinch = two simultaneous strokes moving toward/away from center
                val displaySize = getDisplaySize()
                val cx = gesture.cx * displaySize.x
                val cy = gesture.cy * displaySize.y
                val offset = 150f  // pixels between two fingers
                val scale = gesture.scale.coerceIn(0.1f, 10f)

                // Finger 1: starts at (cx - offset, cy), ends scaled
                val path1 = Path().apply {
                    moveTo(cx - offset, cy)
                    lineTo(cx - offset * scale, cy)
                }
                // Finger 2: starts at (cx + offset, cy), ends scaled
                val path2 = Path().apply {
                    moveTo(cx + offset, cy)
                    lineTo(cx + offset * scale, cy)
                }
                val stroke1 = GestureDescription.StrokeDescription(path1, 0L, 200L)
                val stroke2 = GestureDescription.StrokeDescription(path2, 0L, 200L)
                val pinchGesture = GestureDescription.Builder()
                    .addStroke(stroke1)
                    .addStroke(stroke2)
                    .build()
                dispatchGesture(pinchGesture, null, null)
            }

            else -> {}
        }
    }

    private fun handleSystem(system: SystemEvent) {
        val action = when (system.action) {
            SystemAction.SYSTEM_ACTION_BACK -> GLOBAL_ACTION_BACK
            SystemAction.SYSTEM_ACTION_HOME -> GLOBAL_ACTION_HOME
            SystemAction.SYSTEM_ACTION_RECENTS -> GLOBAL_ACTION_RECENTS
            SystemAction.SYSTEM_ACTION_NOTIFICATIONS -> GLOBAL_ACTION_NOTIFICATIONS
            SystemAction.SYSTEM_ACTION_QUICK_SETTINGS -> GLOBAL_ACTION_QUICK_SETTINGS
            else -> {
                Log.w(TAG, "Unhandled system action: ${system.action}")
                return
            }
        }
        performGlobalAction(action)
    }

    private fun injectText(text: String) {
        // Find focused input field via accessibility tree and fill text
        rootInActiveWindow?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
            ?.let { node ->
                val args = android.os.Bundle().apply {
                    putCharSequence(
                        android.view.accessibility.AccessibilityNodeInfo
                            .ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        text,
                    )
                }
                node.performAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT,
                    args,
                )
                node.recycle()
            }
    }

    private fun getDisplaySize(): Point {
        val display = getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
        val point = Point()
        display?.getRealSize(point)
        return if (point.x == 0) Point(1080, 1920) else point  // safe default
    }
}
