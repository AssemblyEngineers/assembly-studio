package org.assemblyengine.studio.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.proposal.Annotation;
import org.junit.jupiter.api.Test;

class AgentReviewMessageTest {
  @Test
  void reviewPromptPreservesNotesSourcePlacesAndCoordinatesInOrder() {
    var located =
        new Annotation(
            "a1",
            Optional.empty(),
            Optional.of(7L),
            Optional.of(new Annotation.Position(72, 68, -33)),
            Optional.empty(),
            Annotation.Status.OPEN,
            Optional.of("east_approach"),
            Optional.of("plots/east.ae"),
            Optional.of(14),
            Optional.empty(),
            "Meet the deck\nKeep seven cells wide");
    var general =
        new Annotation(
            "a2",
            Optional.empty(),
            Optional.of(7L),
            Optional.empty(),
            Optional.empty(),
            Annotation.Status.OPEN,
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            "Explain the result");
    assertEquals(
        "Review comments\n{\"checkpoint\":7,\"comments\":["
            + "{\"note\":\"Meet the deck\\nKeep seven cells wide\",\"element\":\"east_approach\","
            + "\"file\":\"plots/east.ae\",\"line\":14,\"at\":[72,68,-33]},"
            + "{\"note\":\"Explain the result\",\"element\":null,\"file\":null,\"line\":null,\"at\":null}]}",
        AgentReviewMessage.text(7, List.of(located, general)));
  }
}
