package com.example.radioapp

import android.graphics.Bitmap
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
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class MainActivity : AppCompatActivity() {

    private val mountId = "ym2ajdpna4ouv"
    private val streamUrl = "https://stream.zeno.fm/$mountId"
    private val metadataSseUrl = "https://api.zeno.fm/mounts/metadata/subscribe/$mountId"
    private val stationNameText = "Radio Pizzo Calabra"

    private lateinit var player: ExoPlayer
    private lateinit var coverImage: ImageView
    private lateinit var songTitleView: TextView
    private lateinit var artistNameView: TextView
    private lateinit var statusText: TextView
    private lateinit var playButton: Button
    private lateinit var stopButton: Button

    private var metadataJob: Job? = null
    private var lastTrackKey: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        coverImage = findViewById(R.id.coverImage)
        songTitleView = findViewById(R.id.songTitle)
        artistNameView = findViewById(R.id.artistName)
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
            startMetadataStream()
        }

        stopButton.setOnClickListener {
            player.stop()
            player.clearMediaItems()
            player.setMediaItem(MediaItem.fromUri(streamUrl))
            player.prepare()
            statusText.text = "Fermo"
        }

        startMetadataStream()
    }

    private fun startMetadataStream() {
        if (metadataJob?.isActive == true) return
        metadataJob = lifecycleScope.launch(Dispatchers.IO) {
            var retryDelayMs = 1000L
            val maxRetries = 5
            var attempts = 0

            while (isActive) {
                val connected = readZenoSseOnce()
                if (connected) {
                    retryDelayMs = 1000L
                    attempts = 0
                } else {
                    attempts++
                    if (attempts > maxRetries) {
                        delay(15000L)
                        attempts = 0
                    } else {
                        delay(retryDelayMs)
                        retryDelayMs = (retryDelayMs * 2).coerceAtMost(16000L)
                    }
                }
            }
        }
    }

    private suspend fun readZenoSseOnce(): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(metadataSseUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "text/event-stream")
                connectTimeout = 10000
                readTimeout = 0
            }

            BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val currentLine = line ?: continue
                    if (currentLine.startsWith("data:")) {
                        val payload = currentLine.removePrefix("data:").trim()
                        if (payload.isNotEmpty()) {
                            handleZenoPayload(payload)
                        }
                    }
                }
            }
            true
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    private suspend fun handleZenoPayload(payload: String) {
        try {
            val json = JSONObject(payload)
            val streamTitle = json.optString("streamTitle", "").trim()
            if (streamTitle.isEmpty()) return

            val parts = if (streamTitle.contains(" - ")) {
                streamTitle.split(" - ", limit = 2)
            } else {
                listOf("", streamTitle)
            }

            val artist = decodeEntities(parts[0].trim())
            val song = decodeEntities(parts[1].trim())
            val trackKey = "$artist|$song"

            withContext(Dispatchers.Main) {
                songTitleView.text = song.ifEmpty { streamTitle }
                artistNameView.text = artist
            }

            if (trackKey == lastTrackKey) return
            lastTrackKey = trackKey

            val coverBitmap = fetchDeezerCoverBitmap(song, artist)
            if (coverBitmap != null) {
                withContext(Dispatchers.Main) {
                    coverImage.setImageBitmap(coverBitmap)
                }
            }
        } catch (_: Exception) {
            // Ignora payload SSE non JSON o parziali
        }
    }

    private fun fetchDeezerCoverBitmap(song: String, artist: String): Bitmap? {
        val trackQuery = "$artist $song".trim()
        if (trackQuery.isNotEmpty()) {
            val encodedTrack = URLEncoder.encode(trackQuery, "UTF-8")
            val trackJson = fetchJson("https://api.deezer.com/search?q=$encodedTrack&limit=1")
            val trackData = trackJson?.optJSONArray("data")
            if (trackData != null && trackData.length() > 0) {
                val album = trackData.optJSONObject(0)?.optJSONObject("album")
                val coverUrl = album?.optString("cover_big", "").orEmpty()
                    .ifEmpty { album?.optString("cover_medium", "").orEmpty() }
                val bmp = downloadBitmap(coverUrl)
                if (bmp != null) return bmp
            }
        }

        if (artist.isNotEmpty()) {
            val encodedArtist = URLEncoder.encode(artist, "UTF-8")
            val artistJson = fetchJson("https://api.deezer.com/search/artist?q=$encodedArtist&limit=1")
            val artistData = artistJson?.optJSONArray("data")
            if (artistData != null && artistData.length() > 0) {
                val pictureUrl = artistData.optJSONObject(0)?.optString("picture_big", "").orEmpty()
                    .ifEmpty { artistData.optJSONObject(0)?.optString("picture_medium", "").orEmpty() }
                val bmp = downloadBitmap(pictureUrl)
                if (bmp != null) return bmp
            }
        }

        return null
    }

    private fun fetchJson(urlStr: String): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun downloadBitmap(urlStr: String): Bitmap? {
        if (urlStr.isBlank()) return null
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
            }
            conn.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun decodeEntities(value: String): String {
        return value
            .replace("&apos;", "'")
            .replace("&#039;", "'")
            .replace("&amp;", "&")
            .replace("&quot;", 34.toChar().toString())
    }

    override fun onStop() {
        super.onStop()
        metadataJob?.cancel()
        metadataJob = null
    }

    override fun onDestroy() {
        metadataJob?.cancel()
        player.release()
        super.onDestroy()
    }
}
