package com.music.bitchord.desktop

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import java.awt.Color
import java.awt.Toolkit
import java.awt.Window
import java.util.concurrent.atomic.AtomicBoolean

/**
 * macOS native window frame and vibrancy bridge via AppKit and Objective-C runtime (JNA).
 * Attaches an NSVisualEffectView to provide authentic macOS frosted glass materials
 * behind the window chrome.
 */
internal object DesktopMacFrame {

    private val installed = AtomicBoolean(false)
    private var windowPtr: Pointer? = null
    private var effectViewPtr: Pointer? = null
    @Volatile
    private var currentBackdropKind: Int = 0

    private interface LibObjC : Library {
        fun objc_getClass(name: String): Pointer?
        fun sel_registerName(name: String): Pointer
        fun objc_allocateClassPair(superclass: Pointer, name: String, extraBytes: Long): Pointer?
        fun objc_registerClassPair(cls: Pointer)
        fun class_addMethod(cls: Pointer, name: Pointer, imp: Callback, types: String): Boolean
        fun object_getClass(obj: Pointer): Pointer?
        fun class_getName(cls: Pointer): String?
    }

    private interface FieldEditorCallback : Callback {
        fun invoke(self: Pointer, _cmd: Pointer, sender: Pointer?, client: Pointer?): Pointer?
    }

    /**
     * AWT's window delegate says it answers -windowWillReturnFieldEditor:toObject: and then throws
     * when asked, which aborts the process. A borderless window never asks; a titled one does as
     * soon as its (hidden) title field is laid out or restyled. Nil means "use the window's own".
     */
    private val noFieldEditorRef = object : FieldEditorCallback {
        override fun invoke(self: Pointer, _cmd: Pointer, sender: Pointer?, client: Pointer?): Pointer? = null
    }

    /**
     * Gives AWT's window delegate the field-editor answer it claims, before the first window is
     * made: the titled main window would otherwise abort on its first layout. Called from main.
     */
    fun prepareAppKit() {
        if (!DesktopPlatform.isMac) return
        Toolkit.getDefaultToolkit() // loads AWT's AppKit classes
        val o = objc ?: return
        o.objc_getClass("AWTWindow")?.let(::addFieldEditorAnswer)
    }

    private fun addFieldEditorAnswer(cls: Pointer) {
        val o = objc ?: return
        val added = o.class_addMethod(
            cls, o.sel_registerName("windowWillReturnFieldEditor:toObject:"), noFieldEditorRef, "@@:@@",
        )
        DesktopTrackLog.log("DesktopMacFrame: field editor answer on ${o.class_getName(cls)}: $added")
    }

    private interface ActionCallback : Callback {
        fun invoke(self: Pointer, _cmd: Pointer, arg: Pointer)
    }

    private val objc: LibObjC? by lazy {
        if (!DesktopPlatform.isMac) null
        else runCatching { Native.load("objc", LibObjC::class.java) }.getOrNull()
    }

    private val msgSend by lazy {
        if (!DesktopPlatform.isMac) null
        else runCatching { NativeLibrary.getInstance("objc").getFunction("objc_msgSend") }.getOrNull()
    }

    // Keep strong references to callbacks so they are not garbage collected by JNA
    private val callbackRef = object : ActionCallback {
        override fun invoke(self: Pointer, _cmd: Pointer, arg: Pointer) {
            runCatching {
                applyNativeBackdropOnMainThread(currentBackdropKind)
            }.onFailure {
                DesktopTrackLog.log("DesktopMacFrame main thread error: ${it.message}")
            }
        }
    }

    private val activateCallbackRef = object : ActionCallback {
        override fun invoke(self: Pointer, _cmd: Pointer, arg: Pointer) {
            runCatching {
                activateAppOnMainThread()
            }.onFailure {
                DesktopTrackLog.log("DesktopMacFrame activate main thread error: ${it.message}")
            }
        }
    }

