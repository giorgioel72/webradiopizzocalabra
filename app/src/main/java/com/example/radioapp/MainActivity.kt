package com.example.radioapp

import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class MainActivity : AppCompatActivity() {

    private val streamUrl = "https://stream.zeno.fm/ym2ajdpna4ouv"
    private val stationNameText = "Radio Pizzo Calabra"

    private lateinit var player: ExoPlayer
    private lateinit var coverImage: ImageView
    private lateinit var statusText: TextView
    private lateinit var playButton: Button
    private lateinit var stopButton: Button
    private var coverJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        coverImage = findViewById(R.id.coverImage)
        statusText = findViewById(R.id.statusText)
        playButton = findViewById(R.id.playButton)
        stopButton = findViewById(R.id.stopButton)
        findViewById<TextView>(R.id.stationName).text = stationNameText

        player = ExoPlayer.Builder(this).build()
        player.setMediaItem(MediaItem.fromUri(streamUrl))
        player.prepare()

        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> statusText.text = "Connessione..."
                    Player.STATE_READY -> if (player.isPlaying) statusText.text = "In onda"
                    Player.STATE_ENDED, Player.STATE_IDLE -> statusText.text = "Fermo"
                }
            }
        })

        playButton.setOnClickListener {
            player.play()
            statusText.text = "In onda"
            startCoverPolling()
        }

        stopButton.setOnClickListener {
            coverJob?.cancel()
            player.stop()
            player.clearMediaItems()
            player.setMediaItem(MediaItem.fromUri(streamUrl))
            player.prepare()
            statusText.text = "Fermo"
        }

        startCoverPolling()
    }

    private fun startCoverPolling() {
        coverJob?.cancel()
        coverJob = lifecycleScope.launch {
            while (isActive) {
                fetchCoverArtOnce()
                delay(15000)
            }
        }
    }

    private suspend fun fetchCoverArtOnce() {
        withContext(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(streamUrl, "UTF-8")
                val apiUrl = "https://api.twj.es/?url=$encoded"
                val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                val response = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val json = JSONObject(response)
                if (json.optBoolean("loading", false)) return@withContext

                val albumArtUrl = json.optString("albumArt", "")
                if (albumArtUrl.isNotEmpty()) {
                    val artConn = (URL(albumArtUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8000
                        readTimeout = 8000
                    }
                    val bitmap = artConn.inputStream.use { BitmapFactory.decodeStream(it) }
                    artConn.disconnect()

                    if (bitmap != null) {
                        withContext(Dispatchers.Main) {
                            coverImage.setImageBitmap(bitmap)
                        }
                    }
                }
            } catch (_: Exception) {
                // Ignora errori temporanei di rete sulla copertina
            }
        }
    }

    override fun onStop() {
        super.onStop()
        coverJob?.cancel()
    }

    override fun onDestroy() {
        coverJob?.cancel()
        player.release()
        super.onDestroy()
    }
}
