package me.kavishdevar.librepods

import android.view.Surface
import me.kavishdevar.librepods.presentation.glint.GlassLight
import me.kavishdevar.librepods.presentation.glint.GlassTilt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassTiltTest {
    @Test fun levelPhoneKeepsTheLightOverhead() {
        assertEquals(0f, GlassTilt.swingFor(0f), 0.001f)
        assertEquals(0f, GlassTilt.smooth(0.1f, 0f), 0f)
    }

    @Test fun tiltSwingsTheLightAgainstItAndIsCapped() {
        // 30 degrees left edge down: light swings about 15 degrees the other way, capped at 14.
        val g = (9.80665 * kotlin.math.sin(Math.toRadians(30.0))).toFloat()
        assertEquals(-GlassTilt.MAX, GlassTilt.swingFor(g), 0.01f)
        val small = (9.80665 * kotlin.math.sin(Math.toRadians(10.0))).toFloat()
        assertEquals(-5f, GlassTilt.swingFor(small), 0.05f)
        assertEquals(GlassTilt.MAX, GlassTilt.swingFor(-20f), 0.01f)
    }

    @Test fun smoothingDriftsInsteadOfJumping() {
        val next = GlassTilt.smooth(0f, 10f)
        assertTrue(next > 0f && next < 2f)
    }

    @Test fun dtNormalizedSmoothingMatchesAcross60HzAnd120Hz() {
        val one60Hz = GlassTilt.smooth(0f, 10f, dtMs = 16.67f)
        val first120Hz = GlassTilt.smooth(0f, 10f, dtMs = 8.335f)
        val two120Hz = GlassTilt.smooth(first120Hz, 10f, dtMs = 8.335f)
        assertEquals("Two 120 Hz steps should match one 60 Hz step", one60Hz, two120Hz, 0.01f)
    }

    @Test fun displayRotationRemapsGravityAxesIntoScreenSpace() {
        assertEquals(2f to 5f, GlassLight.remapForRotation(2f, 5f, Surface.ROTATION_0))
        assertEquals(-5f to 2f, GlassLight.remapForRotation(2f, 5f, Surface.ROTATION_90))
        assertEquals(-2f to -5f, GlassLight.remapForRotation(2f, 5f, Surface.ROTATION_180))
        assertEquals(5f to -2f, GlassLight.remapForRotation(2f, 5f, Surface.ROTATION_270))
    }
}