    /** AppKit's full-screen notifications, however the Space was entered or left; see [install]. */
    private val fullScreenEnteredRef = object : ActionCallback {
        override fun invoke(self: Pointer, _cmd: Pointer, arg: Pointer) {
            DesktopTrackLog.log("DesktopMacFrame: entered full screen")
            DesktopWindowMode.onSystemFullScreen(true)
        }
    }
    private val fullScreenExitedRef = object : ActionCallback {
        override fun invoke(self: Pointer, _cmd: Pointer, arg: Pointer) {
            DesktopTrackLog.log("DesktopMacFrame: left full screen")
            DesktopWindowMode.onSystemFullScreen(false)
        }
    }

    private val helperInstance: Pointer? by lazy {
        initHelper()
    }

    private val selPerformOnMain: Pointer? by lazy {
        objc?.sel_registerName("performOnMainThread:on:withObject:waitUntilDone:")
    }

    private val selApplyBackdrop: Pointer? by lazy {
        objc?.sel_registerName("applyBackdrop:")
    }

    private val selActivateApp: Pointer? by lazy {
        objc?.sel_registerName("activateApp:")
    }

    private val threadUtilities: Pointer? by lazy {
        Toolkit.getDefaultToolkit() // Ensure AWT native libs are loaded
        objc?.objc_getClass("ThreadUtilities")
    }

    private fun initHelper(): Pointer? {
        val o = objc ?: return null
        val send = msgSend ?: return null
        val nsObjectClass = o.objc_getClass("NSObject") ?: return null
        val clsName = "BitChordMacFrameHelper"
        var cls = o.objc_getClass(clsName)
        if (cls == null) {
            cls = o.objc_allocateClassPair(nsObjectClass, clsName, 0L) ?: return null
            val sel = o.sel_registerName("applyBackdrop:")
            o.class_addMethod(cls, sel, callbackRef, "v@:@")
            val selActivate = o.sel_registerName("activateApp:")
            o.class_addMethod(cls, selActivate, activateCallbackRef, "v@:@")
            o.class_addMethod(cls, o.sel_registerName("fullScreenEntered:"), fullScreenEnteredRef, "v@:@")
            o.class_addMethod(cls, o.sel_registerName("fullScreenExited:"), fullScreenExitedRef, "v@:@")
            o.objc_registerClassPair(cls)
        }
        val selAlloc = o.sel_registerName("alloc")
        val selInit = o.sel_registerName("init")
        val alloc = send.invokePointer(arrayOf(cls, selAlloc)) ?: return null
        return send.invokePointer(arrayOf(alloc, selInit))
    }

    private fun isMainThread(): Boolean {
        val o = objc ?: return false
        val send = msgSend ?: return false
        val nsThreadClass = o.objc_getClass("NSThread") ?: return false
        val selIsMainThread = o.sel_registerName("isMainThread")
        return runCatching {
            send.invoke(Boolean::class.java, arrayOf(nsThreadClass, selIsMainThread)) as? Boolean
        }.getOrDefault(false) ?: false
    }

    private fun dispatchToMainThread() {
        val tu = threadUtilities ?: return
        val helper = helperInstance ?: return
        val selPerform = selPerformOnMain ?: return
        val selAction = selApplyBackdrop ?: return
        val send = msgSend ?: return
        send.invoke(arrayOf(tu, selPerform, selAction, helper, helper, false))
    }

    private fun dispatchActivateToMainThread() {
        val tu = threadUtilities ?: run {
            activateAppOnMainThread()
            return
        }
        val helper = helperInstance ?: run {
            activateAppOnMainThread()
            return
        }
        val selPerform = selPerformOnMain ?: run {
            activateAppOnMainThread()
            return
        }
        val selAction = selActivateApp ?: run {
            activateAppOnMainThread()
            return
        }
        val send = msgSend ?: run {
            activateAppOnMainThread()
            return
        }
        send.invoke(arrayOf(tu, selPerform, selAction, helper, helper, false))
    }

