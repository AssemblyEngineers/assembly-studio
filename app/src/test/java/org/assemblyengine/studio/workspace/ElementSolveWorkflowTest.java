package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import org.assemblyengine.studio.lsp.LanguageServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ElementSolveWorkflowTest {
  private static final String ELEMENT = "grade";
  private static final String SOLVE = "extension.example.action.solve";
  private static final String OTHER_SOLVER = "extension.example.action.other-solve";
  private static final Path DESIGN = Path.of("grade.ae");
  private static final Path OTHER = Path.of("other.ae");
  private static final ElementSolveWorkflow.Target TARGET =
      new ElementSolveWorkflow.Target(ELEMENT, DESIGN, "example", "earthwork", 1);

  @Test
  void recallsTheSelectionAndWaitsForItsCheckAndSolver() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      assertNull(site.solves.rememberedTarget());
      site.rememberSelection();
      site.revision++;
      site.checking = true;
      site.available = false;
      assertEquals(TARGET, site.solves.rememberedTarget());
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
      site.solves.refresh();
      site.solves.refresh();
    });
    assertEquals(List.of(TARGET), edt(site::invoked));
    SwingUtilities.invokeAndWait(site.solves::refresh);
    assertEquals(List.of(TARGET), edt(site::invoked));
  }

  @Test
  void anUnavailableStandingDoesNotBecomeARecallTarget() throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.reportedAction = null;
      site.selection.select(ELEMENT, DESIGN);
      assertEquals(SolveStanding.UNAVAILABLE, site.solves.refresh().state());
      site.selection.select(null);
      site.solves.refresh();
      assertNull(site.solves.rememberedTarget());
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
    assertEquals(List.of(TARGET), edt(site::invoked));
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
    KIND
  }

  @ParameterizedTest
  @EnumSource(ChangedOwner.class)
  void aRecalledSolveCannotAcquireAReplacementDeclaration(ChangedOwner change) throws Exception {
    var site = new Site();
    SwingUtilities.invokeAndWait(() -> {
      site.rememberSelection();
      var remembered = site.solves.rememberedTarget();
      assertEquals(TARGET, remembered);
      switch (change) {
        case CONNECTION -> site.connection++;
        case COMPONENT -> site.component = "other";
        case KIND -> site.kind = "cells";
      }
      assertNull(site.solves.rememberedTarget());
      site.solves.selectForSolve(remembered);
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
      site.solves.selectForSolve(TARGET);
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
    assertEquals(List.of(TARGET), edt(site::invoked));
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

  private static final class Site {
    private final ElementSelection selection = new ElementSelection();
    private final SiteActions actions = new SiteActions();
    private final List<ElementSolveWorkflow.Target> invoked = new ArrayList<>();
    private long connection = 1;
    private long revision = 1;
    private long publications;
    private long sourceRevision = 1;
    private String component = "example";
    private String kind = "earthwork";
    private boolean checking;
    private boolean available = true;
    private boolean offered = true;
    private boolean agentWriting;
    private String reportedAction = SOLVE;
    private Runnable onReport = () -> {};
    private Runnable onElements = () -> {};
    private Runnable onCheckRevision = () -> {};
    private final ElementSolveWorkflow solves =
        new ElementSolveWorkflow(
            language(), selection, actions, this::standing, () -> agentWriting);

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

    private void requestRemembered() {
      solves.selectForSolve(solves.rememberedTarget());
      solves.refresh();
    }

    private List<ElementSolveWorkflow.Target> invoked() {
      return List.copyOf(invoked);
    }

    private ElementSolveWorkflow.Target target() {
      return new ElementSolveWorkflow.Target(
          selection.current(), selection.file(), component, kind, connection);
    }

    private SolveStatus standing() {
      onReport.run();
      return offered && ELEMENT.equals(selection.current())
          ? new SolveStatus(
              ELEMENT,
              reportedAction == null ? SolveStanding.UNAVAILABLE : SolveStanding.NEEDS_SOLVE,
              Optional.ofNullable(reportedAction),
              Optional.empty(),
              Optional.empty())
          : null;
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
                    case "elements" -> {
                      onElements.run();
                      yield List.of(element(DESIGN), element(OTHER));
                    }
                    default -> throw new AssertionError(method);
                  });
    }

    private LanguageServer.Element element(Path file) {
      return new LanguageServer.Element(ELEMENT, kind, component, file.toString(), 0, 4, null);
    }
  }
}
