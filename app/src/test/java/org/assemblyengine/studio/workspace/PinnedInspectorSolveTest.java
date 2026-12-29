package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Contributions.SolveStanding;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/// The run widget's Solve while the pinned Inspector holds another element than the selected one,
/// on a scripted engine and the test extension, with a module that publishes from the solve state.
/// No window opens.
class PinnedInspectorSolveTest {
  /// A window with an engine set judges the engine ready once one is connected. This one exits at
  /// once, and the scripted engine takes its place.
  private static final Path STAND_IN_ENGINE = Path.of("/usr/bin/true");

  private static final String SOLVE = "extension.fixture.test.action.solve";
  private static final String LAST = "solve.last-element";
  private static final String READING = "Loading bridge_1. Solve is offered when it has loaded.";
  private static final String UNREAD = "Studio couldn’t load solve options for bridge_1.";
  private static final String NOT_OFFERED =
      "The extension doesn’t offer Solve in Studio for bridge_1.";
  private static final String DESIGN =
      """
      test_link wall_1 {
      }
      test_link bridge_1 {
      }
      // Nothing is declared below.

      """;
  private static final String ELEMENTS =
      """
      [{"name": "wall_1", "kind": "test_link", "component": "fixture.test", "path": "piece.ae",
        "lowered": false,
        "range": {"start": {"line": 0, "character": 0}, "end": {"line": 1, "character": 1}}},
       {"name": "bridge_1", "kind": "test_link", "component": "fixture.test", "path": "piece.ae",
        "lowered": false,
        "range": {"start": {"line": 2, "character": 0}, "end": {"line": 3, "character": 1}}}]
      """;
  private static final String REPLY =
      """
      {"members": [{"name": "width", "type": "INTEGER", "presence": "optional", "words": null,
                    "fields": null, "value": null, "range": null}],
       "solved": {"solution": "absent"}}
      """;

  @TempDir Path temporary;
  private WorkspaceView view;
  private LanguageServer engine;
  private ExtensionUiFixture.Open open;
  private ModuleContext module;
  private final Set<String> offering = new HashSet<>();
  // Each element the module was asked to solve, in order.
  private final List<String> solves = new ArrayList<>();
  // What the Solve button said after each event that changed it, so a sentence that shows only
  // until something else arrives is heard too.
  private final List<String> said = new ArrayList<>();
  // Why the module's solve action is off, or null while it can run.
  private String off;
  // What the module says of the element's solve, in place of what the solve state says.
  private SolveStanding says;
  // Whether the module is still reading the design, and so says nothing of the element.
  private boolean readingDesign;
  // Whether the module's action comes on only once it has heard how the solve stands.
  private boolean offUntilHeard;

  @AfterEach
  void dispose() throws Exception {
    if (view != null) close();
  }

  @Test
  void theCaretsElementIsOfferedAndThePinnedOneHasItsButtonBack() throws Exception {
    start(Map.of("states", Map.of("wall_1", "current")));
    offerFromState("wall_1", "bridge_1");
    select("wall_1");
    offered("wall_1", "Solved");
    pin();

    said.clear();
    select("bridge_1");
    offered("bridge_1", "Needs solve");
    assertEquals("wall_1", pinned());
    select("wall_1");
    offered("wall_1", "Solved");
    select("bridge_1");
    offered("bridge_1", "Needs solve");

    assertNeverSaidNotOffered();
  }

  @Test
  void theWidgetSaysItIsLoadingWhileTheStateIsRead() throws Exception {
    start();
    offerFromState("wall_1", "bridge_1");
    select("wall_1");
    offered("wall_1", "Needs solve");
    pin();
    members(Map.of("hold", List.of("bridge_1")));

    said.clear();
    select("bridge_1");
    until("the loading sentence", () -> READING.equals(solve().getToolTipText()));
    assertFalse(edt(() -> solve().isEnabled()));
    members(Map.of());

    offered("bridge_1", "Needs solve");
    assertNeverSaidNotOffered();
  }