    internal fun isObjcAvailable(): Boolean {
        val o = objc ?: return false
        val nsWindowClass = o.objc_getClass("NSWindow")
        val nsEffectClass = o.objc_getClass("NSVisualEffectView")
        return nsWindowClass != null && nsEffectClass != null
    }

    private fun isNSWindow(ptr: Pointer?): Boolean {
        if (ptr == null || ptr == Pointer.NULL) return false
        val o = objc ?: return false
        val send = msgSend ?: return false
        val nsWindowClass = o.objc_getClass("NSWindow") ?: return false
        val selIsKindOfClass = o.sel_registerName("isKindOfClass:")
        return runCatching {
            send.invoke(Boolean::class.java, arrayOf(ptr, selIsKindOfClass, nsWindowClass)) as? Boolean
        }.getOrDefault(false) ?: false
    }

    private fun toNSWindow(handle: Pointer): Pointer {
        if (isNSWindow(handle)) return handle
        val o = objc ?: return handle
        val send = msgSend ?: return handle

        val selNsWindow = o.sel_registerName("nsWindow")
        val winFromNsWindow = runCatching {
            send.invokePointer(arrayOf(handle, selNsWindow))
        }.getOrNull()
        if (winFromNsWindow != null && isNSWindow(winFromNsWindow)) return winFromNsWindow

        val selWindow = o.sel_registerName("window")
        val winFromWindow = runCatching {
            send.invokePointer(arrayOf(handle, selWindow))
        }.getOrNull()
        if (winFromWindow != null && isNSWindow(winFromWindow)) return winFromWindow

        return handle
    }

    private fun findAppKitWindow(): Pointer? {
        val o = objc ?: return null
        val send = msgSend ?: return null
        val nsAppClass = o.objc_getClass("NSApplication") ?: return null
        val selSharedApp = o.sel_registerName("sharedApplication")
        val app = send.invokePointer(arrayOf(nsAppClass, selSharedApp)) ?: return null

        val selKeyWindow = o.sel_registerName("keyWindow")
        val keyWin = send.invokePointer(arrayOf(app, selKeyWindow))
        if (keyWin != null && isNSWindow(keyWin)) return keyWin

        val selMainWindow = o.sel_registerName("mainWindow")
        val mainWin = send.invokePointer(arrayOf(app, selMainWindow))
        if (mainWin != null && isNSWindow(mainWin)) return mainWin

        val selWindows = o.sel_registerName("windows")
        val windows = send.invokePointer(arrayOf(app, selWindows)) ?: return null
        val selCount = o.sel_registerName("count")
        val count = (send.invoke(Long::class.java, arrayOf(windows, selCount)) as? Number)?.toLong() ?: 0L
        val selObjAtIndex = o.sel_registerName("objectAtIndex:")
        for (i in 0 until count) {
            val win = send.invokePointer(arrayOf(windows, selObjAtIndex, i)) ?: continue
            if (isNSWindow(win)) return win
        }
        return null
    }

    private fun getWindowPointer(window: Window): Pointer? {
        try {
            val method = window.javaClass.getMethod("getWindowHandle")
            val handle = method.invoke(window) as? Long
            if (handle != null && handle != 0L) {
                return Pointer.createConstant(handle)
            }
        } catch (_: Throwable) {}

        // Fallback: search AppKit NSApplication windows
        findAppKitWindow()?.let { return it }

        // Fallback: AWT peer reflection
        return try {
            val peer = window.javaClass.getMethod("getPeer").invoke(window)
            val platformWindow = peer.javaClass.getMethod("getPlatformWindow").invoke(peer)
            var targetClass: Class<*>? = platformWindow.javaClass
            var field: java.lang.reflect.Field? = null
            while (targetClass != null && field == null) {
                field = runCatching { targetClass.getDeclaredField("ptr") }.getOrNull()
                targetClass = targetClass.superclass
            }
            if (field != null) {
                field.isAccessible = true
                val ptr = field.getLong(platformWindow)
                if (ptr != 0L) Pointer.createConstant(ptr) else null
            } else null
        } catch (_: Throwable) {
            null
        }
    }

