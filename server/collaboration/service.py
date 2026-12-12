"""WavTape collaboration HTTP service. Bind locally behind a TLS reverse proxy."""

import argparse
import hashlib
import json
import os
import re
import secrets
import sqlite3
import threading
import time
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

IDENTITY = re.compile(r"(?:yt_[A-Za-z0-9_-]{11}|online_[A-Za-z0-9_-]{1,64})")
TOKEN = re.compile(r"[A-Za-z0-9_-]{16,96}")
ROLES = ("editor", "viewer")
MAX_TRACKS = 1000
MAX_BODY = 1536 * 1024


class Rejected(Exception):
    def __init__(self, code, message):
        super().__init__(message)
        self.code = code


def id_value(value):
    if not isinstance(value, str) or not TOKEN.fullmatch(value):
        raise Rejected(400, "Invalid identifier")
    return value


def label(value, limit=120):
    if (not isinstance(value, str) or not 1 <= len(value.strip()) <= limit or "://" in value
            or any(ord(c) < 32 for c in value)):
        raise Rejected(400, "Invalid label")
    return value.strip()


def song(value):
    if not isinstance(value, dict) or set(value) != {"id", "title", "artist"}:
        raise Rejected(400, "Only public catalogue metadata is accepted")
    identity = value["id"]
    if not isinstance(identity, str) or not IDENTITY.fullmatch(identity):
        raise Rejected(400, "Invalid public catalogue identifier")
    return {"id": identity, "title": label(value["title"], 180), "artist": label(value["artist"], 180)}


def new_token(length=24):
    return secrets.token_urlsafe(length)


def digest(token):
    return hashlib.sha256(token.encode("ascii")).hexdigest()


