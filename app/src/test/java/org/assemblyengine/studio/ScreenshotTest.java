package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.HelpDialogs;
import org.assemblyengine.studio.actions.SettingsDialog;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.demo.DemoChanges;
import org.assemblyengine.studio.demo.DemoScene;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.forms.EarthworkFixture;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.lsp.LanguageServer.State;
import org.assemblyengine.studio.review.ChangeTree;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.settings.StudioPreferences.RecentSite;
import org.assemblyengine.studio.shell.WelcomePanel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.kit.FormRow;
import org.assemblyengine.studio.ui.kit.ValueSource;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.CutRegion;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.View3dPaneTest;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.HoldAndMoveExamples;
import org.assemblyengine.studio.workspace.WorkspaceView;
import org.assemblyengine.studio.workspace.inspector.ElementInspectorTest;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/// Paints each demo screen in each theme into `build/screenshots`, with no window, so a visual
/// change can be looked at in all three themes.
///
/// Captures check populated editors and minimum editor width as well as nonblank painting. Visual
/// fidelity and native interaction still require review.
class ScreenshotTest {
  @TempDir Path temporary;
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
  private static final Path DEMO_SITE = ROOT.resolve("demo/sites/neotrains-east");

  private static final int WIDTH = 1440;
  private static final int HEIGHT = 900;
  private static final Dimension MINIMUM = new Dimension(960, 640);

  // Sampling every seventh pixel keeps the blank-screen check cheap and still sees any content.
  private static final int SAMPLE_STEP = 7;
  private static final int MIN_DISTINCT_COLORS = 8;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void inspectorFormEarthwork(Theme theme) throws Exception {
    for (var size : List.of(new Dimension(420, 280), new Dimension(1540, 820))) {
      for (String state :
          List.of(
              "summary",
              "inline",
              "picker",
              "override",
              "empty",
              "locked",
              "hover",
              "focus",
              "help")) {
        shoot(
            "inspector-form-" + state + "-" + size.width,
            theme,
            screens -> ElementInspectorTest.earthworkExample(state),
            0,
            panel -> prepareEarthworkForm(panel, state, size.width),
            size);
      }
    }
  }

  private static void prepareEarthworkForm(JComponent panel, String state, int width) {
    assertInstanceOf(MemberForm.class, named(panel, "memberForm"), "Earthwork members loaded");
    switch (state) {
      case "inline" -> assertInlineCoordinates(panel);
      case "picker" -> checkLongPickerDescription(panel);
      case "override" -> {
        clickInspectorControl(panel, named(panel, "addSetting"));
        ((JTextField) named(panel, "settingSearch")).setText("bench interval");
        layout(panel);
        verifyOverrideTag((JList<?>) named(panel, "unsetSettings"));
      }
      case "empty" -> {
        var slope = (JTextField) named(panel, "field-cut_slope");
        assertEquals("1/4", slope.getText(), "The default is shown in the field.");
      }
      case "locked" -> assertNull(named(panel, "pick-pads-0"));
      case "help" -> checkPointHelpOnHover(panel);
      case "hover" -> checkPadActivation(panel, ScreenshotTest::hover);
      case "focus" -> checkPadActivation(panel, ScreenshotTest::focus);
      case "summary" -> {
        assertEarthworkColumns(panel, width);
        assertSummaryControlsFit(panel);
      }
      default -> throw new AssertionError("Unknown inspector state: " + state);
    }
  }

  private static void checkPadActivation(JComponent panel, Consumer<Component> activate) {
    var pad = assertInstanceOf(JComponent.class, named(panel, "shape-pads-0-box"));
    var summary = assertInstanceOf(JComponent.class, named(pad, "shape-facts-pads-0"));
    var remove = assertInstanceOf(JButton.class, named(pad, "remove-pads-0"));
    for (int pass = 0; pass < 6; pass++) layout(panel);
    assertFalse(remove.isVisible(), "Remove starts quiet on the inactive pad");
    pad.scrollRectToVisible(new Rectangle(pad.getSize()));
    var rowBounds = pad.getBounds();
    var summaryBounds = summary.getBounds();
    activate.accept(pad);
    layout(panel);
    assertTrue(remove.isVisible(), "Remove becomes available on the active pad");
    assertEquals(rowBounds, pad.getBounds(), "Revealing Remove preserves the row layout");
    assertEquals(
        summaryBounds, summary.getBounds(), "Revealing Remove preserves the summary layout");
    assertEquals(
        new Rectangle(pad.getSize()), pad.getVisibleRect(), "The whole pad can scroll into view");
    assertTrue(remove.isFocusable() && remove.isEnabled());
    assertEquals("inspector.removeRow", remove.getInputMap().get(KeyStroke.getKeyStroke("DELETE")));
    assertEquals(
        new Rectangle(remove.getSize()), remove.getVisibleRect(), "Remove fits in the dock");
  }

  private static void focus(Component component) {
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .redispatchEvent(
            component,
            new FocusEvent(
                component,
                FocusEvent.FOCUS_GAINED,
                false,
                null,
                FocusEvent.Cause.TRAVERSAL_FORWARD));
  }

  private static void assertInlineCoordinates(JComponent panel) {
    for (String control : List.of("Area 1 Max X", "field-pads-0-level")) {
      var component = (JComponent) named(panel, control);
      assertNotNull(component, control);
      assertTrue(component.getWidth() > 0, control);
    }
  }

  private static void checkLongPickerDescription(JComponent panel) {
    clickInspectorControl(panel, named(panel, "addSetting"));
    layout(panel);
    var list = (JList<?>) named(panel, "unsetSettings");
    assertEquals(13, list.getModel().getSize());
    ((JTextField) named(panel, "settingSearch")).setText("must leave");
    layout(panel);
    assertEquals(1, list.getModel().getSize());
    var description = pickerDescription(list);
    assertEquals(EarthworkFixture.KEEP_HELP, description.getText());
    assertEquals(145, description.getText().length());
    try {
      var end = description.modelToView2D(description.getText().length());
      assertTrue(end.getMaxY() <= description.getHeight(), "The last word fits");
      assertTrue(end.getY() > 0, "The description wraps in the row");
    } catch (BadLocationException impossible) {
      throw new AssertionError(impossible);
    }
  }

