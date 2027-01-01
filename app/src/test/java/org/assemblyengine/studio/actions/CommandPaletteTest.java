package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Popover;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.workspace.WorkspaceView;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public final class CommandPaletteTest {
  @TempDir Path temporaryDirectory;

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void everyActionForThisSiteHasAPaletteRowWithItsShortcutAndUnavailableReason() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeContext();
      context.layer.register(
          SiteActions.SiteAction.of("audit.extension", "Inspect extension", () -> {})
              .withKeys("ctrl alt shift U", "ctrl alt shift U")
              .inMenu("View"));
      var all = new ArrayList<>(Actions.all());
      all.addAll(context.layer.actions());
      var ids = new HashSet<String>();
      for (var action : all) {
        assertFalse(action.id().isBlank());
        assertTrue(ids.add(action.id()), action.id());
        assertFalse(action.name().isBlank(), action.id());
        assertFalse(action.name().contains("—") || action.name().contains("–"), action.id());
        var ordinaryWords =
            action
                .name()
                .replace("Assembly Studio", "")
                // The product's name, as the pane says it ("What Studio sends").
                .replace("Studio", "")
                .replace("3D", "")
                .replace("Top", "")
                .replace("Side", "")
                .replace("Before", "")
                .replace("Proposed", "")
                // A pane's title is its name, as the rail and View menu show it.
                .replace("Inspector", "")
                .replaceAll("\\b[XYZ]\\b", "");
        assertFalse(
            Pattern.compile("(?U)\\s\\p{Lu}[\\p{L}]+").matcher(ordinaryWords).find(),
            action.id() + ": " + action.name());
        context.unavailable.put(action.id(), "Unavailable for the audit.");
      }
      assertNotNull(Actions.get("app.palette").keyStroke());
      var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5));
      ids.removeIf(id -> !Actions.visible(id, false));
      assertEquals(ids, picker.rows().stream().map(StudioAction::id).collect(Collectors.toSet()));
      var list = picker.results();
      for (int i = 0; i < list.getModel().getSize(); i++) {
        var action = list.getModel().getElementAt(i);
        var texts = paletteRowLabels(list, i);
        var reason = "Unavailable for the audit.";
        assertTrue(texts.stream().anyMatch(text -> text.contains(reason)), action.id());
        assertRenderedShortcut(action, texts);
      }
    });
  }

  /// Audits the actual workspace registry and returns a reproducible catalogue snapshot.
  public static List<String> auditWorkspaceRegistry(ActionContext context) {
    var origin = MenuBars.focusedComponent();
    var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5));
    var expected = new HashSet<String>();
    Actions.all().forEach(action -> assertTrue(expected.add(action.id()), action.id()));
    context
        .siteActions()
        .actions()
        .forEach(action -> assertTrue(expected.add(action.id()), action.id()));
    expected.removeIf(id -> Availability.hidden(context, id) != null);
    assertEquals(
        expected, picker.rows().stream().map(StudioAction::id).collect(Collectors.toSet()));
    var bar = MenuBars.build(context);
    for (int i = 0; i < bar.getMenuCount(); i++) auditMenu(bar.getMenu(i));
    var paths = MenuBars.actionPaths(context);
    var rows = new ArrayList<String>();
    var list = picker.results();
    for (int i = 0; i < list.getModel().getSize(); i++) {
      var action = list.getModel().getElementAt(i);
      assertFalse(action.id().isBlank());
      assertFalse(action.name().isBlank(), action.id());
      assertSentenceCase(action.name(), action.id());
      var texts = paletteRowLabels(list, i);
      var shortcut = assertRenderedShortcut(action, texts);
      var reason = paletteRowReason(context, origin, action.id());
      assertRenderedAvailability(action, texts, shortcut, reason);
      rows.add(catalogueRow(action, paths.getOrDefault(action.id(), "No menu"), shortcut, reason));
    }
    return rows;
  }

  private static List<String> paletteRowLabels(JList<StudioAction> list, int row) {
    var action = list.getModel().getElementAt(row);
    var rendered =
        (Container)
            list.getCellRenderer().getListCellRendererComponent(list, action, row, false, false);
    return labels(rendered).stream().map(JLabel::getText).filter(Objects::nonNull).toList();
  }

  private static String assertRenderedShortcut(StudioAction action, List<String> texts) {
    var shortcut =
        String.join(" / ", Actions.shortcuts(action).stream().map(StudioAction::keyText).toList());
    if (!shortcut.isEmpty()) assertTrue(texts.contains(shortcut), action.id());
    return shortcut;
  }

  private static String paletteRowReason(ActionContext context, Component origin, String id) {
    return MenuBars.actionReasonAtFocus(
        context, id, origin, origin != null && MenuBars.isFocusedTextAction(id));
  }

  private static void assertRenderedAvailability(
      StudioAction action, List<String> texts, String shortcut, String reason) {
    if (action.id().equals("edit.paste")) {
      assertPasteRow(action, texts, shortcut, reason);
    } else if (reason != null) {
      assertFalse(reason.isBlank(), action.id());
      assertTrue(texts.stream().anyMatch(text -> text.contains(reason)), action.id());
    }
  }

  private static void assertPasteRow(
      StudioAction action, List<String> texts, String shortcut, String reason) {
    // Clipboard availability can change between rendering the row and asking for its reason.
    assertEquals("Paste", action.name());
    assertTrue(texts.contains("Paste"), action.id());
    assertFalse(shortcut.isEmpty(), action.id());
    var pasteReasons =
        List.of(
            "Focus a text field or open a file.",
            "Focus a text field or editor first.",
            "This text cannot be edited.",
            "There is no text on the clipboard.",
            "The clipboard is not available.");
    assertTrue(reason == null || pasteReasons.contains(reason), action.id() + ": " + reason);
  }

  private static String catalogueRow(
      StudioAction action, String path, String shortcut, String reason) {
    String source =
        Actions.has(action.id())
            ? "Built-in"
            : action.id().contains("earthworks")
                ? "Earthworks extension"
                : action.id().contains("fixture.test") ? "Test extension" : "Workspace";
    return "| "
        + action.id()
        + " | "
        + markdown(action.name())
        + " | "
        + markdown(path)
        + " | "
        + markdown(shortcut.isEmpty() ? "None" : shortcut)
        + " | "
        + source
        + " | "
        + markdown(reason == null ? "Available" : reason)
        + " |";
  }

  private static void auditMenu(JMenu menu) {
    assertSentenceCase(menu.getText(), "menu");
    for (var component : menu.getMenuComponents()) {
      if (component instanceof JMenu nested) auditMenu(nested);
      else if (component instanceof JMenuItem item) {
        assertSentenceCase(
            item.getText(), String.valueOf(item.getClientProperty("studio.actionId")));
      }
    }
  }

  private static void assertSentenceCase(String label, String id) {
    assertNotNull(label, id);
    assertFalse(label.contains("—") || label.contains("–"), id + ": " + label);
    var words =
        label
            .replace(" (Test)", "")
            .replace("Assembly Studio", "")
            // The product's name, as the pane says it ("What Studio sends").
            .replace("Studio", "")
            .replace("3D", "")
            .replace("Top", "")
            .replace("Side", "")
            .replace("Before", "")
            .replace("Proposed", "")
            // The Inspector is a pane's name, as Agent is.
            .replace("Inspector", "")
            .replaceAll("\\b[XYZ]\\b", "");
    assertFalse(
        Pattern.compile("(?U)\\s\\p{Lu}[\\p{L}]+").matcher(words).find(), id + ": " + label);
  }

  private static String markdown(String text) {
    return text.replace("|", "\\|").replace("\n", " ");
  }

  @Test
  void paletteSearchFindsRenameElementByItsLabel() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var picker = CommandPalette.createPicker(new FakeContext(), new QuickPicker.Recents(5));
      find(picker, JTextField.class, "commandPaletteSearch").setText("Rename element");
      var results = list(picker).getModel();
      assertEquals(1, results.getSize());
      assertEquals("edit.rename-element", results.getElementAt(0).id());
    });
  }

  @Test
  void previewTogglesMatchCellsAndLayersWithoutChangingTheSlicePriority() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var picker = CommandPalette.createPicker(new FakeContext(), new QuickPicker.Recents(5));
      assertPreviewToggle(picker, "design cells", "scene.toggle-design", "Show or hide design");
      assertPreviewToggle(picker, "world cells", "scene.toggle-world", "Show or hide world");
      assertPreviewToggle(
          picker, "outline layer", "scene.toggle-outlines", "Show or hide outlines");

      picker.search().setText("layer");
      var matches = picker.rows().stream().map(StudioAction::id).toList();
      assertTrue(matches.contains("slice.toggle-below"), matches.toString());
      for (var id : List.of("scene.toggle-world", "scene.toggle-design", "scene.toggle-outlines")) {
        assertTrue(matches.indexOf(id) > matches.indexOf("slice.toggle-below"), matches.toString());
      }
    });
  }

  private static void assertPreviewToggle(
      QuickPicker<StudioAction> picker, String query, String id, String title) {
    picker.search().setText(query);
    var row = picker.results().getSelectedIndex();
    assertTrue(row >= 0, query);
    var action = picker.results().getSelectedValue();
    assertEquals(id, action.id());
    var labels = paletteRowLabels(picker.results(), row);
    assertTrue(labels.contains(title), labels.toString());
    assertRenderedShortcut(action, labels);
  }

  @Test
  void availableActionsRankBeforeUnavailableRecentAndExactMatches() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeContext();
      context.unavailable.put("file.save", "Open a design file first.");
      context.unavailable.put("design.cancel-save", "No design edit is being saved.");
      var recents = new QuickPicker.Recents(5);
      recents.touch("file.save");
      var picker = CommandPalette.createPicker(context, recents);
      var ids = picker.rows().stream().map(StudioAction::id).toList();
      assertTrue(ids.indexOf("file.save-all") < ids.indexOf("file.save"));
      assertFalse(context.unavailable.containsKey(picker.results().getSelectedValue().id()));

      picker.search().setText("save");
      ids = picker.rows().stream().map(StudioAction::id).toList();
      assertTrue(ids.indexOf("file.save-all") < ids.indexOf("file.save"));
      assertTrue(ids.indexOf("file.save-all") < ids.indexOf("design.cancel-save"));
      int blockedIndex = ids.indexOf("file.save");
      var list = picker.results();
      var row =
          (Container)
              list.getCellRenderer()
                  .getListCellRendererComponent(
                      list, list.getModel().getElementAt(blockedIndex), blockedIndex, false, false);
      assertTrue(
          labels(row).stream().anyMatch(label -> "Unavailable actions".equals(label.getText())));
      assertTrue(
          labels(row).stream()
              .anyMatch(label ->
                  label.getText() != null
                      && label.getText().contains("Open a design file first.")));

      context.unavailable.remove("file.save");
      picker.refresh();
      assertEquals("file.save", picker.rows().getFirst().id());
    });
  }

  @Test
  void paletteFiltersShowsUnavailableReasonAndRunsOnlyAvailableActions() throws Exception {
    var context = new FakeContext();
    context.unavailable.put("server.apply", "Choose a server first.");
    var panelRef = new AtomicReference<QuickPicker<StudioAction>>();
    SwingUtilities.invokeAndWait(
        () -> panelRef.set(CommandPalette.createPicker(context, new QuickPicker.Recents(5))));
    var panel = panelRef.get();
    var search = find(panel, JTextField.class, "commandPaletteSearch");
    var list = list(panel);
    assertNotNull(search);
    assertNotNull(list);

    SwingUtilities.invokeAndWait(() -> search.setText("server.apply"));
    assertEquals(2, list.getModel().getSize());
    SwingUtilities.invokeAndWait(() -> {
      for (int i = 0; i < list.getModel().getSize(); i++)
        if (list.getModel().getElementAt(i).id().equals("server.apply")) list.setSelectedIndex(i);
    });
    assertEquals("server.apply", list.getSelectedValue().id());
    SwingUtilities.invokeAndWait(() -> {
      var row =
          (Container)
              list.getCellRenderer()
                  .getListCellRendererComponent(
                      list, list.getSelectedValue(), list.getSelectedIndex(), true, false);
      var reason =
          labels(row).stream()
              .filter(label -> "Server · Choose a server first.".equals(label.getText()))
              .findFirst()
              .orElseThrow();
      var title =
          labels(row).stream()
              .filter(label -> Actions.get("server.apply").name().equals(label.getText()))
              .findFirst()
              .orElseThrow();
      assertTrue(reason.getY() > title.getY(), "reason is under action before activation");
      var accessibleRow =
          list.getAccessibleContext()
              .getAccessibleChild(list.getSelectedIndex())
              .getAccessibleContext();
      assertEquals(reason.getText(), accessibleRow.getAccessibleDescription());
      assertEquals(reason.getText(), ((JComponent) row).getToolTipText());
      assertEquals("Apply plan…, Choose a server first.", accessibleRow.getAccessibleName());
    });
    SwingUtilities.invokeAndWait(() -> invoke(search, "choose"));
    assertTrue(context.ran.isEmpty());
    assertEquals("Choose a server first.", context.status);

    context.unavailable.remove("server.apply");
    SwingUtilities.invokeAndWait(() -> {
      var selection = list.getAccessibleContext().getAccessibleSelection();
      var row = selection.getAccessibleSelection(0).getAccessibleContext();
      assertEquals("Apply plan…", row.getAccessibleName());
      assertEquals("Server", row.getAccessibleDescription());
      invoke(search, "choose");
    });
    assertEquals(List.of("server.apply"), context.ran);
  }

  @Test
  void choosingEitherAgentPermissionActionOnlyRevealsItsReview() throws Exception {
    var context = new FakeContext();
    SwingUtilities.invokeAndWait(() -> {
      var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5));
      picker.search().setText("agent.allow");
      assertEquals("agent.allow", picker.results().getSelectedValue().id());
      invoke(picker.search(), "choose");
      picker.search().setText("agent.reject");
      assertEquals("agent.reject", picker.results().getSelectedValue().id());
      invoke(picker.search(), "choose");
    });
    SwingUtilities.invokeAndWait(
        () -> assertEquals(List.of("view.agent", "view.agent"), context.ran));
  }

  @Test
  void stageSearchFindsThePlanningForm() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var context = new FakeContext();
      context.unavailable.put("plan.again", "The site already has a current plan.");
      var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5));
      picker.search().setText("stage");
      var action = picker.results().getSelectedValue();
      assertEquals("plan.staging", action.id());
      assertNotNull(action.keyStroke());
      invoke(picker.search(), "choose");
      assertEquals(List.of(action.id()), context.ran);
    });
  }

  @Test
  void paletteAndEmptySearchFitAllThemes() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var recent = new QuickPicker.Recents(5);
        recent.touch("go.newest-plan");
        recent.touch("plan.again");
        var context = new FakeContext();
        context.unavailable.put("plan.again", "The design has not changed since the last plan.");
        context.names.put("inspector.pickLevel", "Pick pad level");
        context.unavailable.put("inspector.pickLevel", "Select a pad first.");
        context.paletteNames.put("view.show-selection", "Show in view: plan");
        context.unavailable.put("solve.show-in-view", "Select a solve stop first.");
        var panel = CommandPalette.createPicker(context, recent);
        for (var query :
            List.of(
                "plan", "find action", "no matching action", "Pick pad level", "Show in view")) {
          find(panel, JTextField.class, "commandPaletteSearch").setText(query);
          if (query.equals("Show in view")) {
            var list = list(panel);
            var titles = new HashMap<String, String>();
            for (int i = 0; i < list.getModel().getSize(); i++) {
              var action = list.getModel().getElementAt(i);
              var row =
                  (Container)
                      list.getCellRenderer()
                          .getListCellRendererComponent(list, action, i, false, false);
              titles.put(
                  action.id(),
                  labels(row).stream()
                      .map(JLabel::getText)
                      .filter(text -> text != null && text.startsWith("Show in view"))
                      .findFirst()
                      .orElseThrow());
            }
            assertEquals("Show in view: plan", titles.get("view.show-selection"));
            assertEquals("Show in view: solve stop", titles.get("solve.show-in-view"));
          }
          var scenario =
              switch (query) {
                case "no matching action" -> "empty-";
                case "find action" -> "shortcuts-";
                case "Pick pad level" -> "unavailable-pad-";
                case "Show in view" -> "show-in-view-";
                default -> "";
              };
          writePaletteScreenshot(
              panel, output.resolve("command-palette-" + scenario + theme.id() + ".png"));
        }
      });
    }
  }

  private static void writePaletteScreenshot(QuickPicker<StudioAction> picker, Path output) {
    var surface = new Popover(picker);
    surface.setSize(surface.getPreferredSize());
    layoutScreenshot(surface);
    assertEquals(StudioTheme.px("dialog-width-wide"), picker.getWidth());
    var image =
        new BufferedImage(surface.getWidth(), surface.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    try {
      surface.paint(graphics);
      ImageIO.write(image, "png", output.toFile());
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    } finally {
      graphics.dispose();
    }
  }

  private static void layoutScreenshot(Container root) {
    root.doLayout();
    for (var child : root.getComponents())
      if (child instanceof Container nested) layoutScreenshot(nested);
  }

  @Test
  void recentActionsRankFirstAndEveryRowHasItsShortcutOnTheRightWithNoSidewaysScroll()
      throws Exception {
    var context = new FakeContext();
    var recents = new QuickPicker.Recents(5);
    SwingUtilities.invokeAndWait(() -> {
      var first = CommandPalette.createPicker(context, recents);
      first.search().setText("find");
      first.chooseSelected();
      var again = CommandPalette.createPicker(context, recents);
      assertEquals("edit.find", again.rows().get(0).id(), "the action just run leads");
      var save =
          again.rows().stream().filter(a -> a.id().equals("file.save")).findFirst().orElseThrow();
      var row =
          again
              .results()
              .getCellRenderer()
              .getListCellRendererComponent(again.results(), save, 0, false, false);
      assertTrue(
          labels((Container) row).stream()
              .anyMatch(label -> save.keyText().equals(label.getText())));
      assertEquals(
          ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER,
          again.scroll().getHorizontalScrollBarPolicy());
    });
  }

  @Test
  void escapeClosesAndSearchRetainsEveryRegistryActionWithoutKeys() throws Exception {
    var context = new FakeContext();
    var panelRef = new AtomicReference<QuickPicker<StudioAction>>();
    SwingUtilities.invokeAndWait(
        () -> panelRef.set(CommandPalette.createPicker(context, new QuickPicker.Recents(5))));
    var list = list(panelRef.get());
    var registry =
        Actions.all().stream().filter(action -> Actions.visible(action.id(), false)).toList();
    assertEquals(registry.size(), list.getModel().getSize());
    assertEquals(
        new HashSet<>(registry.stream().map(StudioAction::id).toList()),
        new HashSet<>(
            IntStream.range(0, list.getModel().getSize())
                .mapToObj(index -> list.getModel().getElementAt(index).id())
                .toList()));
    assertNotNull(Actions.get("app.palette").mac());
    assertNotNull(Actions.get("app.palette").other());
    assertTrue(
        registry.stream()
            .anyMatch(
                action -> action.id().equals("server.rollback") && action.keyStroke() == null));
    assertEquals(
        "close",
        panelRef
            .get()
            .getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
            .get(KeyStroke.getKeyStroke("ESCAPE")));
  }

  @Test
  void bothPalettesAndTheKeymapLeaveOutActionsForTheOtherKindOfSite() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      for (boolean demo : new boolean[] {false, true}) {
        ActionContext context =
            new ActionContext() {
              public void run(String id) {}

              public String commandLine(String id) {
                return null;
              }

              public void status(String text) {}

              public boolean demo() {
                return demo;
              }
            };
        var panel = CommandPalette.createPicker(context, new QuickPicker.Recents(5));
        var listed = list(panel);
        var ids =
            IntStream.range(0, listed.getModel().getSize())
                .mapToObj(index -> listed.getModel().getElementAt(index).id())
                .toList();
        var target = new JPanel();
        KeyBindings.install(
            target, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context, () -> null, false);
        for (var action : Actions.all()) {
          assertEquals(Actions.visible(action.id(), demo), ids.contains(action.id()), action.id());
          if (action.keyStroke() != null) {
            boolean local =
                KeyBindings.previewShortcut(action.id())
                    || KeyBindings.renderShortcut(action.id())
                    || KeyBindings.kitShortcut(action.id());
            assertEquals(
                Actions.visible(action.id(), demo) && !local,
                target.getActionMap().get(action.id()) != null,
                action.id());
          }
        }
        assertFalse(ids.contains("plan.show"));
        assertFalse(ids.contains("agent.review"));
        var expectedModes =
            new HashMap<>(
                Map.of(
                    "scene.mode-3d", "3D",
                    "scene.mode-plan", "Top",
                    "scene.mode-elevation", "Side",
                    "scene.mode-render", "Render",
                    "scene.mode-profile", "Profile"));
        for (int index = 0; index < listed.getModel().getSize(); index++) {
          var action = listed.getModel().getElementAt(index);
          if (!action.id().startsWith("scene.mode-")) continue;
          var expected = expectedModes.remove(action.id());
          assertNotNull(expected, action.id());
          var row =
              listed
                  .getCellRenderer()
                  .getListCellRendererComponent(listed, action, index, false, false);
          assertTrue(
              labels((Container) row).stream().anyMatch(label -> expected.equals(label.getText())));
        }
        assertTrue(expectedModes.isEmpty(), expectedModes.toString());
        panel.search().setText("server.fetch-world");
        var action = listed.getSelectedValue();
        assertEquals(demo, action == null || !action.id().equals("server.fetch-world"));
      }
    });
  }

  @Test
  void paletteShowsTheNestedMenuPathAndBothFindActionKeys() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var picker = CommandPalette.createPicker(new FakeContext(), new QuickPicker.Recents(5));
      for (var expected :
          Map.of(
                  "camera.reset",
                  "View › Preview › 3D camera",
                  "app.palette",
                  "Help",
                  "language.restart",
                  "Server",
                  "language.disconnect",
                  "Server",
                  "run.cancel",
                  "View › Run",
                  "checkpoint.save",
                  "File",
                  "solve.out-of-date",
                  "Plan",
                  "annotations.add-at",
                  "Edit")
              .entrySet()) {
        picker.search().setText(expected.getKey());
        var list = picker.results();
        var action = list.getSelectedValue();
        assertNotNull(action);
        assertEquals(expected.getKey(), action.id());
        var row = list.getCellRenderer().getListCellRendererComponent(list, action, 0, true, false);
        var texts = labels((Container) row).stream().map(JLabel::getText).toList();
        assertTrue(texts.contains(expected.getValue()), texts.toString());
        if (action.id().equals("app.palette")) {
          assertTrue(
              texts.contains(StudioAction.MAC ? "⇧⌘A / ⇧⌘P" : "Ctrl+Shift+A / Ctrl+Shift+P"),
              texts.toString());
        }
      }
      // An available action with no menu item shows only what it has: a name and its keys.
      picker.search().setText("file.open-recent-site");
      var list = picker.results();
      var action = list.getSelectedValue();
      assertEquals("file.open-recent-site", action.id());
      var row = list.getCellRenderer().getListCellRendererComponent(list, action, 0, true, false);
      var texts = labels((Container) row).stream().map(JLabel::getText).toList();
      assertTrue(
          texts.stream().noneMatch(text -> text != null && text.contains("menu")),
          texts.toString());
    });
  }

  @Test
  void focusedSearchKeysRunActionsAndMoveSelectionWithinFilteredResults() throws Exception {
    var context = new FakeContext();
    var panelRef = new AtomicReference<QuickPicker<StudioAction>>();
    SwingUtilities.invokeAndWait(
        () -> panelRef.set(CommandPalette.createPicker(context, new QuickPicker.Recents(5))));
    var search = find(panelRef.get(), JTextField.class, "commandPaletteSearch");
    var list = list(panelRef.get());

    assertEquals("choose", focusedAction(search, "ENTER"));
    assertEquals("previous", focusedAction(search, "UP"));
    assertEquals("next", focusedAction(search, "DOWN"));

    SwingUtilities.invokeAndWait(() -> {
      search.setText("file.");
      assertTrue(list.getModel().getSize() > 1);
      int initial = list.getSelectedIndex();
      invoke(search, "next");
      assertEquals(initial + 1, list.getSelectedIndex());
      invoke(search, "previous");
      assertEquals(initial, list.getSelectedIndex());
      invoke(search, "previous");
      assertEquals(0, list.getSelectedIndex());
      invoke(search, "next");
      assertEquals(1, list.getSelectedIndex());
      // Close tab's id is now the start of Close tabs to the right, so the one-result query is
      // another file command's.
      search.setText("file.save-all");
      assertEquals(1, list.getModel().getSize());
      assertEquals(0, list.getSelectedIndex());
      invoke(search, "next");
      assertEquals(0, list.getSelectedIndex());
      invoke(search, "choose");
    });
    assertEquals(List.of("file.save-all"), context.ran);
  }

  @Test
  void heightSearchFindsTheAddressedPadLevelWithoutShowingKeywords() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context =
          new ActionContext() {
            @Override
            public void run(String id) {}

            @Override
            public String commandLine(String id) {
              return null;
            }

            @Override
            public void status(String text) {}

            @Override
            public String unavailableReason(String id) {
              return switch (id) {
                case "inspector.changeHeight" -> "Select a box first.";
                case "inspector.pickLevel" -> "Select a pad first.";
                default -> null;
              };
            }

            @Override
            public String actionName(StudioAction action) {
              return action.id().equals("inspector.pickLevel") ? "Pick pad level" : action.name();
            }
          };
      var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5));
      var results = picker.results();
      for (String query : List.of("height", "level", "Y", "elevation", "top", "bottom")) {
        picker.search().setText(query);
        var model = results.getModel();
        var pad =
            IntStream.range(0, model.getSize())
                .filter(i -> model.getElementAt(i).id().equals("inspector.pickLevel"))
                .findFirst();
        assertTrue(pad.isPresent(), query);
        assertEquals("Pick pad level", context.actionName(model.getElementAt(pad.getAsInt())));
        var padRow =
            (JComponent)
                results
                    .getCellRenderer()
                    .getListCellRendererComponent(
                        results, model.getElementAt(pad.getAsInt()), pad.getAsInt(), false, false);
        assertTrue(padRow.getToolTipText().contains("Select a pad first."));
        if (query.equals("height")) {
          var heights =
              IntStream.range(0, model.getSize())
                  .mapToObj(model::getElementAt)
                  .filter(action -> context.actionName(action).equals("Change height"))
                  .toList();
          assertEquals(1, heights.size());
          var action = heights.getFirst();
          assertEquals("inspector.changeHeight", action.id());
          var row =
              (JComponent)
                  results
                      .getCellRenderer()
                      .getListCellRendererComponent(results, action, 0, false, false);
          assertTrue(row.getToolTipText().contains("Select a box first."));
        }
      }
      for (String query : List.of("move", "resize", "grip", "revert")) {
        picker.search().setText(query);
        var model = results.getModel();
        String wanted =
            query.equals("revert") ? "edit.undo-workspace-edit" : "inspector.editWithKeys";
        assertTrue(
            IntStream.range(0, model.getSize())
                .anyMatch(i -> model.getElementAt(i).id().equals(wanted)),
            query);
      }
    });
  }

  /// Exercises the actual search field and Enter binding against the caller's live workspace.
  public static void chooseUndoLastAccept(ActionContext context) {
    assertNull(context.unavailableReason("proposal.undo-accept"));
    var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5));
    picker.search().setText("Undo Accept solve");
    assertEquals("proposal.undo-accept", picker.results().getSelectedValue().id());
    assertEquals("choose", focusedAction(picker.search(), "ENTER"));
    invoke(picker.search(), "choose");
  }

  public static Runnable findReviewFileAction(ActionContext context, String id) {
    assertNull(context.unavailableReason(id));
    var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5));
    picker.search().setText(context.paletteActionName(Actions.get(id)));
    assertEquals(id, picker.results().getSelectedValue().id());
    assertEquals("choose", focusedAction(picker.search(), "ENTER"));
    return () -> invoke(picker.search(), "choose");
  }

  /// Checks both history routes and chooses the source action through the palette's Enter binding.
  public static void chooseReviewedFixHistory(
      ActionContext context, Component origin, boolean redo) {
    var id = redo ? "edit.redo" : "edit.undo";
    var siteId = id + "-workspace-edit";
    var title = context.historyActionName(redo, origin);
    assertTrue(title.contains("minecraft:stone"), title);
    assertEquals(context.paletteActionName(Actions.get(siteId)), title);
    var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5), origin);
    picker.search().setText(title);
    assertEquals(List.of(id, siteId), picker.rows().stream().map(StudioAction::id).toList());

    var focused = paletteRowLabels(picker.results(), 0);
    assertTrue(focused.contains(title), focused.toString());
    assertRenderedShortcut(Actions.get(id), focused);
    assertTrue(
        focused.contains("Edit · Uses the history of the editor or text field that had focus."),
        focused.toString());
    var site = paletteRowLabels(picker.results(), 1);
    var scope = context.worldWorkspace() ? "assembly" : "site";
    var label = title + " (" + scope + " design)";
    assertTrue(site.contains(label), site.toString());
    assertTrue(
        site.contains("Uses this " + scope + "’s design history from any pane."), site.toString());
    assertSame(origin, CommandPalette.focusBeforePalette(picker.search()));

    picker.search().setText(label);
    assertEquals(List.of(siteId), picker.rows().stream().map(StudioAction::id).toList());
    picker.search().setText(siteId);
    assertEquals(siteId, picker.results().getSelectedValue().id());
    picker.search().setText(id);
    assertEquals(id, picker.results().getSelectedValue().id());
    captureReviewedFixPalette(context, origin, redo ? "redo" : "undo");
    assertEquals("choose", focusedAction(picker.search(), "ENTER"));
    invoke(picker.search(), "choose");
  }

  private static void captureReviewedFixPalette(
      ActionContext context, Component origin, String direction) {
    var output = Path.of(System.getProperty("studio.screenshots"));
    var previous = StudioTheme.current();
    try {
      for (var theme : Theme.values()) {
        StudioTheme.install(theme);
        var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5), origin);
        picker.search().setText(direction);
        writePaletteScreenshot(
            picker, output.resolve("command-palette-" + direction + "-" + theme.id() + ".png"));
      }
    } finally {
      StudioTheme.install(previous);
    }
  }

  /// Proves an action without a key is discoverable and uses the real palette commit path. The
  /// command the palette offers first for `query`, or null when it offers none.
  public static String firstOffered(ActionContext context, String query) {
    var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5));
    picker.search().setText(query);
    var item = picker.results().getSelectedValue();
    return item == null ? null : item.id();
  }

  public static void chooseWithoutShortcut(ActionContext context, String id) {
    assertTrue(Actions.shortcuts(choose(context, id)).isEmpty(), id);
  }

  /// Chooses the command `id` in the palette, and gives what was chosen.
  public static StudioAction choose(ActionContext context, String id) {
    var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5));
    picker.search().setText(id);
    var item = picker.results().getSelectedValue();
    assertNotNull(item, id);
    assertEquals(id, item.id());
    invoke(picker.search(), "choose");
    return item;
  }

  @Test
  void focusedQueryEnterRunsRegisteredEditorUndoOnce() throws Exception {
    var siteRoot = Files.createDirectory(temporaryDirectory.resolve("palette-site"));
    Files.writeString(siteRoot.resolve("site.ae"), "site = {}\n");
    var viewRef = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(
        () -> viewRef.set(new WorkspaceView(DemoSite.openLocal(siteRoot))));
    var view = viewRef.get();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> {
        var editor = find(view, RSyntaxTextArea.class);
        var original = editor.getText();
        assertNotNull(view.unavailableReason("edit.undo"));
        editor.setCaretPosition(editor.getDocument().getLength());
        editor.replaceSelection("// palette edit\n");
        assertNull(view.unavailableReason("edit.undo"));

        var panel = CommandPalette.createPicker(view, new QuickPicker.Recents(5), editor);
        var search = find(panel, JTextField.class, "commandPaletteSearch");
        var actions = list(panel);
        search.setText("edit.undo");
        assertEquals("edit.undo", actions.getSelectedValue().id());
        assertEquals("choose", focusedAction(search, "ENTER"));

        invoke(search, "choose");

        assertEquals(original, editor.getText());
        assertNotNull(view.unavailableReason("edit.undo"));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void historyUsesTheOpeningFieldAndFollowsItsCurrentDraftOwnership() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeContext();
      var origin = new JTextField();
      MenuBars.installFieldUndo(origin);
      origin.setText("Draft");
      context.designHistoryOrigin = origin;
      var picker = CommandPalette.createPicker(context, new QuickPicker.Recents(5), origin);
      var search = picker.search();
      search.setText("edit.undo");
      assertEquals("edit.undo", picker.results().getSelectedValue().id());
      assertEquals("Edit · Uses this site’s design history here.", search.getToolTipText());

      invoke(search, focusedAction(search, "DOWN"));
      assertEquals("edit.undo-workspace-edit", picker.results().getSelectedValue().id());
      invoke(search, focusedAction(search, "UP"));
      invoke(search, focusedAction(search, "ENTER"));
      assertEquals(List.of("edit.undo-workspace-edit"), context.ran);
      assertEquals("Draft", origin.getText());

      context.designHistoryOrigin = null;
      picker.refresh();
      assertEquals(
          "Edit · Uses the history of the editor or text field that had focus.",
          search.getToolTipText());
      invoke(search, focusedAction(search, "ENTER"));
      assertEquals("", origin.getText());
      assertEquals(List.of("edit.undo-workspace-edit"), context.ran);

      search.setText("edit.redo");
      assertEquals("edit.redo", picker.results().getSelectedValue().id());
      invoke(search, focusedAction(search, "ENTER"));
      assertEquals("Draft", origin.getText());
      assertEquals(List.of("edit.undo-workspace-edit"), context.ran);

      search.setText("edit.redo-workspace-edit");
      assertEquals("edit.redo-workspace-edit", picker.results().getSelectedValue().id());
      invoke(search, focusedAction(search, "ENTER"));
      assertEquals(List.of("edit.undo-workspace-edit", "edit.redo-workspace-edit"), context.ran);
      assertEquals("Draft", origin.getText());
    });
  }

  @Test
  void searchNavigationIsSafeWhenFilteringHasNoMatches() throws Exception {
    var context = new FakeContext();
    var panelRef = new AtomicReference<QuickPicker<StudioAction>>();
    SwingUtilities.invokeAndWait(
        () -> panelRef.set(CommandPalette.createPicker(context, new QuickPicker.Recents(5))));
    var search = find(panelRef.get(), JTextField.class, "commandPaletteSearch");
    var list = list(panelRef.get());

    SwingUtilities.invokeAndWait(() -> {
      search.setText("no matching action");
      assertEquals(0, list.getModel().getSize());
      invoke(search, "previous");
      invoke(search, "next");
      assertEquals(-1, list.getSelectedIndex());
      invoke(search, "choose");
      assertTrue(panelRef.get().message().getParent().isVisible());
      search.setText("");
      assertFalse(panelRef.get().message().getParent().isVisible());
      assertTrue(list.getModel().getSize() > 0);
    });
    assertTrue(context.ran.isEmpty());
  }

  private static List<JLabel> labels(Container root) {
    var found = new ArrayList<JLabel>();
    for (var child : root.getComponents()) {
      if (child instanceof JLabel label) found.add(label);
      if (child instanceof Container nested) found.addAll(labels(nested));
    }
    return found;
  }

  private static String focusedAction(JComponent component, String key) {
    return (String) component.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(key));
  }

  @Test
  void menusRefreshAvailabilityWhenOpenedAndDoNotDispatchStaleDisabledItems() throws Exception {
    var context = new FakeContext();
    context.unavailable.put("file.save", "No site is open.");
    var barRef = new AtomicReference<JMenuBar>();
    SwingUtilities.invokeAndWait(() -> barRef.set(MenuBars.build(context)));
    var file = barRef.get().getMenu(0);
    var save = findAction(file, "file.save");
    assertFalse(save.isEnabled());
    assertEquals("No site is open.", save.getToolTipText());
    context.unavailable.remove("file.save");
    SwingUtilities.invokeAndWait(() -> selectMenu(file));
    assertTrue(save.isEnabled());
    assertEquals(null, save.getToolTipText());

    context.unavailable.put("file.save", "No site is open.");
    SwingUtilities.invokeAndWait(save::doClick);
    assertTrue(context.ran.isEmpty());
    assertEquals("No site is open.", context.status);
  }

  @Test
  void openingViewAndNestedThemeMenusRefreshesTheirActions() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeContext();
      context.layer.register(
          SiteActions.SiteAction.of("extension.inspect", "Inspect extension", () -> {})
              .inMenu("View"));
      var view = MenuBars.build(context).getMenu(2);
      var theme = submenu(view, "Theme");
      var show = submenu(submenu(view, "Preview"), "Show");
      var dark = assertInstanceOf(JRadioButtonMenuItem.class, findAction(theme, "view.theme-dark"));
      var light = findAction(theme, "view.theme-light");
      var world = assertInstanceOf(JCheckBoxMenuItem.class, findAction(show, "scene.toggle-world"));
      var extension = findAction(view, "extension.inspect");
      assertTrue(dark.isSelected());
      assertFalse(world.isSelected());
      assertTrue(extension.isEnabled());

      StudioTheme.install(Theme.LIGHT);
      context.unavailable.put("view.theme-dark", "Theme changes are unavailable.");
      context.unavailable.put("extension.inspect", "No extension is active.");
      context.selected.add("scene.toggle-world");
      selectMenu(view);
      assertFalse(dark.isEnabled());
      assertEquals("Theme changes are unavailable.", dark.getToolTipText());
      assertFalse(dark.isSelected());
      assertTrue(light.isSelected());
      assertTrue(world.isSelected());
      assertSame(extension, findAction(view, "extension.inspect"));
      assertFalse(extension.isEnabled());
      assertEquals("No extension is active.", extension.getToolTipText());

      context.unavailable.remove("view.theme-dark");
      context.selected.clear();
      selectMenu(theme);
      selectMenu(show);
      assertTrue(dark.isEnabled());
      assertNull(dark.getToolTipText());
      assertTrue(light.isSelected());
      assertFalse(world.isSelected());
    });
  }

  @Test
  void nativeAppMenuDispatchUsesAvailabilityGuard() {
    var context = new FakeContext();
    context.unavailable.put("help.about", "About is unavailable.");

    MenuBars.dispatch(context, "help.about");

    assertTrue(context.ran.isEmpty());
    assertEquals("About is unavailable.", context.status);
  }

  private static void selectMenu(JMenu menu) {
    for (var listener : menu.getMenuListeners()) {
      listener.menuSelected(new MenuEvent(menu));
    }
  }

  private static JMenu submenu(JMenu parent, String title) {
    for (var component : parent.getMenuComponents()) {
      if (component instanceof JMenu menu && title.equals(menu.getText())) return menu;
    }
    throw new AssertionError("Missing submenu " + title);
  }

  private static JMenuItem findAction(JMenu menu, String id) {
    for (int index = 0; index < menu.getItemCount(); index++) {
      var item = menu.getItem(index);
      if (item != null && id.equals(item.getClientProperty("studio.actionId"))) {
        return item;
      }
    }
    throw new AssertionError("Missing menu action " + id);
  }

  @SuppressWarnings("unchecked")
  private static JList<StudioAction> list(Container root) {
    return (JList<StudioAction>) find(root, JList.class, "commandPaletteActions");
  }

  private static void invoke(JComponent component, String action) {
    var value = component.getActionMap().get(action);
    assertNotNull(value);
    value.actionPerformed(new ActionEvent(component, ActionEvent.ACTION_PERFORMED, action));
  }

  private static <T extends Component> T find(Container root, Class<T> type, String name) {
    for (var component : root.getComponents()) {
      if (type.isInstance(component)
          && component instanceof JComponent child
          && name.equals(child.getName())) {
        return type.cast(component);
      }
      if (component instanceof Container container) {
        var found = find(container, type, name);
        if (found != null) {
          return found;
        }
      }
    }
    return null;
  }

  private static <T extends Component> T find(Container root, Class<T> type) {
    if (type.isInstance(root)) return type.cast(root);
    for (var component : root.getComponents()) {
      if (type.isInstance(component)) return type.cast(component);
      if (component instanceof Container container) {
        var found = find(container, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static final class FakeContext implements ActionContext {
    private final Map<String, String> unavailable = new HashMap<>();
    private final Map<String, String> names = new HashMap<>();
    private final Map<String, String> paletteNames = new HashMap<>();
    private final SiteActions layer = new SiteActions();
    private final Set<String> selected = new HashSet<>();
    private final List<String> ran = new ArrayList<>();
    private Component designHistoryOrigin;
    private String status;

    @Override
    public void run(String id) {
      ran.add(id);
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {
      status = text;
    }

    @Override
    public String unavailableReason(String id) {
      return unavailable.get(id);
    }

    @Override
    public String actionName(StudioAction action) {
      return names.getOrDefault(action.id(), action.name());
    }

    @Override
    public String paletteActionName(StudioAction action) {
      return paletteNames.getOrDefault(action.id(), actionName(action));
    }

    @Override
    public boolean designUndoAt(Component focused) {
      return focused != null && focused == designHistoryOrigin;
    }

    @Override
    public SiteActions siteActions() {
      return layer;
    }

    @Override
    public boolean isActionSelected(String id) {
      return selected.contains(id);
    }
  }
}