class Collaboration:
    def __init__(self, path):
        self.path = Path(path)
        self.path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        with self.connect() as db:
            db.executescript("""
                PRAGMA journal_mode=WAL;
                CREATE TABLE IF NOT EXISTS users (id TEXT PRIMARY KEY, token TEXT UNIQUE NOT NULL, name TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS playlists (
                    id TEXT PRIMARY KEY, owner TEXT NOT NULL, title TEXT NOT NULL, revision INTEGER NOT NULL,
                    active INTEGER NOT NULL DEFAULT 1, request TEXT NOT NULL, UNIQUE(owner,request)
                );
                CREATE TABLE IF NOT EXISTS members (
                    playlist TEXT, user TEXT, role TEXT NOT NULL, applied INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY (playlist,user)
                );
                CREATE TABLE IF NOT EXISTS tracks (
                    playlist TEXT, id TEXT, title TEXT NOT NULL, artist TEXT NOT NULL,
                    contributor TEXT NOT NULL, position INTEGER NOT NULL, PRIMARY KEY (playlist,id)
                );
                CREATE TABLE IF NOT EXISTS invitations (
                    hash TEXT PRIMARY KEY, playlist TEXT UNIQUE NOT NULL, role TEXT NOT NULL, expires INTEGER NOT NULL
                );
                CREATE TABLE IF NOT EXISTS rate (actor TEXT PRIMARY KEY, window INTEGER NOT NULL, count INTEGER NOT NULL);
            """)

    @contextmanager
    def connect(self):
        conn = sqlite3.connect(self.path, timeout=5)
        conn.row_factory = sqlite3.Row
        try:
            with conn:
                yield conn
        finally:
            conn.close()

    def throttle(self, db, actor, limit):
        window = int(time.time() // 60)
        row = db.execute("SELECT window,count FROM rate WHERE actor=?", (actor,)).fetchone()
        amount = row["count"] if row and row["window"] == window else 0
        if amount >= limit:
            raise Rejected(429, "Try again shortly")
        db.execute("INSERT INTO rate VALUES (?,?,?) ON CONFLICT(actor) DO UPDATE SET window=excluded.window,count=excluded.count",
                   (actor, window, amount + 1))
        if amount == 0:
            db.execute("DELETE FROM rate WHERE window<?", (window - 10,))

    def handle(self, method, path, token, body, peer):
        with self.connect() as limit:
            limit.execute("BEGIN IMMEDIATE")
            self.throttle(limit, peer, 900)
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            if method == "POST" and path == ["register"]:
                self.throttle(db, "register", 20)
                user, secret = new_token(), new_token(32)
                name = label(body.get("name"), 56)
                db.execute("INSERT INTO users VALUES (?,?,?)", (user, digest(secret), name))
                return {"id": user, "token": secret}
            user = db.execute("SELECT id FROM users WHERE token=?", (digest(id_value(token)),)).fetchone()
            if user is None:
                raise Rejected(401, "Sign in to this server")
            self.throttle(db, "user:" + user["id"], 120)
            return self.action(db, user["id"], method, path, body)

    def action(self, db, user, method, path, body):
        if method == "POST" and path == ["join"]:
            invite = db.execute("SELECT * FROM invitations WHERE hash=? AND expires>?",
                                (digest(id_value(body.get("code"))), int(time.time()))).fetchone()
            if invite is None:
                raise Rejected(404, "Invitation expired or was revoked")
            playlist = invite["playlist"]
            if db.execute("SELECT COUNT(*) FROM members WHERE playlist=? AND role!='revoked'", (playlist,)).fetchone()[0] >= 64:
                raise Rejected(409, "The playlist is full")
            if db.execute("SELECT COUNT(*) FROM members WHERE user=? AND role!='revoked' ", (user,)).fetchone()[0] >= 50:
                raise Rejected(409, "Playlist membership limit reached")
            db.execute("""INSERT INTO members(playlist,user,role) VALUES (?,?,?)
                ON CONFLICT(playlist,user) DO UPDATE SET role=excluded.role WHERE members.role='revoked'""",
                (playlist, user, invite["role"]))
            return self.snapshot(db, playlist, user)
        if method == "POST" and path == ["playlists"]:
            request = id_value(body.get("request"))
            old = db.execute("SELECT id FROM playlists WHERE owner=? AND request=?", (user, request)).fetchone()
            if old:
                return self.snapshot(db, old["id"], user)
            if db.execute("SELECT COUNT(*) FROM playlists WHERE owner=? AND active=1", (user,)).fetchone()[0] >= 50:
                raise Rejected(409, "Playlist limit reached")
            title = label(body.get("title"))
            tracks = body.get("tracks", [])
            if not isinstance(tracks, list) or len(tracks) > MAX_TRACKS:
                raise Rejected(400, "Invalid initial queue")
            playlist = new_token()
            db.execute("INSERT INTO playlists VALUES (?,?,?,1,1,?)", (playlist, user, title, request))
            db.execute("INSERT INTO members(playlist,user,role) VALUES (?,?,'owner')", (playlist, user))
            for position, track in enumerate(tracks):
                self.add_song(db, playlist, user, song(track), position)
            return self.snapshot(db, playlist, user)
        if len(path) not in (2, 3) or path[0] != "playlists":
            raise Rejected(404, "Unknown endpoint")
        playlist = id_value(path[1])
        access = self.access(db, playlist, user)
        if method == "GET" and len(path) == 2:
            return self.snapshot(db, playlist, user)
        if method != "POST" or len(path) != 3:
            raise Rejected(404, "Unknown endpoint")
        action = path[2]
        if action == "edits":
            return self.edits(db, playlist, user, access, body)
        if access["role"] != "owner":
            raise Rejected(403, "Owner permission is required")
        if action == "invite":
            role = body.get("role")
            if role not in ROLES:
                raise Rejected(400, "Choose an editor or viewer invitation")
            code = new_token()
            db.execute("DELETE FROM invitations WHERE playlist=?", (playlist,))
            db.execute("INSERT INTO invitations VALUES (?,?,?,?)", (digest(code), playlist, role, int(time.time()) + 86_400))
            return {"code": code}
        if action == "member":
            target, role = id_value(body.get("user")), body.get("role")
            if target == user or role not in (*ROLES, "revoke"):
                raise Rejected(400, "Invalid membership change")
            if role == "revoke":
                db.execute("UPDATE members SET role='revoked' WHERE playlist=? AND user=?", (playlist, target))
                db.execute("DELETE FROM invitations WHERE playlist=?", (playlist,))
            else:
                db.execute("UPDATE members SET role=? WHERE playlist=? AND user=?", (role, playlist, target))
        elif action == "disable":
            db.execute("UPDATE playlists SET active=0 WHERE id=?", (playlist,))
            db.execute("DELETE FROM invitations WHERE playlist=?", (playlist,))
            db.execute("DELETE FROM members WHERE playlist=?", (playlist,))
            db.execute("DELETE FROM tracks WHERE playlist=?", (playlist,))
            return {}
        else:
            raise Rejected(404, "Unknown endpoint")
        db.execute("UPDATE playlists SET revision=revision+1 WHERE id=?", (playlist,))
        return self.snapshot(db, playlist, user)

    def access(self, db, playlist, user):
        result = db.execute("""SELECT playlists.title,playlists.revision,members.role,members.applied
            FROM playlists JOIN members ON playlists.id=members.playlist
            WHERE playlists.id=? AND playlists.active=1 AND members.user=? AND members.role!='revoked' """, (playlist, user)).fetchone()
        if result is None:
            raise Rejected(403, "This playlist is no longer shared with you")
        return result

    def snapshot(self, db, playlist, user):
        access = self.access(db, playlist, user)
        tracks = db.execute("""SELECT tracks.id,tracks.title,tracks.artist,users.name AS contributor
            FROM tracks JOIN users ON users.id=tracks.contributor WHERE tracks.playlist=?
            ORDER BY tracks.position,tracks.id""", (playlist,)).fetchall()
        members = db.execute("""SELECT users.id,users.name,members.role FROM members JOIN users ON users.id=members.user
            WHERE members.playlist=? AND members.role!='revoked' ORDER BY users.id""", (playlist,)).fetchall()
        return {"id": playlist, **dict(access), "tracks": [dict(it) for it in tracks], "members": [dict(it) for it in members]}

    def add_song(self, db, playlist, user, track, position):
        db.execute("INSERT OR IGNORE INTO tracks VALUES (?,?,?,?,?,?)",
                   (playlist, track["id"], track["title"], track["artist"], user, position))

    def edits(self, db, playlist, user, access, body):
        if access["role"] == "viewer":
            raise Rejected(403, "This playlist is view-only")
        edits = body.get("edits")
        if not isinstance(edits, list) or not 1 <= len(edits) <= 32:
            raise Rejected(400, "Invalid edit batch")
        applied = access["applied"]
        order = [it[0] for it in db.execute("SELECT id FROM tracks WHERE playlist=? ORDER BY position,id", (playlist,))]
        for edit in edits:
            if not isinstance(edit, dict) or type(edit.get("sequence")) is not int:
                raise Rejected(400, "Invalid edit sequence")
            sequence = edit["sequence"]
            if sequence <= applied:
                continue
            if sequence != applied + 1:
                raise Rejected(409, "An earlier edit is missing")
            action = edit.get("kind")
            if action == "add":
                track = song(edit.get("track"))
                if track["id"] not in order:
                    if len(order) >= MAX_TRACKS:
                        raise Rejected(409, "Track limit reached")
                    self.add_song(db, playlist, user, track, len(order))
                    order.append(track["id"])
            elif action in ("remove", "move"):
                key = edit.get("trackId")
                before = edit.get("before")
                if not isinstance(key, str) or not IDENTITY.fullmatch(key) or (
                    before is not None and (not isinstance(before, str) or not IDENTITY.fullmatch(before))
                ):
                    raise Rejected(400, "Invalid track identifier")
                if key in order and (action == "remove" or before != key):
                    order.remove(key)
                    if action == "remove":
                        db.execute("DELETE FROM tracks WHERE playlist=? AND id=?", (playlist, key))
                    else:
                        order.insert(order.index(before) if before in order else len(order), key)
            else:
                raise Rejected(400, "Unknown operation")
            applied = sequence
        if applied > access["applied"]:
            db.executemany("UPDATE tracks SET position=? WHERE playlist=? AND id=?",
                           ((i, playlist, key) for i, key in enumerate(order)))
            db.execute("UPDATE members SET applied=? WHERE playlist=? AND user=?", (applied, playlist, user))
            db.execute("UPDATE playlists SET revision=revision+1 WHERE id=?", (playlist,))
        return self.snapshot(db, playlist, user)


class BoundedServer(ThreadingHTTPServer):
    daemon_threads = True
    slots = threading.BoundedSemaphore(12)

    def process_request(self, request, address):
        if not self.slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, address)
        except Exception:
            self.slots.release()
            raise

    def process_request_thread(self, request, address):
        try:
            super().process_request_thread(request, address)
        finally:
            self.slots.release()


