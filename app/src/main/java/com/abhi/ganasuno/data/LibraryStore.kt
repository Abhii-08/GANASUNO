package com.abhi.ganasuno.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Local, private library. Mutations are serialized; backup restores only validated schema. */
object LibraryStore {
    private lateinit var ctx: Context
    @Volatile internal var accountUid: String? = null
        private set
    internal var cloudChanged: ((String) -> Unit)? = null
    private val devicePrefs get() = ctx.getSharedPreferences("library_v2", Context.MODE_PRIVATE)
    private val prefs get() = accountPrefs(accountUid)
    private fun accountPrefs(uid: String?) = if (uid == null) devicePrefs else
        ctx.getSharedPreferences("library_account_${CloudLibraryPolicy.id(uid)}", Context.MODE_PRIVATE)
    private fun journal() = CloudLibraryJournal(JSONObject(prefs.getString("cloud_sync", "{}").orEmpty()))
    private val cloudDevice get() = installId()
    @Synchronized private fun installId(): String {
        val current = devicePrefs.getString("cloud_install_id", null)
        if (current != null) return current
        val id = java.util.UUID.randomUUID().toString()
        check(devicePrefs.edit().putString("cloud_install_id", id).commit())
        return id
    }
    @Synchronized internal fun activate(uid: String?) { accountUid = uid }
    @Synchronized internal fun <T> cloudState(uid: String, block: (CloudLibraryJournal) -> T): T? =
        if (uid == accountUid) block(journal()) else null

    @Synchronized internal fun updateCloud(
        uid: String, materialize: Boolean = false, localImport: JSONObject? = null,
        block: (CloudLibraryJournal) -> Unit,
    ): Boolean {
        if (uid != accountUid) return false
        val state = journal()
        block(state)
        val editor = prefs.edit().putString("cloud_sync", state.json.toString())
        if (materialize) {
            val library = root()
            if (localImport != null) preserveLocalFrom(library, localImport)
            CloudLibraryCodec.materializeLibrary(library, state.desired(CloudLibraryPolicy.LIBRARY))
            if (state.history) {
                val deleted = state.deletedIds(CloudLibraryPolicy.HISTORY)
                val local = CloudLibraryCodec.items(CloudLibraryCodec.rows(library, "history"))
                    .filterNot { it.has("cloudId") || CloudLibraryCodec.historyId(it, cloudDevice) in deleted }
                val localIds = CloudLibraryCodec.history(library, cloudDevice, System.currentTimeMillis()).keys
                val remote = state.desired(CloudLibraryPolicy.HISTORY).filterKeys { it !in localIds }.map { (id, value) -> value.json().put("cloudId", id) }
                library.put("history", JSONArray((local + remote).sortedBy { it.optLong("at") }.takeLast(20_000)))
            }
            if (state.search) {
                val ordered = state.desired(CloudLibraryPolicy.SEARCH).values.sortedByDescending { it.eventAt }
                val times = JSONObject()
                val fromCloud = ordered.map { value -> value.json().getString("query").also {
                    times.put(CloudLibraryPolicy.textKey(it), value.eventAt)
                } }
                val kept = searches().filter { !CloudLibraryCodec.obj(library, "cloud_search_times").has(CloudLibraryPolicy.textKey(it)) }
                library.put("searches", JSONArray((fromCloud + kept).distinctBy(CloudLibraryPolicy::textKey).take(50)))
                library.put("cloud_search_times", times)
            }
            editor.putString("data", library.toString())
            writeAccountOptions(editor, library)
        }
        return editor.commit()
    }

    @Synchronized internal fun hasLegacyLibrary(): Boolean {
        val legacy = JSONObject(devicePrefs.getString("data", "{}").orEmpty())
        return listOf("favorites", "history", "followed", "searches", "local").any { CloudLibraryCodec.rows(legacy, it).length() > 0 } ||
            listOf("playlists", "favorite_albums_v18").any { CloudLibraryCodec.obj(legacy, it).length() > 0 }
    }