  private static void checkPointHelpOnHover(JComponent panel) {
    var row = assertInstanceOf(JComponent.class, named(panel, "shape-points--1-null"));
    var pointX = assertInstanceOf(JTextField.class, named(row, "Points Point 3 X"));
    var pointZ = assertInstanceOf(JTextField.class, named(row, "Points Point 3 Z"));
    assertNull(named(row, "Points Point 3 Y"), "A landform keeps Y as written");
    var note = assertInstanceOf(Prose.class, named(panel, "description-points"));
    var footer = assertInstanceOf(Prose.class, named(panel, "inspectorSettingHelp"));
    var viewport =
        assertInstanceOf(JViewport.class, SwingUtilities.getAncestorOfClass(JViewport.class, row));
    var summary = assertInstanceOf(JComponent.class, named(row, "shape-facts-points--1"));
    for (int pass = 0; pass < 6; pass++) layout(panel);
    var tracked = List.of(viewport, row, summary, pointX, pointZ, note, footer);
    var bounds = tracked.stream().map(Component::getBounds).toList();

    var visible = SwingUtilities.convertRectangle(pointZ, new Rectangle(pointZ.getSize()), pointX);
    pointX.scrollRectToVisible(new Rectangle(pointX.getSize()).union(visible));
    assertEquals(new Rectangle(pointX.getSize()), pointX.getVisibleRect());
    assertEquals(new Rectangle(pointZ.getSize()), pointZ.getVisibleRect());
    assertTrue(pointX.getWidth() >= pointX.getMinimumSize().width);
    assertTrue(pointZ.getWidth() >= pointZ.getMinimumSize().width);
    assertEquals(0, visible.y, "Point coordinates stay inline");
    var center =
        SwingUtilities.convertPoint(pointX, pointX.getWidth() / 2, pointX.getHeight() / 2, panel);
    assertEquals(pointX, SwingUtilities.getDeepestComponentAt(panel, center.x, center.y));
    hover(pointX);
    layout(panel);
    assertEquals(
        bounds,
        tracked.stream().map(Component::getBounds).toList(),
        "Hover preserves the form and viewport geometry");

    String help = EarthworkFixture.POINTS_HELP;
    assertEquals(help, row.getAccessibleContext().getAccessibleDescription());
    assertTrue(pointX.getAccessibleContext().getAccessibleDescription().startsWith(help));
    assertTrue(pointX.getToolTipText().replace("<br>", " ").contains(help));
    assertTrue(footer.getText().isBlank(), "The inline description is shown only once");
    assertNull(footer.getToolTipText());
    var page = assertInstanceOf(JComponent.class, viewport.getView());
    var paragraph = SwingUtilities.convertRectangle(note, new Rectangle(note.getSize()), page);
    page.scrollRectToVisible(paragraph);
    assertTrue(
        viewport.getViewRect().contains(paragraph),
        () ->
            paragraph
                + " fits in the scrollable Inspector at "
                + viewport.getViewRect()
                + " (page "
                + page.getSize()
                + ", preferred "
                + page.getPreferredSize()
                + ")");
    assertPointDescriptionFits(note);
    assertEquals(new Rectangle(pointX.getSize()), pointX.getVisibleRect());
    assertEquals(new Rectangle(pointZ.getSize()), pointZ.getVisibleRect());
  }

  private static void assertPointDescriptionFits(Prose note) {
    assertEquals(EarthworkFixture.POINTS_HELP, note.getText());
    assertEquals(note.getText(), note.getAccessibleContext().getAccessibleName());
    assertTrue(note.getWidth() > 0 && note.getHeight() > 0);
    assertEquals(
        new Rectangle(note.getSize()), note.getVisibleRect(), "The note can scroll into view");
    try {
      var end = note.modelToView2D(note.getText().length());
      assertTrue(
          end.getMaxX() <= note.getWidth() && end.getMaxY() <= note.getHeight(),
          "The final word fits inside the note");
    } catch (BadLocationException impossible) {
      throw new AssertionError(impossible);
    }
  }

  private static void hover(Component component) {
    component.dispatchEvent(
        new MouseEvent(component, MouseEvent.MOUSE_ENTERED, 0, 0, 0, 0, 0, false));
  }

  private static void assertEarthworkColumns(JComponent panel, int width) {
    layout(panel);
    var slope = named(panel, "field-cut_slope");
    var limit = (JComponent) named(panel, "field-max_change");
    var lastRowControl = named(panel, "field-pads-0-level");
    int sx = SwingUtilities.convertPoint(slope, 0, 0, panel).x;
    int lx = SwingUtilities.convertPoint(limit, 0, 0, panel).x;
    int end = SwingUtilities.convertPoint(lastRowControl, lastRowControl.getWidth(), 0, panel).x;
    assertTrue(end <= panel.getWidth(), "The dock keeps the last coordinate field visible");
    if (width == 420) assertTrue(sx < end && lx < end, "Docked groups stack");
    else assertTrue(end < lx && lx < sx, "Wide groups flow across three columns");
  }

