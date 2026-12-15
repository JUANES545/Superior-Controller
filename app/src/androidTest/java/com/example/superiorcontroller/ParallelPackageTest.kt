package com.example.superiorcontroller

import android.content.ComponentName
import androidx.test.platform.app.InstrumentationRegistry
import com.example.superiorcontroller.control.ControlProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParallelPackageTest {
    @Test
    fun targetsOnlyTheParallelAppAndItsProtectedProvider() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        assertEquals("com.example.superiorcontroller.parallel", app.packageName)
        assertEquals("com.example.superiorcontroller.parallel.test", instrumentation.context.packageName)
        val info = app.packageManager.getProviderInfo(ComponentName(app, ControlProvider::class.java), 0)
        assertEquals("com.example.superiorcontroller.parallel.control", info.authority)
        assertEquals("android.permission.DUMP", info.readPermission)
        assertEquals("android.permission.DUMP", info.writePermission)
        assertTrue(info.exported)
        assertFalse(info.grantUriPermissions)
    }
}