    @Synchronized internal fun mergeLegacy(uid: String): Boolean {
        if (uid != accountUid || journal().migration != "approved") return false
        val legacy = JSONObject(devicePrefs.getString("data", "{}").orEmpty())
        return updateCloud(uid, materialize = true, localImport = legacy) { state ->
            val ids = JSONObject()
            val known = state.desired(CloudLibraryPolicy.LIBRARY)
            val byName = known.filterValues { it.kind == "playlist" }.entries.associate {
                CloudLibraryPolicy.textKey(it.value.json().getString("name")) to it.key
            }
            CloudLibraryCodec.keys(CloudLibraryCodec.obj(legacy, "playlists")).forEach { name ->
                byName[CloudLibraryPolicy.textKey(name)]?.let { ids.put(name, it) }
            }
            legacy.put("cloud_playlist_ids", ids)
            val options = JSONObject()
            CloudLibraryPolicy.options.forEach { (key, allowed) ->
                val value = devicePrefs.getInt(key, Int.MIN_VALUE)
                if (value in allowed) options.put(key, value)
            }
            Prefs.deviceAudioLanguage().takeIf(String::isNotEmpty)?.let { options.put("audio_lang", it) }
            legacy.put("cloud_account_options", options)
            state.migrate(CloudLibraryCodec.library(legacy, known, legacy = true))
            if (state.history) state.migrate(CloudLibraryCodec.history(legacy, "legacy:$cloudDevice", System.currentTimeMillis()))
            if (state.search) {
                val terms = CloudLibraryCodec.rows(legacy, "searches")
                val times = JSONObject()
                for (i in 0 until minOf(terms.length(), 50)) times.put(
                    CloudLibraryPolicy.textKey(terms.optString(i).take(120)), System.currentTimeMillis() - i
                )
                legacy.put("cloud_search_times", times)
                state.migrate(CloudLibraryCodec.searches(legacy))
            }
            state.migration = "merged"
        }
    }

    @Synchronized internal fun captureOptionalCloud(uid: String) {
        if (uid != accountUid) return
        val o = root()
        val state = journal()
        if (state.history) state.reconcile(CloudLibraryPolicy.HISTORY,
            CloudLibraryCodec.history(o, cloudDevice, System.currentTimeMillis()), removeMissing = false)
        if (state.search) state.reconcile(CloudLibraryPolicy.SEARCH, CloudLibraryCodec.searches(o), removeMissing = false)
        check(prefs.edit().putString("cloud_sync", state.json.toString()).commit())
    }

    private fun writeAccountOptions(editor: android.content.SharedPreferences.Editor, library: JSONObject) {
        val options = CloudLibraryCodec.obj(library, "cloud_account_options")
        for (key in CloudLibraryPolicy.options.keys) {
            if (options.has(key)) editor.putInt("cloud_option_$key", options.getInt(key))
            else editor.remove("cloud_option_$key")
        }
        editor.putString("cloud_audio_lang", options.optString("audio_lang"))
    }

