// SPDX-License-Identifier: GPL-3.0-or-later
package com.hycnyl.ehbinder

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LauncherIconTest {
    @Test @SdkSuppress(minSdkVersion = 33)
    fun adaptiveIconSupportsBothThemedPalettes() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val sheet = Bitmap.createBitmap(768,256,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        fun icon() = app.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable
        for ((i,palette) in listOf(null, "#DDDFFF" to "#202D69", "#223835" to "#A0DACD").withIndex()) {
            val original = icon()
            val mono = checkNotNull(original.monochrome).mutate()
            val adaptive = if (palette == null) original else {
                mono.setTint(Color.parseColor(palette.second))
                AdaptiveIconDrawable(ColorDrawable(Color.parseColor(palette.first)),mono)
            }
            val center = i*256 + 128
            adaptive.setBounds(center-108,20,center+108,236)
            adaptive.draw(canvas)
            if (palette != null) {
                // The arrow is a cutout, independent of the wallpaper colors.
                assertEquals(Color.parseColor(palette.first),sheet.getPixel(center+13,128))
                assertEquals(Color.parseColor(palette.second),sheet.getPixel(center+52,128))
            }
        }
        File(app.cacheDir,"icons.png").outputStream().use {
            check(sheet.compress(Bitmap.CompressFormat.PNG,100,it))
        }
        sheet.recycle()
    }
}
