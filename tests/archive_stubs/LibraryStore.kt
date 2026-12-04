package com.abhi.ganasuno.data

object LibraryStore {
    var accountUid: String? = null
    var restored = ""
    var local = emptyList<Song>()
    fun list(key: String) = if (key == "local") local else emptyList()
    fun backup() = "{\"schema\":1}"
    fun validateBackup(raw: String) { require(raw == backup()) }
    fun restoreFor(owner: String?, raw: String) {
        check(accountUid == owner)
        validateBackup(raw)
        restored = raw
    }

    data class Song(val localUri: String)
}