    @Synchronized internal fun accountLanguage(): String? = accountUid?.let {
        prefs.getString("cloud_audio_lang", "")
    }
    @Synchronized internal fun setAccountLanguage(value: String): Boolean {
        if (accountUid == null) return false
        val o = root()
        CloudLibraryCodec.obj(o, "cloud_account_options").also { it.put("audio_lang", value); o.put("cloud_account_options", it) }
        save(o)
        return true
    }
    fun init(context: Context) { ctx = context.applicationContext }
    fun encode(s: Song) = JSONObject().put("id", s.id).put("t", s.title).put("a", s.artist)
        .put("d", s.duration).put("th", s.thumb).put("l", s.live).put("uri", s.localUri).put("album",s.album)
    fun decode(o: JSONObject): Song {
        val id=o.getString("id"); val uri=o.optString("uri")
        require(if(uri.isBlank()) id.matches(Regex("[A-Za-z0-9_-]{11}")) else uri.startsWith("content://") && id=="local:$uri") { "Invalid media reference" }
        val thumb=o.optString("th").takeIf { it.startsWith("https://") }.orEmpty()
        return Song(id,o.getString("t"),o.optString("a"),o.optString("d"),thumb,o.optBoolean("l"),uri,o.optString("album"))
    }
    private fun root(): JSONObject = runCatching { JSONObject(prefs.getString("data", "{}") ?: "{}") }.getOrDefault(JSONObject())
    private fun save(o: JSONObject, sync: String? = CloudLibraryPolicy.LIBRARY, durable: Boolean = false) {
        val uid = accountUid
        val editor = prefs.edit()
        if (uid == null || sync == null) {
            editor.putString("data", o.toString())
            if (durable) check(editor.commit()) else editor.apply()
            return
        }
        val state = journal()
        val before = state.json.toString()
        when (sync) {
            CloudLibraryPolicy.LIBRARY -> state.reconcile(sync,
                CloudLibraryCodec.library(o, state.desired(sync)), removeMissing = true)
            CloudLibraryPolicy.HISTORY -> if (state.history) {
                state.pruneHistory(System.currentTimeMillis())
                state.reconcile(sync, CloudLibraryCodec.history(o, cloudDevice, System.currentTimeMillis()), removeMissing = false)
            }
            CloudLibraryPolicy.SEARCH -> if (state.search) state.reconcile(sync, CloudLibraryCodec.searches(o), removeMissing = true)
        }
        val changed = before != state.json.toString()
        editor.putString("data", o.toString())
        if (sync == CloudLibraryPolicy.LIBRARY) writeAccountOptions(editor, o)
        if (changed) {
            check(editor.putString("cloud_sync", state.json.toString()).commit())
            cloudChanged?.invoke(uid)
        } else if (durable) check(editor.commit()) else editor.apply()
    }
    private fun arr(o: JSONObject, key: String): JSONArray = o.optJSONArray(key) ?: JSONArray().also { o.put(key,it) }
    private fun songs(a: JSONArray): List<Song> = (0 until a.length()).mapNotNull { i -> runCatching { decode(a.getJSONObject(i)) }.getOrNull() }
    private fun encodeAll(s: List<Song>) = JSONArray().apply { s.forEach { put(encode(it)) } }
    @Synchronized fun list(key: String): List<Song> = songs(arr(root(), key))
    private fun markAdded(o:JSONObject,scope:String,id:String){val all=o.optJSONObject("added_v9")?:JSONObject().also{o.put("added_v9",it)};val scopeMap=all.optJSONObject(scope)?:JSONObject().also{all.put(scope,it)};if(!scopeMap.has(id))scopeMap.put(id,System.currentTimeMillis())}
    private fun removeAdded(o:JSONObject,scope:String,id:String){o.optJSONObject("added_v9")?.optJSONObject(scope)?.remove(id)}
    @Synchronized fun ordered(items:List<Song>,mode:Int,scope:String=""):List<Song>{val o=root();val all=o.optJSONObject("added_v9");val times=items.associate{song->song.id to (all?.optJSONObject(scope)?.optLong(song.id,0L)?:0L).let{t->if(scope.isNotBlank()||t!=0L)t else listOf("favorites","local").maxOf{all?.optJSONObject(it)?.optLong(song.id,0L)?:0L}}};val recent=history().groupBy{it.song.id}.mapValues{it.value.maxOf{v->v.at}};return BatchCore.order(items,mode,times,recent)}
    @Synchronized fun sortPlaylistMode(name:String,mode:Int){val o=root();val pl=playlists(o);if(!pl.has(name))return;pl.put(name,encodeAll(ordered(songs(arr(pl,name)),mode,"playlist:$name")));save(o)}
    @Synchronized fun toggleFavorite(s: Song): Boolean {
        val o = root(); val list = songs(arr(o,"favorites")); val adding = list.none { it.id == s.id }
        if(adding)markAdded(o,"favorites",s.id)else removeAdded(o,"favorites",s.id);o.put("favorites", encodeAll(if (adding) listOf(s)+list else list.filterNot { it.id == s.id })); save(o); if(adding)runCatching{SmartOffline.kick(ctx)}; return adding
    }
    @Synchronized fun addFavorites(items:List<Song>) { val o=root();items.forEach{markAdded(o,"favorites",it.id)};o.put("favorites",encodeAll((items+songs(arr(o,"favorites"))).distinctBy{it.id}));save(o);runCatching{SmartOffline.kick(ctx)} }
    @Synchronized fun importRemoteFavorites(remote:List<Song>):Int{val o=root();val old=songs(arr(o,"favorites"));val merged=Batch27.merge(old,remote);val ids=old.map{it.id}.toHashSet();merged.filterNot{it.id in ids}.forEach{markAdded(o,"favorites",it.id)};o.put("favorites",encodeAll(merged));save(o);runCatching{SmartOffline.kick(ctx)};return merged.size-old.size}
    @Synchronized fun addLocal(s: Song) { val o=root();markAdded(o,"local",s.id); o.put("local",encodeAll((listOf(s)+songs(arr(o,"local"))).distinctBy { it.id })); save(o, null) }
    @Synchronized fun removeLocal(s: Song) { val o=root();removeAdded(o,"local",s.id); o.put("local",encodeAll(songs(arr(o,"local")).filterNot { it.id==s.id })); save(o, null) }
    private fun playlists(o: JSONObject) = o.optJSONObject("playlists") ?: JSONObject().also { o.put("playlists",it) }
    @Synchronized fun names(): List<String> = playlists(root()).keys().asSequence().toList().sorted()
    @Synchronized fun create(name: String): Boolean { val n=name.trim(); if(n.isEmpty() || n.length>100) return false; val o=root(); val p=playlists(o); if(p.has(n)) return false; p.put(n,JSONArray());save(o);return true }
    @Synchronized fun remotePlaylist(name:String):String? = root().optJSONObject("remote_playlists_v26")?.optString(name)?.takeIf{Batch16.valid("playlist",it)}
    @Synchronized fun linkPlaylist(name:String,id:String?):Boolean {val o=root();if(!playlists(o).has(name))return false;require(id==null||Batch16.valid("playlist",id));val all=o.optJSONObject("remote_playlists_v26")?:JSONObject().also{o.put("remote_playlists_v26",it)};if(id==null)all.remove(name)else all.put(name,id);save(o, null);return true}
    @Synchronized fun playlist(name: String) = songs(arr(playlists(root()),name))
    // A mix can touch every playlist. Parse the library once, instead of once per name.
    @Synchronized internal fun suggestionPlaylists(): List<List<Song>> {
        val lists = playlists(root())
        return lists.keys().asSequence().sorted().map { songs(arr(lists, it)) }.toList()
    }
    @Synchronized fun add(name: String, song: Song): Boolean = addSongs(name, listOf(song))

