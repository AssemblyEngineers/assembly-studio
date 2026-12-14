package org.assemblyengine.studio.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JToolTip;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Paints a finding's hover card the way its tooltip draws it, since a tooltip opens in a window of
/// its own that cannot be painted headless.
class HoverCardTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));

  /// A card's HTML and the picture of it painted in a tooltip.
  private record Card(String html, BufferedImage image) {}

  @ParameterizedTest
  @EnumSource(Theme.class)
  void hoverCardQuotesTheCatalog(Theme theme) throws Exception {
    var card = new AtomicReference<Card>();
    SwingUtilities.invokeAndWait(() -> card.set(firstFindingCard(theme)));

    Files.createDirectories(OUT);
    ImageIO.write(card.get().image(), "png", OUT.resolve("hover-" + theme.id() + ".png").toFile());

    var html = card.get().html();
    assertTrue(html.contains("The element east_approach and another element set one cell"));
    assertTrue(html.contains("Move or shrink one of the elements"));
  }

  @Test
  void backticksInTheCatalogsWordsBecomeCodeText() {
    assertEquals(
        "Move this block to a design file, such as <code>platform.ae</code>.",
        HoverCard.codeSpans("Move this block to a design file, such as `platform.ae`."));
    // A lone backtick is not a pair and stays as it is.
    assertEquals("a ` b", HoverCard.codeSpans("a ` b"));
  }

  /// Builds the card for the demo site's first finding. Runs on the event dispatch thread.
  private static Card firstFindingCard(Theme theme) {
    StudioTheme.install(theme);
    var lsp = DemoSite.open(ROOT.resolve("demo/sites/neotrains-east")).lsp();
    var diagnostic = lsp.diagnostics().getFirst();
    var html =
        HoverCard.html(diagnostic, lsp.catalog(diagnostic.code()), Path.of(diagnostic.file()));

    var tip = new JToolTip();
    tip.setTipText(html);
    var size = tip.getPreferredSize();
    tip.setSize(size);

    var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    tip.printAll(graphics);
    graphics.dispose();
    return new Card(html, image);
  }
}
