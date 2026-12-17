package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Popover;
import org.assemblyengine.studio.workspace.site.ElementLocation;
import org.junit.jupiter.api.Test;

class ElementNavigatorTest {
  private static Element element(String name, String kind, String path, int first, int last) {
    return new Element(name, kind, "kernel", path, first, last, null);
  }

  @Test
  void validatesPathsAndRanges() {
    var files = List.of(Path.of("plots/east.ae"));
    assertEquals(
        new ElementLocation(files.getFirst(), 2),
        ElementLocation.from(element("x", "kind", "plots/east.ae", 1, 2), files).orElseThrow());
    for (var bad :
        List.of(
            element("x", "k", "../east.ae", 0, 1),
            element("x", "k", "/plots/east.ae", 0, 1),
            element("x", "k", "plots/../plots/east.ae", 0, 1),
            element("x", "k", "bad\u0000.ae", 0, 1),
            element("x", "k", "plots/east.ae", -1, 1),
            element("x", "k", "plots/east.ae", 2, 1),
            element("x", "k", "plots/east.ae", 0, Integer.MAX_VALUE))) {
      assertTrue(ElementLocation.from(bad, files).isEmpty());
    }
  }

  @Test
  void filtersAndNavigatesSnapshot() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var a = element("bridge", "structure", "plots/east.ae", 0, 2);
      var b = element("yard", "route", "plots/yard.ae", 1, 2);
      var source = new ArrayList<>(List.of(a, b));
      var opened = new ArrayList<Element>();
      var picker =
          ElementNavigator.createPicker(
              source, opened::add, null, new org.assemblyengine.studio.ui.QuickPicker.Recents(5));
      source.clear();
      var search = picker.search();
      var list = picker.results();
      assertEquals(2, list.getModel().getSize());
      search.setText("ROUTE");
      assertEquals(b, list.getSelectedValue());
      search.setText("plots/east");
      assertEquals(a, list.getSelectedValue());
      search.setText("missing");
      assertNull(list.getSelectedValue());
      invoke(search, "choose");
      assertTrue(opened.isEmpty());
      assertEquals("No elements match your search.", picker.message().getText());
      search.setText("");
      assertEquals(2, list.getModel().getSize());
      invoke(search, "next");
      assertEquals(b, list.getSelectedValue());
      invoke(search, "choose");
      assertEquals(List.of(b), opened);
    });
  }

  @Test
  void searchesElement1500Of2000WhileCappingDisplayedMatches() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var elements =
          java.util.stream.IntStream.rangeClosed(1, 2000)
              .mapToObj(index -> element("element-" + index, "structure", "site.ae", 0, 1))
              .toList();
      var opened = new ArrayList<Element>();
      var picker = ElementNavigator.createPicker(elements, opened::add, null);
      assertEquals(1000, picker.rows().size());
      picker.search().setText("element-1500");
      assertEquals(List.of(elements.get(1499)), picker.rows());
      invoke(picker.search(), "choose");
      assertEquals(List.of(elements.get(1499)), opened);
    });
  }

  @Test
  void emptyElementsOfferEngineSettingsThroughTheActionRegistry() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var checked = new ArrayList<String>();
      var runs = new ArrayList<String>();
      var actions =
          new org.assemblyengine.studio.actions.ActionContext() {
            public String unavailableReason(String id) {
              checked.add(id);
              return null;
            }

            public void run(String id) {
              runs.add(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          };
      var picker =
          ElementNavigator.createPicker(
              List.of(),
              ignored -> {},
              actions,
              new org.assemblyengine.studio.ui.QuickPicker.Recents(5));
      var buttons = new ArrayList<JButton>();
      collectButtons(picker, buttons);
      var engine =
          buttons.stream()
              .filter(button -> button.getText().equals("Engine settings"))
              .findFirst()
              .orElseThrow();
      assertTrue(engine.isVisible());
      engine.doClick();
      assertEquals(List.of("engine.settings"), checked);
      assertEquals(List.of("engine.settings"), runs);
    });
  }

  private static void collectButtons(Container root, List<JButton> buttons) {
    for (var child : root.getComponents()) {
      if (child instanceof JButton button) buttons.add(button);
      if (child instanceof Container nested) collectButtons(nested, buttons);
    }
  }

  @Test
  void screenshotsInAllThemes() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : List.of(Theme.LIGHT, Theme.DARK, Theme.HIGH_CONTRAST)) {
      var image = new BufferedImage[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var panel =
            ElementNavigator.createPicker(
                List.of(element("bridge", "structure", "plots/east.ae", 0, 1)),
                ignored -> {},
                null,
                new org.assemblyengine.studio.ui.QuickPicker.Recents(5));
        assertEquals(StudioTheme.px("dialog-width-wide"), panel.getPreferredSize().width);
        var surface = new Popover(panel);
        surface.setSize(surface.getPreferredSize());
        layout(surface);
        image[0] =
            new BufferedImage(surface.getWidth(), surface.getHeight(), BufferedImage.TYPE_INT_ARGB);
        var graphics = image[0].createGraphics();
        surface.printAll(graphics);
      });
      ImageIO.write(
          image[0],
          "png",
          output.resolve("element-navigator-" + theme.name().toLowerCase() + ".png").toFile());
    }
  }

  private static void layout(Container c) {
    c.doLayout();
    for (var child : c.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private static void invoke(JComponent c, String name) {
    c.getActionMap().get(name).actionPerformed(new ActionEvent(c, 0, name));
  }

  private static <T extends Component> T find(Container root, Class<T> type) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child)) return type.cast(child);
      if (child instanceof Container nested) {
        var found = find(nested, type);
        if (found != null) return found;
      }
    }
    return null;
  }
}