    internal data class PlaylistTarget(val name: String, val id: String?)
    internal data class PlaylistSummary(
        val target: PlaylistTarget, val count: Int, val cover: String,
        val thumbnail: String, val containsSelection: Boolean,
    )

    @Synchronized internal fun playlistSummaries(owner: String?, selection: Set<String>): List<PlaylistSummary> {
        if (owner != accountUid) return emptyList()
        val library = root()
        val lists = playlists(library)
        val ids = CloudLibraryCodec.obj(library, "cloud_playlist_ids")
        val covers = CloudLibraryCodec.obj(library, "covers_v10")
        return CloudLibraryCodec.keys(lists).sorted().map { name ->
            val tracks = songs(arr(lists, name))
            val idsInPlaylist = tracks.mapTo(hashSetOf()) { it.id }
            PlaylistSummary(
                PlaylistTarget(name, ids.optString(name).ifEmpty { null }), tracks.size,
                covers.optString(name), tracks.firstOrNull { it.thumb.isNotBlank() }?.thumb.orEmpty(),
                selection.isNotEmpty() && idsInPlaylist.containsAll(selection),
            )
        }
    }

    @Synchronized internal fun playlistName(owner: String?, target: PlaylistTarget): String? {
        if (owner != accountUid) return null
        val library = root()
        val lists = playlists(library)
        val id = target.id ?: return target.name.takeIf(lists::has)
        val ids = CloudLibraryCodec.obj(library, "cloud_playlist_ids")
        return CloudLibraryCodec.keys(ids).firstOrNull { lists.has(it) && ids.optString(it) == id }
    }

    @Synchronized internal fun addToPlaylist(owner: String?, target: PlaylistTarget, selected: List<Song>): Boolean =
        playlistName(owner, target)?.let { addSongs(it, selected) } ?: false

    @Synchronized internal fun createWithSongs(owner: String?, name: String, selected: List<Song>): Boolean =
        owner == accountUid && addSongs(name, selected, create = true)

