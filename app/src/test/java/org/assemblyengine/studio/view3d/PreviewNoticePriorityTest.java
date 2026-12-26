package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// The notices that can stand together in the one footer slot, and which of them wins.
class PreviewNoticePriorityTest {
  private static final String NO_PLACE =
      "The engine reports no cells or outline for ghost, so there is nothing to show.";

  @BeforeEach
  void theme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private static View3dPane pane() throws Exception {
    var holder = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      holder[0] = new View3dPane(new TestScene(), text -> {});
      holder[0].setSize(900, 600);
      layoutAll(holder[0]);
      holder[0].selectElement("ghost", null);
      holder[0].designFacts(DesignState.Facts.empty());
    });
    return holder[0];
  }

  private static void layoutAll(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layoutAll(child);
  }

  private static void onEdt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
  }

  private static boolean shows(View3dPane pane, String name) {
    var text = find(pane, name);
    return text != null && SwingUtilities.isDescendingFrom(text, pane);
  }

  private static JTextArea find(Component component, String name) {
    if (component instanceof JTextArea area && name.equals(area.getName())) return area;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, name);
        if (found != null) return found;
      }
    return null;
  }

  @Test
  void aSelectionWithNoPlaceSaysSoWhereThePersonIsLooking() throws Exception {
    var pane = pane();
    try {
      onEdt(() -> {
        assertTrue(shows(pane, "previewNoPlace"));
        assertEquals(NO_PLACE, find(pane, "previewNoPlace").getText());
        pane.designFacts(DesignState.Facts.empty().withEngine(DesignState.Engine.CHECKING));
        assertEquals(
            "Where ghost is isn’t known yet. The engine is still checking the design.",
            find(pane, "previewNoPlace").getText());
        pane.selectElement(null, null);
        assertFalse(shows(pane, "previewNoPlace"));
      });
    } finally {
      onEdt(pane::close);
    }
  }

  @Test
  void theNoPlaceReasonFitsInEveryThemeAtNormalAndNarrowWidths() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      onEdt(() -> StudioTheme.install(theme));
      for (int width : new int[] {900, 320}) {
        var pane = pane();
        try {
          onEdt(() -> {
            pane.setSize(width, 520);
            layoutAll(pane);
            layoutAll(pane);
            var text = find(pane, "previewNoPlace");
            assertTrue(text.getHeight() > 0 && text.getWidth() <= width, "fits");
            var image = new BufferedImage(width, 520, BufferedImage.TYPE_INT_RGB);
            var g = image.createGraphics();
            pane.printAll(g);
            g.dispose();
            try {
              ImageIO.write(
                  image,
                  "png",
                  output.resolve("preview-no-place-" + theme.id() + "-" + width + ".png").toFile());
            } catch (IOException e) {
              throw new UncheckedIOException(e);
            }
          });
        } finally {
          onEdt(pane::close);
        }
      }
    }
  }

  @Test
  void aSolveOwnerOutranksTheNoPlaceReasonAndTheReasonOutranksAGeneralHint() throws Exception {
    var pane = pane();
    try {
      onEdt(() -> {
        pane.setSeeThrough(true);
        assertTrue(shows(pane, "previewNoPlace"), "the reason beats the terrain hint");
        assertFalse(shows(pane, "previewTerrainNotice"));

        pane.solvingElements(true, List.of("grade"));
        assertTrue(shows(pane, "previewSolvingElements"), "the owner of the solve beats it");
        assertFalse(shows(pane, "previewNoPlace"));

        pane.solvingElements(false, List.of());
        assertTrue(shows(pane, "previewNoPlace"), "nothing was dropped for good");
        pane.selectElement(null, null);
        assertNotNull(find(pane, "previewTerrainNotice"));
        assertTrue(shows(pane, "previewTerrainNotice"), "the hint returns when the reason ends");
      });
    } finally {
      onEdt(pane::close);
    }
  }

  /// An error that judges only the finished plan refuses no solve, so the way to the element whose
  /// solve draws the selection stays.
  @Test
  void theOwnerOfASolveStaysNamedUnlessAnErrorRefusesTheSolve() throws Exception {
    var pane = pane();
    try {
      onEdt(() -> {
        pane.solvingElements(true, List.of("grade"));
        pane.designFacts(withError("AE5004"));
        assertTrue(shows(pane, "previewSolvingElements"));
        pane.designFacts(withError("AE1001"));
        assertFalse(shows(pane, "previewSolvingElements"));
      });
    } finally {
      onEdt(pane::close);
    }
  }

  private static DesignState.Facts withError(String code) {
    var finding =
        new LanguageServer.Diagnostic("yard.ae", 0, 0, 1, 1, code, null, "cause", "Refused.");
    return DesignState.of(new UnavailableLanguageServer(), List.of(finding))
        .withEngine(DesignState.Engine.READY);
  }

  @Test
  void loadingProgressOutranksTheNoPlaceReason() throws Exception {
    var pane = pane();
    try {
      onEdt(() -> {
        pane.showPreviewProgress(
            new TileStreamer.PreviewProgress(
                "Loading the world: 10%", 1, 10, null, () -> {}, null));
        assertFalse(shows(pane, "previewNoPlace"));
        assertTrue(shows(pane, "previewLoadingText"));
      });
    } finally {
      onEdt(pane::close);
    }
  }
}