  @Test
  void anElementWhoseModuleOffersNoSolveSaysSoOnceItIsRead() throws Exception {
    start();
    select("wall_1");
    until("the members", () -> !view.extensionHost().solveElementLoading());
    pin();
    members(Map.of("hold", List.of("bridge_1")));

    said.clear();
    select("bridge_1");
    until("the loading sentence", () -> READING.equals(solve().getToolTipText()));
    assertNeverSaidNotOffered();
    members(Map.of());

    until(
        "the extension's sentence",
        () -> ("Needs solve. " + NOT_OFFERED).equals(solve().getToolTipText()));
    assertFalse(edt(() -> solve().isEnabled()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aPressOnTheLastSolveWaitsForTheReadThatRuns(boolean pinned) throws Exception {
    rememberBridge(pinned);
    members(Map.of("hold", List.of("bridge_1")));

    pressLast();
    until("the loading sentence", () -> READING.equals(solve().getToolTipText()));
    assertTrue(edt(solves::isEmpty), "nothing starts before the state is read");
    members(Map.of());

    until("the solve", () -> !solves.isEmpty());
    assertEquals(List.of("bridge_1"), edt(() -> List.copyOf(solves)));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aPressIsDroppedWhenTheSelectionMoves(boolean pinned) throws Exception {
    rememberBridge(pinned);
    members(Map.of("hold", List.of("bridge_1")));
    pressLast();
    until("the press to wait", () -> READING.equals(solve().getToolTipText()));

    select("wall_1");
    members(Map.of());
    until("the members", () -> !view.extensionHost().solveElementLoading());
    select("bridge_1");

    offered("bridge_1", "Needs solve");
    assertNothingStarts();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aPressIsDroppedWhenTheDesignChanges(boolean pinned) throws Exception {
    rememberBridge(pinned);
    members(Map.of("hold", List.of("bridge_1")));
    pressLast();
    until("the press to wait", () -> READING.equals(solve().getToolTipText()));

    // The press selects without moving the caret, which an edit would otherwise follow away.
    select("bridge_1");
    edit();
    assertEquals("bridge_1", edt(view::selectedElementForTest));
    members(Map.of());

    offered("bridge_1", "Needs solve");
    assertNothingStarts();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aPressIsDroppedWhenTheReadFails(boolean pinned) throws Exception {
    rememberBridge(pinned);
    members(Map.of("fail", List.of("bridge_1")));

    pressLast();
    until("the failure", () -> UNREAD.equals(solve().getToolTipText()));
    assertFalse(edt(() -> solve().isEnabled()));
    members(Map.of());
    // Read again with the selection and the design unchanged, so only the failure drops the press.
    edt(() -> {
      view.elementInspector().refresh();
      return null;
    });

    offered("bridge_1", "Needs solve");
    assertNothingStarts();
  }

  /// What keeps a module's action off for an element it has read, and what it says once it is on.
  private enum Refusal {
    RUNNING_SOLVE(SolveStanding.SOLVING, "A solve is running.", SolveStanding.STOPPED),
    REVIEW(SolveStanding.NEEDS_SOLVE, "Review the proposed blocks.", SolveStanding.NEEDS_SOLVE),
    STOPPED_SOLVE(SolveStanding.STOPPED, "The saved ground is missing.", SolveStanding.STOPPED);

    private final SolveStanding during;
    private final String reason;
    private final SolveStanding after;

    Refusal(SolveStanding during, String reason, SolveStanding after) {
      this.during = during;
      this.reason = reason;
      this.after = after;
    }
  }

  private static Stream<Arguments> refusals() {
    return Stream.of(Refusal.values())
        .flatMap(refusal -> Stream.of(Arguments.of(refusal, true), Arguments.of(refusal, false)));
  }

  @ParameterizedTest
  @MethodSource("refusals")
  void aPressTheModuleRefusesStartsNothingLater(Refusal refusal, boolean preview) throws Exception {
    rememberBridge(true);
    if (!preview) turnThePreviewOff();
    moduleSays(refusal.reason, refusal.during);

    pressLast();
    until("bridge_1 to be read", this::bridgeIsRead);
    assertNothingStarts();
    moduleSays(null, refusal.after);

    offered("bridge_1", "Needs solve");
    assertNothingStarts();
    assertTrue(edt(() -> SolvePreviewSteps.showing(view).isEmpty()), "a preview with no press");

    // The next press is a new one, and starts.
    pressLast();
    until("the solve", () -> !solves.isEmpty());
    until("the preview", () -> SolvePreviewSteps.showing(view).isPresent() == preview);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aPressWaitsWhileTheModuleReadsTheDesign(boolean preview) throws Exception {
    rememberBridge(true);
    if (!preview) turnThePreviewOff();
    readingDesign = true;
    moduleSays("Wait for Studio to read the design.", null);

    pressLast();
    until("bridge_1 to be read", this::bridgeIsRead);
    assertNothingStarts();
    readingDesign = false;
    moduleSays(null, null);

    until("the solve", () -> !solves.isEmpty());
    assertEquals(List.of("bridge_1"), edt(() -> List.copyOf(solves)));
    until("the preview", () -> SolvePreviewSteps.showing(view).isPresent() == preview);
  }

  /// A module can say how an earlier solve ended, with its action still off, before the state of
  /// the element has arrived.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aPressWaitsForAStateThatHasNotArrived(boolean preview) throws Exception {
    rememberBridge(true);
    if (!preview) turnThePreviewOff();
    members(Map.of("hold", List.of("bridge_1")));
    offUntilHeard = true;
    moduleSays("Wait for the engine to check the solve result.", SolveStanding.STOPPED);

    pressLast();
    until("bridge_1 to be selected", () -> "bridge_1".equals(view.selectedElementForTest()));
    for (int turn = 0; turn < 5; turn++) FakeDesignEngine.settle();
    assertEquals(List.of(), edt(() -> List.copyOf(solves)), "nothing starts before the state");
    members(Map.of());

    until("the solve", () -> !solves.isEmpty());
    assertEquals(List.of("bridge_1"), edt(() -> List.copyOf(solves)));
    until("the preview", () -> SolvePreviewSteps.showing(view).isPresent() == preview);
  }

  /// A read can fail before the engine's first check, as after a restart, and the element is read
  /// again once the check ends.
  @Test
  void theWidgetSaysItIsLoadingWhileACheckRunsAfterAFailedRead() throws Exception {
    start();
    offerFromState("bridge_1");
    select("wall_1");
    until("the members", () -> !view.extensionHost().solveElementLoading());
    pin();
    members(Map.of("fail", List.of("bridge_1")));
    select("bridge_1");
    until("the failure", () -> UNREAD.equals(solve().getToolTipText()));

    check(true);
    edit();
    until("the check", () -> engine.checkingDesign());
    until("the loading sentence", () -> String.valueOf(solve().getToolTipText()).endsWith(READING));
    members(Map.of());
    check(false);

    offered("bridge_1", "Needs solve");
  }

  /// The pin is saved for the site, and the next window starts with it on and holds the first
  /// element that is selected.
  @Test
  void aWindowThatStartsPinnedOffersTheCaretsElement() throws Exception {
    start();
    pin();
    var site = open.site().root();
    close();
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    open =
        ExtensionUiFixture.openSite(site, preferences, Theme.DARK, STAND_IN_ENGINE, new StandIns());
    view = open.view();
    connect(Map.of());
    until("the saved pin", () -> !view.elementInspector().following());
    offerFromState("wall_1", "bridge_1");

    select("wall_1");
    offered("wall_1", "Needs solve");
    assertEquals("wall_1", pinned());
    select("bridge_1");

    offered("bridge_1", "Needs solve");
    assertEquals("wall_1", pinned());
  }

  private void start() throws Exception {
    start(Map.of());
  }

  private void start(Map<String, Object> members) throws Exception {
    open = ExtensionUiFixture.open(temporary, Theme.DARK, null, STAND_IN_ENGINE);
    view = open.view();
    Files.writeString(open.site().root().resolve("piece.ae"), DESIGN);
    connect(members);
  }

  /// @param members what the engine does with member reads from the first one, which opening the
  ///   file asks for
  private void connect(Map<String, Object> members) throws Exception {
    engine = open.site().lsp();
    ScriptedSolveEngine.connect(engine, open.site().root(), temporary, ELEMENTS, REPLY);
    members(members);
    edt(() -> {
      view.editorPanel().open(Path.of("piece.ae"));
      solve()
          .addPropertyChangeListener(
              "ToolTipText",
              change -> SwingUtilities.invokeLater(() -> said.add(solve().getToolTipText())));
      return null;
    });
    until("the elements", () -> engine.elements().size() == 2);
    // The elements can arrive first, and an element of a file with no tab is selected only once the
    // file is read.
    until("the open file", () -> view.editorPanel().hasTab(Path.of("piece.ae")));
  }

  private void close() throws Exception {
    var closing = view;
    view = null;
    edt(() -> {
      closing.dispose();
      return null;
    });
  }

  /// A module that offers Solve for one of `elements` once it has heard how its solve stands.
  private void offerFromState(String... elements) throws Exception {
    offering.addAll(List.of(elements));
    edt(() -> {
      module = view.extensionSession().loadedModules().getFirst().context();
      module.action(
          new Contributions.Action(
              "solve",
              "Solve",
              "Propose the blocks.",
              Optional.empty(),
              Optional.empty(),
              () -> Optional.ofNullable(off),
              () -> {
                var element = module.selection().current().elements().getFirst().id();
                solves.add(element);
                module.jobs().start(Jobs.Request.forElement("link", element));
              }));
      module.selection().listen(this::publishFrom);
      publishFrom(module.selection().current());
      return null;
    });
  }

  private void publishFrom(Workspace.Selected selected) {
    var element = selected.elements().isEmpty() ? null : selected.elements().getFirst();
    SolveStanding standing = null;
    if (element != null && offering.contains(element.id()) && !readingDesign) {
      var state = element.solved().get("solution");
      if (state != null && offUntilHeard) off = null;
      standing = says;
      if (standing == null && state != null)
        standing = state == SolveState.CURRENT ? SolveStanding.SOLVED : SolveStanding.NEEDS_SOLVE;
    }
    module.publishSolveStatus(
        Optional.ofNullable(standing)
            .map(shown ->
                new Contributions.SolveStatus(
                    element.id(),
                    shown,
                    Optional.of("solve"),
                    Optional.empty(),
                    Optional.empty())));
    module.refreshActionAvailability();
  }

  /// Changes why the module's action is off and what it says of the selected element, as a module
  /// does when a solve of it starts or ends.
  private void moduleSays(String reason, SolveStanding standing) throws Exception {
    edt(() -> {
      off = reason;
      says = standing;
      publishFrom(module.selection().current());
      return null;
    });
  }

  private boolean bridgeIsRead() {
    return "bridge_1".equals(view.selectedElementForTest())
        && !view.extensionHost().solveElementLoading();
  }

  private void turnThePreviewOff() throws Exception {
    edt(() -> {
      view.run("app.skip-solve-preview");
      return null;
    });
  }

  /// Leaves `bridge_1` as the last solve with nothing selected, and no reply of it kept, so that
  /// the next read of it can be held. With `pinned`, the Inspector holds `wall_1`, which the module
  /// offers nothing for, so that it does not become the last solve.
  private void rememberBridge(boolean pinned) throws Exception {
    start();
    offerFromState("bridge_1");
    select("bridge_1");
    offered("bridge_1", "Needs solve");
    select("wall_1");
    until("the members", () -> !view.extensionHost().solveElementLoading());
    if (pinned) pin();
    edt(() -> {
      var area = view.editorPanel().selectedEditor().area();
      area.setCaretPosition(area.getText().length());
      view.elementInspector().refresh();
      return null;
    });
    until("the last solve", () -> view.selectedElementForTest() == null && lastOffered());
  }

  private boolean lastOffered() {
    return "Solve bridge_1".equals(solve().getText())
        && solve().isEnabled()
        && LAST.equals(solve().getClientProperty("studio.actionId"));
  }

  private void pressLast() throws Exception {
    edt(() -> {
      solve().doClick(0);
      return null;
    });
  }

  private void select(String element) throws Exception {
    edt(() -> {
      view.reveal(element);
      return null;
    });
    assertEquals(element, edt(view::selectedElementForTest));
  }

  private void pin() throws Exception {
    edt(() -> {
      view.pinInspector(true);
      return null;
    });
  }

  private String pinned() throws Exception {
    return edt(() -> InspectorTestHooks.shownElement(view.elementInspector()));
  }

  private void offered(String element, String standing) throws Exception {
    until(
        "Solve " + element + ", " + standing,
        () ->
            solve().isEnabled()
                && SOLVE.equals(solve().getClientProperty("studio.actionId"))
                && ("Solve " + element + ". " + standing)
                    .equals(solve().getAccessibleContext().getAccessibleName()));
  }

  /// Sets what the engine does with each member read from here on.
  private void members(Map<String, Object> settings) throws Exception {
    engine.request("test/members", settings).get(10, TimeUnit.SECONDS);
  }

  /// With `hold`, the next design check stays running until this is called without it.
  private void check(boolean hold) throws Exception {
    engine.request("test/check", Map.of("hold", hold)).get(10, TimeUnit.SECONDS);
  }

  private void edit() throws Exception {
    edt(() -> {
      var area = view.editorPanel().selectedEditor().area();
      area.insert("\n", area.getText().length());
      return null;
    });
  }

  private void assertNeverSaidNotOffered() throws Exception {
    FakeDesignEngine.settle();
    var heard = edt(() -> List.copyOf(said));
    assertFalse(heard.isEmpty(), "the button said something");
    assertTrue(
        heard.stream().noneMatch(words -> String.valueOf(words).contains(NOT_OFFERED)),
        heard::toString);
  }

  /// Lets whatever is still on its way arrive, then finds that no solve was asked for.
  private void assertNothingStarts() throws Exception {
    members(Map.of());
    for (int turn = 0; turn < 5; turn++) FakeDesignEngine.settle();
    assertEquals(List.of(), edt(() -> List.copyOf(solves)), "a solve started with no press");
  }

  /// The run widget's button. Call it on the event thread.
  private JButton solve() {
    return (JButton) named(view, "workspaceSolve");
  }

  private void until(String what, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (!edt(condition)) {
      assertTrue(
          System.nanoTime() < deadline,
          () ->
              "Timed out waiting for "
                  + what
                  + ". Solve says "
                  + solve().getText()
                  + " / "
                  + solve().getToolTipText()
                  + ". Said "
                  + said);
      Thread.sleep(10);
    }
  }
}