    @Synchronized fun addSongs(name: String, selected: List<Song>, create: Boolean = false): Boolean {
        val key = name.trim()
        if (key.isEmpty() || key.length > 100 || selected.isEmpty()) return false
        val library = root()
        val lists = playlists(library)
        if (create == lists.has(key)) return false
        val existing = songs(arr(lists, key))
        val ids = existing.mapTo(hashSetOf()) { it.id }
        val additions = selected.filter { ids.add(it.id) }
        if (additions.isEmpty()) return false
        additions.forEach { markAdded(library, "playlist:$key", it.id) }
        lists.put(key, encodeAll(existing + additions))
        save(library, durable = true)
        return true
    }
    @Synchronized fun mergeRemote(name:String,expectedId:String,remote:List<Song>):Int {
        val o=root();val p=playlists(o);require(p.has(name)&&o.optJSONObject("remote_playlists_v26")?.optString(name)==expectedId){"Playlist association changed"}
        val old=songs(arr(p,name));val merged=Batch27.merge(old,remote);val oldIds=old.map{it.id}.toHashSet();merged.filterNot{it.id in oldIds}.forEach{markAdded(o,"playlist:$name",it.id)};p.put(name,encodeAll(merged));save(o);return merged.size-old.size
    }
    @Synchronized fun remove(name: String,s: Song) { val o=root();val p=playlists(o);removeAdded(o,"playlist:$name",s.id);p.put(name,encodeAll(songs(arr(p,name)).filterNot { it.id==s.id }));save(o) }
    @Synchronized fun move(name:String,id:String,delta:Int):Boolean {
        val o=root();val p=playlists(o);if(!p.has(name))return false
        val list=songs(arr(p,name)).toMutableList();val from=list.indexOfFirst{it.id==id};val to=from+delta
        if(from<0||to !in list.indices)return false
        list.add(to,list.removeAt(from));p.put(name,encodeAll(list));save(o);return true
    }
    @Synchronized fun sortPlaylist(name:String,byArtist:Boolean){val o=root();val p=playlists(o);if(!p.has(name))return;val list=songs(arr(p,name));p.put(name,encodeAll(list.sortedBy{if(byArtist)it.artist.lowercase() else it.title.lowercase()}));save(o)}
    data class SavedAlbum(val title:String,val artist:String)
    @Synchronized fun savedAlbums():List<SavedAlbum>{val a=root().optJSONObject("favorite_albums_v18")?:return emptyList();return a.keys().asSequence().mapNotNull{k->a.optJSONObject(k)?.let{SavedAlbum(it.optString("title"),it.optString("artist"))} }.filter{it.title.isNotBlank()}.sortedBy{it.title.lowercase()}.toList()}
    @Synchronized fun toggleSavedAlbum(title:String,artist:String):Boolean{require(title.isNotBlank()&&title.length<=200&&artist.length<=300);val o=root();val a=o.optJSONObject("favorite_albums_v18")?:JSONObject().also{o.put("favorite_albums_v18",it)};val k=Batch18.albumKey(title,artist);val adding=!a.has(k);if(adding){require(a.length()<500);a.put(k,JSONObject().put("title",title).put("artist",artist))}else a.remove(k);save(o);return adding}
    @Synchronized fun savedPlaylists():List<String>{val o=root();val a=o.optJSONObject("favorite_playlists_v18")?:return emptyList();return a.keys().asSequence().filter{a.optBoolean(it)&&playlists(o).has(it)}.sorted().toList()}
    @Synchronized fun toggleSavedPlaylist(name:String):Boolean{val o=root();require(playlists(o).has(name));val a=o.optJSONObject("favorite_playlists_v18")?:JSONObject().also{o.put("favorite_playlists_v18",it)};val adding=!a.optBoolean(name);if(adding)a.put(name,true)else a.remove(name);save(o, null);return adding}
    @Synchronized fun delete(name: String) { val o=root();playlists(o).remove(name);o.optJSONObject("remote_playlists_v26")?.remove(name);o.optJSONObject("favorite_playlists_v18")?.remove(name);o.optJSONObject("covers_v10")?.remove(name);o.optJSONObject("cloud_playlist_ids")?.remove(name);o.optJSONObject("playlist_descriptions")?.remove(name);o.optJSONObject("cloud_name_aliases")?.remove(name);o.optJSONObject("added_v9")?.remove("playlist:$name");save(o) }
    @Synchronized fun rename(old: String,new: String): Boolean { val n=new.trim();val o=root();val p=playlists(o);if(n.isEmpty()||n.length>100||p.has(n)||!p.has(old))return false;p.put(n,p.getJSONArray(old));p.remove(old);o.optJSONObject("remote_playlists_v26")?.let{all->all.remove(old)?.let{all.put(n,it)}};o.optJSONObject("favorite_playlists_v18")?.let{a->if(a.optBoolean(old)){a.remove(old);a.put(n,true)}};o.optJSONObject("covers_v10")?.let{all->all.remove(old)?.let{all.put(n,it)}};o.optJSONObject("cloud_playlist_ids")?.let{all->all.remove(old)?.let{all.put(n,it)}};o.optJSONObject("playlist_descriptions")?.let{all->all.remove(old)?.let{all.put(n,it)}};o.optJSONObject("cloud_name_aliases")?.remove(old);o.optJSONObject("added_v9")?.let{all->all.remove("playlist:$old")?.let{all.put("playlist:$n",it)}};save(o);return true }
    @Synchronized fun query(q: String) {
        val o=root(); val recent=(listOf(q)+searches().filterNot { it.equals(q,true) }).take(50)
        val old=o.optJSONObject("search_counts_v31"); val counts=JSONObject()
        val key=q.lowercase(java.util.Locale.ROOT)
        recent.forEach { term -> val k=term.lowercase(java.util.Locale.ROOT); val n=(old?.optInt(k,1) ?: 1).coerceIn(1,999999); counts.put(k,if(k==key)n+1 else n) }
        if(old?.has(key)!=true && searches().none{it.equals(q,true)})counts.put(key,1)
        val times = CloudLibraryCodec.obj(o, "cloud_search_times")
        times.put(CloudLibraryPolicy.textKey(q.take(120)), System.currentTimeMillis())
        o.put("cloud_search_times", times)
        o.put("search_counts_v31",counts);o.put("searches",JSONArray(recent));save(o, CloudLibraryPolicy.SEARCH)
    }
    @Synchronized fun frequentSearches():List<String>{val counts=root().optJSONObject("search_counts_v31");return searches().sortedByDescending{counts?.optInt(it.lowercase(java.util.Locale.ROOT),1)?:1}}
    @Synchronized fun searches(): List<String> { val a=arr(root(),"searches");return (0 until a.length()).map { a.getString(it) } }
    @Synchronized fun clearSearch() {val o=root();o.remove("searches");o.remove("search_counts_v31");o.remove("cloud_search_times");save(o, CloudLibraryPolicy.SEARCH)}
    @Synchronized fun lyric(id:String):String = root().optJSONObject("lyrics")?.optString(id).orEmpty()
    @Synchronized fun setLyric(id:String,text:String) {val o=root();val l=o.optJSONObject("lyrics")?:JSONObject().also{o.put("lyrics",it)};l.put(id,text);save(o, null)}
    @Synchronized fun albumTags():Map<String,String>{val all=root().optJSONObject("albums_v9")?:return emptyMap();return all.keys().asSequence().associateWith{all.optString(it)}}
    @Synchronized fun setAlbum(id:String,name:String){val o=root();val all=o.optJSONObject("albums_v9")?:JSONObject().also{o.put("albums_v9",it)};if(name.isBlank())all.remove(id)else all.put(id,name.trim().take(200));save(o, null)}
    @Synchronized fun record(s: Song, ms: Long) { if(ms<=0)return; val o=root();val a=arr(o,"history");a.put(encode(s).put("at",System.currentTimeMillis()).put("ms",ms)); val trimmed=JSONArray();for(i in (a.length()-20000).coerceAtLeast(0) until a.length())trimmed.put(a.get(i));o.put("history",trimmed);save(o, CloudLibraryPolicy.HISTORY) }
    data class Listen(val song: Song,val at: Long,val ms: Long)
    @Synchronized fun history(days:Int=0): List<Listen> {val a=arr(root(),"history");val cutoff=if(days==0)0L else System.currentTimeMillis()-days*86400000L;return (0 until a.length()).mapNotNull { i -> runCatching {val o=a.getJSONObject(i);Listen(decode(o),o.getLong("at"),o.getLong("ms"))}.getOrNull() }.filter{it.at>=cutoff} }
    private val skipPreferences get() = ctx.getSharedPreferences("local_recommendation_skips" + accountUid?.let { "_${CloudLibraryPolicy.id(it)}" }.orEmpty(), Context.MODE_PRIVATE)

