package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.studio.api.Jobs.StopAge;
import org.assemblyengine.studio.lsp.DesignState.Cells;
import org.assemblyengine.studio.lsp.DesignState.Engine;
import org.assemblyengine.studio.lsp.DesignState.Facts;
import org.assemblyengine.studio.lsp.DesignState.Standing;
import org.junit.jupiter.api.Test;

/// Every surface that speaks about the design reads one state, so no combination of facts can make
/// two of them disagree.
class DesignStateTest {
  private static final Pattern SOLVE_STEP =
      Pattern.compile("\\bsolve\\b", Pattern.CASE_INSENSITIVE);

  private record Design(Engine engine, int shapes, int errors, int warnings) {}

  private record Solve(int need, boolean changed, boolean running, Optional<StopAge> stop) {}

  private static List<Facts> everyCombination() {
    var all = new ArrayList<Facts>();
    var solves = solveStates();
    for (var design : designStates()) {
      for (var solve : solves) {
        for (var cells : Cells.values()) {
          for (boolean review : List.of(false, true)) {
            for (boolean tools : List.of(false, true)) {
              all.add(
                  new Facts(
                      design.engine(),
                      design.shapes(),
                      design.errors(),
                      design.warnings(),
                      solve.need(),
                      solve.changed(),
                      solve.running(),
                      solve.stop(),
                      cells,
                      review,
                      design.errors() > 0 ? "design/grade.ae" : null,
                      tools));
            }
          }
        }
      }
    }
    return all;
  }

  private static List<Design> designStates() {
    var states = new ArrayList<Design>();
    for (var engine : Engine.values()) {
      for (int shapes : List.of(0, 2)) {
        for (int errors : List.of(0, 1)) {
          for (int warnings : List.of(0, 1)) {
            states.add(new Design(engine, shapes, errors, warnings));
          }
        }
      }
    }
    return states;
  }

  private static List<Solve> solveStates() {
    var states = new ArrayList<Solve>();
    for (int need : List.of(0, 1, 2)) {
      // A changed solution always has at least one outstanding item.
      for (boolean changed : need == 0 ? List.of(false) : List.of(false, true)) {
        for (boolean running : List.of(false, true)) {
          for (var stop : stops()) {
            states.add(new Solve(need, changed, running, stop));
          }
        }
      }
    }
    return states;
  }

  private static List<Optional<StopAge>> stops() {
    return List.of(Optional.empty(), Optional.of(StopAge.CURRENT), Optional.of(StopAge.EARLIER));
  }

  /// Everything the design says about itself in words, for one state.
  private static List<String> surfaces(DesignState state) {
    var words = new ArrayList<String>();
    state.preview().ifPresent(words::add);
    state.stateLine().ifPresent(words::add);
    state.status().ifPresent(words::add);
    state.summary().ifPresent(words::add);
    words.add(state.treeMark());
    words.add(state.lastCheck(2, true));
    words.add(state.lastCheck(2, false));
    words.add(state.olderTooltip("Cells"));
    words.add(state.runStanding().label());
    state.runReason().ifPresent(words::add);
    return words;
  }