    /** Prepares the window for macOS transparency and vibrancy. */
    fun install(window: Window): Boolean {
        if (!DesktopPlatform.isMac) return false

        // Clear AWT background layers immediately on the caller thread. AWT refuses a see-through
        // background on a decorated frame; that one is cleared natively instead (see
        // ensureWindowAndEffectView), so its Java background stays opaque.
        val decorated = (window as? java.awt.Frame)?.isUndecorated == false
        if (!decorated) window.background = Color(0, 0, 0, 0)
        (window as? javax.swing.RootPaneContainer)?.let { rpc ->
            rpc.contentPane?.background = Color(0, 0, 0, 0)
            (rpc.contentPane as? javax.swing.JComponent)?.isOpaque = false
            rpc.rootPane?.isOpaque = false
            rpc.rootPane?.background = Color(0, 0, 0, 0)
            rpc.rootPane?.putClientProperty("apple.awt.transparentTitleBar", true)
            rpc.rootPane?.putClientProperty("apple.awt.fullWindowContent", true)
            // The real title bar, transparent and untitled, so the window keeps its look and AppKit
            // gives it the traffic lights and a full-screen Space of its own.
            rpc.rootPane?.putClientProperty("apple.awt.windowTitleVisible", false)
            rpc.rootPane?.putClientProperty("apple.awt.fullscreenable", true)
        }
        if (decorated) enableComposeTransparency(window)

        val handle = getWindowPointer(window) ?: run {
            DesktopTrackLog.log("DesktopMacFrame: failed to obtain window pointer")
            return false
        }
        val nsWindow = toNSWindow(handle)
        if (!isNSWindow(nsWindow)) {
            DesktopTrackLog.log("DesktopMacFrame: pointer is not an NSWindow: $nsWindow")
            return false
        }
        windowPtr = nsWindow
        installed.set(true)
        observeFullScreen(nsWindow)
        // In case the delegate is not the class prepareAppKit found by name.
        objc?.let { o ->
            val delegate = msgSend?.invokePointer(arrayOf(nsWindow, o.sel_registerName("delegate")))
            if (delegate != null && delegate != Pointer.NULL) {
                val cls = o.object_getClass(delegate)
                if (cls != null && o.class_getName(cls) != "AWTWindow") addFieldEditorAnswer(cls)
            }
        }

        if (isMainThread()) {
            runCatching { applyNativeBackdropOnMainThread(currentBackdropKind) }
        } else {
            dispatchToMainThread()
        }
        DesktopTrackLog.log("DesktopMacFrame: installed successfully on NSWindow $nsWindow")
        return true
    }

    /** Applies or removes the NSVisualEffectView native backdrop blur. */
    fun setBackdrop(nativeKind: Int): Boolean {
        if (!DesktopPlatform.isMac) return false
        currentBackdropKind = nativeKind
        if (isMainThread()) {
            runCatching {
                applyNativeBackdropOnMainThread(nativeKind)
            }.onFailure {
                DesktopTrackLog.log("DesktopMacFrame error: ${it.message}")
            }
        } else {
            dispatchToMainThread()
        }
        return true
    }

    /** Adjusts the vibrancy view corner radius to match the Compose window placement. */
    fun updateCornerRadius(maximized: Boolean) {
        if (!DesktopPlatform.isMac) return
        val o = objc ?: return
        val send = msgSend ?: return
        val view = effectViewPtr ?: return
        val selLayer = o.sel_registerName("layer")
        val layer = send.invokePointer(arrayOf(view, selLayer)) ?: return
        val selSetCornerRadius = o.sel_registerName("setCornerRadius:")
        send.invoke(arrayOf(layer, selSetCornerRadius, if (maximized) 0.0 else 10.0))
    }

