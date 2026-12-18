package org.assemblyengine.studio.workspace.findings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.inspector.DesignMessage;
import org.assemblyengine.studio.workspace.inspector.DesignMessages;
import org.junit.jupiter.api.Test;

/// The finding card under a source line shows its whole button row at every editor width.
class FindingCardLayoutTest {
  private static final String SOURCE =
      """
      site site2 {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0, -64, 0] max = [255, 319, 255] }
      }
      cells platform {
        box = { min = [14, 70, 99] max = [22, 70, 107] }
        block = "minecraft:stone"
      }
      """;

  /// The finding a new site shows first, in the engine's words.
  private static Findings.Finding misplacedBlock() {
    return Findings.fromDiagnostic(
        new Diagnostic(
            "site.ae",
            5,
            0,
            5,
            1,
            "AE2002",
            "block.placement",
            "not_accepted",
            "`site.ae` holds only the site block, so a `cells` block cannot be here.\n"
                + "Move this block to a design file, such as `platform.ae`.",
            null,
            "Move this block to a design file, such as `platform.ae`.",
            ""));
  }

  private static DesignMessage message() {
    var messages =
        new DesignMessages(
            null,
            null,
            new UnavailableLanguageServer(),
            null,
            null,
            (address, id) -> {},
            null,
            null,
            finding -> {});
    messages.onNewDesignFile((name, finding) -> {}, file -> false, (file, finding) -> {});
    return messages.finding(misplacedBlock());
  }

  @Test
  void everyButtonOfTheCardIsInsideItAtEveryEditorWidth() throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (Theme theme : Theme.values()) {
      // 366 is the editor of the reported window; the others cross each wrap of the button row.
      for (int width = 200; width <= 900; width += width == 360 ? 6 : width == 366 ? 14 : 20) {
        int at = width;
        var image = new BufferedImage[1];
        SwingUtilities.invokeAndWait(() -> {
          StudioTheme.install(theme);
          var editor = new AeEditor(Path.of("site.ae"), SOURCE, new UnavailableLanguageServer());
          var scroll = editor.component();
          scroll.setSize(at, 420);
          layout(scroll);
          var card = new FindingCard(message(), () -> {});
          editor.showCard(5, card, false);
          layout(scroll);
          layout(scroll);

          assertEquals(List.of("Move block…", "Go to source", "Details"), inside(card, at));
          image[0] =
              new BufferedImage(scroll.getWidth(), scroll.getHeight(), BufferedImage.TYPE_INT_ARGB);
          var graphics = image[0].createGraphics();
          scroll.printAll(graphics);
          graphics.dispose();
          // Opening Details makes the card taller, and the same rule holds for what it adds.
          for (var button : buttons(card, new ArrayList<>()))
            if ("Details".equals(button.getText())) button.doClick();
          layout(scroll);
          layout(scroll);
          assertEquals(List.of("Move block…", "Go to source", "Details", "Copy"), inside(card, at));
          // The card itself is inside the part of the editor that is on screen.
          var seen = editor.area().getVisibleRect();
          assertTrue(
              seen.x <= card.getX() && card.getX() + card.getWidth() <= seen.x + seen.width,
              "at " + at + " px the card " + card.getBounds() + " leaves the editor " + seen);

          editor.dispose();
        });
        if (at == 366 || at == 640)
          ImageIO.write(
              image[0],
              "png",
              output.resolve("finding-card-repair-" + theme.id() + "-" + at + ".png").toFile());
      }
    }
  }

  /// The labels of the card's shown buttons, after checking that the card cuts none of them off.
  private static List<String> inside(FindingCard card, int width) {
    var labels = new ArrayList<String>();
    var cardBox = new Rectangle(0, 0, card.getWidth(), card.getHeight());
    for (var button : buttons(card, new ArrayList<>())) {
      if (!visible(button, card)) continue;
      var box = SwingUtilities.convertRectangle(button.getParent(), button.getBounds(), card);
      assertTrue(
          cardBox.contains(box),
          "at " + width + " px the card " + cardBox + " cuts off " + name(button) + " " + box);
      if (button.getText() != null && !button.getText().isEmpty()) labels.add(button.getText());
    }
    return labels;
  }

  private static boolean visible(Component component, Component root) {
    for (var at = component; at != null && at != root.getParent(); at = at.getParent())
      if (!at.isVisible()) return false;
    return true;
  }

  private static String name(AbstractButton button) {
    return button.getText() == null || button.getText().isEmpty()
        ? String.valueOf(button.getAccessibleContext().getAccessibleName())
        : button.getText();
  }

  private static List<AbstractButton> buttons(Container root, List<AbstractButton> found) {
    for (var child : root.getComponents()) {
      if (child instanceof AbstractButton button) found.add(button);
      else if (child instanceof Container inner) buttons(inner, found);
    }
    return found;
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (Component child : container.getComponents()) layout(child);
  }
}
