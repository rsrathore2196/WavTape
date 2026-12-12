import json
import tempfile
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from service import BoundedServer, Collaboration, Handler


class PlaylistServiceTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.server = BoundedServer(("127.0.0.1", 0), Handler)
        self.server.service = Collaboration(Path(self.directory.name) / "library.sqlite")
        self.worker = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.worker.start()
        self.owner = self.identity("Owner")
        self.editor = self.identity("Editor")
        self.viewer = self.identity("Viewer")
        self.path = "playlists/" + self.request("playlists", self.owner, {
            "request": "test-enable-request-01", "title": "Evening",
            "tracks": [self.song("yt_dQw4w9WgXcQ")],
        })["id"]

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.worker.join(5)
        self.directory.cleanup()

    def request(self, path, user=None, body=None):
        request = Request(f"http://127.0.0.1:{self.server.server_port}/v1/{path}",
                          json.dumps(body).encode() if body is not None else None,
                          headers={"Content-Type": "application/json"})
        if user:
            request.add_header("Authorization", "Bearer " + user["token"])
        with urlopen(request, timeout=5) as reply:
            return json.load(reply)

    def identity(self, name):
        return self.request("register", body={"name": name})

    def invite(self, user, role):
        invitation = self.request(self.path + "/invite", self.owner, {"role": role})["code"]
        return self.request("join", user, {"code": invitation})

    def song(self, identity):
        return {"id": identity, "title": "Recording", "artist": "Artist"}

    def reject(self, code, path, user=None, body=None):
        with self.assertRaises(HTTPError) as exception:
            self.request(path, user, body)
        self.assertEqual(code, exception.exception.code)

    def test_join_permissions_revoke_and_regeneration(self):
        self.reject(401, self.path)
        self.reject(403, self.path, self.viewer)
        initial = self.invite(self.editor, "editor")
        self.assertEqual("editor", initial["role"])
        self.invite(self.viewer, "viewer")
        self.reject(403, self.path + "/invite", self.editor, {"role": "editor"})
        self.reject(403, self.path + "/edits", self.viewer, {"edits": []})
        earlier = self.request(self.path + "/invite", self.owner, {"role": "viewer"})["code"]
        active = self.request(self.path + "/invite", self.owner, {"role": "editor"})["code"]
        self.reject(404, "join", self.viewer, {"code": earlier})
        self.request(self.path + "/member", self.owner, {"user": self.editor["id"], "role": "revoke"})
        self.reject(403, self.path, self.editor)
        self.reject(404, "join", self.editor, {"code": active})
        self.request(self.path + "/disable", self.owner, {})
        self.reject(403, self.path, self.viewer)

    def test_edits_are_atomic_idempotent_deduplicated_and_preserve_contributors(self):
        self.invite(self.editor, "editor")
        edit_path = self.path + "/edits"
        added = {"sequence": 1, "kind": "add", "track": self.song("online_SaavnId01")}
        response = self.request(edit_path, self.editor, {"edits": [added]})
        self.assertEqual("Editor", response["tracks"][1]["contributor"])
        self.assertEqual(response, self.request(edit_path, self.editor, {"edits": [added]}))
        duplicate = {**added, "sequence": 2}
        moved = {"sequence": 3, "kind": "move", "trackId": "online_SaavnId01", "before": "yt_dQw4w9WgXcQ"}
        actual = self.request(edit_path, self.editor, {"edits": [duplicate, moved]})
        self.assertEqual(["online_SaavnId01", "yt_dQw4w9WgXcQ"], [it["id"] for it in actual["tracks"]])
        self.reject(409, edit_path, self.editor, {"edits": [{**moved, "sequence": 5}]})
        self.reject(400, edit_path, self.editor, {"edits": [{**added, "sequence": 4},
            {"sequence": 5, "kind": "add", "track": {"id": "local-audio-private", "title": "A", "artist": "B"}}]})
        self.assertEqual(3, self.request(self.path, self.editor)["applied"])
        self.request(edit_path, self.owner, {"edits": [{"sequence": 1, "kind": "remove", "trackId": "yt_dQw4w9WgXcQ"}]})
        self.assertEqual(1, len(self.request(self.path, self.editor)["tracks"]))

    def test_concurrent_edits_from_distinct_participants_merge(self):
        self.invite(self.editor, "editor")
        def add(user, identity):
            return self.request(self.path + "/edits", user, {"edits": [
                {"sequence": 1, "kind": "add", "track": self.song(identity)},
            ]})
        with ThreadPoolExecutor(max_workers=2) as pool:
            owner = pool.submit(add, self.owner, "online_OwnerTrack")
            editor = pool.submit(add, self.editor, "online_EditorTrack")
            self.assertEqual(1, owner.result()["applied"])
            self.assertEqual(1, editor.result()["applied"])
        rows = self.request(self.path, self.owner)["tracks"]
        self.assertEqual({"online_OwnerTrack": "Owner", "online_EditorTrack": "Editor", "yt_dQw4w9WgXcQ": "Owner"},
                         {row["id"]: row["contributor"] for row in rows})

    def test_excludes_transport_and_idempotently_enables_existing_playlist(self):
        same = self.request("playlists", self.owner, {"request": "test-enable-request-01", "title": "Evening"})
        self.assertEqual(self.path.split("/")[-1], same["id"])
        self.reject(400, self.path + "/edits", self.owner, {"edits": [{"sequence": 1, "kind": "add",
            "track": {**self.song("online_X"), "audioUrl": "https://private.test/?secret=1"}}]})
        self.assertEqual(0, self.request(self.path, self.owner)["applied"])


if __name__ == "__main__":
    unittest.main()