  private static void assertSummaryControlsFit(JComponent panel) {
    for (String control : List.of("add-areas", "add-pads", "field-pads-0-level")) {
      var component = (JComponent) named(panel, control);
      assertTrue(component != null, control);
      assertTrue(component.getWidth() > 0, control);
      assertTrue(component.getWidth() >= component.getPreferredSize().width, control);
    }
    var earthworks = (JComponent) named(panel, "extension-inspector-earthworks-form-fixture");
    assertTrue(earthworks.getVisibleRect().height >= earthworks.getHeight());
    var name = named(panel, "inspectorElementName");
    assertTrue(name.getWidth() >= name.getPreferredSize().width, "The name fits the dock");
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void inspectorDensityFitsNarrowViewports(Theme theme) throws Exception {
    for (int width : List.of(300, 340, 420, 540)) {
      shoot(
          "inspector-density-" + width,
          theme,
          screens -> ElementInspectorTest.earthworkExample("density"),
          0,
          panel -> {
            layout(panel);
            var form = (JComponent) named(panel, "memberForm");
            var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, form);
            assertWithinViewport(viewport, viewport);
            assertSettingColumns(
                form, width, "cut_slope", "fill_slope", "bench_every", "bench_width");
            assertSettingColumns(form, width, "vegetation_to_clear", "replanting");
            for (String member :
                List.of("fill_slope", "bench_every", "bench_width", "vegetation_to_clear")) {
              var editor = (JComponent) named(form, "field-" + member);
              var valueSource = (ValueSource) named(form, "source-" + member + "--1-null");
              Assertions.assertEquals(ValueSource.Source.SITE, valueSource.source(), member);
              int editorY = SwingUtilities.convertPoint(editor, 0, 0, form).y;
              int sourceY = SwingUtilities.convertPoint(valueSource, 0, 0, form).y;
              if (member.equals("vegetation_to_clear")) {
                assertTrue(
                    sourceY + valueSource.getHeight() <= editorY,
                    "Source fits above the full-width choice");
              } else {
                assertTrue(
                    editorY < sourceY + valueSource.getHeight()
                        && sourceY < editorY + editor.getHeight(),
                    member + " and its source stay inline");
              }
              assertTrue(valueSource.getWidth() >= valueSource.getPreferredSize().width);
            }
            var valueSource = (ValueSource) named(form, "source-cut_slope--1-null");
            Assertions.assertEquals(ValueSource.Source.HERE, valueSource.source());
            var reset =
                Arrays.stream(valueSource.getComponents())
                    .filter(JButton.class::isInstance)
                    .map(JButton.class::cast)
                    .findFirst()
                    .orElseThrow();
            var resetName = reset.getAccessibleContext().getAccessibleName();
            assertTrue(resetName.startsWith("Reset to site value "), resetName);
            assertTrue(
                "inspector.resetToSite".equals(reset.getActionCommand()), reset.getActionCommand());
            assertTrue(reset.getWidth() >= reset.getPreferredSize().width);
            var remove = (JButton) named(form, "remove-replanting--1");
            Assertions.assertEquals("Remove", remove.getText());
            assertTrue(remove.getWidth() >= remove.getPreferredSize().width);
          },
          new Dimension(width, 800));
    }
  }

  private static void assertSettingColumns(
      Container form, int width, String first, String... others) {
    assertSettingRow(form, width, first);
    for (String member : others) assertSettingRow(form, width, member);
  }

  private static void assertSettingRow(Container form, int width, String member) {
    var field = (JComponent) named(form, "field-" + member);
    FormRow row = null;
    for (var parent = field.getParent(); parent != null; parent = parent.getParent())
      if (parent instanceof FormRow formRow) {
        row = formRow;
        break;
      }
    Assertions.assertNotNull(row, member + " has a form row");
    var label = row.label();
    var labelPosition = SwingUtilities.convertPoint(label, 0, 0, row);
    var fieldPosition = SwingUtilities.convertPoint(field, 0, 0, row);
    if (member.equals("vegetation_to_clear") || member.equals("replanting")) {
      assertTrue(
          labelPosition.y + label.getHeight() <= fieldPosition.y,
          member + " label clears the choice at " + width);
      assertTrue(
          fieldPosition.x <= labelPosition.x
              && field.getWidth() >= row.getWidth() - row.getInsets().left - row.getInsets().right,
          member + " uses the row width for the choice and description at " + width);
      assertTrue(
          field.getHeight() >= field.getPreferredSize().height,
          member + " retains its description at " + width);
      return;
    }
    assertTrue(
        labelPosition.x + label.getWidth() <= fieldPosition.x,
        member + " label precedes its field at " + width);
    assertTrue(
        labelPosition.y < fieldPosition.y + field.getHeight()
            && fieldPosition.y < labelPosition.y + label.getHeight(),
        member + " label stays in its field row");
  }

  private static void assertWithinViewport(Container parent, JViewport viewport) {
    for (var child : parent.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JComponent control && !control.getBounds().isEmpty()) {
        var bounds = SwingUtilities.convertRectangle(parent, child.getBounds(), viewport);
        assertTrue(
            bounds.x >= 0 && bounds.getMaxX() <= viewport.getWidth(),
            () ->
                child.getClass().getSimpleName()
                    + " "
                    + child.getName()
                    + " at "
                    + bounds
                    + " overflows a viewport "
                    + viewport.getWidth()
                    + " pixels wide");
      }
      if (child instanceof Container nested) assertWithinViewport(nested, viewport);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void inspectorFixedHeader(Theme theme) throws Exception {
    for (var size :
        List.of(new Dimension(420, 280), new Dimension(340, 800), new Dimension(300, 800))) {
      inspectorFixedHeaderAt(theme, size);
    }
  }

  private void inspectorFixedHeaderAt(Theme theme, Dimension size) throws Exception {
    for (var state :
        size.width == 300
            ? List.of("box", "pad", "points")
            : List.of("none", "box", "pad", "points", "stop", "override")) {
      shoot(
          "inspector-header-" + state + "-" + size.width,
          theme,
          screens -> ElementInspectorTest.earthworkExample("strip-" + state),
          0,
          panel -> checkFixedHeader(panel, state, size.width),
          size);
    }
  }

  private static void checkFixedHeader(JComponent panel, String state, int width) {
    layout(panel);
    var fixed = (JComponent) named(panel, "inspectorFixedRegion");
    var selectedRegion = (JComponent) named(fixed, "inspectorSelectedRegion");
    assertEquals(StudioTheme.color("surface-panel"), selectedRegion.getBackground());
    var strip = (JComponent) named(fixed, "inspectorSelectionStrip");
    if (state.equals("none")) {
      assertTrue(strip.isVisible());
      return;
    }
    assertFalse(strip.isVisible(), state);
    assertSelectedHeader(fixed);
    switch (state) {
      case "box" -> {} // Its selection only exercises the common fixed header.
      case "points" -> {
        if (width <= 340) {
          assertShapeSummaryWrapped((JComponent) named(panel, "shape-facts-points--1"));
        }
      }
      case "pad" -> assertPadRowControls(panel);
      case "stop" -> {
        assertPadRowControls(panel);
        assertStopStaysInFixedHeader(panel, fixed, strip, width);
      }
      case "override" -> assertResetCanScrollIntoView(panel);
      default -> throw new AssertionError("Unknown inspector header state: " + state);
    }
  }

  private static void assertSelectedHeader(JComponent fixed) {
    var name = (JLabel) named(fixed, "inspectorElementName");
    var source = (JLabel) named(fixed, "inspectorElementSource");
    var solveState = (JComponent) named(fixed, "inspectorStateLine");
    assertTrue(name.isVisible() && !name.getText().isBlank());
    assertTrue(source.isVisible() && source.getText().contains("grade.ae:"));
    assertTrue(solveState.isVisible() && solveState.getComponentCount() > 0);
  }

  private static void assertPadRowControls(JComponent panel) {
    var areaRemove = named(panel, "remove-areas-0");
    assertFalse(areaRemove.isVisible(), "Remove is quiet away from the current row");
    assertTrue(named(panel, "remove-pads-0").isVisible());
    assertTrue(named(panel, "pick-pads-0") == null && named(panel, "height-pads-0") == null);
  }

  private static void assertStopStaysInFixedHeader(
      JComponent panel, JComponent fixed, JComponent strip, int width) {
    var message = (JComponent) named(fixed, "inspectorMessage");
    var form = named(panel, "memberForm");
    assertTrue(named(strip, "selection-pickLevel") == null);
    assertEquals("Pick pad level", ((JButton) named(message, "designMessageAction")).getText());
    assertTrue(message.getHeight() > 0 && message.getHeight() == message.getVisibleRect().height);
    assertTrue(SwingUtilities.isDescendingFrom(message, fixed));
    var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, form);
    var before = SwingUtilities.convertPoint(message, 0, 0, panel);
    int scroll = viewport.getViewSize().height - viewport.getExtentSize().height;
    if (width == 420) assertTrue(scroll > 0);
    if (scroll > 0) {
      viewport.setViewPosition(new Point(0, scroll));
      layout(panel);
      assertTrue(viewport.getViewPosition().y > 0);
      assertEquals(before, SwingUtilities.convertPoint(message, 0, 0, panel));
      viewport.setViewPosition(new Point());
    }
  }

