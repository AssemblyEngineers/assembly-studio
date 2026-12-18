package org.assemblyengine.studio.workspace.extension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.junit.jupiter.api.Test;

/// The elements that solve the selection are looked up in the background. Only the answer to the
/// latest lookup, for the snapshot still read, reaches the window, and none after it closes.
class SolveOwnerLookupTest {
  private static final Element DECK = new Element("deck", "cells", "kernel", "deck.ae", 0, 3, null);
  private static final SolveOwnerLookup.Lookup FIRST =
      new SolveOwnerLookup.Lookup("pier", Path.of("pier.ae"), "s1");
  private static final SolveOwnerLookup.Lookup SECOND =
      new SolveOwnerLookup.Lookup("span", Path.of("span.ae"), "s1");

  private final List<CompletableFuture<List<Element>>> asked = new ArrayList<>();
  private final List<String> said = new ArrayList<>();
  private String snapshot = "s1";
  private final SolveOwnerLookup lookup =
      new SolveOwnerLookup(
          request -> {
            var answer = new CompletableFuture<List<Element>>();
            asked.add(answer);
            return answer;
          },
          read -> read.equals(snapshot),
          (withoutOwnSolve, names) -> said.add("marks " + withoutOwnSolve + " " + names),
          () -> said.add("changed"),
          () -> said.add("found"));

  @Test
  void anAnswerForTheLatestSelectionIsKept() throws Exception {
    edt(() -> lookup.follow(FIRST));
    asked.getFirst().complete(List.of(DECK));
    edt(() -> {});
    edt(() -> assertEquals(List.of(DECK), lookup.owners()));
    assertEquals(
        List.of(
            "marks false []", "marks true []", "changed", "marks true [deck]", "changed", "found"),
        said);
  }

  @Test
  void aLateAnswerForAnEarlierSelectionIsDropped() throws Exception {
    edt(() -> {
      lookup.follow(FIRST);
      lookup.follow(SECOND);
    });
    asked.getFirst().complete(List.of(DECK));
    edt(() -> {});
    edt(() -> assertEquals(List.of(), lookup.owners()));
  }

  @Test
  void anAnswerForAnotherSnapshotOrAfterCloseIsDropped() throws Exception {
    edt(() -> lookup.follow(FIRST));
    snapshot = "s2";
    asked.getFirst().complete(List.of(DECK));
    edt(() -> {});
    edt(() -> {
      assertEquals(List.of(), lookup.owners());
      snapshot = "s1";
      lookup.follow(FIRST);
      lookup.close();
    });
    asked.getLast().complete(List.of(DECK));
    edt(() -> {});
    edt(() -> assertEquals(List.of(), lookup.owners()));
  }

  @Test
  void aSelectionThatNeedsNoSolverClearsAndSaysSo() throws Exception {
    edt(() -> lookup.follow(null));
    assertEquals(List.of("marks false []", "changed"), said);
    assertEquals(List.of(), asked);
  }

  /// A failed lookup leaves the selection without solvers, as before, and is recorded without the
  /// element's name or the failure's words, which can be design text.
  @Test
  void aFailedLookupIsLoggedWithoutDesignText() throws Exception {
    var logged = new ArrayList<String>();
    var handler =
        new Handler() {
          @Override
          public void publish(LogRecord record) {
            logged.add(
                record.getLevel()
                    + " "
                    + record.getMessage()
                    + " "
                    + Arrays.toString(record.getParameters())
                    + " "
                    + record.getThrown());
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    var logger = Logger.getLogger(SolveOwnerLookup.class.getName());
    logger.addHandler(handler);
    try {
      edt(() -> lookup.follow(FIRST));
      asked.getFirst().completeExceptionally(new IllegalStateException("pier = {"));
      edt(() -> {});
      edt(() -> assertEquals(List.of(), lookup.owners()));
      assertEquals(1, logged.size(), logged.toString());
      assertTrue(logged.getFirst().startsWith("WARNING"), logged.getFirst());
      assertTrue(logged.getFirst().contains("IllegalStateException"), logged.getFirst());
      assertFalse(logged.getFirst().contains("pier"), logged.getFirst());
    } finally {
      logger.removeHandler(handler);
    }
  }

  private static void edt(Runnable step) throws Exception {
    SwingUtilities.invokeAndWait(step);
  }
}
