package org.assemblyengine.studio.workspace;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.FixtureSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.shapes.LevelValidation;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A held Inspector shows the extension's answers for the element it holds, never for the
/// selection: not the selected element's level range or solve state, and not a range that silently
/// drops the extension's check when nothing is selected.
class HeldInspectorExtensionLiveTest {
  private static final Path OTHER = Path.of("other.ae");
  private static final String OTHER_DESIGN =
      """
      earthwork other {
        areas = [{ box = { min = [11, -64, 11] max = [14, -56, 14] } }]
        pads = [{ box = { min = [12, -64, 12] max = [13, -56, 13] } level = -58 }]
        replant = none
      }
      """;
  private static final String SITE_RANGE = "-64 to 8";

  @TempDir Path temporary;

  @Test
  void aHeldEarthworkKeepsItsOwnLevelCheckAndSolveState() throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    Files.writeString(FixtureSite.inAssembly(fixture.site(), OTHER.toString()), OTHER_DESIGN);
    var model = fixture.world();
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(Theme.DARK, model);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      onEdt(view::extensionSession).ready().get(15, SECONDS);
      SwingUtilities.invokeAndWait(
          () -> view.editorPanel().open(EarthworksWorkspaceFixture.WORLD_DESIGN, 1, 1));
      WorkspaceTestSupport.awaitLoaded(view);
      fixture.selectWorldInputs(engine);
      EarthworksWorkspaceFixture.awaitWorldGrade(engine, 60);
      SwingUtilities.invokeAndWait(() -> {
        view.reveal("bay.grade");
        view.dockHost().showPane("inspector");
        view.setSize(1440, 900);
      });
      await(view, "grade's own range and solve state", () -> gradeChecked(view));

      SwingUtilities.invokeAndWait(() -> {
        view.elementInspector().hold();
        assertTrue(view.editorPanel().closeCurrent());
      });
      await(
          view,
          "the held grade with nothing selected",
          () ->
              holdNote(view).equals("Held: bay.grade. Nothing is selected.")
                  && "bay.grade".equals(shown(view))
                  && levelField(view));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(LevelValidation.UNCHECKED, uncheckedNote(view), () -> describe(view));
        assertEquals(SITE_RANGE, range(view), () -> describe(view));
      });

      SwingUtilities.invokeAndWait(() -> view.reveal("bay.other"));
      await(
          view,
          "the held grade with other selected",
          () ->
              holdNote(view).equals("Held: bay.grade. Selected: bay.other.")
                  && "bay.grade".equals(shown(view))
                  && levelField(view));
      // Let the extension read other, whose answers would otherwise reach grade's form.
      await(view, "other's solve state", () -> solveState(view) != null);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("bay.grade", shown(view));
        assertEquals(LevelValidation.UNCHECKED, uncheckedNote(view), () -> describe(view));
        assertEquals(SITE_RANGE, range(view), () -> describe(view));
        assertTrue(!shows(view, "earthworks-solve-state"), () -> describe(view));
      });

      SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
      await(view, "grade's own range and state again", () -> gradeChecked(view));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void await(
      WorkspaceView view, String expected, java.util.function.BooleanSupplier state)
      throws Exception {
    try {
      awaitState(state, expected, 60);
    } catch (AssertionError timeout) {
      throw new AssertionError(timeout.getMessage() + ": " + onEdt(() -> describe(view)), timeout);
    }
  }

  /// The range the extension allows grade's pad, and its solve state, both on show.
  private static boolean gradeChecked(WorkspaceView view) {
    return "bay.grade".equals(shown(view))
        && levelField(view)
        && "-62 to -60".equals(range(view))
        && "Solved".equals(solveState(view))
        && shows(view, "earthworks-solve-state");
  }

  /// The element whose settings the Inspector shows, or null.
  private static String shown(WorkspaceView view) {
    var members = view.elementInspector().currentMembers();
    return members == null ? null : members.members().element().name();
  }

  private static boolean levelField(WorkspaceView view) {
    return named(view.elementInspector(), "field-pads-0-level") != null;
  }

  private static String range(WorkspaceView view) {
    var input = named(view.elementInspector(), "field-pads-0-level");
    var field =
        input == null
            ? null
            : (NumberField) SwingUtilities.getAncestorOfClass(NumberField.class, input);
    return field == null ? null : field.rangeText();
  }

  private static String uncheckedNote(WorkspaceView view) {
    var note = named(view.elementInspector(), "unchecked-pads-0-level");
    return note instanceof JTextComponent text && shows(view, note) ? text.getText() : null;
  }

  private static String solveState(WorkspaceView view) {
    return named(view.elementInspector(), "earthworks-solve-state") instanceof JTextComponent state
        ? state.getText()
        : null;
  }

  private static String holdNote(WorkspaceView view) {
    var note = named(view.elementInspector(), "inspectorHoldNote");
    return note instanceof javax.swing.JLabel label && shows(view, note) ? label.getText() : "";
  }

  private static boolean shows(WorkspaceView view, String name) {
    var component = named(view.elementInspector(), name);
    return component != null && shows(view, component);
  }

  /// Visible all the way up to the Inspector, which a headless run never puts on screen.
  private static boolean shows(WorkspaceView view, Component component) {
    for (var at = component; at != null; at = at.getParent()) {
      if (!at.isVisible()) return false;
      if (at == view.elementInspector()) return true;
    }
    return false;
  }

  private static String describe(WorkspaceView view) {
    return "shown="
        + shown(view)
        + " hold="
        + holdNote(view)
        + " range="
        + range(view)
        + " unchecked="
        + uncheckedNote(view)
        + " state="
        + solveState(view)
        + " stateShows="
        + shows(view, "earthworks-solve-state");
  }
}
