package com.abhi.ganasuno.data

import com.abhi.ganasuno.data.CloudLibraryCodec.Value
import org.json.JSONObject
import java.util.UUID

internal class CloudLibraryJournal(val json: JSONObject) {
    data class Server(val id: String, val value: Value, val revision: Long, val deleted: Boolean, val operation: String)
    data class Operation(
        val id: String, val value: Value, val base: Long, val token: String, val deleted: Boolean, val migration: Boolean,
    )

    private fun objectFor(key: String) = CloudLibraryCodec.obj(json, key).also { json.put(key, it) }
    private val server = objectFor("server")
    private val pending = objectFor("pending")

    var enabled: Boolean
        get() = json.optBoolean("enabled", true)
        set(value) { json.put("enabled", value) }
    var history: Boolean
        get() = json.optBoolean("history")
        set(value) { json.put("history", value) }
    var search: Boolean
        get() = json.optBoolean("search")
        set(value) { json.put("search", value) }
    var migration: String
        get() = json.optString("migration")
        set(value) { json.put("migration", value) }
    var lastSuccess: Long
        get() = json.optLong("lastSuccess")
        set(value) { json.put("lastSuccess", value) }
    var conflicts: Int
        get() = json.optInt("conflicts")
        set(value) { json.put("conflicts", value) }
    var lastPrune: Long
        get() = json.optLong("lastPrune")
        set(value) { json.put("lastPrune", value) }

    fun collections(): List<String> = buildList {
        add(CloudLibraryPolicy.LIBRARY)
        if (history) add(CloudLibraryPolicy.HISTORY)
        if (search) add(CloudLibraryPolicy.SEARCH)
    }

    fun cursor(collection: String) = objectFor("cursors").optString(collection)
    fun cursor(collection: String, value: String) { objectFor("cursors").put(collection, value) }

    private fun value(row: JSONObject) = Value(row.getString("kind"), row.getString("body"), row.optLong("eventAt"))
    private fun encode(value: Value) = JSONObject().put("kind", value.kind).put("body", value.body).put("eventAt", value.eventAt)
    private fun operation(id: String, row: JSONObject) = Operation(id, value(row), row.optLong("base"), row.getString("token"),
        row.optBoolean("deleted"), row.optBoolean("migration"))

    fun desired(collection: String): Map<String, Value> = buildMap {
        CloudLibraryCodec.keys(server).forEach { id ->
            val row = server.getJSONObject(id)
            val value = value(row)
            if (value.collection == collection && !row.optBoolean("deleted")) put(id, value)
        }
        CloudLibraryCodec.keys(pending).forEach { id ->
            val op = operation(id, pending.getJSONObject(id))
            if (op.value.collection == collection) {
                if (op.deleted) remove(id) else put(id, op.value)
            }
        }
    }

    fun deletedIds(collection: String): Set<String> = buildSet {
        for (id in CloudLibraryCodec.keys(server)) {
            val row = server.getJSONObject(id)
            if (row.optBoolean("deleted") && value(row).collection == collection) add(id)
        }
        for (id in CloudLibraryCodec.keys(pending)) {
            val op = operation(id, pending.getJSONObject(id))
            if (op.value.collection == collection) {
                if (op.deleted) add(id) else remove(id)
            }
        }
    }

    private fun same(a: Value?, b: Value?): Boolean = a == b ||
        (a != null && b != null && a.kind == b.kind && a.eventAt == b.eventAt && CloudLibraryCodec.sameJson(a.json(), b.json()))

    fun reconcile(collection: String, next: Map<String, Value>, removeMissing: Boolean) {
        val old = desired(collection)
        next.forEach { (id, value) -> if (!same(old[id], value) && CloudLibraryCodec.validate(value)) put(id, value, false) }
        if (removeMissing) (old.keys - next.keys).forEach { id -> put(id, old.getValue(id), true) }
    }

    private fun put(id: String, value: Value, deleted: Boolean, migration: Boolean = false) {
        val existing = pending.optJSONObject(id)
        val original = server.optJSONObject(id)
        // A never-sent create may be in flight. Keep the delete and let the transaction settle it.
        val base = if (migration) 0 else existing?.optLong("base") ?: original?.optLong("revision") ?: 0
        pending.put(id, encode(value).put("base", base).put("token", UUID.randomUUID().toString())
            .put("deleted", deleted).put("migration", migration))
    }

    fun migrate(records: Map<String, Value>) {
        records.forEach { (id, value) ->
            if (!server.has(id) && !pending.has(id) && CloudLibraryCodec.validate(value)) put(id, value, false, true)
        }
    }

    fun operations(now: Long, readyOnly: Boolean = true): List<Operation> {
        val enabledCollections = collections()
        return CloudLibraryCodec.keys(pending).asSequence().map { operation(it, pending.getJSONObject(it)) }
            .filter { it.value.collection in enabledCollections }
            .filter { !readyOnly || it.deleted || it.value.kind != "history" ||
                (it.value.eventAt / CloudLibraryPolicy.HISTORY_BUCKET + 1) * CloudLibraryPolicy.HISTORY_BUCKET <= now }
            .toList()
    }

    fun discard(collection: String) {
        CloudLibraryCodec.keys(pending).forEach { id ->
            if (value(pending.getJSONObject(id)).collection == collection) pending.remove(id)
        }
    }

    fun receive(record: Server) {
        val old = server.optJSONObject(record.id)
        if (old == null || old.optLong("revision") <= record.revision) {
            server.put(record.id, encode(record.value).put("revision", record.revision)
                .put("deleted", record.deleted).put("operation", record.operation))
        }
    }

    fun acknowledge(sent: Operation, result: Server) {
        receive(result)
        val current = pending.optJSONObject(sent.id) ?: return
        if (current.optString("token") == sent.token) pending.remove(sent.id)
        else if (result.operation == sent.token && current.optLong("base") == sent.base) {
            current.put("base", result.revision)
            current.put("migration", false)
        }
    }

    fun pruneHistory(now: Long) {
        val cutoff = now - CloudLibraryPolicy.HISTORY_WINDOW
        listOf(pending, server).forEach { rows ->
            CloudLibraryCodec.keys(rows).forEach { id ->
                val row = rows.getJSONObject(id)
                if (row.optString("kind") == "history" && row.optLong("eventAt") < cutoff) rows.remove(id)
            }
        }
    }
}
