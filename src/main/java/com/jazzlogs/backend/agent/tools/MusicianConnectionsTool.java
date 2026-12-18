package com.jazzlogs.backend.agent.tools;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import com.jazzlogs.backend.agent.ToolCallRequest;
import com.jazzlogs.backend.agent.ToolExecutionResult;
import com.jazzlogs.backend.artist.ArtistRepository;
import com.jazzlogs.backend.graph.ArtistCollaborator;
import com.jazzlogs.backend.graph.GraphService;

/**
 * Who an artist recorded with, across the catalogued tracks: the one question
 * only the graph can answer. A thin adapter over {@link
 * GraphService#findCollaborators} — it checks the artist exists, so "no such
 * artist" and "no collaborators" read differently to the model.
 */
@Component
public class MusicianConnectionsTool extends JazzTool {

    public static final String NAME = "MUSICIAN_CONNECTIONS";

    /** Enough for a whole band or two; more would be names the model can't weigh. */
    static final int MAX_COLLABORATORS = 15;

    private static final Map<String, Object> SCHEMA = Map.of(
        "type", "object",
        "properties", Map.of("artistId", Map.of(
            "type", "string",
            "description", "The artist, as an entityId from RESOLVE_JAZZLOGS_ENTITY."
        )),
        "required", List.of("artistId")
    );

    private final JsonMapper objectMapper;
    private final GraphService graphService;
    private final ArtistRepository artistRepository;

    public MusicianConnectionsTool(GraphService graphService, ArtistRepository artistRepository, JsonMapper objectMapper) {
        super(
            NAME,
            "Who an artist recorded with on the tracks JazzLogs has logs for. Call it when the user "
                + "asks who someone played with, where else a musician from a track plays, or what "
                + "connects two artists. Returns the artists who share at least one track with them, "
                + "the most tracks together first: for each, the shared tracks (entityId, entityName) "
                + "with that collaborator's role and instruments on each, and otherTracks — how many more "
                + "tracks the collaborator plays on without them. To follow a collaborator to those "
                + "other tracks, call FIND_TRACKS with their artistId; to talk about a track, read it "
                + "with EDITORIAL_CONTENT.",
            "Following the musicians"
        );
        this.graphService = graphService;
        this.artistRepository = artistRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    protected Map<String, Object> schema() {
        return SCHEMA;
    }

    /** Lists the artist's collaborators, most tracks together first. */
    @Override
    public ToolExecutionResult execute(ToolCallRequest call, UUID userId) {
        UUID artistId = requireArtistId(parseArgs(call.argumentsJson()).artistId());
        if (!artistRepository.existsById(artistId)) {
            throw new IllegalArgumentException(
                "artistId " + artistId + " is not an artist in the JazzLogs catalog. Resolve the artist by name with "
                    + ResolveJazzlogsEntityTool.NAME + " and pass the entityId of an ARTIST candidate."
            );
        }

        List<ArtistCollaborator> collaborators = graphService.findCollaborators(artistId, MAX_COLLABORATORS);
        String content = collaborators.isEmpty()
            ? "No one else is credited on this artist's tracks in JazzLogs."
            : "Found " + collaborators.size() + " collaborator(s), most tracks together first.";
        return new ToolExecutionResult(writeJson(new Output(content, new Metadata(collaborators))), true);
    }

    /** Parses the model's raw JSON args, rejecting malformed JSON. */
    private Args parseArgs(String argumentsJson) {
        try {
            return objectMapper.readValue(argumentsJson, Args.class);
        } catch (JacksonException e) {
            throw new IllegalArgumentException(NAME + " arguments were not valid JSON: " + e.getMessage(), e);
        }
    }

    /** Rejects a missing/blank/malformed artistId. */
    private static UUID requireArtistId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("artistId must not be blank");
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("artistId is not a valid id: " + raw);
        }
    }

    /** Serializes the tool's output — a failure here is our bug, not the model's, hence {@link IllegalStateException}. */
    private String writeJson(Output output) {
        try {
            return objectMapper.writeValueAsString(output);
        } catch (JacksonException e) {
            throw new IllegalStateException("Failed to serialize " + NAME + " output", e);
        }
    }

    /** The model's raw tool-call arguments, before validation. */
    private record Args(String artistId) {
    }

    /** The tool's structured payload, alongside the summary line. */
    private record Metadata(List<ArtistCollaborator> collaborators) {
    }

    /** The tool's full JSON result shape — conversational summary plus structured metadata. */
    private record Output(String content, Metadata metadata) {
    }
}
