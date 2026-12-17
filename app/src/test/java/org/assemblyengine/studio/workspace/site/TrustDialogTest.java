package org.assemblyengine.studio.workspace.site;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.Test;

class TrustDialogTest {
  @Test
  void trustRequiresAnExplicitChoiceAndTheDialogFitsAllThemes() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var scaffold = TrustDialog.createScaffold(Path.of("/sites/city"));
        scaffold.setSize(scaffold.getPreferredSize());
        layout(scaffold);
        assertEquals(DialogScaffold.Width.COMPACT.pixels(), scaffold.getWidth());
        var intro = scaffold.introText();
        assertNotNull(intro);
        assertTrue(intro.getText().contains("can run code from this site’s extensions"));
        assertTrue(intro.getText().contains("you’ve already approved"));
        assertTrue(
            intro.getHeight() >= intro.getPreferredSize().height,
            "the extension-code warning must remain visible");
        var trust = button(scaffold, "Trust this site");
        var cancel = button(scaffold, "Cancel");
        assertTrue(trust.isEnabled() && cancel.isEnabled());
        assertTrue(trust.getWidth() >= trust.getPreferredSize().width);
        assertSame(scaffold.closeButton(), cancel);
        assertSame(scaffold.primaryButton(), trust);
        assertEquals(cancel.getParent(), trust.getParent());
        assertTrue(trust.getX() > cancel.getX(), "the primary action is last");
        assertSame(cancel, scaffold.defaultButton(), "Return cancels rather than trusting");
        var image =
            new BufferedImage(
                scaffold.getWidth(), scaffold.getHeight(), BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        scaffold.paint(graphics);
        graphics.dispose();
        try {
          ImageIO.write(image, "png", output.resolve("trust-site-" + theme.id() + ".png").toFile());
        } catch (IOException failure) {
          throw new UncheckedIOException(failure);
        }
      });
    }
  }

  private static void layout(Container root) {
    root.doLayout();
    for (Component child : root.getComponents())
      if (child instanceof Container nested) layout(nested);
  }

  private static JButton button(Container root, String text) {
    for (Component child : root.getComponents()) {
      if (child instanceof JButton button && text.equals(button.getText())) return button;
      if (child instanceof Container nested) {
        var found = button(nested, text);
        if (found != null) return found;
      }
    }
    return null;
  }
}
