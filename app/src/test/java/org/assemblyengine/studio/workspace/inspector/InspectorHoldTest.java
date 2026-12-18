package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;

/// A held Inspector keeps its element through everything but a deliberate pick.
class InspectorHoldTest {
  private static final Element GRADE =
      new Element("grade", "cells", "kernel", "grade.ae", 0, 0, null);
  private static final Element PAD = new Element("pad", "cells", "kernel", "pad.ae", 0, 0, null);

  private final List<Element> elements = new ArrayList<>(List.of(GRADE, PAD));
  private final ElementSelection selection = new ElementSelection();
  private final List<String> commands = new ArrayList<>();

  @Test
  void caretMovesAndAClearedSelectionLeaveAHeldElement() throws Exception {
    onEdt(inspector -> {
      selection.select("grade", Path.of("grade.ae"));
      inspector.hold();
      selection.select("pad", Path.of("pad.ae"));
      assertEquals("grade", shownName(inspector));
      assertEquals("Held: grade. Selected: pad.", text(inspector, "inspectorHoldNote"));
      selection.select(null);
      assertEquals("grade", shownName(inspector));
      assertEquals("Held: grade. Nothing is selected.", text(inspector, "inspectorHoldNote"));
      assertFalse(inspector.following());
    });
  }

  @Test
  void aPickReplacesTheHeldElementEvenWhenItIsAlreadySelected() throws Exception {
    onEdt(inspector -> {
      selection.select("grade", Path.of("grade.ae"));
      inspector.hold();
      selection.select("pad", Path.of("pad.ae"));
      selection.select("pad", Path.of("pad.ae"), ElementSelection.Origin.PICKED);
      assertEquals("pad", shownName(inspector));
      assertEquals("Held: pad.", text(inspector, "inspectorHoldNote"));
      assertEquals(Optional.of("pad"), inspector.heldElement());
    });
  }

  @Test
  void followingShowsTheCurrentSelectionAtOnce() throws Exception {
    onEdt(inspector -> {
      selection.select("grade", Path.of("grade.ae"));
      inspector.hold();
      selection.select("pad", Path.of("pad.ae"));
      inspector.follow();
      assertTrue(inspector.following());
      assertEquals("pad", shownName(inspector));
      assertFalse(find(inspector, "inspectorHold").isVisible());
      selection.select("grade", Path.of("grade.ae"));
      assertEquals("grade", shownName(inspector));
    });
  }

  @Test
  void aHeldElementThatLeavesTheDesignIsReportedAndNotExchanged() throws Exception {
    onEdt(inspector -> {
      selection.select("grade", Path.of("grade.ae"));
      inspector.hold();
      selection.select("pad", Path.of("pad.ae"));
      elements.remove(GRADE);
      inspector.refresh();
      assertEquals("grade", shownName(inspector));
      var problem = find(inspector, "inspectorHoldProblem");
      assertTrue(problem.isVisible());
      assertTrue(
          ((JTextComponent) problem).getText().startsWith("Studio can’t find grade in the design."),
          ((JTextComponent) problem).getText());
      elements.add(GRADE);
      inspector.refresh();
      assertFalse(find(inspector, "inspectorHoldProblem").isVisible());
      assertEquals("grade", shownName(inspector));
    });
  }

  @Test
  void aPanePinnedWithNothingShownHoldsTheFirstElementItShows() throws Exception {
    onEdt(inspector -> {
      inspector.hold();
      assertEquals(InspectorHold.WAITING, inspector.holdState());
      assertEquals(
          "Pinned. The Inspector keeps the next element it shows.",
          text(inspector, "inspectorHoldNote"));
      selection.select("grade", Path.of("grade.ae"));
      assertEquals(
          new InspectorHold.Holding(new ElementSelection.Pick("grade", Path.of("grade.ae"))),
          inspector.holdState());
      selection.select("pad", Path.of("pad.ae"));
      assertEquals("grade", shownName(inspector));
      assertEquals("Held: grade. Selected: pad.", text(inspector, "inspectorHoldNote"));
    });
  }

  /// The window keeps its own state for what the pane shows, so it hears of a new held subject only
  /// when the element changes, not when a pick or a return to the selection keeps the same one.
  @Test
  void theHostHearsOfAHeldSubjectOnlyWhenItBecomesAnotherElement() throws Exception {
    onEdt(inspector -> {
      var changes = new ArrayList<String>();
      inspector.onHeldSubjectChanged(() -> changes.add(shownName(inspector)));
      selection.select("grade", Path.of("grade.ae"));
      inspector.hold();
      selection.select("grade", Path.of("grade.ae"), ElementSelection.Origin.PICKED);
      assertEquals(List.of(), changes);
      selection.select("pad", Path.of("pad.ae"), ElementSelection.Origin.PICKED);
      assertEquals(List.of("pad"), changes);
      selection.select("grade", Path.of("grade.ae"));
      inspector.follow();
      assertEquals(List.of("pad", "grade"), changes);
      inspector.hold();
      inspector.follow();
      assertEquals(List.of("pad", "grade"), changes);
    });
  }

