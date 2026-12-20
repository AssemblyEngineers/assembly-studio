package org.assemblyengine.studio.workspace.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer.BoundElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.lsp.LanguageServer.Taken;
import org.junit.jupiter.api.Test;

class TakenCellsTest {
  private static Element loser(String name) {
    return new Element(
        name, "cells", "kernel", "site.ae", 0, 1, null, 0, 1, List.of(new Taken("gate", 1)));
  }

  private static Run lost(int x) {
    return new Run(0, 0, x, 1, "write", "minecraft:stone", "gate");
  }

  private static Run kept(int x) {
    return new Run(0, 0, x, 1, "write", "minecraft:stone");
  }

  /// A site whose reads the test completes by hand.
  private static final class Site implements BoundElementCells {
    final List<Element> elements;
    final Map<String, CompletableFuture<Optional<ElementCells>>> reads = new HashMap<>();
    boolean current = true;

    Site(Element... elements) {
      this.elements = List.of(elements);
    }

    @Override
    public List<Element> elements() {
      return elements;
    }

    @Override
    public boolean current() {
      return current;
    }

    @Override
    public CompletableFuture<Optional<ElementCells>> read(String element) {
      return reads.computeIfAbsent(element, name -> new CompletableFuture<>());
    }

    void reply(String element, Run... runs) {
      reads.get(element).complete(Optional.of(new ElementCells(element, Map.of(), List.of(runs))));
    }
  }

  private static void drain() throws Exception {
    // Replies hop to the event thread twice: once to start, once to arrive.
    for (int i = 0; i < 3; i++) SwingUtilities.invokeAndWait(() -> {});
  }

  private static TakenCells.Reading[] listen(TakenCells cells) {
    var seen = new TakenCells.Reading[1];
    cells.onChange(reading -> seen[0] = reading);
    return seen;
  }

  @Test
  void readsOnlyTheTakenRunsOfElementsThatLostCells() throws Exception {
    var site =
        new Site(loser("floor"), new Element("gate", "cells", "kernel", "site.ae", 2, 3, null));
    var cells = new TakenCells();
    var seen = listen(cells);
    SwingUtilities.invokeAndWait(() -> cells.update(site));
    drain();
    site.reply("floor", kept(0), lost(2), lost(3));
    drain();
    assertEquals(List.of("floor"), List.copyOf(site.reads.keySet()));
    assertEquals(Map.of("floor", List.of(lost(2), lost(3))), seen[0].runs());
    assertFalse(seen[0].truncated());
  }

  @Test
  void aSiteWhereNothingWasLostReadsNothing() throws Exception {
    var site = new Site(new Element("gate", "cells", "kernel", "site.ae", 2, 3, null));
    var cells = new TakenCells();
    var seen = listen(cells);
    SwingUtilities.invokeAndWait(() -> cells.update(site));
    drain();
    assertTrue(site.reads.isEmpty());
    assertEquals(TakenCells.Reading.NONE, seen[0]);
  }

  @Test
  void oneBigLoserPastTheLimitKeepsTheFirstRunsAndSaysItIsCutShort() throws Exception {
    var site = new Site(loser("floor"));
    var cells = new TakenCells();
    var seen = listen(cells);
    SwingUtilities.invokeAndWait(() -> cells.update(site));
    drain();
    var runs = new ArrayList<Run>();
    for (int i = 0; i < TakenCells.RUN_LIMIT + 10; i++) runs.add(lost(i));
    site.reply("floor", runs.toArray(Run[]::new));
    drain();
    assertEquals(TakenCells.RUN_LIMIT, seen[0].runs().get("floor").size());
    assertTrue(seen[0].truncated());
  }

  @Test
  void manySmallLosersPastTheLimitStopAtTheLimitAndKeepEarlierOnes() throws Exception {
    var losers = new ArrayList<Element>();
    for (int i = 0; i < 5; i++) losers.add(loser("e" + i));
    var site = new Site(losers.toArray(Element[]::new));
    var cells = new TakenCells();
    var seen = listen(cells);
    SwingUtilities.invokeAndWait(() -> cells.update(site));
    int each = TakenCells.RUN_LIMIT / 2;
    for (int i = 0; i < 3; i++) {
      drain();
      var runs = new ArrayList<Run>();
      for (int x = 0; x < each; x++) runs.add(lost(x));
      site.reply("e" + i, runs.toArray(Run[]::new));
    }
    drain();
    assertTrue(seen[0].truncated());
    assertEquals(each, seen[0].runs().get("e0").size());
    assertEquals(each, seen[0].runs().get("e1").size());
    assertFalse(seen[0].runs().containsKey("e3"), "no read after the limit");
    assertFalse(site.reads.containsKey("e3"));
  }

  @Test
  void aReplyForABindingThatWentStalePublishesNothing() throws Exception {
    var site = new Site(loser("floor"));
    var cells = new TakenCells();
    var seen = listen(cells);
    SwingUtilities.invokeAndWait(() -> cells.update(site));
    drain();
    site.current = false;
    site.reply("floor", lost(2));
    drain();
    assertEquals(TakenCells.Reading.NONE, seen[0]);
  }

  @Test
  void aReplacedReadingIgnoresTheOldRepliesAndSameElementsDoNotReadAgain() throws Exception {
    var first = new Site(loser("floor"));
    var cells = new TakenCells();
    var seen = listen(cells);
    SwingUtilities.invokeAndWait(() -> cells.update(first));
    drain();
    SwingUtilities.invokeAndWait(() -> cells.update(first));
    drain();
    assertEquals(1, first.reads.size());

    var second = new Site(loser("roof"));
    SwingUtilities.invokeAndWait(() -> cells.update(second));
    drain();
    first.reply("floor", lost(1));
    drain();
    assertEquals(TakenCells.Reading.NONE, seen[0]);
    second.reply("roof", lost(5));
    drain();
    assertEquals(Map.of("roof", List.of(lost(5))), seen[0].runs());
  }
}
