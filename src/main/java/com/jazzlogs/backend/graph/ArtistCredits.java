package com.jazzlogs.backend.graph;

import java.util.UUID;

/**
 * How often an artist is credited across a set of tracks — see {@link GraphService#countArtistCreditsAmong}.
 *
 * @param artistId   the artist's catalog id
 * @param artistName the artist's name
 * @param asLeader   tracks they lead
 * @param asSideman  tracks they play on in someone else's band
 */
public record ArtistCredits(UUID artistId, String artistName, int asLeader, int asSideman) {
}
