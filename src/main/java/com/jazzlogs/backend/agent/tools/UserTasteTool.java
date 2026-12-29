package com.jazzlogs.backend.agent.tools;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import com.jazzlogs.backend.agent.ToolCallRequest;
import com.jazzlogs.backend.agent.ToolExecutionResult;
import com.jazzlogs.backend.agent.tools.UserTasteReader.UserTaste;

/**
 * What the agent knows about the user: what they told it and what they did
 * in JazzLogs — see {@link UserTasteReader}. Always
 * the user driving the chat: the model passes nothing, so it can never ask
 * about anyone else.
 */
@Component
public class UserTasteTool extends JazzTool {

    public static final String NAME = "USER_TASTE";

    private static final Map<String, Object> SCHEMA = Map.of(
        "type", "object",
        "properties", Map.of(),
        "required", List.of()
    );

    private final JsonMapper objectMapper;
    private final UserTasteReader userTasteReader;

    public UserTasteTool(UserTasteReader userTasteReader, JsonMapper objectMapper) {
        super(
            NAME,
            "What you know about this user. Call it when they ask for something based on their "
                + "taste (\"something I'd like\", \"based on what I liked\", \"what haven't I heard\"), "
                + "ask about their own history or what you know about them, or give you nothing to go "
                + "on. Takes no arguments. Returns what they told you they like or dislike in earlier "
                + "chats (learned, most recent first, with the day they said it: trust it over "
                + "anything inferred, and avoid what they dislike when something else fits); their most recent "
                + "tracks, each with whether they listened to it, liked its log, their rating out of "
                + "5 and whether they saved it for later; the most common tags and the artists "
                + "credited most among their favourites (tasteBasedOn says whether those come from "
                + "favourites, from what they listened to, or from any activity); and how many "
                + "tracks they have activity on in total. Use the tags and the artists to search "
                + "with FIND_TRACKS.",
            "Looking at what you like"
        );
        this.userTasteReader = userTasteReader;
        this.objectMapper = objectMapper;
    }

    @Override
    protected Map<String, Object> schema() {
        return SCHEMA;
    }

    /** Reads the history of the user driving the chat. */
    @Override
    public ToolExecutionResult execute(ToolCallRequest call, UUID userId) {
        UserTaste taste = userTasteReader.read(userId);
        String learned = taste.learned().isEmpty()
            ? "They haven't told you anything they like or dislike yet. "
            : "They told you " + taste.learned().size() + " thing(s) they like or dislike. ";
        String activity = taste.totalTracks() == 0
            ? "No activity in JazzLogs yet: nothing listened to, liked, rated or saved."
            : "Activity on " + taste.totalTracks() + " track(s); the " + taste.tracks().size()
                + " most recent are listed, and their taste is read from " + taste.tasteBasedOn() + ".";
        String content = learned + activity;
        return new ToolExecutionResult(writeJson(new Output(content, taste)), true);
    }

    /** Serializes the tool's output — a failure here is our bug, not the model's, hence {@link IllegalStateException}. */
    private String writeJson(Output output) {
        try {
            return objectMapper.writeValueAsString(output);
        } catch (JacksonException e) {
            throw new IllegalStateException("Failed to serialize " + NAME + " output", e);
        }
    }

    /** The tool's full JSON result shape — conversational summary plus the user's taste. */
    private record Output(String content, UserTaste metadata) {
    }
}