    @Synchronized fun earlySkip(id: String) {
        if (id.isBlank()) return
        val rows = JSONObject(skipPreferences.getString("tracks", "{}").orEmpty())
        val count = (rows.optInt(id) + 1).coerceAtMost(5)
        rows.remove(id)
        rows.put(id, count)
        if (rows.length() > 200) rows.remove(rows.keys().next())
        skipPreferences.edit().putString("tracks", rows.toString()).apply()
    }

    @Synchronized fun earlySkips(): Map<String, Int> {
        val rows = JSONObject(skipPreferences.getString("tracks", "{}").orEmpty())
        return rows.keys().asSequence().associateWith { rows.optInt(it) }
    }

    @Synchronized fun clearHistory(){val o=root();o.remove("history");o.remove("plays_v10")
        val uid = accountUid
        if (uid != null) {
            val state = journal()
            if (state.history) state.reconcile(CloudLibraryPolicy.HISTORY, emptyMap(), removeMissing = true)
            check(prefs.edit().putString("data", o.toString()).putString("cloud_sync", state.json.toString()).commit())
            cloudChanged?.invoke(uid)
        } else save(o, null)
        skipPreferences.edit().clear().apply()}
    @Synchronized fun backup() = JSONObject().put("schema",1).put("library",root()).toString(2)
    fun validateBackup(raw:String):JSONObject {val b=JSONObject(raw);require(b.getInt("schema")==1);val o=b.getJSONObject("library");for(k in listOf("favorites","local","history")) {if(o.has(k)){val a=o.getJSONArray(k);for(i in 0 until a.length())decode(a.getJSONObject(i))}};val p=o.optJSONObject("playlists");p?.keys()?.forEach { k -> val a=p.getJSONArray(k);for(i in 0 until a.length())decode(a.getJSONObject(i)) };return o}
    private fun preserveLocalFrom(current: JSONObject, source: JSONObject) {
        for (key in listOf("local", "favorites")) {
            val local = songs(arr(source, key)).filter { it.localUri.isNotBlank() }
            current.put(key, encodeAll((songs(arr(current, key)) + local).distinctBy { it.id }))
        }
        val incoming = playlists(source)
        val target = playlists(current)
        val targetIds = CloudLibraryCodec.obj(current, "cloud_playlist_ids")
        val sourceIds = CloudLibraryCodec.obj(source, "cloud_playlist_ids")
        val targetById = CloudLibraryCodec.keys(targetIds).associateBy { targetIds.optString(it) }
        for (originalName in CloudLibraryCodec.keys(incoming)) {
            val local = songs(arr(incoming, originalName)).filter { it.localUri.isNotBlank() }
            if (local.isEmpty()) continue
            val originalId = sourceIds.optString(originalName)
            val name = targetById[originalId] ?: originalName
            if (!targetIds.has(name) && originalId.isNotBlank()) targetIds.put(name, originalId)
            val old = songs(arr(target, name))
            val existingIds = old.mapTo(hashSetOf()) { it.id }
            target.put(name, encodeAll(old + local.filterNot { it.id in existingIds }))
        }
        current.put("cloud_playlist_ids", targetIds)
    }

    @Synchronized internal fun restoreFor(owner: String?, raw: String) {
        check(owner == accountUid) { "Account changed" }
        restore(raw)
    }

