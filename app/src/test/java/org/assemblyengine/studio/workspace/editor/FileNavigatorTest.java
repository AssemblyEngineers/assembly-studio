package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.event.ListDataEvent;
import javax.swing.event.ListDataListener;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.QuickPicker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class FileNavigatorTest {
  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private static QuickPicker<Path> picker(List<Path> files, List<Path> opened) {
    return FileNavigator.createPicker(files, opened::add, null, new QuickPicker.Recents(5));
  }

  @Test
  void filtersCaseInsensitivelyAndOpensSelectedFileWithEnter() throws Exception {
    var files = List.of(Path.of("plots/East.ae"), Path.of("roads/main.ae"));
    var opened = new ArrayList<Path>();
    SwingUtilities.invokeAndWait(() -> {
      var picker = picker(files, opened);
      var search = find(picker, JTextField.class, "fileNavigatorSearch");
      var list = picker.results();
      assertNotNull(search);
      assertEquals("Search site files", search.getAccessibleContext().getAccessibleName());
      assertEquals("choose", search.getInputMap().get(javax.swing.KeyStroke.getKeyStroke("ENTER")));
      assertEquals(
          "close",
          picker
              .getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
              .get(javax.swing.KeyStroke.getKeyStroke("ESCAPE")));
      search.setText("EAST");
      assertEquals(1, list.getModel().getSize());
      assertEquals(files.get(0), list.getSelectedValue());
      invoke(search, "choose");
    });
    assertEquals(List.of(files.get(0)), opened);
  }

  @Test
  void aFileNameBeatsAFolderNameAndRecentFilesComeFirst() throws Exception {
    var files =
        List.of(
            Path.of("roads/yard/signals.ae"), Path.of("yard/notes.ae"), Path.of("plots/yard.ae"));
    SwingUtilities.invokeAndWait(() -> {
      var recents = new QuickPicker.Recents(5);
      var picker = FileNavigator.createPicker(files, p -> {}, null, recents);
      picker.search().setText("yard");
      assertEquals(
          List.of(Path.of("plots/yard.ae"), files.get(0), files.get(1)),
          picker.rows(),
          "the file called yard first, then the files inside folders called yard");
      picker.search().setText("");
      picker.results().setSelectedValue(files.get(1), false);
      picker.chooseSelected();
      assertEquals(
          files.get(1), FileNavigator.createPicker(files, p -> {}, null, recents).rows().get(0));
    });
  }

  @Test
  void arrowsNavigateFromSearchAndEmptyFilterClearsSelection() throws Exception {
    var files = List.of(Path.of("site.ae"), Path.of("plots/east.ae"));
    SwingUtilities.invokeAndWait(() -> {
      var picker = picker(files, new ArrayList<>());
      var search = picker.search();
      var list = picker.results();
      invoke(search, "next");
      assertEquals(files.get(1), list.getSelectedValue());
      invoke(search, "previous");
      assertEquals(files.get(0), list.getSelectedValue());
      search.setText("missing");
      assertEquals(-1, list.getSelectedIndex());
      assertEquals("No text files in this site match your search.", picker.message().getText());
      assertNull(list.getSelectedValue());
      var clear = find(picker, javax.swing.JButton.class, "fileNavigatorClearSearch");
      assertTrue(clear.isVisible());
      clear.doClick();
      assertEquals("", search.getText());
      assertEquals(files.size(), list.getModel().getSize());
    });
  }

  @Test
  void enterDoesNothingWhenFilterHasNoMatch() throws Exception {
    var opened = new ArrayList<Path>();
    SwingUtilities.invokeAndWait(() -> {
      var picker = picker(List.of(Path.of("site.ae")), opened);
      picker.search().setText("absent");
      invoke(picker.search(), "choose");
    });
    assertTrue(opened.isEmpty());
  }

  @Test
  void largeFilterPublishesOneAddedIntervalAndPreservesSelectionAndOrder() throws Exception {
    var files = new ArrayList<Path>();
    files.add(Path.of("site.ae"));
    for (int i = 0; i < 5000; i++) files.add(Path.of("folder/file-" + i + ".ae"));
    files.add(Path.of("large.ae"));
    var opened = new ArrayList<Path>();
    SwingUtilities.invokeAndWait(() -> {
      var picker = picker(files, opened);
      var search = picker.search();
      JList<Path> list = picker.results();
      var additions = new AtomicInteger();
      var removals = new AtomicInteger();
      list.getModel()
          .addListDataListener(
              new ListDataListener() {
                public void intervalAdded(ListDataEvent event) {
                  additions.incrementAndGet();
                }

                public void intervalRemoved(ListDataEvent event) {
                  removals.incrementAndGet();
                }

                public void contentsChanged(ListDataEvent event) {}
              });
      list.setSelectedIndex(4000);
      var selected = files.get(4000);
      search.setText("folder");
      assertEquals(1, additions.get());
      assertEquals(1, removals.get());
      assertEquals(5000, list.getModel().getSize());
      assertEquals(files.get(1), list.getModel().getElementAt(0));
      assertEquals(files.get(5000), list.getModel().getElementAt(4999));
      assertEquals(selected, list.getSelectedValue());
      invoke(search, "choose");
      assertEquals(List.of(selected), opened);
      search.setText("no matching file");
      assertEquals(0, list.getModel().getSize());
      assertNull(list.getSelectedValue());
    });
  }

  @Test
  void emptySiteRefreshesThroughTheActionRegistry() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var runs = new ArrayList<String>();
      var picker =
          FileNavigator.createPicker(
              List.of(), ignored -> {}, actions(runs), new QuickPicker.Recents(5));
      var refresh = find(picker, javax.swing.JButton.class, "fileNavigatorRefresh");
      assertTrue(refresh.isVisible());
      refresh.doClick();
      assertEquals(List.of("file.refresh-site"), runs);
      var withFiles =
          FileNavigator.createPicker(
              List.of(Path.of("site.ae")),
              ignored -> {},
              actions(runs),
              new QuickPicker.Recents(5));
      assertFalse(find(withFiles, javax.swing.JButton.class, "fileNavigatorRefresh").isVisible());
    });
  }

  @Test
  void filePickerAndEmptyStatesFitAllThemes() throws Exception {
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        for (var state : List.of("ready", "no-match", "empty")) {
          var files =
              state.equals("empty")
                  ? List.<Path>of()
                  : List.of(
                      Path.of("site.ae"),
                      Path.of("deeply-nested-design-folder".repeat(6), "east.ae"));
          var picker =
              FileNavigator.createPicker(
                  files, ignored -> {}, actions(new ArrayList<>()), new QuickPicker.Recents(5));
          if (state.equals("no-match")) picker.search().setText("not a design file");
          var surface = new org.assemblyengine.studio.ui.Popover(picker);
          surface.setSize(surface.getPreferredSize());
          layout(surface);
          assertEquals(StudioTheme.px("dialog-width-wide"), picker.getWidth());
          var image =
              new BufferedImage(
                  surface.getWidth(), surface.getHeight(), BufferedImage.TYPE_INT_ARGB);
          var graphics = image.createGraphics();
          surface.paint(graphics);
          graphics.dispose();
          try {
            var output = Path.of(System.getProperty("studio.screenshots"));
            java.nio.file.Files.createDirectories(output);
            javax.imageio.ImageIO.write(
                image,
                "png",
                output.resolve("file-navigator-" + state + "-" + theme.id() + ".png").toFile());
          } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
          }
        }
      });
    }
  }

  private static ActionContext actions(List<String> runs) {
    return new ActionContext() {
      public void run(String id) {
        runs.add(id);
      }

      public String commandLine(String id) {
        return null;
      }

      public void status(String text) {}
    };
  }

  private static void layout(Container root) {
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private static void invoke(JComponent component, String name) {
    var action = component.getActionMap().get(name);
    assertNotNull(action, name);
    action.actionPerformed(new ActionEvent(component, ActionEvent.ACTION_PERFORMED, name));
  }

  private static <T extends Component> T find(Container root, Class<T> type, String name) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child) && name.equals(child.getName())) return type.cast(child);
      if (child instanceof Container nested) {
        var found = find(nested, type, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