    /**
     * Hands window dragging to AppKit via -[NSWindow performWindowDragWithEvent:],
     * providing native macOS ProMotion dragging, Spaces switching, and Mission Control support.
     */
    fun startDrag(): Boolean {
        if (!DesktopPlatform.isMac) return false
        val o = objc ?: return false
        val send = msgSend ?: return false
        val nsWindow = windowPtr ?: return false

        return runCatching {
            val nsAppClass = o.objc_getClass("NSApplication") ?: return false
            val selSharedApp = o.sel_registerName("sharedApplication")
            val app = send.invokePointer(arrayOf(nsAppClass, selSharedApp)) ?: return false
            val selCurrentEvent = o.sel_registerName("currentEvent")
            val event = send.invokePointer(arrayOf(app, selCurrentEvent))
            if (event == null || event == Pointer.NULL) return false

            val selPerformDrag = o.sel_registerName("performWindowDragWithEvent:")
            send.invoke(arrayOf(nsWindow, selPerformDrag, event))
            true
        }.getOrDefault(false)
    }

    /**
     * Follows the window into and out of its full-screen Space, which the green button, Ctrl-Cmd-F
     * from the menu, Mission Control and the app's own controls all reach, so [DesktopWindowMode]
     * never thinks the window is still in full screen after AppKit took it out.
     */
    private fun observeFullScreen(nsWindow: Pointer) {
        val o = objc ?: return
        val send = msgSend ?: return
        val helper = helperInstance ?: return
        val center = send.invokePointer(
            arrayOf(o.objc_getClass("NSNotificationCenter"), o.sel_registerName("defaultCenter")),
        ) ?: return
        for ((note, sel) in listOf(
            "NSWindowDidEnterFullScreenNotification" to "fullScreenEntered:",
            "NSWindowDidExitFullScreenNotification" to "fullScreenExited:",
        )) {
            val name = send.invokePointer(
                arrayOf(o.objc_getClass("NSString"), o.sel_registerName("stringWithUTF8String:"), note),
            ) ?: continue
            send.invoke(
                arrayOf(center, o.sel_registerName("addObserver:selector:name:object:"), helper,
                    o.sel_registerName(sel), name, nsWindow),
            )
        }
    }

    /**
     * Compose only lets an undecorated window be transparent, and the Mac window is decorated (a
     * real, transparent title bar is what gives it AppKit's full screen). The check is Compose's own,
     * not AppKit's: the vibrancy view behind a cleared window works the same under a title bar. So
     * the same switch Compose throws is flipped here, minus the background AWT refuses a decorated
     * frame, which [ensureWindowAndEffectView] clears natively. Pinned to Compose 1.12 internals;
     * when they move, the window just stays opaque (logged), with no material behind it.
     */
    private fun enableComposeTransparency(window: Window) {
        runCatching {
            val panelField = generateSequence<Class<*>>(window.javaClass) { it.superclass }
                .firstNotNullOf { c -> runCatching { c.getDeclaredField("composePanel") }.getOrNull() }
            panelField.isAccessible = true
            val panel = panelField.get(window)
            val panelClass = panel.javaClass
            panelClass.getDeclaredField("isWindowTransparent").apply { isAccessible = true }.setBoolean(panel, true)
            val container = panelClass.getDeclaredMethod("getComposeContainer").apply { isAccessible = true }
                .invoke(panel)
            container.javaClass.getMethod("onWindowTransparencyChanged", Boolean::class.javaPrimitiveType)
                .invoke(container, true)
            (panel as? javax.swing.JComponent)?.isOpaque = false
        }.onFailure {
            DesktopTrackLog.log("DesktopMacFrame: Compose transparency unavailable: ${it.message}")
        }
    }

