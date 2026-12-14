package fr.tvluncher.launcher.fire

import android.content.Context
import android.util.AttributeSet
import android.util.Log
import android.view.TextureView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.RawResourceDataSource
import androidx.media3.exoplayer.ExoPlayer
import fr.tvluncher.launcher.R

/**
 * The fireplace loop, played silently and seamlessly behind the home screen.
 *
 * A TextureView rather than a SurfaceView so it can sit under translucent views
 * and fade like any other view. The player exists only between [start] and
 * [stop], so nothing decodes while an app is in front. The clip was rendered to
 * loop (scripts/fire/fire.py) and ExoPlayer repeats it without the stall
 * MediaPlayer has at each loop point.
 */
class FireplaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : TextureView(context, attrs) {

    private var player: ExoPlayer? = null

    /** Called once the first frame is on screen, so a poster image can be removed. */
    var onFirstFrame: (() -> Unit)? = null

    fun start() {
        if (player != null) return
        val exo = try {
            ExoPlayer.Builder(context).build()
        } catch (e: Exception) {
            Log.w(TAG, "No player", e)
            return
        }
        exo.setVideoTextureView(this)
        exo.volume = 0f
        exo.repeatMode = Player.REPEAT_MODE_ONE
        exo.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                onFirstFrame?.invoke()
            }

            override fun onPlayerError(error: PlaybackException) {
                // A box without a suitable decoder keeps the still poster instead.
                Log.w(TAG, "Fireplace video failed", error)
                stop()
            }
        })
        exo.setMediaItem(MediaItem.fromUri(RawResourceDataSource.buildRawResourceUri(R.raw.fireplace)))
        exo.prepare()
        exo.playWhenReady = true
        player = exo
    }

    fun stop() {
        player?.release()
        player = null
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val TAG = "Fireplace"
    }
}
