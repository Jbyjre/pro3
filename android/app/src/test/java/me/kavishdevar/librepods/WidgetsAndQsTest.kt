package me.kavishdevar.librepods

import android.app.Application
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import me.kavishdevar.librepods.presentation.widgets.BatteryWidget
import me.kavishdevar.librepods.presentation.widgets.NoiseControlWidget
import me.kavishdevar.librepods.services.ChosenDevice
import me.kavishdevar.librepods.services.CommandFeedback
import me.kavishdevar.librepods.services.DeviceChoice
import me.kavishdevar.librepods.services.DeviceKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Regression tests for unified Home Screen widget builders (AirPods + Beats Solo 4) and click wiring. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class WidgetsAndQsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun cleanUp() {
        CommandFeedback.reset()
        DeviceChoice.choose(context, ChosenDevice(DeviceKind.AIRPODS, "", "AirPods"))
    }

    @Test fun noiseControlWidgetHidesAdaptiveAndOffWhenDisallowedAndKeepsClicksClickable() {
        val views = NoiseControlWidget.buildViews(
            context,
            NoiseControlWidget.RenderState(
                connected = true,
                activeMode = 2,
                allowOff = false,
                adaptiveAllowed = false,
            ),
        )
        val root = views.apply(context, FrameLayout(context))
        assertEquals(View.GONE, root.findViewById<View>(R.id.widget_off_button).visibility)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.widget_transparency_button).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.widget_adaptive_button).visibility)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.widget_anc_button).visibility)
        assertTrue(root.findViewById<View>(R.id.widget_anc_button).hasOnClickListeners())
        assertTrue(root.findViewById<View>(R.id.widget_transparency_button).hasOnClickListeners())
    }

    @Test fun noiseControlWidgetDisconnectedIsStillClickableToOpenApp() {
        val views = NoiseControlWidget.buildViews(
            context,
            NoiseControlWidget.RenderState(
                connected = false,
                activeMode = 2,
                allowOff = true,
                adaptiveAllowed = true,
            ),
        )
        val root = views.apply(context, FrameLayout(context))
        assertTrue(root.findViewById<View>(R.id.noise_control_widget).hasOnClickListeners())
        assertTrue(root.findViewById<View>(R.id.widget_anc_button).hasOnClickListeners())
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.widget_off_button).visibility)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.widget_adaptive_button).visibility)
    }

    @Test fun batteryWidgetRendersAirPodsSlotsWhenAirPodsSelected() {
        val views = BatteryWidget.buildViews(
            context,
            BatteryWidget.RenderState(
                showPhone = true,
                phone = BatteryWidget.Slot(level = 74, charging = true),
                airPodsMode = true,
                left = BatteryWidget.Slot(level = 90, charging = false),
                right = BatteryWidget.Slot(level = 85, charging = false),
                case = BatteryWidget.Slot(level = 60, charging = true),
            ),
        )
        val root = views.apply(context, FrameLayout(context))
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.phone_battery_widget_container).visibility)
        assertEquals("74%", root.findViewById<TextView>(R.id.phone_battery_widget).text.toString())
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.phone_charging_icon).visibility)

        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.left_battery_widget_container).visibility)
        assertEquals("90%", root.findViewById<TextView>(R.id.left_battery_widget).text.toString())
        assertEquals("85%", root.findViewById<TextView>(R.id.right_battery_widget).text.toString())
        assertEquals("60%", root.findViewById<TextView>(R.id.case_battery_widget).text.toString())
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.case_charging_icon).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.headphones_battery_widget_container).visibility)
        assertTrue(root.findViewById<View>(R.id.battery_widget).hasOnClickListeners())
    }

    @Test fun batteryWidgetRendersBeatsSlotWhenBeatsSolo4Selected() {
        val views = BatteryWidget.buildViews(
            context,
            BatteryWidget.RenderState(
                showPhone = true,
                phone = BatteryWidget.Slot(level = 80, charging = false),
                airPodsMode = false,
                headphones = BatteryWidget.Slot(level = 78, charging = false),
            ),
        )
        val root = views.apply(context, FrameLayout(context))
        assertEquals(View.GONE, root.findViewById<View>(R.id.left_battery_widget_container).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.right_battery_widget_container).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.case_battery_widget_container).visibility)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.headphones_battery_widget_container).visibility)
        assertEquals("78%", root.findViewById<TextView>(R.id.headphones_battery_widget).text.toString())
        assertEquals("80%", root.findViewById<TextView>(R.id.phone_battery_widget).text.toString())
        assertEquals(View.GONE, root.findViewById<View>(R.id.phone_charging_icon).visibility)
    }

    @Test fun batteryWidgetCurrentStateReflectsBeatsChoiceWithoutServiceRunning() {
        DeviceChoice.choose(context, ChosenDevice(DeviceKind.BEATS_SOLO_4, "AA:BB:CC:DD:EE:FF", "Beats Solo 4"))
        val state = BatteryWidget.currentState(context)
        assertFalse("Beats Solo 4 choice switches BatteryWidget out of 3-slot AirPods layout", state.airPodsMode)
    }
}
