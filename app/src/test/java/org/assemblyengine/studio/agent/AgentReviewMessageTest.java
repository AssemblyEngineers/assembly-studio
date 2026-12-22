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
    assertEquals(
        """
        Review comments

        plots/east.ae:14 · east_approach · 72, 68, -33
        Meet the deck
        Keep seven cells wide

        Explain the result\
        """,
        AgentReviewMessage.shown(List.of(located, general)));
    assertEquals("Review comment\nExplain the result", AgentReviewMessage.shown(List.of(general)));
  }

  @Test
  void reviewPromptEncodesBoxAnnotationsWhenPresent() {
    var boxNote =
        new Annotation(
            "b1",
            Optional.empty(),
            Optional.of(9L),
            Optional.empty(),
            Optional.of(
                new Annotation.Box(
                    new Annotation.Position(10, 64, -30), new Annotation.Position(20, 70, -20))),
            Optional.empty(),
            Annotation.Status.OPEN,
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            "Keep this yard clear.",
            false);
    assertEquals(
        "Review comments\n{\"checkpoint\":9,\"comments\":["
            + "{\"note\":\"Keep this yard clear.\",\"element\":null,\"file\":null,\"line\":null,"
            + "\"at\":null,\"box\":{\"min\":[10,64,-30],\"max\":[20,70,-20]}}]}",
        AgentReviewMessage.text(9, List.of(boxNote)));
    assertEquals(
        "Review comment on 10 64 -30 to 20 70 -20\nKeep this yard clear.",
        AgentReviewMessage.shown(List.of(boxNote)));
  }
}
