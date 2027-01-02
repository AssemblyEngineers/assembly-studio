package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.JComponent;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.FixtureSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

final class InspectorFormHelpLiveTest {
  private static final Dimension COMPACT = new Dimension(960, 640);
  private static final Dimension NORMAL = new Dimension(1440, 900);
  private static final String FIRST_X = "Landform points Point 1 X";
  private static final ShapeId PATH = new ShapeId("points", -1, null);
  private static final ShapeId FIRST_POINT = new ShapeId("points", 0, null);
  private static final String PAD_LEVEL = "field-pads-0-level";
  private static final String CUT_SLOPE = "field-cut_slope";

  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void hoverAndFocusLeaveOneDescriptionInTheInspector(Theme theme) throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var settings = FixtureSite.inAssembly(fixture.site(), "settings.ae");
    Files.writeString(settings, "settings earthworks {\n  cut_slope = 1/2\n}\n");
    var model = fixture.world();
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(theme, model);
    try {
      openLandform(fixture, engine, view);
      checkLandform(view, theme);
      editRecord(view, theme);
      editAssemblySetting(view, theme, fixture.site().resolve("bay/settings.ae"));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void checkLandform(WorkspaceView view, Theme theme) throws Exception {
    for (var size : List.of(NORMAL, COMPACT)) {
      capturePointHelp(
          view,
          theme,
          size,
          "hover",
          () -> {
            assertTrue(view.shapesForTest().hovered().isEmpty());
            hover(field(view.elementInspector(), FIRST_X));
            assertEquals(PATH, view.shapesForTest().hovered().orElseThrow());
          });
    }
    for (var size : List.of(NORMAL, COMPACT)) {
      capturePointHelp(
          view,
          theme,
          size,
          "focus",
          () -> {
            assertEquals(PATH, view.elementInspector().currentAddress());
            focus(field(view.elementInspector(), FIRST_X));
            assertEquals(FIRST_POINT, view.elementInspector().currentAddress());
          });
    }
  }

  private static void capturePointHelp(
      WorkspaceView view, Theme theme, Dimension size, String state, Runnable interaction)
      throws Exception {
    var image =
        onEdt(() -> {
          view.setSize(size);
          layout(view);
          view.dockHost().showPane("inspector");
          // Each capture starts on the whole path, before the pointer or keyboard reaches a point.
          var shapes = view.shapesForTest();
          shapes.hover(null, shapes);
          shapes.select(PATH, shapes);
          var inspector = view.elementInspector();
          var field = field(inspector, FIRST_X);
          var row = assertInstanceOf(JComponent.class, named(inspector, "shape-points--1-null"));
          var description = assertNoRowDescription(inspector, facts(inspector, "points"));
          var viewport =
              assertInstanceOf(
                  JViewport.class, SwingUtilities.getAncestorOfClass(JViewport.class, field));
          // The footer keeps room for the form's longest help, so showing one moves nothing.
          var tracked = List.of(viewport, viewport.getView(), row, field, help(inspector));
          var before = new ArrayList<Rectangle>();
          var capture =
              ReviewScreenshotTest.capture(
                  view,
                  size,
                  () -> {
                    assertEquals("inspector", view.dockHost().selectedTaskPane());
                    field.scrollRectToVisible(new Rectangle(field.getSize()));
                    before.addAll(tracked.stream().map(Component::getBounds).toList());
                    interaction.run();
                  });
          assertEquals(before, tracked.stream().map(Component::getBounds).toList(), state);
          assertPointHelp(inspector, field, description);
          return capture;
        });
    String mode = size.equals(COMPACT) ? "compact" : "normal";
    ReviewScreenshotTest.writeCapture("inspector-form-help-" + mode + "-" + state, theme, image);
  }

  private static void assertPointHelp(
      ElementInspector inspector, JTextField field, String description) {
    assertFullyVisible(field);
    assertFooterDescription(inspector, description);
    assertTrue(field.isFocusable() && field.isEnabled());
    assertEquals(FIRST_X, field.getAccessibleContext().getAccessibleName());
    assertTrue(field.getAccessibleContext().getAccessibleDescription().startsWith(description));
    assertTrue(field.getToolTipText().replace("<br>", " ").contains(description));
    var y = assertInstanceOf(Prose.class, named(inspector, "source-y-points-0"));
    assertTrue(y.getToolTipText().contains("Y stays as written."));
    assertEquals(y.getToolTipText(), y.getAccessibleContext().getAccessibleDescription());
  }

  private static void editRecord(WorkspaceView view, Theme theme) throws Exception {
    var inspector = view.elementInspector();
    SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
    awaitState(
        () ->
            editable(inspector, PAD_LEVEL)
                && named(inspector, "unchecked-pads-0-level") instanceof Prose note
                && !note.isVisible(),
        "the editable pad level with its reachable range");
    var level = onEdt(() -> field(inspector, PAD_LEVEL));
    ReviewScreenshotTest.shoot(
        "inspector-form-help-record",
        theme,
        view,
        COMPACT,
        () -> {
          view.dockHost().showPane("inspector");
          var description =
              assertNoRowDescription(inspector, facts(inspector, "pads").fields().get("level"));
          level.scrollRectToVisible(new Rectangle(level.getSize()));
          hover(level);
          focus(level);
          assertEquals(new ShapeId("pads", 0, "level"), inspector.currentAddress());
          level.scrollRectToVisible(new Rectangle(level.getSize()));
          assertFullyVisible(level);
          assertFooterDescription(inspector, description);
          assertTrue(level.getAccessibleContext().getAccessibleDescription().contains(description));
          assertTrue(level.getAccessibleContext().getAccessibleDescription().contains("blocks"));
        });
    var source = onEdt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()));
    awaitText(
        source,
        text -> text.contains("level = -61"),
        () -> {
          var input = field(inspector, PAD_LEVEL);
          commit(input, "-61");
          var number =
              assertInstanceOf(NumberField.class, input.getClientProperty("studio.numberField"));
          assertNull(number.invalidMessage());
        },
        "the pad level edit in grade.ae");
  }

  private static void editAssemblySetting(WorkspaceView view, Theme theme, Path settings)
      throws Exception {
    var inspector = view.elementInspector();
    var tabs = onEdt(() -> assertInstanceOf(JTabbedPane.class, named(inspector, "inspectorTabs")));
    SwingUtilities.invokeAndWait(() -> tabs.setSelectedIndex(tabs.indexOfTab("Assembly settings")));
    var site = onEdt(tabs::getSelectedComponent);
    awaitState(() -> editable(site, CUT_SLOPE), "the editable site cut slope");
    var slope = onEdt(() -> field(site, CUT_SLOPE));
    ReviewScreenshotTest.shoot(
        "inspector-form-help-site-settings",
        theme,
        view,
        COMPACT,
        () -> {
          // Assembly settings has no help footer, so a description lives in the field's tooltip and
          // accessible description rather than under its row.
          assertNull(named(site, "description-cut_slope"));
          slope.scrollRectToVisible(new Rectangle(slope.getSize()));
          hover(slope);
          focus(slope);
          assertFullyVisible(slope);
          assertEquals("Cut slope", slope.getAccessibleContext().getAccessibleName());
          var described = slope.getAccessibleContext().getAccessibleDescription();
          assertTrue(described != null && !described.isBlank(), "The slope keeps its description");
          var tip = slope.getToolTipText();
          assertTrue(tip != null && !tip.isBlank(), "The slope keeps its tooltip");
          assertFalse(help(inspector).isVisible());
          assertEquals("1/2", slope.getText());
        });
    SwingUtilities.invokeAndWait(() -> commit(field(site, CUT_SLOPE), "2/3"));
    awaitState(
        () -> editable(site, CUT_SLOPE) && field(site, CUT_SLOPE).getText().equals("2/3"),
        "the committed site cut slope");
    assertTrue(Files.readString(settings).contains("cut_slope = 2/3"));
  }

  private static void openLandform(
      EarthworksWorkspaceFixture fixture, LanguageServerSession engine, WorkspaceView view)
      throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    onEdt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    fixture.selectWorldInputs(engine);
    EarthworksWorkspaceFixture.awaitWorldGrade(engine, 60);
    SwingUtilities.invokeAndWait(() -> {
      view.setSize(NORMAL);
      view.dockHost().showPane("inspector");
      view.reveal("bay.berm");
      view.view3dPane().setMode(ViewMode.PLAN);
    });
    awaitState(() -> named(view.elementInspector(), FIRST_X) != null, "the landform point fields");
  }

  private static JTextField field(Component root, String name) {
    return assertInstanceOf(JTextField.class, named(root, name));
  }

  private static boolean editable(Component root, String name) {
    return named(root, name) instanceof JTextField field && field.isEnabled() && field.isEditable();
  }

  private static Prose help(ElementInspector inspector) {
    return assertInstanceOf(Prose.class, named(inspector, "inspectorSettingHelp"));
  }

  private static WorkspaceClient.MemberFacts facts(ElementInspector inspector, String name) {
    return inspector.currentMembers().members().presentation().get(name);
  }

  /// A description is not printed under its row. The footer may still show it from an earlier
  /// hover, so only the footer may carry it.
  private static String assertNoRowDescription(
      ElementInspector inspector, WorkspaceClient.MemberFacts facts) {
    var description = facts.description().orElseThrow();
    var notes = new ArrayList<Prose>();
    collectNotes(inspector, description, notes);
    notes.remove(help(inspector));
    assertEquals(List.of(), notes, description);
    return description;
  }

  /// Hover or focus shows the row's description once, in the Inspector's footer, whole.
  private static void assertFooterDescription(ElementInspector inspector, String description) {
    var help = help(inspector);
    var notes = new ArrayList<Prose>();
    collectNotes(inspector, description, notes);
    assertEquals(List.of(help), notes, help::getText);
    assertEquals(help.getText().indexOf(description), help.getText().lastIndexOf(description));
    assertReadable(help);
  }

  private static void collectNotes(Component component, String description, List<Prose> notes) {
    if (!component.isVisible()) return;
    if (component instanceof Prose prose && prose.getText().contains(description)) notes.add(prose);
    if (component instanceof Container parent)
      for (var child : parent.getComponents()) collectNotes(child, description, notes);
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container parent)
      for (var child : parent.getComponents()) layout(child);
  }

  private static void assertFullyVisible(JComponent component) {
    assertTrue(component.getWidth() > 0 && component.getHeight() > 0, component::getName);
    assertEquals(
        new Rectangle(component.getSize()), component.getVisibleRect(), component::getName);
  }

  private static void assertReadable(Prose note) {
    assertFullyVisible(note);
    try {
      var end = note.modelToView2D(note.getText().length());
      assertTrue(
          end.getMaxX() <= note.getWidth() && end.getMaxY() <= note.getHeight(), note::getText);
    } catch (BadLocationException impossible) {
      throw new AssertionError(impossible);
    }
  }

  private static void commit(JTextField field, String value) {
    field.setText(value);
    field.postActionEvent();
  }

  private static void hover(Component field) {
    field.dispatchEvent(new MouseEvent(field, MouseEvent.MOUSE_ENTERED, 0, 0, 1, 1, 0, false));
  }

  private static void focus(Component field) {
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .redispatchEvent(
            field,
            new FocusEvent(
                field, FocusEvent.FOCUS_GAINED, false, null, FocusEvent.Cause.TRAVERSAL_FORWARD));
  }
}
