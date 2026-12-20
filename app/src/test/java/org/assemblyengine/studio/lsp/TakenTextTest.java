package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.Taken;
import org.junit.jupiter.api.Test;

class TakenTextTest {
  private static Element element(Taken... taken) {
    return new Element("floor", "cells", "kernel", "site.ae", 0, 3, null, 0, 1, List.of(taken));
  }

  @Test
  void anElementThatLostNothingHasNoSentence() {
    assertEquals("", TakenText.sentence(element()));
  }

  @Test
  void oneTakerIsNamedWithTheCount() {
    assertEquals(
        "Lost 12 cells to gate, a later element in this file.",
        TakenText.sentence(element(new Taken("gate", 12))));
    assertEquals(
        "Lost 1 cell to gate, a later element in this file.",
        TakenText.sentence(element(new Taken("gate", 1))));
  }

  @Test
  void severalTakersAreEachNamedWithTheirShare() {
    assertEquals(
        "Lost 5 cells to later elements in this file: gate (4 cells) and wall (1 cell).",
        TakenText.sentence(element(new Taken("gate", 4), new Taken("wall", 1))));
    assertEquals(
        "Lost 6 cells to later elements in this file: a (1 cell), b (2 cells) and c (3 cells).",
        TakenText.sentence(element(new Taken("a", 1), new Taken("b", 2), new Taken("c", 3))));
  }
}