class Handler(BaseHTTPRequestHandler):
    def setup(self):
        self.request.settimeout(10)
        super().setup()

    def do_GET(self):
        self.send_result("GET")

    def do_POST(self):
        self.send_result("POST")

    def send_result(self, method):
        try:
            url = urlsplit(self.path)
            if url.query or not url.path.startswith("/v1/"):
                raise Rejected(404, "Unknown endpoint")
            size = int(self.headers.get("Content-Length", "0"))
            if size < 0 or size > MAX_BODY:
                raise Rejected(413, "Request too large")
            body = json.loads(self.rfile.read(size)) if size else {}
            if not isinstance(body, dict):
                raise Rejected(400, "Expected an object")
            bearer = self.headers.get("Authorization", "")
            token = bearer.removeprefix("Bearer ") if bearer.startswith("Bearer ") else ""
            if not token and url.path != "/v1/register":
                raise Rejected(401, "Sign in to this server")
            result = self.server.service.handle(method, url.path[4:].split("/"), token, body, self.client_address[0])
            status = 200
        except Rejected as exc:
            status, result = exc.code, {"error": str(exc)}
        except (ValueError, TypeError, UnicodeError, RecursionError):
            status, result = 400, {"error": "Invalid JSON request"}
        except sqlite3.Error:
            status, result = 503, {"error": "Server storage is temporarily unavailable"}
        encoded = json.dumps(result, separators=(",", ":"), ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        if status == 429:
            self.send_header("Retry-After", "60")
        self.send_header("Content-Length", str(len(encoded)))
        self.end_headers()
        self.wfile.write(encoded)

    def log_message(self, format, *args):
        # Access tokens and invitation codes are intentionally excluded from logging.
        pass


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--database", required=True)
    args.add_argument("--port", type=int, default=8765)
    options = args.parse_args()
    os.umask(0o077)
    service = Collaboration(options.database)
    with BoundedServer(("127.0.0.1", options.port), Handler) as server:
        server.service = service
        server.serve_forever()
