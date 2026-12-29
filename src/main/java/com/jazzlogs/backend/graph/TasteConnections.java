package com.jazzlogs.backend.graph;

import java.util.List;
import java.util.UUID;

/**
 * One candidate track and how it connects in the graph to what a user loves
 * — see {@link GraphService#findTasteConnections}. Raw paths only; weighing
 * them is the caller's job.
 *
 * @param trackId         the candidate's catalog id
 * @param trackName       the candidate's name
 * @param sharedMusicians musicians who play on both the candidate and a seed track
 * @param sharedTags      tags the candidate shares with a seed track
 * @param artists         everyone credited on the candidate
 * @param tags            every vocabulary tag on the candidate
 */
public record TasteConnections(
    UUID trackId,
    String trackName,
    List<SharedMusician> sharedMusicians,
    List<SharedTag> sharedTags,
    List<Artist> artists,
    List<Tag> tags
) {

    /** A musician on both the candidate and the seed track {@code viaTrackId}. */
    public record SharedMusician(UUID artistId, String artistName, UUID viaTrackId, String viaTrackName) {
    }

    /** A tag on both the candidate and the seed track {@code viaTrackId}. */
    public record SharedTag(TasteTargetType type, String code, String name, UUID viaTrackId, String viaTrackName) {
    }

    /** An artist credited on the candidate. */
    public record Artist(UUID id, String name) {
    }

    /** A vocabulary tag on the candidate; {@code type} is never TRACK or ARTIST. */
    public record Tag(TasteTargetType type, String code, String name) {
    }
}
