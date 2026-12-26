package org.assemblyengine.studio.workspace.extension;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.api.Contributions.SolveStanding;
import org.assemblyengine.studio.api.Contributions.SolveStatus;
import org.assemblyengine.studio.contracts.FindingCells;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.assemblyengine.studio.workspace.site.PendingSolves;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class ElementSolveWorkflowTest {
  private static final String ELEMENT = "grade";
  private static final String SOLVE = "extension.example.action.solve";
  private static final String OTHER_SOLVER = "extension.example.action.other-solve";
  private static final Path DESIGN = Path.of("grade.ae");
  private static final Path OTHER = Path.of("other.ae");

  @Test
  void recallsTheSelectionAndWaitsForItsCheckAndSolver() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      assertNull(site.solves.rememberedSolve());
      site.rememberSelection();
      site.revision++;
      site.checking = true;
      site.available = false;
      site.read = false;
      assertEquals(site.initialTarget, site.recall().intent().target());
      site.requestRemembered();
      assertEquals(ELEMENT, site.selection.current());
      assertEquals(DESIGN, site.selection.file());
      assertTrue(site.solves.waitingForCheck());
    });
    assertEquals(List.of(), edt(site::invoked));
    SwingUtilities.invokeAndWait(() -> {
      site.checking = false;
      site.solves.refresh();
      assertFalse(site.solves.waitingForCheck());
    });
    assertEquals(List.of(), edt(site::invoked));
    SwingUtilities.invokeAndWait(() -> {
      site.available = true;
      site.read = true;
      site.solves.refresh();
      site.solves.refresh();
    });
    assertEquals(List.of(site.initialTarget), edt(site::invoked));
    SwingUtilities.invokeAndWait(site.solves::refresh);
    assertEquals(List.of(site.initialTarget), edt(site::invoked));
  }

  @Test
  void aPressThatFindsTheActionOffForAReadElementIsDropped() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.rememberSelection();
      site.available = false;
      site.requestRemembered();
    });
    assertEquals(List.of(), edt(site::invoked));
    SwingUtilities.invokeAndWait(() -> {
      site.available = true;
      site.solves.refresh();
    });
    assertEquals(List.of(), edt(site::invoked));
  }

  @Test
  void aCatalogThatArrivesAfterTheCaretLeavesCanAuthorizeTheRecordedAction() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.catalogReady = false;
      site.rememberSelection();
      var recall = site.recall();
      assertEquals(site.initialTarget, recall.intent().target());
      assertEquals("Loading solve options for grade.", recall.unavailableReason());
      site.solves.selectForSolve(recall.intent(), Runnable::run);
      assertNull(site.selection.current());
      site.catalogReady = true;
      site.solves.refresh();
      assertNull(site.recall().unavailableReason());
      site.requestRemembered();
    });
    assertEquals(List.of(site.initialTarget), edt(site::invoked));
  }

  @Test
  void aDifferentSelectionWithoutAnOfferCannotDisplaceTheLastAction() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.rememberSelection();
      site.selection.select("berm", DESIGN);
      site.solves.refresh();
      assertNull(site.solves.rememberedSolve());
      site.selection.select(null);
      site.requestRemembered();
    });
    assertEquals(List.of(site.initialTarget), edt(site::invoked));
  }

  @Test
  void anUnavailableStandingDoesNotBecomeARecallTarget() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.reportedAction = null;
      site.selection.select(ELEMENT, DESIGN);
      assertEquals(SolveStanding.UNAVAILABLE, site.solves.refresh().standing().state());
      site.selection.select(null);
      site.solves.refresh();
      assertNull(site.solves.rememberedSolve());
    });
  }

  @Test
  void solveOptionsRequireTheExactRetainedDeclarationEvenWithoutASolveAction() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.reportedAction = null;
      site.optionAction = "extension.example.action.undo";
      site.actions.register(SiteAction.of(site.optionAction, "Undo solve", () -> {}));
      site.selection.select(ELEMENT, DESIGN);
      assertNull(site.solves.refresh().target());
      var options = site.solves.options();
      assertNotNull(options);
      assertEquals(site.optionAction, options.actions().getFirst().id());
      site.boundFile = OTHER;
      assertNull(site.solves.options());
    });
  }

  @Test
  void onlyARefreshWithSomethingNewReplacesTheOptionsAnOpenMenuBorrowed() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.optionAction = "extension.example.action.undo";
      site.actions.register(SiteAction.of(site.optionAction, "Undo solve", () -> {}));
      site.selection.select(ELEMENT, DESIGN);
      site.solves.refresh();
      var options = site.solves.options();
      assertNotNull(options);
      site.solves.refresh();
      assertSame(options, site.solves.options());

      site.actions.remove(site.optionAction);
      site.actions.register(SiteAction.of(site.optionAction, "Undo solve", () -> {}));
      site.solves.refresh();
      assertNotNull(site.solves.options());
      assertNotSame(options, site.solves.options(), "the replacement only looks the same");
    });
  }

  @Test
  void aRegistrationPublishedAfterTheCaretLeavesCannotAuthorizeAnUnregisteredOffer()
      throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.catalogReady = false;
      site.selection.select(ELEMENT, DESIGN);
      site.solves.refresh();
      site.selection.select(null);
      site.actions.register(site.solveAction(SOLVE));
      site.catalogReady = true;
      site.solves.refresh();
      assertNull(site.solves.rememberedSolve());
    });
  }

  @Test
  void publishingAnInFlightCheckDoesNotRetireItsSolve() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.rememberSelection();
      site.checking = true;
      site.requestRemembered();
      site.publications++;
      site.solves.refresh();
      assertTrue(site.solves.waitingForCheck(), "Publishing diagnostics keeps the same check");
    });
    assertEquals(List.of(), edt(site::invoked));
    SwingUtilities.invokeAndWait(() -> {
      site.publications++;
      site.checking = false;
      site.solves.refresh();
    });
    assertEquals(List.of(site.initialTarget), edt(site::invoked));
  }

  private enum SupersedingChange {
    SOURCE_EDIT,
    ANOTHER_CHECK,
    REPLACED_CONNECTION
  }

  @ParameterizedTest
  @EnumSource(SupersedingChange.class)
  void retiresPendingWorkWhenItsCheckIsSuperseded(SupersedingChange change) throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.rememberSelection();
      site.checking = true;
      site.requestRemembered();
      switch (change) {
        case SOURCE_EDIT -> site.sourceRevision++;
        case ANOTHER_CHECK -> site.revision++;
        case REPLACED_CONNECTION -> site.connection++;
      }
      site.checking = false;
      site.solves.refresh();
    });
    assertEquals(List.of(), edt(site::invoked));
    SwingUtilities.invokeAndWait(() -> {
      site.selection.select(null);
      site.requestRemembered();
    });
    assertEquals(
        List.of(edt(site::target)), edt(site::invoked), "A new request uses the new check");
  }

  private enum ChangedOwner {
    CONNECTION,
    COMPONENT,
    KIND,
    FILE,
    POSITION,
    SOURCE,
    REGISTRATION
  }

  @ParameterizedTest
  @EnumSource(ChangedOwner.class)
  void aRecalledSolveCannotAcquireAReplacementDeclaration(ChangedOwner change) throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.rememberSelection();
      var remembered = site.recall().intent();
      assertEquals(site.initialTarget, remembered.target());
      switch (change) {
        case CONNECTION -> site.connection++;
        case COMPONENT -> site.component = "other";
        case KIND -> site.kind = "cells";
        case FILE -> site.boundFile = OTHER;
        case POSITION -> site.line++;
        case SOURCE -> site.sourceRevision++;
        case REGISTRATION -> site.replaceSolve();
      }
      var recall = site.solves.rememberedSolve();
      assertTrue(recall == null || recall.unavailableReason() != null);
      site.solves.selectForSolve(remembered, Runnable::run);
      assertNull(site.selection.current());
    });
    assertEquals(List.of(), edt(site::invoked));
  }

  @Test
  void aConnectionReplacedWhileValidatingTheCheckCannotAcquireTheSelection() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.rememberSelection();
      site.onElements = () -> site.onCheckRevision = () -> site.connection++;
      site.solves.selectForSolve(site.recall().intent(), Runnable::run);
      assertNull(site.selection.current());
      site.onElements = () -> {};
      site.onCheckRevision = () -> {};
      site.selection.select(ELEMENT, DESIGN);
      site.solves.refresh();
    });
    assertEquals(List.of(), edt(site::invoked));
  }

  @Test
  void navigatingToTheSameNameInAnotherFileAndBackRetiresAQueuedSolve() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.rememberSelection();
      site.requestRemembered();
      site.selection.select(ELEMENT, OTHER);
      site.selection.select(ELEMENT, DESIGN);
      site.solves.refresh();
    });
    assertEquals(List.of(), edt(site::invoked));
  }

  @Test
  void aQueuedDispatchRechecksTheRevisionBeforeRunning() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.rememberSelection();
      site.requestRemembered();
      site.revision++;
    });
    assertEquals(List.of(), edt(site::invoked));
  }

  @Test
  void anActionWithdrawnBeforeDispatchMustBeOfferedAgain() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.rememberSelection();
      site.requestRemembered();
      site.offered = false;
    });
    assertEquals(List.of(), edt(site::invoked));
    SwingUtilities.invokeAndWait(() -> {
      site.offered = true;
      site.solves.refresh();
    });
    assertEquals(List.of(site.initialTarget), edt(site::invoked));
  }

  @Test
  void aDifferentActionCannotReplaceOneWaitingForItsCheck() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.rememberSelection();
      site.checking = true;
      site.requestRemembered();
      site.actions.register(site.solveAction(OTHER_SOLVER));
      site.reportedAction = OTHER_SOLVER;
      site.checking = false;
      site.solves.refresh();
      site.reportedAction = SOLVE;
      site.solves.refresh();
    });
    assertEquals(List.of(), edt(site::invoked));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aPlanFindingCanSelectDuringACheckButCannotMoveItsSolve(boolean moved) throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.actions.register(site.solveAction(SOLVE));
      site.checking = true;
      var intent = site.solves.planTarget(List.of(ELEMENT));
      assertNotNull(intent);
      site.solves.selectForSolve(intent, Runnable::run);
      assertTrue(site.solves.waitingForCheck());
      if (moved) site.boundFile = OTHER;
      site.checking = false;
      site.solves.refresh();
    });
    assertEquals(moved ? List.of() : List.of(site.initialTarget), edt(site::invoked));
  }

  private enum ActionChange {
    REPLACED_DURING_AVAILABILITY,
    REPLACED_DURING_REPORT,
    DIFFERENT_SOLVER
  }

  @ParameterizedTest
  @EnumSource(ActionChange.class)
  void aSolveCannotFollowAnActionThatChangesDuringAdmission(ActionChange change) throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.rememberSelection();
      site.actions.register(site.solveAction(OTHER_SOLVER));
      site.selection.select(ELEMENT, DESIGN);
      site.actions.remove(SOLVE);
      site.actions.register(
          site.solveAction(SOLVE)
              .availableWhen(() -> {
                switch (change) {
                  case REPLACED_DURING_AVAILABILITY -> site.replaceSolve();
                  case REPLACED_DURING_REPORT -> site.onReport = site::replaceSolve;
                  case DIFFERENT_SOLVER -> site.reportedAction = OTHER_SOLVER;
                }
                return null;
              }));
      site.solves.refresh();
      site.selection.select(null);
      site.requestRemembered();
    });
    assertEquals(List.of(), edt(site::invoked));
  }

  private enum Interruption {
    CANCEL,
    AGENT_TURN,
    CLOSE
  }

  @ParameterizedTest
  @EnumSource(Interruption.class)
  void ignoresQueuedDispatchAfterAnInterruption(Interruption interruption) throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.rememberSelection();
      site.requestRemembered();
      switch (interruption) {
        case CANCEL -> assertTrue(site.solves.cancelPending());
        case AGENT_TURN -> site.agentWriting = true;
        case CLOSE -> site.solves.close();
      }
    });
    assertEquals(List.of(), edt(site::invoked));
    SwingUtilities.invokeAndWait(() -> {
      site.agentWriting = false;
      site.solves.refresh();
    });
    assertEquals(List.of(), edt(site::invoked));
  }

  private static final class Site implements ElementSolveWorkflow.Solver {
    private final ElementSelection selection = new ElementSelection();
    private final SiteActions actions = new SiteActions();
    private final List<ElementSolveWorkflow.Target> invoked = new ArrayList<>();
    private long connection = 1;
    private long revision = 1;
    private long publications;
    private long sourceRevision = 1;
    private String component = "example";
    private String kind = "earthwork";
    private Path boundFile = DESIGN;
    private int line;
    private boolean checking;
    private boolean catalogReady = true;
    private boolean available = true;
    private boolean offered = true;
    private boolean read = true;
    private boolean agentWriting;
    private String reportedAction = SOLVE;
    private String optionAction;
    private Runnable onReport = () -> {};
    private Runnable onElements = () -> {};
    private Runnable onCheckRevision = () -> {};
    private final LanguageServer language = language();
    private final ElementSolveWorkflow.Target initialTarget =
        ElementSolveWorkflow.Target.find(language, ELEMENT, DESIGN);
    private final ElementSolveWorkflow solves =
        new ElementSolveWorkflow(
            language,
            new PendingSolves(language),
            selection,
            actions,
            () -> this,
            () -> agentWriting);

    private void rememberSelection() {
      actions.register(solveAction(SOLVE));
      selection.select(ELEMENT, DESIGN);
      solves.refresh();
      selection.select(null);
      solves.refresh();
    }

    private SiteAction solveAction(String id) {
      return SiteAction.of(id, "Solve grade", () -> invoked.add(target()))
          .availableWhen(() -> available ? null : "The solver is still loading.");
    }

    private void replaceSolve() {
      actions.remove(SOLVE);
      actions.register(solveAction(SOLVE));
    }

    private ElementSolveWorkflow.Recall recall() {
      var recall = solves.rememberedSolve();
      assertNotNull(recall);
      return recall;
    }

    private void requestRemembered() {
      solves.selectForSolve(recall().intent(), Runnable::run);
      solves.refresh();
    }

    private List<ElementSolveWorkflow.Target> invoked() {
      return List.copyOf(invoked);
    }

    private ElementSolveWorkflow.Target target() {
      return ElementSolveWorkflow.Target.find(language, selection.current(), selection.file());
    }

    @Override
    public ElementSolveWorkflow.Report selectedSolve() {
      onReport.run();
      if (!offered || !ELEMENT.equals(selection.current())) return null;
      var selected = target();
      var standing =
          new SolveStatus(
              ELEMENT,
              reportedAction == null ? SolveStanding.UNAVAILABLE : SolveStanding.NEEDS_SOLVE,
              Optional.ofNullable(catalogReady ? reportedAction : null),
              Optional.empty(),
              Optional.ofNullable(optionAction));
      return new ElementSolveWorkflow.Report(
          standing, reportedAction == null ? null : selected, reportedAction, null, selected);
    }

    @Override
    public String recallUnavailableReason(ElementSolveWorkflow.Target target) {
      return catalogReady ? null : "Loading solve options for grade.";
    }

    @Override
    public boolean selectedElementRead() {
      return read;
    }

    private LanguageServer language() {
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "state" -> LanguageServer.State.READY;
                    case "connectionGeneration" -> connection;
                    case "elementsRevision" -> revision + publications;
                    case "designCheckRevision" -> {
                      onCheckRevision.run();
                      yield revision;
                    }
                    case "designSourceRevision" -> sourceRevision;
                    case "checkingDesign" -> checking;
                    case "designCurrent" -> !checking;
                    case "checkedWithChosenInputs" -> true;
                    case "diagnostics" ->
                        List.of(
                            new LanguageServer.Diagnostic(
                                DESIGN.toString(),
                                0,
                                0,
                                1,
                                1,
                                "AE3005",
                                "Needs solve",
                                "absent",
                                "Needs solve",
                                FindingCells.none(),
                                "",
                                "",
                                ELEMENT,
                                true));
                    case "elementsSnapshot" -> Optional.of("binding");
                    case "retainedTarget" ->
                        checking || !ELEMENT.equals(args[0])
                            ? Optional.empty()
                            : Optional.of(
                                new LanguageServer.ElementKey(
                                    boundFile.toString(), line, 0, "binding"));
                    case "elements" -> {
                      onElements.run();
                      yield List.of(
                          new LanguageServer.Element(
                              ELEMENT,
                              kind,
                              component,
                              boundFile.toString(),
                              line,
                              line + 4,
                              null));
                    }
                    default -> throw new AssertionError(method);
                  });
    }
  }
}
