package com.jazzlogs.backend.agent.tools;

import java.util.UUID;

import com.jazzlogs.backend.graph.TasteTargetType;
import com.jazzlogs.backend.vocabulary.ContextVocabulary;
import com.jazzlogs.backend.vocabulary.InstrumentVocabulary;
import com.jazzlogs.backend.vocabulary.MoodVocabulary;
import com.jazzlogs.backend.vocabulary.RhythmVocabulary;
import com.jazzlogs.backend.vocabulary.StyleVocabulary;

/**
 * Checks the shape of a taste target for {@link RecordTasteTool} and {@link
 * ForgetTasteTool}: a catalog type takes a UUID, a tag type a code from its
 * vocabulary. Whether a catalog id actually exists is the caller's concern.
 */
final class TasteTargets {

    private TasteTargets() {
    }

    /** The target in the form the graph stores it, or an error naming what was wrong. */
    static String canonical(TasteTargetType type, String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("target must not be blank");
        }
        return switch (type) {
            case TRACK -> uuid(raw, "track").toString();
            case ARTIST -> uuid(raw, "artist").toString();
            case STYLE -> JazzTool.parseEnumValue(raw, StyleVocabulary.class, "style").name();
            case MOOD -> JazzTool.parseEnumValue(raw, MoodVocabulary.class, "mood").name();
            case CONTEXT -> JazzTool.parseEnumValue(raw, ContextVocabulary.class, "context").name();
            case RHYTHM -> JazzTool.parseEnumValue(raw, RhythmVocabulary.class, "rhythm").name();
            case INSTRUMENT -> JazzTool.parseEnumValue(raw, InstrumentVocabulary.class, "instrument").name();
        };
    }

    private static UUID uuid(String raw, String kind) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("target is not a valid " + kind + " id: " + raw);
        }
    }
}
