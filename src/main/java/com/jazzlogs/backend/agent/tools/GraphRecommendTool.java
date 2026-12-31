package com.jazzlogs.backend.agent.tools;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import com.jazzlogs.backend.agent.ToolCallRequest;
import com.jazzlogs.backend.agent.ToolExecutionResult;
import com.jazzlogs.backend.agent.tools.TasteRecommender.Recommendations;
import com.jazzlogs.backend.graph.VocabularyDimension;
import com.jazzlogs.backend.vocabulary.ContextVocabulary;
import com.jazzlogs.backend.vocabulary.InstrumentVocabulary;
import com.jazzlogs.backend.vocabulary.MoodVocabulary;
import com.jazzlogs.backend.vocabulary.RhythmVocabulary;
import com.jazzlogs.backend.vocabulary.StyleVocabulary;

/**
 * Picks for the user from their own taste, through the graph — see {@link
 * TasteRecommender}. Always the user driving the chat: the model passes only
 * what the request narrows to, never whose taste.
 */
@Component
public class GraphRecommendTool extends JazzTool {

    public static final String NAME = "GRAPH_RECOMMEND";

    private static final Map<String, Object> SCHEMA = Map.of(
        "type", "object",
        "properties", Map.of(
            "styles", codesOf(StyleVocabulary.class),
            "moods", codesOf(MoodVocabulary.class),
            "contexts", codesOf(ContextVocabulary.class),
            "rhythms", codesOf(RhythmVocabulary.class),
            "instruments", codesOf(InstrumentVocabulary.class)
        ),
        "required", List.of()
    );

    private final JsonMapper objectMapper;
    private final TasteRecommender tasteRecommender;

    public GraphRecommendTool(TasteRecommender tasteRecommender, JsonMapper objectMapper) {
        super(
            NAME,
            "Tracks this user hasn't heard yet that are closest to their own taste, found by following "
                + "the JazzLogs graph from what they love: favourites, tracks, artists and tags they told "
                + "you they like. Call it when they want something picked for them (\"something I'd love\", "
                + "\"surprise me\", \"something for me for cooking\"). The tags are optional and narrow the "
                + "picks to what the request asks for — only tracks carrying at least one of the codes in "
                + "each dimension you set; leave them out when they just want something for them. It "
                + "already reads their taste, so never call USER_TASTE first. Returns up to 3 picks, best "
                + "first, each with a score and its strongest reasons: musicians and tags it shares with a "
                + "track they love (via names that track; seeds says why it is theirs), things they told you "
                + "they like, and anything on it they dislike. A score of 0 means no connection to their "
                + "taste. hasTaste is false when there is nothing of theirs to start from.",
            "Finding what you'll love"
        );
        this.tasteRecommender = tasteRecommender;
        this.objectMapper = objectMapper;
    }

    @Override
    protected Map<String, Object> schema() {
        return SCHEMA;
    }

    /** Ranks for the user driving the chat, inside whatever the request narrowed to. */
    @Override
    public ToolExecutionResult execute(ToolCallRequest call, UUID userId) {
        Args args = parseArgs(call.argumentsJson());
        Map<VocabularyDimension, List<String>> required = new EnumMap<>(VocabularyDimension.class);
        required.put(VocabularyDimension.STYLE, names(parseEnumList(args.styles(), StyleVocabulary.class, "styles")));
        required.put(VocabularyDimension.MOOD, names(parseEnumList(args.moods(), MoodVocabulary.class, "moods")));
        required.put(VocabularyDimension.CONTEXT, names(parseEnumList(args.contexts(), ContextVocabulary.class, "contexts")));
        required.put(VocabularyDimension.RHYTHM, names(parseEnumList(args.rhythms(), RhythmVocabulary.class, "rhythms")));
        required.put(VocabularyDimension.INSTRUMENT, names(parseEnumList(args.instruments(), InstrumentVocabulary.class, "instruments")));

        Recommendations recommendations = tasteRecommender.recommend(userId, required);
        String content;
        if (!recommendations.hasTaste()) {
            content = "Nothing of theirs to start from yet: no favourites, nothing listened to, nothing they told you "
                + "they like. Search with " + FindTracksTool.NAME + " instead.";
        } else if (recommendations.picks().isEmpty()) {
            content = "Nothing they haven't heard fits this. Search with " + FindTracksTool.NAME + " instead.";
        } else {
            content = recommendations.picks().size() + " pick(s), best first. Read the one you choose with "
                + EditorialContentTool.NAME + " before recommending it.";
        }
        return new ToolExecutionResult(writeJson(new Output(content, recommendations)), true);
    }

    private static List<String> names(List<? extends Enum<?>> values) {
        return values.stream().map(Enum::name).toList();
    }

    private static <E extends Enum<E>> Map<String, Object> codesOf(Class<E> vocabulary) {
        List<String> codes = Arrays.stream(vocabulary.getEnumConstants()).map(Enum::name).toList();
        return Map.of("type", "array", "items", Map.of("type", "string", "enum", codes));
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

    /** The model's raw tool-call arguments, before validation. */
    private record Args(List<String> styles, List<String> moods, List<String> contexts, List<String> rhythms, List<String> instruments) {
    }

    /** The tool's full JSON result shape — conversational summary plus the picks. */
    private record Output(String content, Recommendations metadata) {
    }
}
