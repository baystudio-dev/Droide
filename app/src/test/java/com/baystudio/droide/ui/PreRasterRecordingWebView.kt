package com.baystudio.droide.ui

import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import org.robolectric.fakes.RoboWebSettings

/** Robolectric's settings fake drops offscreen pre-raster. Keep the last value so tests can check the raster policy. */
internal class PreRasterRecordingSettings : RoboWebSettings() {
    private var preRaster = false
    override fun setOffscreenPreRaster(enabled: Boolean) { preRaster = enabled }
    override fun getOffscreenPreRaster(): Boolean = preRaster
}

/** ShadowWebView only exposes its settings through getSettings, so replacing them changes nothing else. */
internal open class PreRasterRecordingWebView(context: Context) : WebView(context) {
    private var recorded: WebSettings? = null
    override fun getSettings(): WebSettings = recorded ?: PreRasterRecordingSettings().also { recorded = it }
}