  private static void assertResetCanScrollIntoView(JComponent panel) {
    var valueSource = (ValueSource) named(panel, "source-cut_slope--1-null");
    var reset =
        Arrays.stream(valueSource.getComponents())
            .filter(JButton.class::isInstance)
            .map(JButton.class::cast)
            .findFirst()
            .orElseThrow();
    var resetName = reset.getAccessibleContext().getAccessibleName();
    assertTrue(resetName.startsWith("Reset to site value "), resetName);
    assertEquals("inspector.resetToSite", reset.getActionCommand());
    reset.scrollRectToVisible(new Rectangle(reset.getSize()));
    layout(panel);
    assertEquals(reset.getSize(), reset.getVisibleRect().getSize());
  }

  private static void assertShapeSummaryWrapped(JComponent scope) {
    var name = (JTextArea) named(scope, "shape-summary-name");
    var facts = (JComponent) named(scope, "shape-summary-details");
    Assertions.assertEquals(EarthworkFixture.LONG_SHAPE_NAME, name.getText());
    try {
      var end = name.modelToView2D(name.getText().length());
      assertTrue(end.getMaxX() <= name.getWidth(), "Final character fits");
      assertTrue(end.getMaxY() <= name.getHeight(), () -> end + " fits in " + name.getSize());
    } catch (BadLocationException impossible) {
      throw new AssertionError(impossible);
    }
    var title = SwingUtilities.convertRectangle(name.getParent(), name.getBounds(), scope);
    var summary = SwingUtilities.convertRectangle(facts.getParent(), facts.getBounds(), scope);
    assertTrue(title.getMaxY() <= summary.y, "Summary goes under the complete name");
  }

  private static <T> void verifyOverrideTag(JList<T> list) {
    Assertions.assertEquals(1, list.getModel().getSize());
    var row =
        (JComponent)
            list.getCellRenderer()
                .getListCellRendererComponent(
                    list, list.getModel().getElementAt(0), 0, true, false);
    row.setSize(list.getCellBounds(0, 0).getSize());
    layout(row);
    var tag = (JLabel) named(row, "settingOutcomeTag");
    Assertions.assertEquals("Override inherited value", tag.getText());
    assertTrue(tag.isVisible() && tag.getWidth() == tag.getPreferredSize().width);
  }

  private static <T> JTextArea pickerDescription(JList<T> list) {
    for (int i = 0; i < list.getModel().getSize(); i++) {
      var renderer =
          (JComponent)
              list.getCellRenderer()
                  .getListCellRendererComponent(
                      list, list.getModel().getElementAt(i), i, true, false);
      var description = (JTextArea) named(renderer, "settingDescription");
      if (!EarthworkFixture.KEEP_HELP.equals(description.getText())) continue;
      list.setSelectedIndex(i);
      list.ensureIndexIsVisible(i);
      renderer.setSize(list.getCellBounds(i, i).getSize());
      layout(renderer);
      return description;
    }
    throw new AssertionError("The long description is missing from the picker");
  }