  @Test
  void everyCombinationOfFactsIsToldTheSameWayEverywhere() {
    int checked = 0;
    for (var facts : everyCombination()) {
      var state = new DesignState(facts);
      var about = facts + " -> " + state.standing();
      var words = surfaces(state);
      boolean findings = facts.errors() + facts.warnings() > 0;

      for (var line : words) {
        assertFalse(line.toLowerCase().contains("design cell"), "builders say cells: " + about);
        if (facts.shapes() > 0)
          assertFalse(line.contains("Draw with the tools"), "shapes are drawn: " + line + about);
        if (!facts.drawingTools())
          assertFalse(line.contains("tools"), "the site has no tools: " + line + about);
        if (!findings) {
          var rest = line.replace("no findings", "").replace("No findings", "");
          // The tree and the older caption speak of a finding only when one is there.
          assertFalse(rest.contains("finding"), "no finding exists: " + line + " " + about);
        }
        if (facts.errors() == 0) assertFalse(line.contains("error"), line + " " + about);
        if (facts.warnings() == 0) assertFalse(line.contains("warning"), line + " " + about);
        if (state.standing() == Standing.SOLVED)
          assertFalse(SOLVE_STEP.matcher(line).find(), "nothing to solve: " + line + " " + about);
      }

      assertEquals(
          state.standing() == Standing.BROKEN_SOURCE, state.runReason().isPresent(), about);
      state
          .runReason()
          .ifPresent(
              reason -> assertTrue(reason.startsWith("Fix the error"), reason + " " + about));

      // The preview.
      var preview = state.preview();
      if (facts.reviewOpen())
        assertTrue(preview.isEmpty(), "inside a Review the preview says nothing: " + about);
      if (facts.engine() == Engine.OFF && !facts.reviewOpen())
        assertEquals(Optional.of("Start the engine to preview the design."), preview, about);
      if (facts.engine() == Engine.CHECKING) assertTrue(preview.isEmpty(), about);
      if (preview.isPresent() && !state.hasCells())
        assertFalse(preview.get().contains("Cells are from"), "no cells to be from: " + about);
      if (preview.isPresent() && facts.engine() == Engine.READY && !facts.reviewOpen()) {
        var text = preview.get();
        if (state.hasCells() && state.standing().wantsSolve())
          assertTrue(text.contains("solve to update"), text + " " + about);
        if (!state.hasCells() && facts.shapes() > 0 && state.standing() == Standing.NEVER_SOLVED)
          assertEquals("Solve to make cells.", text, about);
        if (!state.hasCells() && facts.shapes() == 0 && state.standing() != Standing.BROKEN_SOURCE)
          assertEquals(
              facts.drawingTools()
                  ? "Draw with the tools on the left."
                  : "Add an element to a design file to see its cells.",
              text,
              about);
        assertEquals(
            text.equals("Add an element to a design file to see its cells."),
            state.wantsFirstElement(),
            "New design file is offered with its sentence and never without: " + about);
        if (facts.cells() == Cells.ELSEWHERE && state.standing() != Standing.BROKEN_SOURCE)
          assertTrue(text.startsWith("No cells on this layer"), text + " " + about);
        if (state.standing() == Standing.BROKEN_SOURCE)
          assertTrue(text.contains("blocks the preview"), text + " " + about);
      }
      if (state.standing() == Standing.NEVER_SOLVED) {
        assertFalse(state.hasCells(), "never solved means no cells anywhere: " + about);
        for (var line : words)
          assertFalse(line.contains("from the last solve"), line + " " + about);
      }

      // The standing, which one place decides.
      if (facts.errors() > 0) assertEquals(Standing.BROKEN_SOURCE, state.standing(), about);
      else if (facts.solving()) assertEquals(Standing.SOLVING, state.standing(), about);
      else if (facts.stop().isPresent() && facts.stop().get() == StopAge.CURRENT)
        assertEquals(Standing.STOPPED, state.standing(), about);
      else if (facts.stop().isPresent())
        assertEquals(Standing.STOPPED_THEN_EDITED, state.standing(), about);
      else if (facts.needSolve() > 0) assertTrue(state.standing().wantsSolve(), about);
      else assertEquals(Standing.SOLVED, state.standing(), about);

      // The state line, the run widget and the status bar name the same standing.
      var line = state.stateLine();
      if (facts.engine() == Engine.OFF) assertTrue(line.isEmpty(), about);
      else assertTrue(line.orElseThrow().startsWith(state.runStanding().label()), about);
      if (state.standing().wantsSolve()) {
        assertTrue(line.isEmpty() || line.get().startsWith("Needs solve"), about);
        assertEquals("Needs solve", state.runStanding().label(), about);
      }
      if (state.standing() == Standing.STOPPED_THEN_EDITED && line.isPresent())
        assertTrue(line.get().contains("The last attempt stopped."), about);
      if (state.standing() == Standing.STOPPED)
        assertEquals("Solve stopped", state.runStanding().label(), about);
      if (state.standing() == Standing.BROKEN_SOURCE)
        assertEquals("Solve unavailable", state.runStanding().label(), about);

      // What is waiting for a solve is counted the same way in the bar, the list, the tree and
      // the server status.
      boolean waiting = facts.needSolve() > 0;
      assertEquals(waiting, state.status().orElse("").contains("to solve"), about);
      assertEquals(waiting, state.summary().orElse("").contains("to solve"), about);
      assertEquals(waiting, state.treeMark().contains("needs solve"), about);
      assertEquals(waiting, state.lastCheck(2, false).contains("to solve"), about);
      assertEquals(waiting, state.lastCheck(2, true).contains("to solve"), about);
      if (facts.errors() > 0) {
        assertTrue(state.status().orElseThrow().contains("error"), about);
        assertTrue(state.summary().orElseThrow().contains("finding"), about);
        assertTrue(state.treeMark().contains("finding"), about);
      }
      checked++;
    }
    assertTrue(checked > 4000, "every combination was walked: " + checked);
  }

  @Test
  void theSentencesTheDesignSaysForTheNamedCases() {
    var base = Facts.empty();
    assertEquals(
        "Add an element to a design file to see its cells.",
        new DesignState(base).preview().orElseThrow(),
        "no shapes, and no drawing tools to point at");
    assertEquals(
        "Draw with the tools on the left.",
        new DesignState(base.withDrawingTools(true)).preview().orElseThrow(),
        "no shapes, with an extension's drawing tools beside the preview");
    var drawn = base.withShapes(2);
    assertEquals(
        Optional.of("The shapes make no cells."),
        new DesignState(drawn).preview(),
        "shapes and nothing to solve, nothing to show");
    var pending =
        new Facts(
            Engine.READY,
            2,
            0,
            0,
            1,
            false,
            false,
            Optional.empty(),
            Cells.NONE,
            false,
            null,
            false);
    assertEquals("Solve to make cells.", new DesignState(pending).preview().orElseThrow());
    var old = pending.withCells(Cells.HERE);
    assertEquals(
        "Cells are from the last solve; solve to update them.",
        new DesignState(old).preview().orElseThrow());
    assertEquals(
        "No cells on this layer in the last solve; solve to update.",
        new DesignState(old.withCells(Cells.ELSEWHERE)).preview().orElseThrow());
    var current = drawn.withCells(Cells.ELSEWHERE);
    assertEquals(
        "No cells on this layer.", new DesignState(current).preview().orElseThrow(), "current");
    assertEquals(Optional.empty(), new DesignState(drawn.withCells(Cells.HERE)).preview());
    assertEquals(Optional.empty(), new DesignState(old.withReview(true)).preview(), "in Review");
    assertEquals(
        "1 element to solve", new DesignState(pending).status().orElseThrow(), "the status bar");
    assertEquals(
        "2 elements, 1 element to solve",
        new DesignState(pending).lastCheck(2, true),
        "the server status");
  }
}
