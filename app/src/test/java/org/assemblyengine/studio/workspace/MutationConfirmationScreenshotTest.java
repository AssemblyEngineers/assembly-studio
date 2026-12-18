package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.swing.JRootPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Apply and roll back open as separate prefilled confirmations, in every theme.
class MutationConfirmationScreenshotTest {
  @TempDir Path temp;
  // A servers file is machine-local and never in the site, so it has a folder of its own.
  @TempDir Path machine;

  private CommandDefaults defaults() {
    return new CommandFixture(temp)
        .plans(List.of("p-aaaaaaaaaaaaaaaa"), "p-aaaaaaaaaaaaaaaa")
        .receipts(List.of("r-000000000002"), "r-000000000002")
        .rollback(List.of("r-000000000002"))
        .servers(machine.resolve("servers.json"), List.of("sandbox"), "sandbox")
        .build();
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (Component child : container.getComponents()) layout(child);
  }

  @Test
  void applyAndRollBackConfirmationsFitInEveryTheme() throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    int width = DialogScaffold.Width.COMPACT.pixels();
    for (Theme theme : Theme.values()) {
      for (var mode : List.of(MutationReview.Mode.APPLY, MutationReview.Mode.ROLLBACK)) {
        var image = new BufferedImage[1];
        SwingUtilities.invokeAndWait(() -> {
          StudioTheme.install(theme);
          var panel =
              new MutationPanel(
                  temp,
                  null,
                  new MutationRuns(),
                  mode,
                  WorkspaceEngine.fixed(new Engine(Path.of("/stand-in-engine/ae"))),
                  (m, e, s, c, n, id) -> null);
          panel.refreshDefaults(defaults());
          assertEquals(width, panel.getPreferredSize().width);
          panel.setSize(panel.getPreferredSize());
          layout(panel);
          panel.setSize(panel.getPreferredSize());
          layout(panel);
          assertEquals("Cancel", panel.closeButton().getText());
          assertNull(panel.defaultButton());
          var root = new JRootPane();
          root.setContentPane(panel);
          root.setDefaultButton(panel.defaultButton());
          assertTrue(panel.closeButton().getWidth() > 0);
          image[0] =
              new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_ARGB);
          var graphics = image[0].createGraphics();
          panel.printAll(graphics);
          graphics.dispose();
          panel.close();
        });
        ImageIO.write(
            image[0],
            "png",
            output
                .resolve(
                    "mutation-confirmation-"
                        + mode.name().toLowerCase(Locale.ROOT)
                        + "-"
                        + theme.id()
                        + "-"
                        + width
                        + ".png")
                .toFile());
      }
    }
  }
}
