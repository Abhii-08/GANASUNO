import assert from "node:assert/strict"
import { readFile } from "node:fs/promises"
import { initializeTestEnvironment, assertFails, assertSucceeds } from "@firebase/rules-unit-testing"
import {
    collection, deleteDoc, doc, getDocFromServer, getDocsFromServer, limit, query, runTransaction,
    serverTimestamp, setDoc, Timestamp,
} from "firebase/firestore"

const env = await initializeTestEnvironment({
    projectId: `demo-ganasuno-rules-${process.pid}`,
    firestore: { rules: await readFile("firestore.rules", "utf8"), host: "127.0.0.1", port: 8881 },
})
const uid = "account-one"
const owner = env.authenticatedContext(uid).firestore()
const peer = env.authenticatedContext(uid).firestore()
const stranger = env.authenticatedContext("account-two").firestore()
const guest = env.unauthenticatedContext().firestore()
const path = ["users", uid, "libraryRecords"]
const id = "a".repeat(64)
const record = doc(owner, ...path, id)
const signal = doc(owner, "users", uid, "settings", "cloudSyncState")
const operation = "0919a144-3cb9-45f9-88f6-76d1e9eba569"
const fields = () => ({
    schemaVersion: 1, kind: "favorite", body: '{"id":"abcdefghijk"}',
    eventAt: Timestamp.fromMillis(0), revision: 1, deleted: false, operation,
    createdAt: serverTimestamp(), updatedAt: serverTimestamp(),
})
const marker = (deleting) => ({ schemaVersion: 1, nonce: operation, deleting, updatedAt: serverTimestamp() })

try {
    await assertSucceeds(getDocFromServer(signal))
    await assertFails(setDoc(doc(stranger, ...path, id), fields()))
    await assertFails(setDoc(doc(owner, ...path, id), { ...fields(), revision: 5 }))
    await assertFails(setDoc(doc(owner, ...path, id), { ...fields(), updatedAt: Timestamp.fromMillis(0) }))
    await assertSucceeds(runTransaction(owner, async tx => {
        await tx.get(signal)
        await tx.get(record)
        tx.set(record, fields())
        tx.set(signal, marker(false))
    }))

    const first = await assertSucceeds(getDocFromServer(record))
    await assertFails(getDocFromServer(doc(stranger, ...path, id)))
    await assertFails(getDocFromServer(doc(guest, ...path, id)))
    await assertFails(getDocsFromServer(collection(owner, ...path)))
    await assertFails(getDocsFromServer(query(collection(stranger, ...path), limit(100))))
    await assertSucceeds(getDocsFromServer(query(collection(owner, ...path), limit(100))))
    await assertFails(setDoc(record, { ...fields(), revision: 2 }))
    await assertSucceeds(runTransaction(owner, async tx => {
        await tx.get(signal)
        const current = await tx.get(record)
        tx.set(record, { ...current.data(), deleted: true, body: "{}", revision: 2, updatedAt: serverTimestamp() })
        tx.set(signal, marker(false))
    }))
    const deleted = await getDocFromServer(record)
    assert.equal(deleted.data().deleted, true)
    assert.ok(deleted.data().createdAt.isEqual(first.data().createdAt))
    await assertFails(setDoc(doc(peer, ...path, id), {
        ...first.data(), revision: 2, deleted: false, updatedAt: serverTimestamp(),
    }))
    const addedA = doc(owner, ...path, "c".repeat(64))
    const addedB = doc(peer, ...path, "d".repeat(64))
    await Promise.all([
        assertSucceeds(setDoc(addedA, { ...fields(), kind: "entry", body: '{"song":"first"}' })),
        assertSucceeds(setDoc(addedB, { ...fields(), kind: "entry", body: '{"song":"second"}' })),
    ])
    assert.equal((await getDocsFromServer(query(collection(owner, ...path), limit(100)))).size, 3)
    const expiredPath = ["users", uid, "listeningRecords", "e".repeat(64)]
    await env.withSecurityRulesDisabled(async admin =>
        setDoc(doc(admin.firestore(), ...expiredPath), { ...fields(), kind: "history",
            eventAt: Timestamp.fromMillis(Date.now() - 32 * 86400000) }))
    await assertSucceeds(deleteDoc(doc(owner, ...expiredPath)))
    await assertFails(deleteDoc(record))
    await assertSucceeds(setDoc(signal, marker(true)))
    await assertFails(setDoc(doc(owner, ...path, "b".repeat(64)), fields()))
    await assertFails(setDoc(signal, marker(false)))
    await assertSucceeds(deleteDoc(record))
    console.log("Firestore emulator rule tests passed for owner, stranger, guest, bounded queries, revisions, timestamps, tombstones, concurrent additions, expired history and deletion lock")
} finally {
    await env.cleanup()
}
