package tv.telvy.player.media3

import android.os.Build
import android.os.Looper
import android.view.Display
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDisplay
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@Suppress("SpreadOperator") // reflection and Robolectric vararg APIs
/** Robolectric helpers for the default display: modes, the active mode and HDR types. */
internal object DisplayShadows {
    fun mode(id: Int, width: Int, height: Int, refreshRate: Float, hdrTypes: IntArray = IntArray(0)): Display.Mode =
        ReflectionHelpers.callConstructor(
            Display.Mode::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType, id),
            ClassParameter.from(Int::class.javaPrimitiveType, width),
            ClassParameter.from(Int::class.javaPrimitiveType, height),
            ClassParameter.from(Float::class.javaPrimitiveType, refreshRate),
            *if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                arrayOf(
                    ClassParameter.from(FloatArray::class.java, FloatArray(0)),
                    ClassParameter.from(IntArray::class.java, hdrTypes),
                )
            } else {
                emptyArray()
            },
        )

    /** Replaces the default display's modes and makes [activeId] the active one; notifies listeners. */
    fun setModes(modes: List<Display.Mode>, activeId: Int) {
        ShadowDisplayManager.setSupportedModes(Display.DEFAULT_DISPLAY, *modes.toTypedArray())
        setActiveMode(activeId)
    }

    fun setActiveMode(id: Int) {
        val globalClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val global = ReflectionHelpers.callStaticMethod<Any>(globalClass, "getInstance")
        val info = ReflectionHelpers.callInstanceMethod<Any>(
            global,
            "getDisplayInfo",
            ClassParameter.from(Int::class.javaPrimitiveType, Display.DEFAULT_DISPLAY),
        )
        ReflectionHelpers.setField(info, "modeId", id)
        val shadow = org.robolectric.shadow.api.Shadow.extract<Any>(global)
        ReflectionHelpers.callInstanceMethod<Any>(
            shadow,
            "changeDisplay",
            ClassParameter.from(Int::class.javaPrimitiveType, Display.DEFAULT_DISPLAY),
            ClassParameter.from(info.javaClass, info),
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** HDR types of the default display: API 34+ on the active mode, older through HdrCapabilities. */
    fun setHdrTypes(vararg types: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            setModes(listOf(mode(0, 1920, 1080, 60f, types)), activeId = 0)
        } else {
            val display = ShadowDisplay.getDefaultDisplay()
            shadowOf(display).setDisplayHdrCapabilities(Display.DEFAULT_DISPLAY, 1000f, 500f, 0.1f, *types)
        }
    }
}
