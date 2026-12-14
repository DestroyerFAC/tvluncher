package fr.tvluncher.launcher.fire

import android.content.Context
import android.graphics.Matrix
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.AttributeSet
import android.util.Log
import android.view.TextureView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.RawResourceDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import fr.tvluncher.launcher.R
import java.io.File

/**
 * The fireplace behind the home screen.
 *
 * First choice is a real filmed fire: "Valley Forge Yule Log", National Park
 * Service, public domain, played from Wikimedia Commons with its own recorded
 * crackle. Ten minutes of it are clipped, cached on disk as they play, and then
 * loop from the cache, so after the first pass it costs no bandwidth at all.
 *
 * When there is no network, or the box cannot play it, the view falls back to
 * the rendered loop bundled in the APK (scripts/fire/fire.py), muted; the host
 * then plays the synthesised crackle instead (see [onFallback]).
 *
 * A TextureView so it can sit under translucent views. The player exists only
 * between [start] and [stop], so nothing decodes while an app is in front.
 */
class FireplaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : TextureView(context, attrs) {

    private var player: ExoPlayer? = null
    private var playingReal = false

    /** Called when the real video is unavailable and the rendered loop plays muted. */
    var onFallback: (() -> Unit)? = null

    /** Called once the real video shows its first frame, to show its credit. */
    var onRealVideo: (() -> Unit)? = null

    /** Starts the fire; [withSound] plays the video's own crackle when it has one. */
    fun start(withSound: Boolean) {
        if (player != null) return
        if (isOnline()) playReal(withSound) else playRendered()
    }

    fun stop() {
        player?.release()
        player = null
        playingReal = false
    }

    private fun newPlayer(): ExoPlayer? = try {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cacheFactory(context)))
            .build()
            .also { it.setVideoTextureView(this) }
    } catch (e: Exception) {
        Log.w(TAG, "No player", e)
        null
    }

    private fun playReal(withSound: Boolean) {
        val exo = newPlayer() ?: return
        playingReal = true
        exo.repeatMode = Player.REPEAT_MODE_ONE
        exo.volume = if (withSound) REAL_VOLUME else 0f
        exo.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (playingReal) {
                    applyZoom(REAL_ZOOM)
                    onRealVideo?.invoke()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // Offline mid-way, a missing decoder, a server refusal: never
                // leave a black screen, burn the rendered fire instead.
                Log.w(TAG, "Real fireplace failed, falling back", error)
                stop()
                playRendered()
            }
        })
        exo.setMediaItem(
            MediaItem.Builder()
                .setUri(realUrl())
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(CLIP_START_MS)
                        .setEndPositionMs(CLIP_START_MS + CLIP_LENGTH_MS)
                        .build()
                )
                .build()
        )
        exo.prepare()
        exo.playWhenReady = true
        player = exo
    }

    private fun playRendered() {
        val exo = newPlayer() ?: return
        playingReal = false
        applyZoom(1f)
        exo.volume = 0f
        exo.repeatMode = Player.REPEAT_MODE_ONE
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // A box without an H.264 decoder keeps the still poster.
                Log.w(TAG, "Rendered fireplace failed", error)
                stop()
            }
        })
        exo.setMediaItem(MediaItem.fromUri(RawResourceDataSource.buildRawResourceUri(R.raw.fireplace)))
        exo.prepare()
        exo.playWhenReady = true
        player = exo
        onFallback?.invoke()
    }

    /**
     * The hearth sits in the middle of a wide, dark frame; a gentle zoom makes
     * the fire the subject without cropping the flames.
     */
    private fun applyZoom(scale: Float) {
        post {
            setTransform(Matrix().apply { setScale(scale, scale, width / 2f, height * ZOOM_PIVOT_Y) })
        }
    }

    private fun isOnline(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** The 720p AV1 original where the box decodes AV1, else Commons' VP9 transcode. */
    private fun realUrl(): String =
        if (hasDecoder("video/av01")) REAL_ORIGINAL else REAL_VP9

    private fun hasDecoder(mime: String): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
    }.getOrDefault(false)

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val TAG = "Fireplace"

        private const val REAL_ORIGINAL =
            "https://upload.wikimedia.org/wikipedia/commons/2/20/Valley_Forge_Yule_Log.webm"
        private const val REAL_VP9 =
            "https://upload.wikimedia.org/wikipedia/commons/transcoded/2/20/Valley_Forge_Yule_Log.webm/" +
                "Valley_Forge_Yule_Log.webm.480p.vp9.webm"

        /** Skips the title card at the start of the video. */
        private const val CLIP_START_MS = 20_000L
        private const val CLIP_LENGTH_MS = 10 * 60_000L
        private const val REAL_VOLUME = 0.7f
        private const val REAL_ZOOM = 1.25f
        private const val ZOOM_PIVOT_Y = 0.55f
        private const val CACHE_BYTES = 150L * 1024 * 1024

        @Volatile
        private var cache: SimpleCache? = null

        /** One cache for the process: SimpleCache refuses two instances on one folder. */
        private fun cacheFactory(context: Context): CacheDataSource.Factory {
            val shared = cache ?: synchronized(this) {
                cache ?: SimpleCache(
                    File(context.applicationContext.cacheDir, "fireplace"),
                    LeastRecentlyUsedCacheEvictor(CACHE_BYTES),
                    StandaloneDatabaseProvider(context.applicationContext),
                ).also { cache = it }
            }
            val http = DefaultHttpDataSource.Factory()
                // Wikimedia asks clients to identify themselves.
                .setUserAgent("TVLuncher (https://github.com/DestroyerFAC/tvluncher)")
                .setAllowCrossProtocolRedirects(false)
            // DefaultDataSource also reads the bundled raw loop; only HTTP ends up cached.
            return CacheDataSource.Factory()
                .setCache(shared)
                .setUpstreamDataSourceFactory(DefaultDataSource.Factory(context.applicationContext, http))
        }
    }
}
