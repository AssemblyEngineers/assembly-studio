package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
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
          (looking, names) -> said.add("marks " + looking + " " + names),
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

  private static void edt(Runnable step) throws Exception {
    SwingUtilities.invokeAndWait(step);
  }
}