    @Synchronized fun restore(raw: String) {
        val imported = validateBackup(raw)
        val uid = accountUid
        if (uid == null) {
            save(imported)
            return
        }
        val current = root()
        val state = journal()
        val known = state.desired(CloudLibraryPolicy.LIBRARY)
        // Backups have no current server revision. Import additions only; a stale backup cannot
        // replace a newer cloud record or resurrect a tombstone.
        val ids = CloudLibraryCodec.obj(current, "cloud_playlist_ids")
        val importIds = JSONObject()
        val lists = playlists(imported)
        for (name in CloudLibraryCodec.keys(lists)) {
            ids.optString(name).takeIf(String::isNotBlank)?.let { importIds.put(name, it) }
        }
        imported.put("cloud_playlist_ids", importIds)
        state.migrate(CloudLibraryCodec.library(imported, known, legacy = true))
        if (state.history) state.migrate(CloudLibraryCodec.history(imported,
            "backup:$cloudDevice", System.currentTimeMillis()))
        preserveLocalFrom(current, imported)
        CloudLibraryCodec.materializeLibrary(current, state.desired(CloudLibraryPolicy.LIBRARY))
        check(prefs.edit().putString("data", current.toString()).putString("cloud_sync", state.json.toString()).commit())
        cloudChanged?.invoke(uid)
    }
    @Synchronized fun followed():List<String> {val a=arr(root(),"followed");return (0 until a.length()).map{a.getString(it)}}
    @Synchronized fun setArtistFollowing(name:String,follow:Boolean){val n=name.trim();require(n.isNotBlank()&&n.length<=200);val o=root();val old=followed();val list=if(follow)(old+n).distinct() else old.filterNot{it==n};o.put("followed",JSONArray(list));save(o)}
    @Synchronized fun toggleArtist(name:String):Boolean {val n=name.trim();if(n.isBlank())return false;val o=root();val list=followed();val add=n !in list;o.put("followed",JSONArray(if(add)list+n else list.filterNot{it==n}));save(o);return add}
    @Synchronized fun note(id:String):String=root().optJSONObject("notes")?.optString(id).orEmpty()
    @Synchronized fun setNote(id:String,value:String){val o=root();val n=o.optJSONObject("notes")?:JSONObject().also{o.put("notes",it)};n.put(id,value.take(4000));save(o, null)}
    @Synchronized fun rating(id:String):Int=root().optJSONObject("ratings")?.optInt(id,0)?:0
    @Synchronized fun rate(id:String,value:Int){val o=root();val n=o.optJSONObject("ratings")?:JSONObject().also{o.put("ratings",it)};n.put(id,value.coerceIn(-1,1));save(o, null)}
    @Synchronized fun releaseYears():Map<String,Int>{val a=root().optJSONObject("years")?:return emptyMap();return a.keys().asSequence().mapNotNull{k->a.optInt(k,0).takeIf{it in 1900..2100}?.let{k to it}}.toMap()}
    @Synchronized fun releaseYear(id:String):Int?=root().optJSONObject("years")?.optInt(id,0)?.takeIf{it in 1900..2100}
    @Synchronized fun setReleaseYear(id:String,year:Int?){require(year==null||year in 1900..2100);val o=root();val a=o.optJSONObject("years")?:JSONObject().also{o.put("years",it)};if(year==null)a.remove(id)else a.put(id,year);save(o, null)}
    data class Marker(val ms:Long,val text:String,val reaction:String)
    @Synchronized fun markers(id:String):List<Marker> {val a=root().optJSONObject("markers")?.optJSONArray(id)?:return emptyList();return (0 until a.length()).mapNotNull{i->runCatching{val x=a.getJSONObject(i);Marker(x.getLong("ms"),x.getString("text"),x.optString("reaction"))}.getOrNull()}.sortedBy{it.ms}}
    @Synchronized fun addMarker(id:String,ms:Long,text:String,reaction:String){val o=root();val all=o.optJSONObject("markers")?:JSONObject().also{o.put("markers",it)};val a=all.optJSONArray(id)?:JSONArray();require(a.length()<200){"Maximum 200 markers per track"};a.put(JSONObject().put("ms",ms.coerceAtLeast(0)).put("text",text.take(250)).put("reaction",reaction.take(12)));all.put(id,a);save(o, null)}
    @Synchronized fun removeMarker(id:String,marker:Marker){val o=root();val a=o.optJSONObject("markers")?.optJSONArray(id)?:return;for(i in 0 until a.length()){val v=a.optJSONObject(i)?:continue;if(v.optLong("ms")==marker.ms&&v.optString("text")==marker.text&&v.optString("reaction")==marker.reaction){a.remove(i);save(o, null);return}}}
    @Synchronized fun clearMarkers(id:String){val o=root();o.optJSONObject("markers")?.remove(id);save(o, null)}
    data class MusicTags(val bpm:Int?,val key:String?)
    @Synchronized fun musicTags(id:String):MusicTags {val a=root().optJSONObject("music_tags_v19")?.optJSONObject(id);return MusicTags(a?.optInt("bpm",0)?.takeIf{it in 20..300},Batch19.key(a?.optString("key").orEmpty()))}
    @Synchronized fun setMusicTags(id:String,bpm:Int?,key:String?){require(bpm==null||bpm in 20..300);require(key==null||Batch19.key(key)==key);val o=root();val all=o.optJSONObject("music_tags_v19")?:JSONObject().also{o.put("music_tags_v19",it)};if(bpm==null&&key==null)all.remove(id)else all.put(id,JSONObject().apply{bpm?.let{put("bpm",it)};key?.let{put("key",it)}});save(o, null)}
    @Synchronized fun option(key: String, default: Int = 0): Int =
        if (accountUid != null && key in CloudLibraryPolicy.options)
            prefs.getInt("cloud_option_$key", default)
        else devicePrefs.getInt(key, default)
    data class CollectionRef(val kind:String,val title:String,val url:String)
    @Synchronized fun collections():List<CollectionRef> {val a=arr(root(),"collections_v8");return (0 until a.length()).mapNotNull{i->runCatching{val v=a.getJSONObject(i);CollectionRef(v.getString("kind"),v.getString("title"),v.getString("url"))}.getOrNull()}.filter{it.kind in setOf("Playlist","Album","Podcast") && V8Core.httpsUrl(it.url)!=null}}
    @Synchronized fun saveCollection(kind:String,title:String,url:String) {require(kind in setOf("Playlist","Album","Podcast"));require(title.isNotBlank()&&title.length<=120);require(V8Core.httpsUrl(url)!=null);val o=root();val all=(listOf(CollectionRef(kind,title,url))+collections().filterNot{it.kind==kind&&it.url==url}).take(500);o.put("collections_v8",JSONArray().apply{all.forEach{put(JSONObject().put("kind",it.kind).put("title",it.title).put("url",it.url))}});save(o, null)}
    @Synchronized fun deleteCollection(ref:CollectionRef){val o=root();o.put("collections_v8",JSONArray().apply{collections().filterNot{it==ref}.forEach{put(JSONObject().put("kind",it.kind).put("title",it.title).put("url",it.url))}});save(o, null)}
    @Synchronized fun explicit(id:String):Boolean=root().optJSONObject("explicit_v8")?.optBoolean(id,false)?:false
    @Synchronized fun toggleExplicit(id:String):Boolean{val o=root();val x=o.optJSONObject("explicit_v8")?:JSONObject().also{o.put("explicit_v8",it)};val marked=!x.optBoolean(id,false);if(marked)x.put(id,true)else x.remove(id);save(o, null);return marked}
    @Synchronized fun providerExplicit(ids:Set<String>){if(ids.isEmpty())return;val o=root();val x=o.optJSONObject("explicit_provider")?:JSONObject().also{o.put("explicit_provider",it)};var changed=false;ids.forEach{if(!x.optBoolean(it)){x.put(it,true);changed=true}};if(changed)save(o, null)}
    @Synchronized fun providerExplicit(id:String)=root().optJSONObject("explicit_provider")?.optBoolean(id,false)?:false
    fun allowed(id:String):Boolean=option("skip_explicit")==0||(!explicit(id)&&!providerExplicit(id))
    @Synchronized fun countPlay(song:Song){val o=root();val all=o.optJSONObject("plays_v10")?:JSONObject().also{o.put("plays_v10",it)};val count=(all.optJSONObject(song.id)?.optLong("count",0L)?:0L).coerceIn(0,Long.MAX_VALUE-1);all.put(song.id,JSONObject().put("song",encode(song)).put("count",count+1));save(o, null)}
    @Synchronized fun mostPlayed():List<Pair<Song,Long>> {val all=root().optJSONObject("plays_v10")?:return emptyList();return Batch10.ranked(all.keys().asSequence().mapNotNull{id->runCatching{val entry=all.getJSONObject(id);decode(entry.getJSONObject("song")) to entry.getLong("count")}.getOrNull()}.toMap())}
    @Synchronized fun cover(name:String):String=root().optJSONObject("covers_v10")?.optString(name).orEmpty()
    @Synchronized fun setCover(name:String,value:String){val o=root();require(playlists(o).has(name));require(value.length<=300000);val all=o.optJSONObject("covers_v10")?:JSONObject().also{o.put("covers_v10",it)};if(value.isEmpty())all.remove(name)else all.put(name,value);save(o)}
    @Synchronized fun option(key: String, value: Int, write: Boolean) {
        if (!write) return
        if (accountUid != null && CloudLibraryPolicy.options[key]?.contains(value) == true) {
            val o = root()
            CloudLibraryCodec.obj(o, "cloud_account_options").also { it.put(key, value); o.put("cloud_account_options", it) }
            save(o)
        } else devicePrefs.edit().putInt(key, value).apply()
    }

    @Synchronized fun description(name: String): String =
        CloudLibraryCodec.obj(root(), "playlist_descriptions").optString(name)

    @Synchronized fun setDescription(name: String, value: String) {
        val o = root()
        if (!playlists(o).has(name)) return
        CloudLibraryCodec.obj(o, "playlist_descriptions").also {
            it.put(name, value.trim().take(1000))
            o.put("playlist_descriptions", it)
        }
        save(o)
    }
}