  @Test
  void aMissingElementSaysWhatCanHaveHappenedToIt() throws Exception {
    onEdt(inspector -> {
      selection.select("grade", Path.of("grade.ae"));
      inspector.hold();
      elements.remove(GRADE);
      inspector.refresh();
      assertEquals(
          "Studio can’t find grade in the design. It may have been renamed or removed."
              + " Follow the selection to show another element.",
          ((JTextComponent) find(inspector, "inspectorHoldProblem")).getText());
      assertTrue(((InspectorHold.Holding) inspector.holdState()).missing());
    });
  }

  /// The hold says what to do next, so it offers that command where a keyboard user reaches it.
  @Test
  void aHeldElementOffersToFollowTheSelection() throws Exception {
    onEdt(inspector -> {
      selection.select("grade", Path.of("grade.ae"));
      assertFalse(find(inspector, "inspectorHold").isVisible());
      inspector.hold();
      selection.select("pad", Path.of("pad.ae"));
      var follow = (JButton) find(inspector, "inspectorFollowSelection");
      assertTrue(follow != null && follow.isVisible() && follow.isEnabled());
      assertTrue(follow.isFocusable());
      assertEquals("Follow selection", follow.getText());
      assertEquals("view.inspector-follow", follow.getClientProperty("studio.actionId"));
      follow.doClick(0);
      assertEquals(List.of("view.inspector-follow"), commands);
    });
  }

  /// A module's section can only read the selection, so it describes the selected element and shows
  /// only while that is the element on show.
  @Test
  void extensionSectionsShowOnlyWhileTheSelectedElementIsShown() throws Exception {
    onEdt(inspector -> {
      var state = new JLabel("Solved");
      var repair = new JLabel("Solve again");
      inspector.extensionSection("state", "fixture.grades", "Solve", state, true);
      inspector.extensionSection("repair", "fixture.grades", "Repair", repair, false, true);
      selection.select("grade", Path.of("grade.ae"));
      assertTrue(shows(inspector, "extension-inspector-state"));
      inspector.hold();
      assertTrue(shows(inspector, "extension-inspector-state"));
      selection.select("pad", Path.of("pad.ae"));
      assertFalse(shows(inspector, "extension-inspector-state"));
      assertFalse(shows(inspector, "extension-inspector-repair"));
      selection.select(null);
      assertFalse(shows(inspector, "extension-inspector-state"));
      selection.select("grade", Path.of("grade.ae"));
      assertTrue(shows(inspector, "extension-inspector-state"));
      selection.select("pad", Path.of("pad.ae"));
      inspector.follow();
      assertEquals("pad", shownName(inspector));
      assertTrue(shows(inspector, "extension-inspector-state"));
    });
  }

  private static boolean shows(ElementInspector inspector, String name) {
    var component = find(inspector, name);
    if (component == null) return false;
    for (var at = component; at != inspector; at = at.getParent())
      if (at == null || !at.isVisible()) return false;
    return true;
  }

  private interface Check {
    void run(ElementInspector inspector) throws Exception;
  }

  private void onEdt(Check check) throws Exception {
    var failure = new Exception[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var inspector =
          new ElementInspector(
              languageServer(), new SchematicView(), selection, null, null, commands::add);
      try {
        check.run(inspector);
      } catch (Exception | AssertionError thrown) {
        failure[0] = thrown instanceof Exception e ? e : new Exception(thrown);
      } finally {
        inspector.dispose();
      }
    });
    if (failure[0] != null) throw failure[0];
  }

  private static String shownName(ElementInspector inspector) {
    return inspector.shownElement();
  }

  private static String text(ElementInspector inspector, String name) {
    return ((JLabel) find(inspector, name)).getAccessibleContext().getAccessibleName();
  }

  private static Component find(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private LanguageServer languageServer() {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "elementsSnapshot" -> Optional.empty();
                  case "connectionGeneration", "elementsRevision", "designCheckRevision" -> 0L;
                  case "fileVersions" -> Map.of("grade.ae", 1, "pad.ae", 1);
                  case "checkingDesign" -> false;
                  case "elements" -> List.copyOf(elements);
                  case "components" ->
                      List.of(new LanguageServer.Component("kernel", "1.0", "kernel"));
                  case "elementCells" -> Optional.empty();
                  case "diagnostics" -> List.of();
                  case "toString" -> "test language server";
                  default -> throw new AssertionError("Unexpected language server call: " + method);
                });
  }
}
