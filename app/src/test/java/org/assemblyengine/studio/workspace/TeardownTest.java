package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TeardownTest {
  @Test
  void stagesRunOnceInTheOrderGivenAndAFailureStopsNothingAfterIt() {
    var closed = new ArrayList<String>();
    var teardown =
        new Teardown()
            .then("stop work", () -> closed.add("work"))
            .then(
                "close panes",
                () -> {
                  throw new IllegalStateException("broken pane");
                },
                () -> closed.add("pane"))
            .then("close session", () -> closed.add("session"));
    assertEquals(List.of("stop work", "close panes", "close session"), teardown.order());

    var failure = assertThrows(IllegalStateException.class, teardown::run);
    assertEquals("Closing failed: close panes", failure.getMessage());
    assertEquals("broken pane", failure.getCause().getMessage());
    assertEquals(List.of("work", "pane", "session"), closed);

    teardown.run();
    assertEquals(List.of("work", "pane", "session"), closed, "a second run does nothing");
  }
}
