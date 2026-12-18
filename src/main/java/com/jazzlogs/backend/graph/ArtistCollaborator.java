package com.jazzlogs.backend.graph;

import java.util.List;
import java.util.UUID;

/**
 * An artist who recorded with another one on at least one catalogued track —
 * see {@link GraphService#findCollaborators}.
 *
 * @param artistId     the collaborator's catalog id
 * @param artistName   the collaborator's name
 * @param sharedTracks the tracks they both play on, with the collaborator's own credit on each
 * @param otherTracks  how many more catalogued tracks the collaborator plays on, without the other artist
 */
public record ArtistCollaborator(UUID artistId, String artistName, List<SharedTrack> sharedTracks, int otherTracks) {

    /**
     * One track both artists play on.
     *
     * @param trackId     the track's catalog id
     * @param trackName   the track's name
     * @param role        the collaborator's role on it (LEADER, SIDEMAN)
     * @param instruments what the collaborator plays on it; empty if not recorded
     */
    public record SharedTrack(UUID trackId, String trackName, String role, List<String> instruments) {
    }
}
