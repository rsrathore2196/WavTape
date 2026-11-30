# MusicDatabase schemas

`xtreme_music_db` is at schema version 16. Room applies the migrations declared in [MusicDatabase.kt](../src/main/java/com/example/data/local/MusicDatabase.kt). The only declared downgrade is 8 → 7, whose entity schemas are identical.

Versions 1–7 are reconstructed fixtures because those releases did not export schemas. Versions 8–16 are Room exports. The schema JSON files are used by migration tests and must be retained alongside their corresponding migrations.
