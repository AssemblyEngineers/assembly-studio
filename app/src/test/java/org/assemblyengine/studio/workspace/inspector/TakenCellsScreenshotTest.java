package org.assemblyengine.studio.workspace.inspector;

import java.awt.Container;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.lsp.LanguageServer.Taken;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Paints the cells an element lost to a later element in Top and Side, the inspector sentence and
/// the editor gutter mark in each theme, into the screenshots folder for a person to look at.
class TakenCellsScreenshotTest {
  private static final Element FLOOR =
      new Element(
          "floor", "cells", "kernel", "site.ae", 0, 1, null, 0, 1, List.of(new Taken("gate", 4)));
  private static final Element WALL =
      new Element(
          "wall",
          "cells",
          "kernel",
          "site.ae",
          4,
          5,
          null,
          0,
          1,
          List.of(
              new Taken("north_gate_frame", 40),
              new Taken("south_gate_frame", 31),
              new Taken("service_window", 12)));
  private static final Element GATE = new Element("gate", "cells", "kernel", "site.ae", 2, 3, null);

  @ParameterizedTest
  @EnumSource(Theme.class)
  void takenCellsInTopSideInspectorAndGutter(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      try {
        planAndSection(theme);
        inspector(theme);
        gutter(theme);
      } catch (java.io.IOException failure) {
        throw new IllegalStateException(failure);
      }
    });
  }

  private static void planAndSection(Theme theme) throws java.io.IOException {
    var cells =
        Map.of(
            "floor",
            List.of(
                new Run(64, 0, 0, 4, "write", "minecraft:stone"),
                new Run(64, 0, 4, 4, "write", "minecraft:stone", "gate"),
                new Run(64, 1, 0, 8, "adopt", null),
                new Run(65, 0, 0, 8, "write", "minecraft:stone", "gate")),
            "gate",
            List.of(
                new Run(64, 0, 4, 4, "write", "minecraft:air"),
                new Run(64, 2, 0, 8, "clear", "minecraft:air"),
                new Run(65, 0, 0, 8, "write", "minecraft:air")));
    var view = new SchematicView();
    view.setSize(420, 240);
    view.setSite(List.of(FLOOR, GATE), cells, List.of());
    view.setLayerY(64);
    view.fitBounds(new LanguageServer.Box(0, 64, 0, 7, 64, 2));
    write(theme, "taken-top", view);
    view.setMode(SchematicView.Mode.ELEVATION);
    view.setSectionZ(0);
    write(theme, "taken-side", view);
  }

  private static void inspector(Theme theme) throws java.io.IOException {
    var server =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "elementsSnapshot" -> Optional.empty();
                      case "connectionGeneration", "elementsRevision", "designCheckRevision" -> 0L;
                      case "fileVersions" -> Map.of("site.ae", 1);
                      case "checkingDesign" -> false;
                      case "elements" -> List.of(FLOOR, GATE, WALL);
                      case "components" ->
                          List.of(new LanguageServer.Component("kernel", "1.0", "kernel"));
                      case "elementCells" -> Optional.empty();
                      case "diagnostics" -> List.of();
                      case "toString" -> "test language server";
                      default -> throw new AssertionError("Unexpected call: " + method);
                    });
    var selection = new ElementSelection();
    var inspector =
        new ElementInspector(
            server,
            new SchematicView(),
            selection,
            new WorkspaceClient(
                new org.assemblyengine.studio.demo.RecordedServe(
                    Path.of(System.getProperty("studio.root"), "demo/serve"))),
            (edit, done) -> {
              throw new AssertionError("Unexpected edit");
            },
            action -> {});
    selection.select("floor");
    inspector.setSize(360, 200);
    layoutTree(inspector);
    layoutTree(inspector);
    write(theme, "taken-inspector", inspector);
    selection.select("wall");
    layoutTree(inspector);
    layoutTree(inspector);
    write(theme, "taken-inspector-long", inspector);
    inspector.dispose();
  }

  private static void gutter(Theme theme) throws java.io.IOException {
    var empty = new UnavailableLanguageServer();
    var server =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    method.getName().equals("elements")
                        ? List.of(FLOOR, GATE)
                        : method.invoke(empty, args));
    var editor =
        new AeEditor(
            Path.of("site.ae"), "cells floor { box = 1 }\n\ncells gate { box = 2 }\n\n", server);
    try {
      editor.component().setSize(420, 120);
      layoutTree(editor.component());
      editor.refresh();
      write(theme, "taken-gutter", editor.component());
    } finally {
      editor.dispose();
    }
  }

  private static void write(Theme theme, String name, JComponent component)
      throws java.io.IOException {
    var size = component.getSize();
    var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    component.printAll(graphics);
    graphics.dispose();
    var folder = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(folder);
    ImageIO.write(
        image, "png", folder.resolve(name + "-" + theme.name().toLowerCase() + ".png").toFile());
  }

  private static void layoutTree(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents()) {
      if (child instanceof Container container) layoutTree(container);
    }
  }
}