    /**
     * Activates the macOS application process and restores/orders the window to the front.
     * Called when the app is reopened from the macOS Dock, Spotlight, or system tray.
     */
    fun activateApp() {
        if (!DesktopPlatform.isMac) return
        if (isMainThread()) {
            runCatching { activateAppOnMainThread() }
        } else {
            dispatchActivateToMainThread()
        }
    }

    private fun activateAppOnMainThread() {
        val o = objc ?: return
        val send = msgSend ?: return
        val nsWindow = windowPtr ?: findAppKitWindow() ?: return

        runCatching {
            val nsAppClass = o.objc_getClass("NSApplication") ?: return
            val selSharedApp = o.sel_registerName("sharedApplication")
            val app = send.invokePointer(arrayOf(nsAppClass, selSharedApp)) ?: return

            // 1. Activate application (bring app process to foreground over other applications)
            val selActivate = o.sel_registerName("activateIgnoringOtherApps:")
            send.invoke(arrayOf(app, selActivate, true))

            // 2. Unminimize window if miniaturized
            val selIsMiniaturized = o.sel_registerName("isMiniaturized")
            val isMini = (send.invoke(Boolean::class.java, arrayOf(nsWindow, selIsMiniaturized)) as? Boolean) ?: false
            if (isMini) {
                val selDeminiaturize = o.sel_registerName("deminiaturize:")
                send.invoke(arrayOf(nsWindow, selDeminiaturize, Pointer.NULL))
            }

            // 3. Make key and order front
            val selMakeKeyAndOrderFront = o.sel_registerName("makeKeyAndOrderFront:")
            send.invoke(arrayOf(nsWindow, selMakeKeyAndOrderFront, Pointer.NULL))

            // 4. Invalidate window shadow so it redraws cleanly
            val selInvalidateShadow = o.sel_registerName("invalidateShadow")
            send.invoke(arrayOf(nsWindow, selInvalidateShadow))

            DesktopTrackLog.log("DesktopMacFrame: activateApp executed successfully on $nsWindow")
        }.onFailure {
            DesktopTrackLog.log("DesktopMacFrame.activateApp failed: ${it.message}")
        }
    }

    private var windowConfigured = false

    private fun applyDarkAppearance(nsWindow: Pointer, effectView: Pointer?) {
        val o = objc ?: return
        val send = msgSend ?: return
        runCatching {
            val nsAppearanceClass = o.objc_getClass("NSAppearance") ?: return
            val nsStringClass = o.objc_getClass("NSString") ?: return
            val selStringWithUtf8 = o.sel_registerName("stringWithUTF8String:")
            val selAppearanceNamed = o.sel_registerName("appearanceNamed:")
            val darkAquaStr = send.invokePointer(arrayOf(nsStringClass, selStringWithUtf8, "NSAppearanceNameDarkAqua")) ?: return
            val darkAppearance = send.invokePointer(arrayOf(nsAppearanceClass, selAppearanceNamed, darkAquaStr)) ?: return

            val selSetAppearance = o.sel_registerName("setAppearance:")

            // 1. Enforce dark mode for the entire application process
            val nsAppClass = o.objc_getClass("NSApplication")
            if (nsAppClass != null) {
                val selSharedApp = o.sel_registerName("sharedApplication")
                val app = send.invokePointer(arrayOf(nsAppClass, selSharedApp))
                if (app != null && app != Pointer.NULL) {
                    send.invoke(arrayOf(app, selSetAppearance, darkAppearance))
                }
            }

            // 2. Enforce dark mode on the window
            send.invoke(arrayOf(nsWindow, selSetAppearance, darkAppearance))

            // 3. Enforce dark mode on the vibrancy view
            if (effectView != null && effectView != Pointer.NULL) {
                send.invoke(arrayOf(effectView, selSetAppearance, darkAppearance))
            }
            DesktopTrackLog.log("DesktopMacFrame: enforced NSAppearanceNameDarkAqua")
        }.onFailure {
            DesktopTrackLog.log("DesktopMacFrame: failed to apply dark appearance: ${it.message}")
        }
    }

