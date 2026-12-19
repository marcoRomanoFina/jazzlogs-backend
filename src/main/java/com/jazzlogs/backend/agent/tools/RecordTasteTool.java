package com.jazzlogs.backend.agent.tools;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import com.jazzlogs.backend.agent.ToolCallRequest;
import com.jazzlogs.backend.agent.ToolExecutionResult;
import com.jazzlogs.backend.artist.ArtistRepository;
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.graph.TastePolarity;
import com.jazzlogs.backend.graph.TasteTargetType;
import com.jazzlogs.backend.track.TrackRepository;
import com.jazzlogs.backend.vocabulary.ContextVocabulary;
import com.jazzlogs.backend.vocabulary.InstrumentVocabulary;
import com.jazzlogs.backend.vocabulary.MoodVocabulary;
import com.jazzlogs.backend.vocabulary.RhythmVocabulary;
import com.jazzlogs.backend.vocabulary.StyleVocabulary;

/**
 * The agent's one way of learning about the user: it records something they
 * said they like or dislike as an edge in the graph (see {@link
 * GraphService#recordTaste}). Only exact things — a catalog track or artist
 * by id, or a vocabulary tag by code — never free text, so what is learned
 * stays queryable and says nothing about the user beyond their taste in music.
 * Always about the user driving the chat: the model passes no user id.
 */
@Component
public class RecordTasteTool extends JazzTool {

    public static final String NAME = "RECORD_TASTE";

    private static final Map<String, Object> SCHEMA = Map.of(
        "type", "object",
        "properties", Map.of(
            "polarity", Map.of(
                "type", "string",
                "enum", namesOf(TastePolarity.values())
            ),
            "targetType", Map.of(
                "type", "string",
                "enum", namesOf(TasteTargetType.values())
            ),
            "target", Map.of(
                "type", "string",
                "description", "For TRACK or ARTIST, its entityId from RESOLVE_JAZZLOGS_ENTITY or another tool; "
                    + "for any other type, its code from CANONICAL FILTER VOCABULARY."
            )
        ),
        "required", List.of("polarity", "targetType", "target")
    );

    private final JsonMapper objectMapper;
    private final GraphService graphService;
    private final TrackRepository trackRepository;
    private final ArtistRepository artistRepository;

    public RecordTasteTool(
        GraphService graphService, TrackRepository trackRepository, ArtistRepository artistRepository, JsonMapper objectMapper
    ) {
        super(
            NAME,
            "Remember something the user just told you they like or dislike, so you know it in every "
                + "chat from now on. Only for what they say outright about music (\"I loved it!\", "
                + "\"I can't stand free jazz\", \"I adore the double bass\") — never something you "
                + "inferred, and never anything about their life. The target is exact: a track or "
                + "artist by its entityId, or a style, mood, context, rhythm or instrument by its "
                + "vocabulary code; if nothing exact fits what they said, don't record it. Recording "
                + "the opposite of something already known replaces it.",
            "Noting what you like"
        );
        this.graphService = graphService;
        this.trackRepository = trackRepository;
        this.artistRepository = artistRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    protected Map<String, Object> schema() {
        return SCHEMA;
    }

    /** Validates the target exactly, then records it for the user driving the chat. */
    @Override
    public ToolExecutionResult execute(ToolCallRequest call, UUID userId) {
        Args args = parseArgs(call.argumentsJson());
        TastePolarity polarity = parseRequiredEnum(args.polarity(), TastePolarity.class, "polarity");
        TasteTargetType type = parseRequiredEnum(args.targetType(), TasteTargetType.class, "targetType");
        String target = requireTarget(type, args.target());

        if (!graphService.recordTaste(userId, polarity, type, target)) {
            throw new IllegalArgumentException(type + " " + target + " is not in the JazzLogs graph; nothing was recorded.");
        }
        String content = "Recorded: the user " + polarity.name().toLowerCase() + " " + type + " " + target + ".";
        return new ToolExecutionResult(writeJson(new Output(content)), true);
    }

    /**
     * A catalog id must be a real track or artist; a code must be in its
     * vocabulary. Checked here, before the graph, so the model is told exactly
     * what was wrong.
     */
    private String requireTarget(TasteTargetType type, String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("target must not be blank");
        }
        return switch (type) {
            case TRACK -> requireExisting(raw, trackRepository::existsById, "track");
            case ARTIST -> requireExisting(raw, artistRepository::existsById, "artist");
            case STYLE -> parseEnumValue(raw, StyleVocabulary.class, "style").name();
            case MOOD -> parseEnumValue(raw, MoodVocabulary.class, "mood").name();
            case CONTEXT -> parseEnumValue(raw, ContextVocabulary.class, "context").name();
            case RHYTHM -> parseEnumValue(raw, RhythmVocabulary.class, "rhythm").name();
            case INSTRUMENT -> parseEnumValue(raw, InstrumentVocabulary.class, "instrument").name();
        };
    }

    private static String requireExisting(String raw, Predicate<UUID> exists, String kind) {
        UUID id;
        try {
            id = UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("target is not a valid " + kind + " id: " + raw);
        }
        if (!exists.test(id)) {
            throw new IllegalArgumentException(
                "target " + raw + " is not a " + kind + " in the JazzLogs catalog. Resolve it by name with "
                    + ResolveJazzlogsEntityTool.NAME + " first."
            );
        }
        return id.toString();
    }

    /** Parses the model's raw JSON args, rejecting malformed JSON. */
    private Args parseArgs(String argumentsJson) {
        try {
            return objectMapper.readValue(argumentsJson, Args.class);
        } catch (JacksonException e) {
            throw new IllegalArgumentException(NAME + " arguments were not valid JSON: " + e.getMessage(), e);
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

    private static List<String> namesOf(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).toList();
    }

    /** The model's raw tool-call arguments, before validation. */
    private record Args(String polarity, String targetType, String target) {
    }

    /** The tool's JSON result: a confirmation the model can read. */
    private record Output(String content) {
    }
}
