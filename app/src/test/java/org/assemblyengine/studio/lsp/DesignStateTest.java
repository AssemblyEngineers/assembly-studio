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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Every surface that speaks about the design reads one state, so no combination of facts can make
/// two of them disagree.
class DesignStateTest {
  private static final Pattern SOLVE_STEP =
      Pattern.compile("\\bsolve\\b", Pattern.CASE_INSENSITIVE);

  private record Design(Engine engine, int shapes, int errors, int planErrors, int warnings) {}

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
                      design.planErrors(),
                      design.warnings(),
                      solve.need(),
                      solve.changed(),
                      solve.running(),
                      solve.stop(),
                      cells,
                      review,
                      design.errors() > design.planErrors() ? "design/grade.ae" : null,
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
          // An error that refuses a solve, and one that stops only the plan.
          for (int planErrors = 0; planErrors <= errors; planErrors++) {
            for (int warnings : List.of(0, 1)) {
              states.add(new Design(engine, shapes, errors, planErrors, warnings));
            }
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
    var cases = everyCombination();
    for (var facts : cases) {
      var state = new DesignState(facts);
      var about = facts + " -> " + state.standing();
      assertSurfaceVocabulary(facts, state, about);
      assertPreview(facts, state, about);
      assertStanding(facts, state, about);
      assertRunControls(facts, state, about);
      assertCounts(facts, state, about);
    }
    assertTrue(cases.size() > 4000, "every combination was walked: " + cases.size());
  }

  @ParameterizedTest
  @ValueSource(strings = {"AE4090", "AE4160", "AE4161", "AE4170", "AE4171", "AE4173", "AE5004"})
  void anErrorThatJudgesOnlyTheFinishedPlanIsCountedAndRefusesNoSolve(String code) {
    var plan = error("yard.ae", code);
    var alone = facts(plan);
    assertEquals(Optional.empty(), new DesignState(alone).runReason());
    assertEquals(Standing.SOLVED, new DesignState(alone).standing());
    assertEquals("1 error", new DesignState(alone).status().orElseThrow());

    var both = facts(plan, error("grade.ae", "AE1001"));
    assertEquals(
        "Fix the error in grade.ae to solve", new DesignState(both).runReason().orElseThrow());
    assertEquals("2 errors", new DesignState(both).status().orElseThrow());
  }

  /// `AE4162` judges the finished plan too, and `AE4174` names a span. The Engine refuses a solve
  /// over both.
  @ParameterizedTest
  @ValueSource(strings = {"AE4162", "AE4172", "AE4174", "AE5001"})
  void anyOtherErrorRefusesASolve(String code) {
    assertEquals(
        "Fix the error in yard.ae to solve",
        new DesignState(facts(error("yard.ae", code))).runReason().orElseThrow());
  }

  /// Only an error is taken off the count of errors, or one that refuses a solve could be hidden.
  @Test
  void aWarningWithSuchACodeHidesNoError() {
    var warning =
        new LanguageServer.Diagnostic("yard.ae", 0, 0, 1, 2, "AE5004", null, "cause", "Noted.");
    var facts = facts(error("yard.ae", "AE1001"), warning);
    assertEquals(0, facts.planErrors());
    assertEquals(Standing.BROKEN_SOURCE, new DesignState(facts).standing());
  }

  /// Each `with` method copies the facts by hand, and a plan count lost on the way would read as a
  /// broken source.
  @Test
  void everyCopyOfTheFactsKeepsThePlanCount() {
    var facts = facts(error("yard.ae", "AE5004"));
    var copies =
        List.of(
            facts.withDrawingTools(true),
            facts.withReview(true),
            facts.withStop(Optional.of(StopAge.CURRENT)),
            facts.withShapes(1),
            facts.withCells(Cells.HERE),
            facts.withEngine(Engine.CHECKING),
            facts.withErrors(facts.errors(), facts.blockingFile()));
    for (var copy : copies) assertFalse(copy.refusesSolve(), copy.toString());
  }

  private static Facts facts(LanguageServer.Diagnostic... findings) {
    return DesignState.of(new UnavailableLanguageServer(), List.of(findings));
  }

  private static LanguageServer.Diagnostic error(String file, String code) {
    return new LanguageServer.Diagnostic(file, 0, 0, 1, 1, code, null, "cause", "Refused.");
  }