    private fun ensureWindowAndEffectView(o: LibObjC, send: com.sun.jna.Function, nsWindow: Pointer): Pointer? {
        if (!windowConfigured) {
            val selSetOpaque = o.sel_registerName("setOpaque:")
            send.invoke(arrayOf(nsWindow, selSetOpaque, false))

            val nsColorClass = o.objc_getClass("NSColor")
            if (nsColorClass != null) {
                val selClearColor = o.sel_registerName("clearColor")
                val clearColor = send.invokePointer(arrayOf(nsColorClass, selClearColor))
                if (clearColor != null) {
                    val selSetBackgroundColor = o.sel_registerName("setBackgroundColor:")
                    send.invoke(arrayOf(nsWindow, selSetBackgroundColor, clearColor))
                }
            }

            val selSetHasShadow = o.sel_registerName("setHasShadow:")
            send.invoke(arrayOf(nsWindow, selSetHasShadow, true))

            val selInvalidateShadow = o.sel_registerName("invalidateShadow")
            send.invoke(arrayOf(nsWindow, selInvalidateShadow))

            windowConfigured = true
        }

        effectViewPtr?.let { return it }

        val selContentView = o.sel_registerName("contentView")
        val contentView = send.invokePointer(arrayOf(nsWindow, selContentView)) ?: run {
            DesktopTrackLog.log("DesktopMacFrame: contentView is null")
            return null
        }

        val selSuperview = o.sel_registerName("superview")
        val superview = send.invokePointer(arrayOf(contentView, selSuperview)) ?: contentView

        val effectClass = o.objc_getClass("NSVisualEffectView") ?: run {
            DesktopTrackLog.log("DesktopMacFrame: NSVisualEffectView class not found")
            return null
        }
        val selAlloc = o.sel_registerName("alloc")
        val selInit = o.sel_registerName("init")
        val alloc = send.invokePointer(arrayOf(effectClass, selAlloc)) ?: return null
        val view = send.invokePointer(arrayOf(alloc, selInit)) ?: return null

        val selSetTranslates = o.sel_registerName("setTranslatesAutoresizingMaskIntoConstraints:")
        send.invoke(arrayOf(view, selSetTranslates, false))

        // NSVisualEffectBlendingModeBehindWindow = 0
        val selSetBlending = o.sel_registerName("setBlendingMode:")
        send.invoke(arrayOf(view, selSetBlending, 0L))

        // NSVisualEffectStateActive = 1
        val selSetState = o.sel_registerName("setState:")
        send.invoke(arrayOf(view, selSetState, 1L))

        // Mask corners to match Compose's 10.dp rounded corners
        val selSetWantsLayer = o.sel_registerName("setWantsLayer:")
        send.invoke(arrayOf(view, selSetWantsLayer, true))
        val selLayer = o.sel_registerName("layer")
        val layer = send.invokePointer(arrayOf(view, selLayer))
        if (layer != null && layer != Pointer.NULL) {
            val selSetCornerRadius = o.sel_registerName("setCornerRadius:")
            val selSetMasksToBounds = o.sel_registerName("setMasksToBounds:")
            val square = DesktopWindowMode.maximized.value || DesktopWindowMode.fullScreen.value
            val radius = if (square) 0.0 else 10.0
            send.invoke(arrayOf(layer, selSetCornerRadius, radius))
            send.invoke(arrayOf(layer, selSetMasksToBounds, true))
        }

        // Add behind AWTView (in superview if available, else below contentView)
        val selAddSubview = o.sel_registerName("addSubview:positioned:relativeTo:")
        if (superview != contentView) {
            send.invoke(arrayOf(superview, selAddSubview, view, -1L, contentView))
        } else {
            send.invoke(arrayOf(contentView, selAddSubview, view, -1L, null))
        }

        pinConstraints(view, contentView)

        effectViewPtr = view
        applyDarkAppearance(nsWindow, view)
        return view
    }