  private static void clickInspectorControl(JComponent panel, Component control) {
    var point =
        SwingUtilities.convertPoint(
            control, control.getWidth() / 2, control.getHeight() / 2, panel);
    var hit = SwingUtilities.getDeepestComponentAt(panel, point.x, point.y);
    Assertions.assertNotNull(hit);
    var local = SwingUtilities.convertPoint(panel, point, hit);
    for (int type :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
      hit.dispatchEvent(
          new MouseEvent(
              hit,
              type,
              0,
              type == MouseEvent.MOUSE_PRESSED ? MouseEvent.BUTTON1_DOWN_MASK : 0,
              local.x,
              local.y,
              1,
              false,
              MouseEvent.BUTTON1));
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void openingSite(Theme theme) throws Exception {
    shoot("opening-site", theme, screens -> Screens.openingPanel(Path.of("/example/site")));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void shortcuts(Theme theme) throws Exception {
    shoot(
        "help-shortcuts",
        theme,
        screens ->
            HelpDialogs.createShortcutsPanel(
                new ActionContext() {
                  public void run(String id) {}

                  public String commandLine(String id) {
                    return null;
                  }

                  public void status(String text) {}
                }));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void viewControls(Theme theme) throws Exception {
    shoot("help-view-controls", theme, screens -> HelpDialogs.createViewControlsPanel(() -> {}));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void about(Theme theme) throws Exception {
    shoot("help-about", theme, screens -> HelpDialogs.createAboutPanel());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void settings(Theme theme) throws Exception {
    shoot(
        "settings",
        theme,
        screens ->
            SettingsDialog.createPanel(
                new ActionContext() {
                  public void run(String id) {}

                  public String commandLine(String id) {
                    return null;
                  }

                  public void status(String text) {}
                }));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void welcome(Theme theme) throws Exception {
    shoot("welcome-first-run", theme, screens -> new WelcomePanel(List.of(), welcomeActions(null)));
    shoot(
        "welcome-no-engine",
        theme,
        screens -> {
          var panel =
              new WelcomePanel(
                  List.of(),
                  welcomeActions("Choose an engine before fetching a region from a server."));
          panel.refreshActions(true);
          return panel;
        });

    var current = Instant.parse("2026-11-18T12:00:00Z");
    var local = Files.createDirectory(temporary.resolve("canal-works"));
    Files.writeString(local.resolve("site.ae"), "site = {}\n");
    var recents =
        List.of(
            new RecentSite(local, current, false),
            new RecentSite(
                DEMO_SITE.toAbsolutePath().normalize(), current.minusSeconds(172_800), true),
            new RecentSite(
                temporary.resolve("old-rail-yard"), current.minusSeconds(345_600), false));
    shoot(
        "welcome-recent",
        theme,
        screens -> new WelcomePanel(recents, welcomeActions(null)),
        0,
        screen -> {
          var row = ((WelcomePanel) screen).initialFocus();
          var focus = new FocusEvent(row, FocusEvent.FOCUS_GAINED);
          for (var listener : row.getFocusListeners()) listener.focusGained(focus);
        });
  }

  /// A Welcome context that offers the sample, as the Welcome window always does.
  private static ActionContext welcomeActions(String serverReason) {
    var site = new SiteActions();
    site.register(
        SiteAction.of(WelcomePanel.OPEN_EXAMPLE, "Open sample", () -> {})
            .withKeys("shift meta E", "shift ctrl E")
            .inMenu("File"));
    return new ActionContext() {
      @Override
      public SiteActions siteActions() {
        return site;
      }

      @Override
      public void run(String id) {}

      @Override
      public String unavailableReason(String id) {
        return id.equals("file.start-from-server") ? serverReason : null;
      }

      @Override
      public String commandLine(String id) {
        return null;
      }

      @Override
      public void status(String text) {}
    };
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void welcomeExample(Theme theme) throws Exception {
    var preferences = new StudioPreferences(temporary.resolve("preferences.properties"));
    for (var size : List.of(MINIMUM, new Dimension(WIDTH, HEIGHT))) {
      shoot(
          "welcome-example-" + size.width,
          theme,
          ignored -> {
            var actions =
                new Screens(ROOT, preferences)
                .new WelcomeActions(null, site -> {}, moved -> Optional.empty());
            var panel = new WelcomePanel(List.of(), actions);
            panel.refreshActions(true);
            return panel;
          },
          0,
          ScreenshotTest::assertExampleFits,
          size);
    }
  }

  private static void assertExampleFits(JComponent screen) {
    for (var name :
        List.of("openSiteFolder", "startFromServer", "openPlanDirectory", "openExample")) {
      var button = named(screen, name);
      assertNotNull(button, name);
      var bounds = SwingUtilities.convertRectangle(button.getParent(), button.getBounds(), screen);
      assertTrue(new Rectangle(screen.getSize()).contains(bounds), name + " fits in Welcome");
      assertEquals(
          button,
          SwingUtilities.getDeepestComponentAt(
              screen, (int) bounds.getCenterX(), (int) bounds.getCenterY()),
          name + " remains exposed");
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void localWorkspace(Theme theme) throws Exception {
    Files.writeString(temporary.resolve("site.ae"), "# Local site\nsite = {}\n");
    var site = DemoSite.openLocal(temporary);
    shoot("local-workspace", theme, screens -> new WorkspaceView(site), 1);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void localReplace(Theme theme) throws Exception {
    Files.writeString(temporary.resolve("site.ae"), "# Local site\nsite = {}\n");
    var site = DemoSite.openLocal(temporary);
    shoot(
        "local-replace",
        theme,
        screens -> new WorkspaceView(site),
        1,
        screen -> ((WorkspaceView) screen).run("edit.replace"));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void workspaceAtMinimumContentSize(Theme theme) throws Exception {
    shoot(
        "workspace-minimum",
        theme,
        screens -> screens.workspaceView(DEMO_SITE),
        3,
        screen -> ((WorkspaceView) screen).run("view.3d"),
        MINIMUM);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void panesRemainVisibleInMinimumWorkspace(Theme theme) throws Exception {
    for (var id :
        List.of(
            "view.inspector",
            "view.agent",
            "view.review",
            "view.annotations",
            "view.runs",
            "edit.find",
            "edit.replace",
            "scene.mode-plan",
            "scene.mode-elevation",
            "scene.mode-render")) {
      shoot(
          "minimum-" + id.replace('.', '-'),
          theme,
          screens -> screens.workspaceView(DEMO_SITE),
          3,
          screen -> ((WorkspaceView) screen).run(id),
          MINIMUM);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void workspace(Theme theme) throws Exception {
    shoot("workspace", theme, screens -> screens.workspaceView(DEMO_SITE));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void recordedAnnotations(Theme theme) throws Exception {
    shoot(
        "annotations-list",
        theme,
        screens -> screens.workspaceView(DEMO_SITE),
        3,
        screen -> {
          ((WorkspaceView) screen).run("view.annotations");
          ((JList<?>) named(screen, "annotations-list")).setSelectedIndex(0);
        });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void recordedAgentSession(Theme theme) throws Exception {
    shoot(
        "agent-session",
        theme,
        screens -> screens.workspaceView(DEMO_SITE),
        3,
        screen -> ((WorkspaceView) screen).run("view.agent"));
  }

  /// A pinned Inspector holding its element: alone, beside another selection, and after the element
  /// has left the design. Each at the usual size and the smallest window.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void inspectorHeld(Theme theme) throws Exception {
    for (var size : Arrays.asList(null, MINIMUM)) {
      String suffix = size == null ? "" : "-960";
      shoot(
          "inspector-held" + suffix,
          theme,
          screens -> screens.workspaceView(DEMO_SITE),
          3,
          screen -> HoldAndMoveExamples.holdInspector(screen, false),
          size);
      shoot(
          "inspector-held-other-selection" + suffix,
          theme,
          screens -> screens.workspaceView(DEMO_SITE),
          3,
          screen -> HoldAndMoveExamples.holdInspector(screen, true),
          size);
    }
    shoot(
        "inspector-held-missing",
        theme,
        screens -> HoldAndMoveExamples.heldMissingInspector(),
        0,
        panel -> {},
        new Dimension(340, 480));
  }

  /// A block move that stopped partway keeps its message above the editor tabs.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void moveStoppedPartway(Theme theme) throws Exception {
    for (var size : Arrays.asList(null, MINIMUM))
      shoot(
          "editor-move-stopped" + (size == null ? "" : "-960"),
          theme,
          screens -> screens.workspaceView(DEMO_SITE),
          3,
          HoldAndMoveExamples::stopMovePartway,
          size);
  }

  /// The Inspector pane with nothing selected, which says so in place of the element's facts.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void inspectorEmpty(Theme theme) throws Exception {
    shoot(
        "inspector-empty",
        theme,
        screens -> screens.workspaceView(DEMO_SITE),
        3,
        screen -> {
          var view = (WorkspaceView) screen;
          view.previewSlice().choose(null);
          view.run("view.inspector");
        });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void workspaceSide(Theme theme) throws Exception {
    shoot(
        "workspace-side",
        theme,
        screens -> {
          var view = screens.workspaceView(DEMO_SITE);
          view.run("scene.mode-elevation");
          var schematic = view.previewSlice();
          schematic.setSectionZ(-38);
          return view;
        });
  }

  /// Walking in the 3D view puts a Walking label on the mode bar and the walk hint over the scene.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void sceneWalking(Theme theme) throws Exception {
    shoot(
        "scene-walking",
        theme,
        screens -> screens.workspaceView(DEMO_SITE),
        1,
        screen -> {
          var pane = (View3dPane) named(screen, "view3d");
          pane.walkFromHere();
          assertTrue(pane.isWalking());
          var label = named(screen, "previewWalking");
          assertTrue(label.isShowing() || label.isVisible(), "the Walking label shows");
          assertEquals("Walking", ((javax.swing.JLabel) label).getText());
        });
  }

  /// Cut to selection on the demo's shed makes the region over its footprint from its top layer up,
  /// and leaves the fence beside it outside the region.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void sceneCutRegion(Theme theme) throws Exception {
    shoot(
        "scene-cut-region",
        theme,
        screens -> screens.workspaceView(DEMO_SITE),
        1,
        screen -> {
          var view = (WorkspaceView) screen;
          view.reveal("old_shed");
          var pane = (View3dPane) named(screen, "view3d");
          view.run("camera.cut-selection");
          // The shed is the box [120, 64, -30] to [125, 67, -28].
          var expected = CutRegion.over(120, 125, 67, -30, -28);
          assertEquals(expected, pane.cutRegion());
          assertFalse(expected.hidesCell(100, 65, -42), "the fence along the road stays whole");
          // Frame the shed with the fence beside it, from above and to the side. The recorded demo
          // world holds nothing above y 63 here, so the shed's cells are plan only and the region
          // has no drawn blocks to take.
          pane.moveTo(
              Camera.framing(new double[] {104, 58, -46}, new double[] {140, 72, -22}, 0.9, 0.6));
        });
  }

  /// The tower in the demo world cut from above at its fourth floor, so the floors below show their
  /// rooms, the one block corridor and the shaft, and the cut leaves shell caps on the walls.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void sceneCutTower(Theme theme) throws Exception {
    shoot(
        "scene-cut-tower",
        theme,
        screens -> screens.workspaceView(DEMO_SITE),
        1,
        screen -> {
          var pane = (View3dPane) named(screen, "view3d");
          // The second floor's planks are at y 69, so a cut above y 68 leaves the ground floor
          // open from above: its rooms and the corridor at x 148 between two walls.
          pane.cutRegion(CutRegion.above(68));
          assertEquals(CutRegion.above(68), pane.cutRegion());
          // The pane draws the scene DemoScene.open makes, so a missing tower tile fails here
          // before the capture is taken.
          try (var scene = DemoScene.open(DEMO_SITE)) {
            scene.loaded().get(60, TimeUnit.SECONDS);
            var top =
                scene.meshes().stream().mapToInt(mesh -> mesh.bounds().maxY()).max().orElseThrow();
            assertTrue(top > 99, "the tower tile is in the demo scene: " + top);
          } catch (Exception e) {
            throw new AssertionError("the demo scene did not load its tiles", e);
          }
          var tower = DemoScene.TOWER;
          pane.moveTo(
              Camera.framing(
                  new double[] {tower.min().x(), 63, tower.min().z()},
                  new double[] {tower.max().x(), 69, tower.max().z()},
                  0.6,
                  0.8));
        });
  }

  /// The Run pane with the demo's recorded fetch below a fetch that is still running.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void runPane(Theme theme) throws Exception {
    shoot(
        "run-pane",
        theme,
        screens -> {
          // Started when the workspace is built, so the pane has redrawn before the shot.
          var view = sizedWorkspace(screens);
          var run =
              view.runLog()
                  .start(
                      "Fetch snapshot",
                      "Executable: \"/usr/local/bin/ae\"\nWorking directory: \"/sites/neotrains-east\"\nArguments:\n\"--json\"\n\"fetch\"\n\"snapshot\"",
                      () -> {});
          for (var line :
              List.of(
                  "{\"command\":\"fetch snapshot\",\"event\":\"started\",\"server\":\"main\"}",
                  "{\"done\":1,\"event\":\"progress\",\"total\":4}",
                  "not an event",
                  "{\"done\":2,\"event\":\"progress\",\"total\":4}")) {
            run.event(StreamingRunner.parse(line));
          }
          return view;
        },
        3,
        screen -> ((WorkspaceView) screen).run("view.runs"));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void workspaceZoomed(Theme theme) throws Exception {
    shoot(
        "workspace-zoomed",
        theme,
        screens -> {
          var view = sizedWorkspace(screens);
          view.run("scene.mode-plan");
          view.previewSlice().frame("east_approach");
          return view;
        });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void diff(Theme theme) throws Exception {
    shoot(
        "diff",
        theme,
        screens ->
            new DiffView("plots/east.ae", diffText("east-before.ae"), diffText("east-after.ae")),
        0,
        screen -> ((DiffView) screen).nextChange(),
        new Dimension(1000, 640));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void diffOfAnAddedFile(Theme theme) throws Exception {
    shoot(
        "diff-added",
        theme,
        screens -> new DiffView("plots/east.ae", null, diffText("east-after.ae")),
        0,
        screen -> {},
        new Dimension(1000, 640));
  }

  /// The diff at the widths the Review pane gives it, where its header has to wrap.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void diffAtNarrowWidths(Theme theme) throws Exception {
    for (int width : new int[] {420, 460}) {
      shoot(
          "diff-" + width,
          theme,
          screens ->
              new DiffView("plots/east.ae", diffText("east-before.ae"), diffText("east-after.ae")),
          0,
          screen -> {},
          new Dimension(width, 360));
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void changes(Theme theme) throws Exception {
    var tree = new ChangeTree[1];
    shoot(
        "changes",
        theme,
        screens -> {
          tree[0] = new ChangeTree();
          try {
            tree[0].setChanges(DemoChanges.changes(DEMO_SITE));
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
          return tree[0];
        },
        0,
        screen -> {
          tree[0].expand("east_approach");
          tree[0].expand("platform_deck");
          tree[0].select("platform_deck");
        },
        new Dimension(640, 480));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void changesWithoutCheckpointCells(Theme theme) throws Exception {
    shoot(
        "changes-no-cells",
        theme,
        screens -> {
          var tree = new ChangeTree();
          tree.setChanges(
              DesignChanges.compare(
                  Optional.empty(),
                  new DesignCellsFile(
                      new Span(
                          new org.assemblyengine.studio.serve.Point(0, 0, 0),
                          new org.assemblyengine.studio.serve.Point(1, 1, 1)),
                      List.of())));
          return tree;
        },
        0,
        screen -> {},
        new Dimension(640, 240));
  }

  private static String diffText(String name) {
    try (var in = ScreenshotTest.class.getResourceAsStream("diff/" + name)) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static Stream<Arguments> serverStates() {
    return Stream.of(Theme.values())
        .flatMap(theme ->
            Stream.of(State.PAUSED, State.RELOADING, State.STOPPED)
                .map(state -> Arguments.of(theme, state)));
  }

  @ParameterizedTest
  @MethodSource("serverStates")
  void workspaceWhenServer(Theme theme, State state) throws Exception {
    shoot(
        "workspace-" + state.name().toLowerCase(Locale.ROOT),
        theme,
        screens -> {
          var view = screens.workspaceView(DEMO_SITE);
          view.serverState(state);
          return view;
        });
  }

  /// The demo workspace at screen size and laid out, for the tests that act on its panels before
  /// the shot, since a panel has no size to act on until it is laid out.
  private static WorkspaceView sizedWorkspace(Screens screens) {
    var view = screens.workspaceView(DEMO_SITE);
    view.setSize(WIDTH, HEIGHT);
    layoutAll(view);
    return view;
  }

  /// A single quick layout pass that gives every panel a size, without the invalidation of
  /// [#layout].
  private static void layoutAll(Component component) {
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        layoutAll(child);
      }
    }
  }

  /// Builds a screen in a theme on the event dispatch thread, paints it into a screen-sized image
  /// and writes it to `OUT` as `name-theme.png`.
  static void shoot(String name, Theme theme, Function<Screens, JComponent> build)
      throws Exception {
    shoot(name, theme, build, 3);
  }

  private static void shoot(
      String name, Theme theme, Function<Screens, JComponent> build, int editorCount)
      throws Exception {
    shoot(name, theme, build, editorCount, screen -> {});
  }

  private static void shoot(
      String name,
      Theme theme,
      Function<Screens, JComponent> build,
      int editorCount,
      Consumer<JComponent> afterLoad)
      throws Exception {
    shoot(name, theme, build, editorCount, afterLoad, null);
  }

  private static void shoot(
      String name,
      Theme theme,
      Function<Screens, JComponent> build,
      int editorCount,
      Consumer<JComponent> afterLoad,
      Dimension requestedSize)
      throws Exception {
    var screen = new JComponent[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      screen[0] = build.apply(new Screens(ROOT));
    });
    var root = screen[0];
    try {
      awaitScreenReady(root);
      var preview = new View3dPane[1];
      SwingUtilities.invokeAndWait(
          () -> preview[0] = prepareCapture(root, editorCount, afterLoad, requestedSize));
      if (preview[0] != null) View3dPaneTest.awaitFrame(preview[0]);

      var image = new BufferedImage[1];
      SwingUtilities.invokeAndWait(() -> {
        checkCapture(root, name);
        image[0] = paintScreen(root);
      });
      Files.createDirectories(OUT);
      ImageIO.write(image[0], "png", OUT.resolve(name + "-" + theme.id() + ".png").toFile());
      assertTrue(
          distinctColors(image[0]) > MIN_DISTINCT_COLORS,
          name + " in " + theme.id() + " painted almost nothing");
    } finally {
      if (root instanceof WorkspaceView view) SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void awaitScreenReady(JComponent screen) throws Exception {
    if (screen instanceof WorkspaceView view) WorkspaceTestSupport.awaitLoaded(view);
    if (screen instanceof WelcomePanel panel) {
      panel.recentsReady().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }
  }

  private static View3dPane prepareCapture(
      JComponent screen, int editorCount, Consumer<JComponent> afterLoad, Dimension requestedSize) {
    if (screen instanceof WorkspaceView view) {
      assertTrue(loadedEditors(view) >= editorCount, "workspace has populated editor tabs");
    }
    screen.setSize(captureSize(screen, requestedSize));
    layout(screen);
    afterLoad.accept(screen);
    // The interaction can change preferred sizes before the final layout.
    layout(screen);
    layout(screen);
    if (!(screen instanceof WorkspaceView)) return null;
    var preview = (View3dPane) named(screen, "view3d");
    View3dPaneTest.startHeadless(preview);
    return preview;
  }

  private static Dimension captureSize(JComponent screen, Dimension requestedSize) {
    if (requestedSize != null) return requestedSize;
    if (screen instanceof DialogScaffold) return screen.getPreferredSize();
    return new Dimension(WIDTH, HEIGHT);
  }

  private static void checkCapture(JComponent screen, String name) {
    if (screen instanceof WorkspaceView && screen.getSize().equals(MINIMUM)) {
      checkNoHorizontalScrollOrOverlap(screen);
    }
    if (name.equals("workspace-minimum")) assertMinimumWorkspaceUsable(screen);
    if (name.startsWith("minimum-")) provePaneIsVisible(screen, name);
    if (name.equals("agent-session")) {
      var transcript = (JTextArea) named(screen, "agentTranscript");
      assertTrue(
          transcript.getVisibleRect().height
              >= transcript.getFontMetrics(transcript.getFont()).getHeight(),
          "the authoring pane shows the recorded transcript before scrolling");
      assertTrue(transcript.getText().contains("Allowed once"));
    }
  }

  private static void assertMinimumWorkspaceUsable(JComponent screen) {
    assertTrue(named(screen, "editor").getWidth() >= 200, "minimum workspace keeps editor usable");
    var preview = named(screen, "view3d");
    assertTrue(
        preview.getWidth() >= 200 && preview.getHeight() >= 64,
        "minimum workspace keeps the preview usable");
    var site = named(screen, "Site");
    while (site != screen && site.isVisible()) site = site.getParent();
    assertFalse(site.isVisible(), "the Site tree starts folded at the minimum size");
  }

  private static BufferedImage paintScreen(JComponent screen) {
    var size = screen.getSize();
    var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      screen.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static void provePaneIsVisible(JComponent workspace, String capture) {
    String pane =
        switch (capture) {
          case "minimum-view-inspector" -> "Inspector";
          case "minimum-view-agent" -> "Agent";
          case "minimum-view-review" -> "reviewPane";
          case "minimum-view-annotations" -> "annotations-list";
          case "minimum-view-runs" -> "Run";
          case "minimum-edit-find", "minimum-edit-replace" -> "editorSearch";
          default -> "";
        };
    if (pane.isEmpty()) {
      var preview = (View3dPane) named(workspace, "view3d");
      var expected =
          switch (capture) {
            case "minimum-scene-mode-plan" -> ViewMode.PLAN;
            case "minimum-scene-mode-elevation" -> ViewMode.ELEVATION;
            case "minimum-scene-mode-render" -> ViewMode.RENDER;
            default -> throw new AssertionError(capture);
          };
      Assertions.assertEquals(expected, preview.mode());
      return;
    }
    var visible = named(workspace, pane);
    assertTrue(visible != null && visible.getWidth() > 0 && visible.getHeight() > 0, capture);
    for (var node = visible; node != workspace; node = node.getParent()) {
      assertTrue(node.isVisible(), capture + " has a hidden pane");
    }
  }

  private static void checkNoHorizontalScrollOrOverlap(Container parent) {
    if (parent instanceof JScrollPane scroll
        && !(scroll.getViewport().getView() instanceof RSyntaxTextArea)) {
      assertFalse(
          scroll.getHorizontalScrollBar().isVisible(),
          () -> "Horizontal scroll in " + scroll.getViewport().getView());
    }
    var children = parent.getComponents();
    for (int index = 0; index < children.length; index++) {
      var child = children[index];
      if (!child.isVisible() || child.getWidth() <= 0 || child.getHeight() <= 0) continue;
      for (int next = index + 1; next < children.length; next++) {
        var sibling = children[next];
        if (!sibling.isVisible()) continue;
        if (parent instanceof JLayeredPane layers
            && layers.getLayer(child) != layers.getLayer(sibling)) continue;
        assertFalse(
            child.getBounds().intersects(sibling.getBounds()),
            () ->
                "Overlapping siblings in "
                    + parent.getClass().getSimpleName()
                    + ": "
                    + child.getClass().getSimpleName()
                    + " "
                    + child.getBounds()
                    + " and "
                    + sibling.getClass().getSimpleName()
                    + " "
                    + sibling.getBounds());
      }
      if (child instanceof Container nested) checkNoHorizontalScrollOrOverlap(nested);
    }
  }

  private static Component named(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var match = named(child, name);
        if (match != null) return match;
      }
    }
    return null;
  }

  private static int loadedEditors(Component component) {
    if (component instanceof RSyntaxTextArea editor && !editor.getText().isBlank()) return 1;
    if (component instanceof Container container) {
      int count = 0;
      for (var child : container.getComponents()) count += loadedEditors(child);
      return count;
    }
    return 0;
  }

  /// Lays out a tree with no window, top down; split panes need a second pass once sized.
  ///
  /// With no window nothing is ever valid, so a revalidate stops short and box layouts keep sizes
  /// cached from before a label's text changed. Invalidating each container clears them, as
  /// validate would.
  private static void layout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        layout(child);
      }
    }
  }

  private static int distinctColors(BufferedImage image) {
    var seen = new HashSet<Integer>();
    for (int y = 0; y < image.getHeight(); y += SAMPLE_STEP) {
      for (int x = 0; x < image.getWidth(); x += SAMPLE_STEP) {
        seen.add(image.getRGB(x, y));
      }
    }
    return seen.size();
  }
}