  private static void assertSurfaceVocabulary(Facts facts, DesignState state, String about) {
    for (var line : surfaces(state)) {
      var context = line + " " + about;
      assertFalse(line.toLowerCase().contains("design cell"), "builders say cells: " + context);
      if (facts.shapes() > 0)
        assertFalse(line.contains("Draw with the tools"), "shapes are drawn: " + context);
      if (!facts.drawingTools())
        assertFalse(line.contains("tools"), "the site has no tools: " + context);
      if (facts.errors() + facts.warnings() == 0) {
        var rest = line.replace("no findings", "").replace("No findings", "");
        assertFalse(rest.contains("finding"), "no finding exists: " + context);
      }
      if (facts.errors() == 0) assertFalse(line.contains("error"), context);
      if (facts.warnings() == 0) assertFalse(line.contains("warning"), context);
      if (state.standing() == Standing.SOLVED)
        assertFalse(SOLVE_STEP.matcher(line).find(), "nothing to solve: " + context);
      if (state.standing() == Standing.NEVER_SOLVED)
        assertFalse(line.contains("from the last solve"), context);
    }
    if (state.standing() == Standing.NEVER_SOLVED)
      assertFalse(state.hasCells(), "never solved means no cells anywhere: " + about);
  }

  private static void assertPreview(Facts facts, DesignState state, String about) {
    var preview = state.preview();
    if (facts.reviewOpen() || facts.engine() == Engine.CHECKING) {
      assertTrue(preview.isEmpty(), "the preview says nothing during Review or checking: " + about);
      return;
    }
    if (facts.engine() == Engine.OFF)
      assertEquals(Optional.of("Start the engine to preview the design."), preview, about);
    preview.ifPresent(text -> {
      if (!state.hasCells())
        assertFalse(text.contains("Cells are from"), "no cells to be from: " + about);
      if (facts.engine() == Engine.READY) assertReadyPreview(facts, state, text, about);
    });
  }

  private static void assertReadyPreview(
      Facts facts, DesignState state, String text, String about) {
    var context = text + " " + about;
    if (state.hasCells() && state.standing().wantsSolve())
      assertTrue(text.contains("solve to update"), context);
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
      assertTrue(text.startsWith("No cells on this layer"), context);
    if (state.standing() == Standing.BROKEN_SOURCE)
      assertTrue(text.contains("blocks the preview"), context);
  }

  private static void assertStanding(Facts facts, DesignState state, String about) {
    // An error that refuses a solve takes precedence over work in progress, then the last stop
    // takes
    // precedence over the outstanding solve count.
    if (facts.errors() > facts.planErrors())
      assertEquals(Standing.BROKEN_SOURCE, state.standing(), about);
    else if (facts.solving()) assertEquals(Standing.SOLVING, state.standing(), about);
    else if (facts.stop().equals(Optional.of(StopAge.CURRENT)))
      assertEquals(Standing.STOPPED, state.standing(), about);
    else if (facts.stop().isPresent())
      assertEquals(Standing.STOPPED_THEN_EDITED, state.standing(), about);
    else if (facts.needSolve() > 0) assertTrue(state.standing().wantsSolve(), about);
    else assertEquals(Standing.SOLVED, state.standing(), about);
  }

  private static void assertRunControls(Facts facts, DesignState state, String about) {
    var line = state.stateLine();
    var label = state.runStanding().label();
    if (facts.engine() == Engine.OFF) assertTrue(line.isEmpty(), about);
    else assertTrue(line.orElseThrow().startsWith(label), about);
    if (state.standing().wantsSolve()) {
      assertTrue(line.isEmpty() || line.get().startsWith("Needs solve"), about);
      assertEquals("Needs solve", label, about);
    }
    if (state.standing() == Standing.STOPPED_THEN_EDITED && line.isPresent())
      assertTrue(line.get().contains("The last attempt stopped."), about);
    if (state.standing() == Standing.STOPPED) assertEquals("Solve stopped", label, about);
    if (state.standing() == Standing.BROKEN_SOURCE) assertEquals("Solve unavailable", label, about);
    assertEquals(state.standing() == Standing.BROKEN_SOURCE, state.runReason().isPresent(), about);
    state
        .runReason()
        .ifPresent(reason -> assertTrue(reason.startsWith("Fix the error"), reason + " " + about));
  }

  private static void assertCounts(Facts facts, DesignState state, String about) {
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
