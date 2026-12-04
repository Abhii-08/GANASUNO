@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.abhi.ganasuno.player

import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import com.abhi.ganasuno.data.LibraryStore
import com.abhi.ganasuno.data.Song
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.abhi.ganasuno.data.Streams
import com.abhi.ganasuno.data.YtApi
import java.io.IOException

/**
 * Background playback. Queue items carry a fake "ganasuno://play/<videoId>" URI; the real stream URL
 * is looked up lazily, right when ExoPlayer opens the item.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var transitions:AndroidTransitions?=null
    private val communitySkipper=CommunitySkipper({PlayerHub.player},{PlayerHub.player?.currentMediaItem?.takeIf{it.mediaMetadata.extras?.getBoolean("live")!=true && it.mediaMetadata.extras?.getString("localUri").isNullOrBlank()}?.mediaId})
    private val mixWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var mixBusy = false
    private var mixRevision = 0L
    private var mixRequestRevision = -1L
    private var mixRetryAt = 0L
    private var mixFailures = 0
    private var refillNetworkAvailable = false
    private var pendingNext: ((Boolean) -> Unit)? = null
    private val recentMixIds = linkedSetOf<String>()

    private fun invalidateMix() {
        mixRevision++
        mixRetryAt = 0L
        mixFailures = 0
        pendingNext = null
    }
    private var retriedItem = ""
    @Volatile private var preloaded = ""
    private val preloadBusy=java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var preloadActive = true
    private lateinit var preloadFactory:androidx.media3.datasource.DataSource.Factory
    private val preloadWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private fun preload(p: androidx.media3.exoplayer.ExoPlayer){
        if(!p.isPlaying || LibraryStore.option("preload")==0 || !p.hasNextMediaItem()){preloaded="";return}
        val index=p.nextMediaItemIndex;if(index<0||index>=p.mediaItemCount)return
        val item=p.getMediaItemAt(index);val id=item.mediaId
        if(!id.matches(Regex("[A-Za-z0-9_-]{11}"))||item.mediaMetadata.extras?.getBoolean("live")==true)return
        val mode=LibraryStore.option("preload")
        val cm=getSystemService(android.net.ConnectivityManager::class.java)
        val caps=cm?.getNetworkCapabilities(cm.activeNetwork)
        val unmetered=caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)==true && caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true
        val quality=com.abhi.ganasuno.data.Prefs.audioQuality
        val key="$id:$quality:${com.abhi.ganasuno.data.Prefs.audioLang}:$mode:$unmetered:${LibraryStore.option("media_cache")}" 
        if(key==preloaded||!preloadBusy.compareAndSet(false,true))return
        preloaded=key
        preloadWorker.execute{try{runCatching{
            if(!preloadActive||preloaded!=key)return@runCatching
            val resolved=Streams.resolve(id)
            if(com.abhi.ganasuno.data.Batch20.canPreload(mode==2,LibraryStore.option("media_cache")==1,unmetered,resolved.live,resolved.url.startsWith("https://"))&&preloadActive){
                val currentCaps=cm?.getNetworkCapabilities(cm.activeNetwork)
                if(currentCaps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)!=true||LibraryStore.option("preload")!=2)return@runCatching
                val source=preloadFactory.createDataSource()
                try {
                    val limit=com.abhi.ganasuno.data.Batch20.PRELOAD_BYTES
                    source.open(DataSpec.Builder().setUri(Uri.parse("$SCHEME://play/$id")).setLength(limit).build())
                    val bytes=ByteArray(32768);var total=0L
                    while(preloadActive&&preloaded==key&&!Thread.currentThread().isInterrupted&&total<limit&&LibraryStore.option("preload")==2&&LibraryStore.option("media_cache")==1){
                        if(cm?.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)!=true)break
                        val n=source.read(bytes,0,minOf(bytes.size.toLong(),limit-total).toInt());if(n<=0)break;total+=n
                    }
                }finally{source.close()}
            }
        }}finally{preloadBusy.set(false)}}
    }
    private fun extendQueue(p: ExoPlayer, onNext: ((Boolean) -> Unit)? = null) {
        val item = p.currentMediaItem
        val repeatOff = p.repeatMode == Player.REPEAT_MODE_OFF
        var ahead = 0
        if (item != null && repeatOff && onNext == null) {
            var index = p.currentMediaItemIndex
            while (ahead <= EndlessQueuePolicy.LOW_WATER) {
                index = p.currentTimeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, p.shuffleModeEnabled)
                if (index == C.INDEX_UNSET) break
                ahead++
            }
        }
        if (item == null || PlayerHub.roomActive || SleepTimer.untilSongEnd ||
            !EndlessQueuePolicy.shouldRefill(
                LibraryStore.option("endless") == 1, p.isPlaying, onNext != null, repeatOff,
                item.mediaMetadata.extras?.getBoolean("live") == true, ahead
            ) || !repeatOff || (onNext != null && p.hasNextMediaItem())
        ) {
            onNext?.invoke(false)
            return
        }
        val localUri = item.mediaMetadata.extras?.getString("localUri").orEmpty()
        val offline = localUri.isNotBlank()
        val artist = item.mediaMetadata.artist?.toString().orEmpty()
        val seed = Song(item.mediaId, item.mediaMetadata.title?.toString().orEmpty(), artist, "", "",
            localUri = localUri, album = item.mediaMetadata.albumTitle?.toString().orEmpty())
        val query = com.abhi.ganasuno.data.MusicRanking.autoplayQuery(seed)
        if (query.isBlank() && item.mediaMetadata.albumTitle.isNullOrBlank()) {
            onNext?.invoke(false)
            return
        }
        if (mixBusy) {
            if (onNext != null && pendingNext == null) {
                if (mixRequestRevision == mixRevision) pendingNext = onNext else onNext(false)
            }
            return
        }
        if (!offline) {
            val manager = getSystemService(android.net.ConnectivityManager::class.java)
            val online = manager?.getNetworkCapabilities(manager.activeNetwork)
                ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            if (online && !refillNetworkAvailable) {
                mixFailures = 0
                mixRetryAt = 0L
            }
            refillNetworkAvailable = online
        }
        if (onNext == null && (mixFailures >= 3 || SystemClock.elapsedRealtime() < mixRetryAt)) return
        pendingNext = onNext
        mixBusy = true
        val revision = mixRevision
        val startedIdle = p.playbackState == Player.STATE_IDLE
        val online = refillNetworkAvailable
        mixRequestRevision = revision
        val previous = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }.toSet() + recentMixIds
        mixWorker.execute {
            val found=runCatching {
                val history=LibraryStore.history(30)
                val groups=LibraryStore.names().map{LibraryStore.playlist(it).map{track->track.artist}}+history.groupBy{java.time.Instant.ofEpochMilli(it.at).atZone(java.time.ZoneId.systemDefault()).toLocalDate()}.values.map{day->day.map{it.song.artist}}
                val related=com.abhi.ganasuno.data.Batch17.related(artist,groups)
                val saved=LibraryStore.list("local")+LibraryStore.list("favorites")+history.map{it.song}+LibraryStore.names().flatMap{LibraryStore.playlist(it)}
                val remote = if (!offline && online && query.isNotBlank()) {
                    runCatching { YtApi.search(query, limit = 30) }.getOrDefault(emptyList())
                } else emptyList()
                val tags = LibraryStore.albumTags()
                val skipped = LibraryStore.earlySkips()
                val allowed = { song: Song ->
                    LibraryStore.allowed(song.id) && (skipped[song.id] ?: 0) < 3 &&
                        (!offline || runCatching {
                            contentResolver.openAssetFileDescriptor(Uri.parse(song.localUri), "r")?.use { true } ?: false
                        }.getOrDefault(false))
                }
                val taggedSeed = seed.copy(album = tags[seed.id] ?: seed.album)
                val tracks = (saved + remote).map { it.copy(album = tags[it.id] ?: it.album) }
                val contextual = tracks.filter {
                    !it.live && !com.abhi.ganasuno.data.Batch17.isVersion(seed.title, it.title) &&
                        (com.abhi.ganasuno.data.MusicRanking.similarContext(taggedSeed, it) > 0 ||
                            (com.abhi.ganasuno.data.MusicRanking.context(seed).isNotEmpty() && it in remote)) &&
                        (if (offline) com.abhi.ganasuno.data.Batch18.local(it) else
                            it.localUri.isBlank() && it.id.matches(Regex("[A-Za-z0-9_-]{11}"))) &&
                        it.id !in previous && allowed(it)
                }.sortedByDescending { com.abhi.ganasuno.data.MusicRanking.similarContext(taggedSeed, it) }
                val relatedTracks = com.abhi.ganasuno.data.Batch18.eligible(taggedSeed, tracks, related, previous,
                    { allowed(it) && !com.abhi.ganasuno.data.Batch17.isVersion(seed.title, it.title) },
                    limit = EndlessQueuePolicy.BATCH_SIZE)
                EndlessQueuePolicy.fresh(contextual, relatedTracks, previous, Song::id)
            }.getOrDefault(emptyList())
            handler.post {
                mixBusy = false
                val advance = pendingNext
                pendingNext = null
                if (PlayerHub.player !== p || revision != mixRevision || p.currentMediaItem !== item ||
                    p.repeatMode != Player.REPEAT_MODE_OFF || PlayerHub.roomActive || SleepTimer.untilSongEnd ||
                    LibraryStore.option("endless") != 1 || (p.playbackState == Player.STATE_IDLE && !startedIdle)
                ) {
                    advance?.invoke(false)
                    return@post
                }
                val fresh = found.filter { LibraryStore.allowed(it.id) }
                if (fresh.isEmpty()) {
                    mixFailures++
                    mixRetryAt = SystemClock.elapsedRealtime() + EndlessQueuePolicy.RETRY_MS * mixFailures.coerceAtMost(3)
                    advance?.invoke(false)
                    return@post
                }
                val trim = EndlessQueuePolicy.trimPrefix(p.currentMediaItemIndex, p.shuffleModeEnabled)
                if (trim > 0) p.removeMediaItems(0, trim)
                val firstNew = p.mediaItemCount
                val resumeEnded = p.playWhenReady && p.playbackState == Player.STATE_ENDED
                p.addMediaItems(fresh.map { song ->
                    val extras = android.os.Bundle().apply {
                        putString("localUri", song.localUri)
                        putBoolean("live", false)
                        item.mediaMetadata.extras?.getString(com.abhi.ganasuno.ui.PlaylistGreeting.SOURCE_KEY)
                            ?.let { putString(com.abhi.ganasuno.ui.PlaylistGreeting.SOURCE_KEY, it) }
                    }
                    androidx.media3.common.MediaItem.Builder()
                        .setMediaId(song.id)
                        .setUri(song.localUri.ifBlank { "$SCHEME://play/${song.id}" })
                        .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder()
                            .setTitle(song.title).setArtist(song.artist)
                            .setAlbumTitle(song.album.takeIf { it.isNotBlank() })
                            .setArtworkUri(song.thumb.takeIf { it.isNotBlank() }?.let(Uri::parse))
                            .setExtras(extras).build())
                        .build()
                })
                if (advance != null || (resumeEnded && p.playWhenReady)) {
                    PlayerHub.cancelTransition?.invoke()
                    if (p.hasNextMediaItem()) p.seekToNextMediaItem() else p.seekTo(firstNew, 0L)
                    if (p.playbackState == Player.STATE_IDLE) p.prepare()
                    p.play()
                }
                advance?.invoke(true)
            }
        }
    }
    private val handler = Handler(Looper.getMainLooper())
    private var lastTick = 0L
    private var activeSong: Song? = null
    private var activeSongOwner: String? = null
    private var accumulated = 0L
    private var playElapsed = 0L
    private var playCounted = false
    private var scrobbleStarted=0L
    private var scrobbled=false
    private var wasPlaying = false
    private fun flush() { if (activeSongOwner == LibraryStore.accountUid) activeSong?.let { LibraryStore.record(it, accumulated) }; accumulated = 0L }
    private fun account(now:Long=SystemClock.elapsedRealtime()) {
        val delta=if(lastTick==0L)0L else (now-lastTick).coerceIn(0L,6000L);lastTick=now
        if(wasPlaying){if(scrobbleStarted==0L)scrobbleStarted=System.currentTimeMillis()/1000L;accumulated+=delta;playElapsed+=delta;if(!playCounted&&playElapsed>=com.abhi.ganasuno.data.Batch10.PLAY_THRESHOLD_MS){activeSong?.takeIf { activeSongOwner == LibraryStore.accountUid }?.let{LibraryStore.countPlay(it);playCounted=true}}}
    }
    private fun track(item:androidx.media3.common.MediaItem?){
        account();flush();playElapsed=0;playCounted=false;scrobbleStarted=0L;scrobbled=false
        activeSongOwner = LibraryStore.accountUid
        activeSong=item?.let{Song(it.mediaId,it.mediaMetadata.title?.toString().orEmpty(),it.mediaMetadata.artist?.toString().orEmpty(),"",it.mediaMetadata.artworkUri?.toString().orEmpty(),it.mediaMetadata.extras?.getBoolean("live")==true,it.mediaMetadata.extras?.getString("localUri").orEmpty(),it.mediaMetadata.albumTitle?.toString().orEmpty())}
    }
    private val tracking = object : Runnable {
        override fun run() {
            val p=PlayerHub.player
            account();wasPlaying=p?.isPlaying==true
            if(accumulated>=30000L||!wasPlaying)flush()
            if(p!=null){
                if(wasPlaying&&!scrobbled&&scrobbleStarted>0&&p.currentMediaItem?.mediaId==activeSong?.id){activeSong?.let{scrobbled=com.abhi.ganasuno.data.LastFmScrobble.submit(it,p.duration,playElapsed,scrobbleStarted)}}
                extendQueue(p);preload(p)
            }
            handler.postDelayed(this,5000L)
        }
    }

    override fun onCreate() {
        super.onCreate()

        val http =
            DefaultHttpDataSource
                .Factory()
                .setUserAgent(YtApi.WEB_UA)
                .setAllowCrossProtocolRedirects(true)

        val resolving =
            PlaybackCache.factory(this, DefaultDataSource.Factory(this, http))

        preloadFactory=resolving
        EffectsSettings.refresh()
        val primarySweep=DeckSweep()
        val player =
            ExoPlayer
                .Builder(this, EffectsRenderers(this,primarySweep))
                .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(resolving))
                .setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    true,
                ).setHandleAudioBecomingNoisy(true)
                .build()

        PlayerHub.player = player
        PlayerHub.applyAll()
        player.addListener(
            object : Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    val id=player.currentMediaItem?.mediaId.orEmpty()
                    val failure=PlaybackFailures.inspect(id,error)
                    PlaybackFailures.last=failure
                    com.abhi.ganasuno.data.Diagnostics.event("Playback error: ${failure.summary().replace('\n',' ')}")
                    android.util.Log.w("GANASUNO-Playback",failure.summary().replace('\n',' '))
                    // One retry for temporary transport errors only. Do not loop on access denials.
                    if(id.matches(Regex("[A-Za-z0-9_-]{11}")) && retriedItem!=id && player.playWhenReady && failure.retryable){
                        retriedItem=id;Streams.invalidate(id)
                        handler.postDelayed({ if(PlayerHub.player===player && player.currentMediaItem?.mediaId==id && player.playWhenReady && player.playerError!=null){player.prepare()} },350L)
                    }
                }
                override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                    if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) invalidateMix()
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (!playWhenReady) invalidateMix()
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_IDLE) invalidateMix()
                }
                override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason:Int){
                    account()
                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && playElapsed in 1..29_999 &&
                        activeSongOwner == LibraryStore.accountUid && activeSong?.id != mediaItem?.mediaId
                    ) activeSong?.takeUnless { it.live }?.let { LibraryStore.earlySkip(it.id) }
                    invalidateMix()
                    mediaItem?.mediaId?.let { id ->
                        recentMixIds.remove(id)
                        recentMixIds.add(id)
                        if (recentMixIds.size > EndlessQueuePolicy.RECENT_LIMIT) recentMixIds.remove(recentMixIds.first())
                    }
                    track(mediaItem);wasPlaying=player.isPlaying
                    com.abhi.ganasuno.data.Diagnostics.event("Track transition reason $reason")
                    if(mediaItem?.mediaId!=retriedItem)retriedItem=""
                    PlaybackFailures.last=null
                    if(mediaItem!=null&&!LibraryStore.allowed(mediaItem.mediaId))handler.post{if(player.currentMediaItem?.mediaId==mediaItem.mediaId){player.removeMediaItem(player.currentMediaItemIndex)}}
                    com.abhi.ganasuno.widget.TurntableWidget.refresh(this@PlaybackService)
                }
                override fun onIsPlayingChanged(isPlaying:Boolean){if(isPlaying)PlaybackFailures.last=null;account();wasPlaying=isPlaying;if(!isPlaying)flush();com.abhi.ganasuno.data.Diagnostics.event(if(isPlaying)"Playback active" else "Playback inactive")}
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    PlayerHub.applyNormalize()
                    ReverbControl.apply()
                    com.abhi.ganasuno.ui.EqualizerDialog.apply()
                }
            },
        )

        player.repeatMode = LibraryStore.option("repeat", Player.REPEAT_MODE_OFF).coerceIn(0,2)
        player.shuffleModeEnabled = LibraryStore.option("shuffle") == 1
        transitions=AndroidTransitions(this,player,resolving,primarySweep)
        PlayerHub.extendQueueForNext = { callback -> extendQueue(player, callback) }
        PlayerHub.cancelTransition={transitions?.cancel()}
        PlayerHub.transitionActive={transitions?.active==true}
        session = MediaSession.Builder(this, player)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    if (controller.uid != applicationInfo.uid && !controller.isTrusted &&
                        !session.isMediaNotificationController(controller)
                    ) {
                        return MediaSession.ConnectionResult.reject()
                    }
                    return super.onConnect(session, controller)
                }
            })
            .build()
        lastTick = SystemClock.elapsedRealtime()
        handler.post(tracking)
        communitySkipper.start()
    }

    private fun resolve(spec: DataSpec): DataSpec {
        val uri = spec.uri
        if (uri.scheme != SCHEME) return spec
        val id = uri.lastPathSegment ?: throw IOException("Bad song id")
        val url =
            try {
                Streams.resolve(id).url
            } catch (e: Exception) {
                throw IOException("Stream lookup failed: ${e.message}", e)
            }
        return spec.withUri(Uri.parse(url))
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        if(LibraryStore.option("stop_on_exit")==1){PlayerHub.player?.pause();stopSelf()} else super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        transitions?.close();transitions=null;PlayerHub.cancelTransition=null;PlayerHub.transitionActive=null
        communitySkipper.close()
        handler.removeCallbacks(tracking)
        PlayerHub.extendQueueForNext = null
        invalidateMix()
        mixWorker.shutdownNow()
        preloadActive=false
        preloadWorker.shutdownNow()
        account();wasPlaying=false;flush()
        ManualFade.cancel()
        SleepTimer.cancel()
        com.abhi.ganasuno.ui.EqualizerDialog.release()
        PlayerHub.release()
        session?.run {
            player.release()
            release()
        }
        session = null
        PlaybackCache.release()
        super.onDestroy()
    }

    companion object {
        const val SCHEME = "ganasuno"
    }
}
