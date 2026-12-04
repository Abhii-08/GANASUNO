package com.abhi.ganasuno.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import java.util.Date
import java.util.UUID

internal class CloudLibraryRemote(private val user: DocumentReference, private val active: () -> Unit) {
    private data class Inspection(
        val operation: CloudLibraryJournal.Operation, val reference: DocumentReference,
        val old: CloudLibraryJournal.Server?, val createdAt: Timestamp?,
    )

    private fun records(bucket: CloudLibraryPolicy.Bucket) =
        if (bucket.settingsDocument == null) user.collection(bucket.path)
        else user.collection("settings").document(bucket.settingsDocument).collection("items")

    val signal: DocumentReference get() = user.collection("settings").document("cloudSyncState")

    data class Page(val rows: List<CloudLibraryJournal.Server>, val cursor: String?, val last: DocumentSnapshot?)

    suspend fun pull(bucket: CloudLibraryPolicy.Bucket, cursor: String, after: DocumentSnapshot?): Page {
        active()
        var query = records(bucket).orderBy("updatedAt").orderBy(FieldPath.documentId())
        if (after != null) query = query.startAfter(after)
        else decodeCursor(cursor)?.let { query = query.startAt(it) }
        val docs = query.limit(CloudLibraryPolicy.PAGE).get(Source.SERVER).await().documents
        active()
        return Page(docs.filter { it.getLong("schemaVersion") == 1L && it.contains("operation") }.map { decode(it, bucket) }, docs.lastOrNull()?.getTimestamp("updatedAt")?.let {
            "${it.seconds}:${it.nanoseconds}"
        }, docs.lastOrNull().takeIf { docs.size == CloudLibraryPolicy.PAGE.toInt() })
    }

    suspend fun write(operations: List<CloudLibraryJournal.Operation>, nonce: String):
        List<Pair<CloudLibraryJournal.Operation, CloudLibraryJournal.Server>> {
        active()
        return user.firestore.runTransaction { tx ->
            active()
            val snapshot = tx.get(signal)
            check(snapshot.getBoolean("deleting") != true) { "Cloud account deletion is in progress." }
            // Firestore requires every transaction read to precede its writes.
            val inspected = operations.map { op ->
                val bucket = CloudLibraryPolicy.bucket(op.value.kind)
                val ref = records(bucket).document(op.id)
                val old = tx.get(ref)
                Inspection(op, ref, if (old.exists()) decode(old, bucket) else null, old.getTimestamp("createdAt"))
            }
            var changed = false
            val confirmed = inspected.map { (op, ref, old, createdAt) ->
                val revision = old?.revision ?: 0
                val apply = old?.operation != op.token && CloudLibraryPolicy.shouldApply(
                    op.base, revision, op.deleted, old?.deleted == true, op.migration,
                )
                val outcome = if (!apply && old == null) {
                    // An aged-out history record can disappear before a stale delete reaches the server.
                    CloudLibraryJournal.Server(op.id, op.value.copy(body = "{}"), op.base, true, op.token)
                } else if (!apply) requireNotNull(old) else {
                    val body = if (op.deleted) "{}" else op.value.body
                    tx.set(ref, mapOf(
                        "schemaVersion" to 1, "kind" to op.value.kind, "body" to body,
                        "eventAt" to Timestamp(Date(op.value.eventAt)),
                        "deleted" to op.deleted, "revision" to revision + 1, "operation" to op.token,
                        "createdAt" to (createdAt ?: FieldValue.serverTimestamp()),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ))
                    changed = true
                    CloudLibraryJournal.Server(op.id, op.value.copy(body = body), revision + 1, op.deleted, op.token)
                }
                op to outcome
            }
            if (changed) tx.set(signal, mapOf(
                "schemaVersion" to 1, "nonce" to nonce, "deleting" to false, "updatedAt" to FieldValue.serverTimestamp(),
            ))
            confirmed
        }.await().also { active() }
    }

    private fun decode(snapshot: DocumentSnapshot, bucket: CloudLibraryPolicy.Bucket): CloudLibraryJournal.Server {
        val value = CloudLibraryCodec.Value(
            requireNotNull(snapshot.getString("kind")), requireNotNull(snapshot.getString("body")),
            snapshot.getTimestamp("eventAt")?.toDate()?.time ?: 0,
        )
        val deleted = snapshot.getBoolean("deleted") ?: error("Invalid cloud record")
        val revision = snapshot.getLong("revision") ?: 0
        require(snapshot.id.matches(Regex("[a-f0-9]{64}")) && snapshot.getLong("schemaVersion") == 1L &&
            snapshot.getTimestamp("createdAt") != null && snapshot.getTimestamp("updatedAt") != null &&
            CloudLibraryPolicy.bucket(value.kind) == bucket && revision > 0 &&
            (if (deleted) value.body == "{}" else CloudLibraryCodec.validate(value)))
        return CloudLibraryJournal.Server(snapshot.id, value, revision, deleted, requireNotNull(snapshot.getString("operation")))
    }

    suspend fun pruneHistory(cutoff: Long) {
        active()
        repeat(5) {
            val rows = records(CloudLibraryPolicy.Bucket.HISTORY).whereLessThan("eventAt", Timestamp(Date(cutoff)))
                .orderBy("eventAt", Query.Direction.ASCENDING).limit(CloudLibraryPolicy.PAGE).get(Source.SERVER).await()
            active()
            if (rows.isEmpty) return
            // The server rules permit physical removal only after retention has expired.
            val batch = user.firestore.batch()
            rows.documents.forEach { batch.delete(it.reference) }
            batch.commit().await()
            if (rows.size() < CloudLibraryPolicy.PAGE) return
        }
    }

    suspend fun erase() {
        active()
        user.firestore.runTransaction { tx ->
            active()
            tx.set(signal, mapOf("schemaVersion" to 1, "nonce" to UUID.randomUUID().toString(),
                "deleting" to true, "updatedAt" to FieldValue.serverTimestamp()))
            Unit
        }.await()
        for (bucket in CloudLibraryPolicy.Bucket.entries) {
            while (true) {
                active()
                val result = records(bucket).limit(CloudLibraryPolicy.PAGE).get(Source.SERVER).await()
                if (result.isEmpty) break
                active()
                val batch = user.firestore.batch()
                result.documents.forEach { batch.delete(it.reference) }
                batch.commit().await()
            }
        }
        active()
        val preferences = user.collection("settings").document("musicPreferences")
        user.firestore.runTransaction { tx ->
            active()
            tx.delete(preferences)
            tx.delete(user)
            Unit
        }.await()
    }

    private fun decodeCursor(cursor: String): Timestamp? = runCatching {
        val parts = cursor.split(":")
        Timestamp(parts[0].toLong(), parts[1].toInt())
    }.getOrNull()
}
