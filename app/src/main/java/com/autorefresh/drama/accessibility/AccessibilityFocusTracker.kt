package com.autorefresh.drama.accessibility

/**
 * Pure-Kotlin focus tracker for Accessibility TYPE_WINDOW_STATE_CHANGED events.
 * Filters out system UI/IME/toasts and transient dialog classes so baselineFocus
 * remains anchored to the real Mini Program UI while still detecting redirects
 * or user navigation to another app.
 */
object AccessibilityFocusTracker {

    fun resolveFocusUpdate(
        previousFocus: String,
        pkgRaw: String?,
        clsRaw: String?,
        ownPackage: String
    ): String {
        val pkg = pkgRaw?.trim().orEmpty()
        val cls = clsRaw?.trim().orEmpty()
        if (pkg.isBlank()) return previousFocus

        // Ignore system overlays, IME, and toasts
        if (pkg == "com.android.systemui" ||
            pkg == "android" ||
            cls.startsWith("android.inputmethodservice.") ||
            cls.contains("InputMethod", ignoreCase = true) ||
            cls.endsWith("Toast")
        ) {
            return previousFocus
        }

        // Only treat our own full Activities as leaving the Mini Program;
        // ignore floating pill AlertDialogs/Popups so baselineFocus is not clobbered.
        if (pkg == ownPackage) {
            return if (cls.contains("Activity") &&
                !cls.contains("Dialog") &&
                !cls.contains("Popup")
            ) {
                "$pkg/$cls"
            } else {
                previousFocus
            }
        }

        val prevPkg = previousFocus.substringBefore('/')

        if (pkg == "com.tencent.mm") {
            if (cls.startsWith("android.widget.") ||
                cls.startsWith("android.view.") ||
                cls.contains("Dialog") ||
                cls.contains("PopupWindow")
            ) {
                return previousFocus
            }
            if (previousFocus.contains("AppBrandUI", ignoreCase = true) &&
                !cls.contains("UI", ignoreCase = true) &&
                !cls.contains("Activity", ignoreCase = true)
            ) {
                return previousFocus
            }
            return "$pkg/$cls"
        }

        // Any other third-party package
        if (pkg != prevPkg) {
            return "$pkg/$cls"
        }
        if (cls.startsWith("android.widget.") ||
            cls.startsWith("android.view.") ||
            cls.contains("Dialog") ||
            cls.contains("PopupWindow")
        ) {
            return previousFocus
        }
        return "$pkg/$cls"
    }
}
