package com.baystudio.droide.ui

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import coil.ImageLoader
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.imageLoader
import coil.request.ImageRequest
import com.baystudio.droide.core.NetworkSecurity
import com.baystudio.droide.core.SafeAgentWebTransport
import kotlinx.coroutines.Dispatchers
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Share Coil's caches. Load only a small first-party icon, never the result page, cookies, or query string. */
internal object AgentSiteIcons {
    private const val MAX_BYTES = 96L * 1024
    private var loader: ImageLoader? = null

    fun address(page: HttpUrl): HttpUrl = HttpUrl.Builder().scheme("https").host(page.host)
        .apply { if (page.scheme == "https") port(page.port) }.addPathSegment("favicon.ico").build()

    @Synchronized fun loader(context: Context): ImageLoader {
        loader?.let { return it }
        val client = OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply { maxRequests = 3; maxRequestsPerHost = 1 })
            .callTimeout(5, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .addInterceptor(::boundedResponse).build()
        // Coil invokes this on its fetch dispatcher after a cache miss. Pin the origin while honoring Android's proxy.
        val calls = Call.Factory { request ->
            val origin = NetworkSecurity.validatePublicHttpsTarget(request.url.toString())
            client.newBuilder().dns(SafeAgentWebTransport.pinnedRouteDns(origin, client)).build().newCall(request)
        }
        return context.applicationContext.imageLoader.newBuilder().callFactory(calls)
            .fetcherDispatcher(Dispatchers.IO.limitedParallelism(3)).build().also { loader = it }
    }

    internal fun boundedResponse(chain: Interceptor.Chain): Response {
        val origin = chain.request().url
        var request = chain.request()
        var response = chain.proceed(request)
        var redirects = 0
        while (response.isRedirect) {
            val next = response.header("Location")?.takeIf { it.length <= 2_048 }?.let(request.url::resolve)
            response.close()
            if (++redirects > 2 || next == null || next.scheme != "https" || next.host != origin.host ||
                next.port != origin.port || next.username.isNotEmpty() || next.password.isNotEmpty()) throw IOException("Invalid icon redirect")
            request = request.newBuilder().url(next).build()
            response = chain.proceed(request)
        }
        if (response.code == 304) return response // Coil can reuse its previously cached icon.
        try {
            val body = response.body
            if (!response.isSuccessful || body == null || body.contentLength() > MAX_BYTES ||
                body.source().request(MAX_BYTES + 1)) throw IOException("Site icon unavailable")
            return response
        } catch (failure: Exception) {
            response.close()
            throw failure
        }
    }
}

@Composable
internal fun AgentSiteIcon(page: HttpUrl, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val address = remember(page.host, page.scheme, page.port) { AgentSiteIcons.address(page).toString() }
    val request = remember(context, address) {
        ImageRequest.Builder(context).data(address).size(48)
            .memoryCacheKey("chat-icon:$address").diskCacheKey("chat-icon:$address").build()
    }
    val painter = rememberAsyncImagePainter(request, imageLoader = remember(context) { AgentSiteIcons.loader(context) })
    if (painter.state is AsyncImagePainter.State.Success) {
        // Transparent favicons can contain black or white glyphs; keep both legible on a themed chip.
        Image(painter, null, modifier.clip(CircleShape).background(DroideColors.Muted))
    } else Icon(Icons.Default.Language, null, modifier, tint = DroideColors.Muted)
}
