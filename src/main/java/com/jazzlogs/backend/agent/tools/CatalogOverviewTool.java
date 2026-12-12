package com.jazzlogs.backend.agent.tools;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import com.jazzlogs.backend.agent.ToolCallRequest;
import com.jazzlogs.backend.agent.ToolExecutionResult;
import com.jazzlogs.backend.editorial.EditorialTrackSummaryRow;
import com.jazzlogs.backend.editorial.TrackEditorialRepository;
import com.jazzlogs.backend.graph.ArtistCredits;
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.graph.TagCount;
import com.jazzlogs.backend.graph.VocabularyDimension;

/**
 * What JazzLogs covers, as a whole: how many logs, how many of them carry each
 * style, mood, context, rhythm and instrument, and which artists appear. Counts
 * only tracks that have a log — the catalog the agent can actually recommend
 * from, not every track node in the graph.
 */
@Component
public class CatalogOverviewTool extends JazzTool {

    public static final String NAME = "CATALOG_OVERVIEW";

    /** The artists credited most often; past this, the rest are only counted. */
    static final int MAX_ARTISTS = 25;

    private static final Map<String, Object> SCHEMA = Map.of(
        "type", "object",
        "properties", Map.of(),
        "required", List.of()
    );

    private final JsonMapper objectMapper;
    private final TrackEditorialRepository trackEditorialRepository;
    private final GraphService graphService;

    public CatalogOverviewTool(TrackEditorialRepository trackEditorialRepository, GraphService graphService, JsonMapper objectMapper) {
        super(
            NAME,
            "An overview of everything JazzLogs covers. Call it when the user asks what you have, "
                + "what styles or moods you cover, how many logs there are (in total or of a style, a "
                + "mood, an instrument), or which artists appear — or when they don't know what to ask "
                + "for and want to see what is there. Takes no arguments. Returns the number of logs "
                + "and the latest log number; for each of styles, moods, contexts, rhythms and "
                + "instruments, how many logs carry each tag, most common first (tags no log carries "
                + "are left out); and the artists credited most often, each with how many logs they "
                + "lead and how many they play on as a sideman. To find the tracks themselves, use "
                + "FIND_TRACKS.",
            "Looking over the catalog"
        );
        this.trackEditorialRepository = trackEditorialRepository;
        this.graphService = graphService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected Map<String, Object> schema() {
        return SCHEMA;
    }

    /** Counts the logged catalog: logs, tags per dimension, and artists. */
    @Override
    public ToolExecutionResult execute(ToolCallRequest call, UUID userId) {
        List<UUID> trackIds = trackEditorialRepository.findAllTrackIds();
        if (trackIds.isEmpty()) {
            return result(new Output("JazzLogs has no logs yet.", new Metadata(0, null, Map.of(), List.of(), 0)));
        }

        Integer latestLogNumber = trackEditorialRepository.findHighestLogNumbers(PageRequest.of(0, 1)).stream()
            .findFirst()
            .map(EditorialTrackSummaryRow::logNumber)
            .orElse(null);
        Map<VocabularyDimension, List<TagCount>> tags = graphService.countTagsAmong(trackIds);
        List<ArtistCredits> artists = graphService.countArtistCreditsAmong(trackIds);

        String content = "JazzLogs has " + trackIds.size() + " log(s), the latest is #" + latestLogNumber
            + ", with " + artists.size() + " artist(s) credited.";
        return result(new Output(content, new Metadata(
            trackIds.size(), latestLogNumber, tags, artists.stream().limit(MAX_ARTISTS).toList(), artists.size()
        )));
    }

    private ToolExecutionResult result(Output output) {
        return new ToolExecutionResult(writeJson(output), true);
    }

    /** Serializes the tool's output — a failure here is our bug, not the model's, hence {@link IllegalStateException}. */
    private String writeJson(Output output) {
        try {
            return objectMapper.writeValueAsString(output);
        } catch (JacksonException e) {
            throw new IllegalStateException("Failed to serialize " + NAME + " output", e);
        }
    }

    /**
     * @param artists      the {@link #MAX_ARTISTS} credited most often, most-led first
     * @param totalArtists every artist credited, including those past the cut
     */
    private record Metadata(
        int totalLogs,
        Integer latestLogNumber,
        Map<VocabularyDimension, List<TagCount>> tags,
        List<ArtistCredits> artists,
        int totalArtists
    ) {
    }

    /** The tool's full JSON result shape — conversational summary plus structured metadata. */
    private record Output(String content, Metadata metadata) {
    }
}
