package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.forms.EarthworkFixture;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.assemblyengine.studio.ui.kit.SegmentedChoice;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.ElementInspectorTest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

final class InspectorKitScreenshotTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void inspectorAndSiteSettings(Theme theme) throws Exception {
    var inspector = new AtomicReference<ElementInspector>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      inspector.set((ElementInspector) ElementInspectorTest.earthworkExample("density"));
    });
    SwingUtilities.invokeAndWait(() -> {
      var panel = inspector.get();
      assertNotNull(named(panel, "Area 1 Min X"));
      assertNotNull(named(panel, "field-cut_slope"));
      screenshot(panel, "inspector-kit", theme);
      var form = (JComponent) named(panel, "memberForm");
      assertNotNull(form);
      screenshot(form, "inspector-member-form-kit", theme, 1200);
      panel.dispose();

      var fixture = new EarthworkFixture(false);
      var members =
          fixture.members.stream()
              .filter(m ->
                  List.of("cut_slope", "max_change", "shoreline", "replant_from")
                      .contains(m.name()))
              .toList();
      var values =
          Map.of(
              "cut_slope", written(new MemberValue.NumberValue("1/3")),
              "max_change", written(new MemberValue.IntegerValue(6)),
              "shoreline", written(new MemberValue.TextValue("hold")),
              "replant_from", written(new MemberValue.TextValue("east_hill")));
      var site =
          MemberForm.siteSettings(
              members,
              List.of("east_hill"),
              null,
              (member, value, current, done) -> {
                throw new AssertionError("No edit expected");
              },
              id -> {
                throw new AssertionError("No action expected");
              },
              fixture,
              values,
              List.of(),
              null);
      assertNotNull(named(site, "field-cut_slope"));
      assertNotNull(named(site, "field-shoreline"));
      assertNotNull(named(site, "field-replant_from"));
      screenshot(PaneContent.top(site), "site-settings-kit", theme);
      site.dispose();
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void dockedWidths(Theme theme) throws Exception {
    var inspector = new AtomicReference<ElementInspector>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      inspector.set((ElementInspector) ElementInspectorTest.earthworkExample("density"));
    });
    SwingUtilities.invokeAndWait(() -> {
      var panel = inspector.get();
      var dock = Tabs.create();
      dock.addTab("Inspector", panel);
      dock.addTab("Review", new JPanel());
      dock.addTab("Agent", new JPanel());
      dock.addTab("Annotations", new JPanel());
      Tabs.namePages(dock);
      Tabs.compactPages(dock);
      for (int width :
          List.of(
              StudioTheme.px("dock-properties-width"),
              StudioTheme.px("dock-properties-min-width"))) {
        screenshot(dock, "inspector-docked-" + width, theme, width, 1000);
      }
      panel.dispose();
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void openPickerNamesTheSelectedOutcome(Theme theme) throws Exception {
    var inspector = new AtomicReference<ElementInspector>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      inspector.set((ElementInspector) ElementInspectorTest.earthworkExample("density"));
    });
    SwingUtilities.invokeAndWait(() -> {
      var panel = inspector.get();
      panel.setSize(StudioTheme.px("dock-properties-width"), 900);
      layout(panel);
      ((AbstractButton) named(panel, "addSetting")).doClick();
      var line = (JTextComponent) named(panel, "settingOutcome");
      assertNotNull(line, "The open picker announces what the selected row will do");
      assertTrue(!line.getText().isBlank());
      @SuppressWarnings("unchecked")
      var list = (JList<Object>) named(panel, "unsetSettings");
      // A list paints its rows through a renderer that headless painting does not lay out, so each
      // row is laid out and painted here at the list's own cell bounds.
      screenshot(
          panel,
          "inspector-picker",
          theme,
          StudioTheme.px("dock-properties-width"),
          900,
          graphics -> {
            var origin = SwingUtilities.convertPoint(list, 0, 0, panel);
            for (int i = 0; i < list.getModel().getSize(); i++) {
              var cell = list.getCellBounds(i, i);
              var row =
                  (JComponent)
                      list.getCellRenderer()
                          .getListCellRendererComponent(
                              list, list.getModel().getElementAt(i), i, i == 0, false);
              row.setSize(cell.getSize());
              layout(row);
              var copy = (Graphics2D) graphics.create();
              var port = list.getParent().getBounds();
              copy.clipRect(origin.x, origin.y + list.getVisibleRect().y, port.width, port.height);
              copy.translate(origin.x + cell.x, origin.y + cell.y);
              row.paint(copy);
              copy.dispose();
            }
          });
      panel.dispose();
    });
  }

  private static WorkspaceClient.SettingValue written(MemberValue value) {
    return new WorkspaceClient.SettingValue(
        Optional.of(value), WorkspaceClient.ValueSource.WRITTEN);
  }

  private static void assertInspectorKit(JComponent inspector, boolean dockedWidth) {
    var clear = (SegmentedChoice<?>) named(inspector, "field-vegetation_to_clear");
    var replant = (DescribedMenu<?>) named(inspector, "field-replanting");
    String clearText = "Remove vegetation that would obstruct the work.";
    String replantText = "Do not add new vegetation after grading.";
    var clearNote = prose(clear, clearText);
    var replantNote = prose(replant, replantText);
    assertNotNull(clearNote);
    assertNotNull(replantNote);
    assertShown(clearNote, clearText);
    assertShown(replantNote, replantText);
    assertBelow(clear, firstButton(clear).getParent(), clearNote);
    assertBelow(replant, replant.combo(), replantNote);
    if (dockedWidth) {
      assertEquals(clear.getPreferredSize().height, clear.getHeight(), "Segmented choice height");
      assertEquals(replant.getPreferredSize().height, replant.getHeight(), "Described menu height");
      assertEquals(
          clearNote.getWidth(),
          clearNote.getPreferredSize().width,
          "The segmented-choice note wraps at its actual field width");
      assertEquals(
          replantNote.getWidth(),
          replantNote.getPreferredSize().width,
          "The described-menu note wraps at its actual field width");
      assertTrue(
          firstButton(clear).getHeight() >= StudioTheme.px("control-height-compact"),
          "The vegetation buttons retain their full height");
      assertTrue(
          replant.combo().getHeight() >= StudioTheme.px("control-height"),
          "The replanting menu retains its full height");
      for (var note : List.of(clearNote, replantNote)) {
        var metrics = note.getFontMetrics(note.getFont());
        boolean wraps = metrics.stringWidth(note.getText()) > note.getWidth();
        assertEquals(
            wraps,
            note.getPreferredSize().height > metrics.getHeight(),
            "The note wraps only when it exceeds the available width");
      }
      int clearBottom =
          SwingUtilities.convertPoint(
                  clear.getParent(), 0, clear.getParent().getHeight(), inspector)
              .y;
      int replantTop = SwingUtilities.convertPoint(replant.getParent(), 0, 0, inspector).y;
      assertTrue(replantTop >= clearBottom, "The next planting row does not overlap the choice");
      int clearNoteBottom =
          SwingUtilities.convertPoint(clearNote, 0, clearNote.getHeight(), clear).y;
      int replantNoteBottom =
          SwingUtilities.convertPoint(replantNote, 0, replantNote.getHeight(), replant).y;
      assertTrue(clearNoteBottom <= clear.getHeight(), "The choice description fits its control");
      assertTrue(replantNoteBottom <= replant.getHeight(), "The menu description fits its control");
    }
    assertTrue(
        named(inspector, "shape-level-pads-0-level") == null,
        "A pad's level appears in its field, not again in the summary row");
    var level = (JTextField) named(inspector, "field-pads-0-level");
    assertNotNull(level);
    assertEquals("-60", level.getText());

    var references = (ReferenceList) named(inspector, "field-fits");
    var list = (JList<?>) references.focusTarget();
    assertEquals(1, list.getModel().getSize());
    assertEquals(StudioTheme.px("row-height-compact"), list.getHeight());
    var add = actionButton(references, "inspector.addReference");
    int listBottom = SwingUtilities.convertPoint(list, 0, list.getHeight(), references).y;
    int addTop = SwingUtilities.convertPoint(add, 0, 0, references).y;
    assertTrue(
        addTop - listBottom <= StudioTheme.px("space-8"),
        "The reference actions sit close to the last row");
  }

  private static Prose prose(Component component, String text) {
    if (component instanceof Prose prose && text.equals(prose.getText())) return prose;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = prose(child, text);
        if (found != null) return found;
      }
    return null;
  }

  private static void assertShown(Prose prose, String text) {
    assertEquals(text, prose.getText());
    assertTrue(
        prose.getHeight() >= prose.getPreferredSize().height,
        "The full description is visible at its assigned width");
  }

  private static void assertBelow(Component parent, Component control, Component note) {
    int bottom = SwingUtilities.convertPoint(control, 0, control.getHeight(), parent).y;
    int top = SwingUtilities.convertPoint(note, 0, 0, parent).y;
    assertTrue(top >= bottom + StudioTheme.px("space-4"));
  }

  private static AbstractButton firstButton(Component component) {
    if (component instanceof AbstractButton button) return button;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = firstButton(child);
        if (found != null) return found;
      }
    return null;
  }

  private static JButton actionButton(Component component, String action) {
    if (component instanceof JButton button && action.equals(button.getActionCommand()))
      return button;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = actionButton(child, action);
        if (found != null) return found;
      }
    return null;
  }

  private static void screenshot(JComponent component, String name, Theme theme) {
    screenshot(component, name, theme, 420, 900);
  }

  private static void screenshot(JComponent component, String name, Theme theme, int height) {
    screenshot(component, name, theme, 420, height);
  }

  private static void screenshot(
      JComponent component, String name, Theme theme, int width, int height) {
    screenshot(component, name, theme, width, height, graphics -> {});
  }

  private static void screenshot(
      JComponent component,
      String name,
      Theme theme,
      int width,
      int height,
      Consumer<Graphics2D> overlay) {
    component.setSize(width, height);
    layout(component);
    // Width-aware descriptions need another pass after their field widths settle.
    layout(component);
    if ("inspector-kit".equals(name) || name.startsWith("inspector-docked-"))
      assertInspectorKit(component, name.startsWith("inspector-docked-"));
    var level = named(component, "field-pads-0-level");
    if (level != null)
      assertTrue(
          level.getWidth() >= level.getPreferredSize().width,
          "The pad level remains wide enough to show its value and unit");
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    try {
      graphics.setColor(StudioTheme.color("surface-panel"));
      graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
      component.printAll(graphics);
      overlay.accept(graphics);
    } finally {
      graphics.dispose();
    }
    try {
      var directory = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
      Files.createDirectories(directory);
      ImageIO.write(
          image,
          "png",
          directory.resolve(name + "-" + theme.name().toLowerCase(Locale.ROOT) + ".png").toFile());
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static void layout(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents()) if (child instanceof Container nested) layout(nested);
    if (parent.getLayout() instanceof BoxLayout layout) layout.invalidateLayout(parent);
  }

  private static Component named(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container parent)
      for (var child : parent.getComponents()) {
        var result = named(child, name);
        if (result != null) return result;
      }
    return null;
  }
}
