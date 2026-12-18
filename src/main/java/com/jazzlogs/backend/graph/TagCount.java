package com.jazzlogs.backend.graph;

/**
 * How many of a set of tracks carry one vocabulary tag — see {@link GraphService#countTagsAmong}.
 *
 * @param code   the tag's vocabulary code
 * @param tracks how many of the tracks carry it
 */
public record TagCount(String code, int tracks) {
}