    /**
     * Skiko fixes its Metal layer's opacity when the layer is made, and on the titled macOS window
     * that is before Compose is told the window is transparent (see [enableComposeTransparency]),
     * so the layer comes out opaque and paints black over the vibrancy view. Clearing the content
     * view's layer tree lets the material through where Compose draws nothing.
     */
    private fun clearContentLayers(o: LibObjC, send: com.sun.jna.Function, nsWindow: Pointer) {
        val content = send.invokePointer(arrayOf(nsWindow, o.sel_registerName("contentView"))) ?: return
        val root = send.invokePointer(arrayOf(content, o.sel_registerName("layer"))) ?: return
        val selOpaque = o.sel_registerName("setOpaque:")
        val selSublayers = o.sel_registerName("sublayers")
        val selCount = o.sel_registerName("count")
        val selAt = o.sel_registerName("objectAtIndex:")
        send.invoke(arrayOf(root, o.sel_registerName("setBackgroundColor:"), Pointer.NULL))
        fun clear(layer: Pointer, depth: Int) {
            send.invoke(arrayOf(layer, selOpaque, false))
            if (depth > 6) return
            val subs = send.invokePointer(arrayOf(layer, selSublayers)) ?: return
            if (subs == Pointer.NULL) return
            for (i in 0 until send.invokeLong(arrayOf(subs, selCount))) {
                send.invokePointer(arrayOf(subs, selAt, i))?.let { clear(it, depth + 1) }
            }
        }
        clear(root, 0)
    }

    private fun applyNativeBackdropOnMainThread(nativeKind: Int) {
        val o = objc ?: return
        val send = msgSend ?: return
        val nsWindow = windowPtr ?: return

        val effectView = ensureWindowAndEffectView(o, send, nsWindow) ?: return
        clearContentLayers(o, send, nsWindow)

        val selSetHidden = o.sel_registerName("setHidden:")
        val selSetMaterial = o.sel_registerName("setMaterial:")

        if (nativeKind == 0) { // OFF
            send.invoke(arrayOf(effectView, selSetHidden, true))
            DesktopTrackLog.log("DesktopMacFrame: backdrop set to OFF (hidden=true)")
        } else {
            // macOS Materials:
            // MICA (2) -> NSVisualEffectMaterialSidebar (7)
            // ACRYLIC (3) -> NSVisualEffectMaterialHUDWindow (13)
            val material = if (nativeKind == 2) 7L else 13L
            send.invoke(arrayOf(effectView, selSetMaterial, material))
            send.invoke(arrayOf(effectView, selSetHidden, false))
            DesktopTrackLog.log("DesktopMacFrame: backdrop applied material $material (nativeKind $nativeKind)")
        }
    }

    private fun pinConstraints(view: Pointer, target: Pointer) {
        val o = objc ?: return
        val send = msgSend ?: return

        val selLeading = o.sel_registerName("leadingAnchor")
        val selTrailing = o.sel_registerName("trailingAnchor")
        val selTop = o.sel_registerName("topAnchor")
        val selBottom = o.sel_registerName("bottomAnchor")
        val selConstraintEqualTo = o.sel_registerName("constraintEqualToAnchor:")
        val selSetActive = o.sel_registerName("setActive:")

        listOf(selLeading, selTrailing, selTop, selBottom).forEach { anchorSel ->
            val vAnchor = send.invokePointer(arrayOf(view, anchorSel)) ?: return@forEach
            val tAnchor = send.invokePointer(arrayOf(target, anchorSel)) ?: return@forEach
            val constraint = send.invokePointer(arrayOf(vAnchor, selConstraintEqualTo, tAnchor)) ?: return@forEach
            send.invoke(arrayOf(constraint, selSetActive, true))
        }
    }
}
