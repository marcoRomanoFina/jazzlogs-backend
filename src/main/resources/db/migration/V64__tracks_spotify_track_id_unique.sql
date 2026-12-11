-- A track's Spotify id is its identity in the catalog: TrackService upserts on
-- it, but only in code, so two concurrent creates of the same track could both
-- insert. Checked that no existing value repeats before writing this.
ALTER TABLE tracks
    ADD CONSTRAINT uk_tracks_spotify_track_id UNIQUE (spotify_track_id);
