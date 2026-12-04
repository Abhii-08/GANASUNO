import assert from "node:assert/strict"
import { initializeTestEnvironment, assertFails } from "@firebase/rules-unit-testing"
import {
  collection, deleteDoc, disableNetwork, doc, enableNetwork, getDocsFromServer, getDocFromServer,
  orderBy, query, serverTimestamp, setDoc, waitForPendingWrites
} from "firebase/firestore"

const rules = `rules_version = '2';
service cloud.firestore {
  match /databases/{database}/documents {
    match /users/{uid}/{bucket}/{document=**} {
      allow read, write: if request.auth != null && request.auth.uid == uid
        && bucket in ['playlists','favorites','history','settings'];
    }
  }
}`;
const env = await initializeTestEnvironment({
  projectId: `demo-ganasuno-owner-${process.pid}`,
  firestore: {rules, host: "127.0.0.1", port: 8881}
});
try {
  const owner = env.authenticatedContext("owner").firestore();
  const fresh = env.authenticatedContext("owner").firestore();
  const other = env.authenticatedContext("other").firestore();
  const guest = env.unauthenticatedContext().firestore();
  const root = "users/owner";
  const data = kind => ({kind, schemaVersion: 1, revision: 1, body: "{}", operation: "fixture", updatedAt: serverTimestamp()});
  const paths = [
    ["playlists/playlist", "playlist"], ["playlists/entry", "entry"],
    ["favorites/song", "favorite"], ["history/listen", "history"],
    ["settings/accountPreferences/items/language", "language"],
    ["settings/searchHistory/items/query", "search"],
    ["settings/musicPreferences", "artistPreferences"],
  ];
  await disableNetwork(owner);
  const writes = paths.map(([path, kind]) => setDoc(doc(owner, `${root}/${path}`), data(kind)));
  assert.equal((await getDocFromServer(doc(fresh, `${root}/favorites/song`))).exists(), false);
  await enableNetwork(owner);
  await Promise.all(writes);
  await waitForPendingWrites(owner);
  assert.equal((await getDocsFromServer(query(collection(fresh, `${root}/playlists`), orderBy("updatedAt")))).size, 2);
  for (const [path, kind] of paths) {
    assert.equal((await getDocFromServer(doc(fresh, `${root}/${path}`))).get("kind"), kind);
    await assertFails(getDocFromServer(doc(other, `${root}/${path}`)));
    await assertFails(getDocFromServer(doc(guest, `${root}/${path}`)));
    await assertFails(setDoc(doc(other, `${root}/${path}`), data(kind)));
    await assertFails(setDoc(doc(guest, `${root}/${path}`), data(kind)));
    await assertFails(deleteDoc(doc(other, `${root}/${path}`)));
    await deleteDoc(doc(owner, `${root}/${path}`));
    assert.equal((await getDocFromServer(doc(fresh, `${root}/${path}`))).exists(), false);
  }
  await assertFails(setDoc(doc(owner, `${root}/libraryRecords/obsolete`), data("favorite")));
  console.log("Owner-path fixture passed offline reconnect, fresh-client restore, guest and cross-UID denial, and nested deletion.");
} finally {
  await env.cleanup();
}
