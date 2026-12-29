package com.jazzlogs.backend.agent.tools;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import com.jazzlogs.backend.agent.ToolCallRequest;
import com.jazzlogs.backend.agent.ToolExecutionResult;
import com.jazzlogs.backend.graph.GraphService;
import com.jazzlogs.backend.graph.TasteTargetType;

/**
 * Undoes {@link RecordTasteTool}: forgets what the user told the agent about
 * one target, liked or disliked (see {@link GraphService#forgetTaste}).
 * Always the user driving the chat: the model passes no user id.
 */
@Component
public class ForgetTasteTool extends JazzTool {

    public static final String NAME = "FORGET_TASTE";

    private static final Map<String, Object> SCHEMA = Map.of(
        "type", "object",
        "properties", Map.of(
            "targetType", Map.of(
                "type", "string",
                "enum", Arrays.stream(TasteTargetType.values()).map(Enum::name).toList()
            ),
            "target", Map.of(
                "type", "string",
                "description", "The target exactly as USER_TASTE lists it under learned."
            )
        ),
        "required", List.of("targetType", "target")
    );

    private final JsonMapper objectMapper;
    private final GraphService graphService;

    public ForgetTasteTool(GraphService graphService, JsonMapper objectMapper) {
        super(
            NAME,
            "Forget something the user told you they like or dislike, when they ask you to (\"forget "
                + "that I don't like free jazz\", \"that's not true anymore\"). The target must be one "
                + "USER_TASTE lists under learned; call it first if you don't have it. Not for a change "
                + "of mind: if they now like what they disliked, record that with RECORD_TASTE, which "
                + "replaces it.",
            "Forgetting that"
        );
        this.graphService = graphService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected Map<String, Object> schema() {
        return SCHEMA;
    }

    /** Forgets the target for the user driving the chat; nothing known about it is not an error. */
    @Override
    public ToolExecutionResult execute(ToolCallRequest call, UUID userId) {
        Args args = parseArgs(call.argumentsJson());
        TasteTargetType type = parseRequiredEnum(args.targetType(), TasteTargetType.class, "targetType");
        String target = TasteTargets.canonical(type, args.target());

        String content = graphService.forgetTaste(userId, type, target)
            ? "Forgotten: whatever the user said about " + type + " " + target + "."
            : "Nothing was known about " + type + " " + target + ", so there was nothing to forget.";
        return new ToolExecutionResult(writeJson(new Output(content)), true);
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
    private record Args(String targetType, String target) {
    }

    /** The tool's JSON result: a confirmation the model can read. */
    private record Output(String content) {
    }
}
