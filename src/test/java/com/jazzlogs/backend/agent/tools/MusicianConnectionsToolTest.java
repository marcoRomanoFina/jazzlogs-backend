package com.jazzlogs.backend.agent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import tools.jackson.databind.json.JsonMapper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.jazzlogs.backend.agent.ToolCallRequest;
import com.jazzlogs.backend.agent.ToolExecutionResult;
import com.jazzlogs.backend.artist.ArtistRepository;
import com.jazzlogs.backend.graph.ArtistCollaborator;
import com.jazzlogs.backend.graph.ArtistCollaborator.SharedTrack;
import com.jazzlogs.backend.graph.GraphService;

// The Cypher query itself is GraphService's; here it is a mock, and these
// cover the tool's own part: validating the id, telling "no such artist" from
// "no collaborators", and the shape of what it hands back.
@ExtendWith(MockitoExtension.class)
class MusicianConnectionsToolTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    // MusicianConnectionsTool never reads userId — any fixed value works here.
    private static final UUID USER_ID = UUID.randomUUID();

    @Mock
    private GraphService graphService;

    @Mock
    private ArtistRepository artistRepository;

    private MusicianConnectionsTool tool;

    @BeforeEach
    void setUp() {
        tool = new MusicianConnectionsTool(graphService, artistRepository, new JsonMapper());
    }

    @Test
    void returnsEachCollaboratorWithTheTracksTheyShare() throws Exception {
        UUID artistId = UUID.randomUUID();
        UUID trackId = UUID.randomUUID();
        when(artistRepository.existsById(artistId)).thenReturn(true);
        when(graphService.findCollaborators(artistId, MusicianConnectionsTool.MAX_COLLABORATORS)).thenReturn(List.of(
            new ArtistCollaborator(UUID.randomUUID(), "Billy Higgins",
                List.of(new SharedTrack(trackId, "Ceora", "SIDEMAN", List.of("DRUMS"))), 1)
        ));

        ToolExecutionResult result = tool.execute(callWith("{\"artistId\":\"" + artistId + "\"}"), USER_ID);

        assertThat(result.success()).isTrue();
        JsonNode json = JSON.readTree(result.payload());
        assertThat(json.get("content").asText()).contains("1 collaborator(s)");
        JsonNode collaborator = json.get("metadata").get("collaborators").get(0);
        assertThat(collaborator.get("artistName").asText()).isEqualTo("Billy Higgins");
        assertThat(collaborator.get("otherTracks").asInt()).isEqualTo(1);
        JsonNode shared = collaborator.get("sharedTracks").get(0);
        assertThat(shared.get("trackId").asText()).isEqualTo(trackId.toString());
        assertThat(shared.get("role").asText()).isEqualTo("SIDEMAN");
        assertThat(shared.get("instruments").get(0).asText()).isEqualTo("DRUMS");
    }

    @Test
    void artistWithNoCollaborators_saysSoInsteadOfFailing() throws Exception {
        UUID artistId = UUID.randomUUID();
        when(artistRepository.existsById(artistId)).thenReturn(true);
        when(graphService.findCollaborators(artistId, MusicianConnectionsTool.MAX_COLLABORATORS)).thenReturn(List.of());

        ToolExecutionResult result = tool.execute(callWith("{\"artistId\":\"" + artistId + "\"}"), USER_ID);

        JsonNode json = JSON.readTree(result.payload());
        assertThat(json.get("content").asText()).contains("No one else");
        assertThat(json.get("metadata").get("collaborators")).isEmpty();
    }

    @Test
    void idThatIsNotAnArtist_tellsTheModelToResolveIt() {
        UUID trackId = UUID.randomUUID();
        when(artistRepository.existsById(trackId)).thenReturn(false);

        assertThatThrownBy(() -> tool.execute(callWith("{\"artistId\":\"" + trackId + "\"}"), USER_ID))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("is not an artist");
        verifyNoInteractions(graphService);
    }

    @Test
    void malformedArtistId_throws() {
        assertThatThrownBy(() -> tool.execute(callWith("{\"artistId\":\"not-a-uuid\"}"), USER_ID))
            .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(artistRepository, graphService);
    }

    private static ToolCallRequest callWith(String argumentsJson) {
        return new ToolCallRequest("call_1", MusicianConnectionsTool.NAME, argumentsJson);
    }
}
