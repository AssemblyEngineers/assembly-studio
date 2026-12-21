package org.assemblyengine.studio.workspace.site;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import javax.swing.TransferHandler;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.PathText;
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

  /// The sheet shows the site under a synthetic home folder as `~/…` on one line, cut in the middle
  /// when it is still too wide, and keeps the full path in the tooltip, the accessible description
  /// and Copy.
  @Test
  void theSitePathIsOneShortLineWithTheFullPathReachable() throws Exception {
    var home = Path.of("/home/tester").toAbsolutePath();
    var given = System.getProperty("user.home");
    System.setProperty("user.home", home.toString());
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        checkSitePath(home.resolve("sites/harbor"), "~/sites/harbor");
        var deep =
            home.resolve(
                "projects/clients/harbor-authority/designs/2026/drafts/"
                    + "sites/northern_harbor_regeneration_masterplan");
        var shown = checkSitePath(deep, null);
        assertTrue(shown.startsWith("~/"), shown);
        assertTrue(shown.endsWith("…/northern_harbor_regeneration_masterplan"), shown);
      });
    } finally {
      System.setProperty("user.home", given);
    }
  }

  /// Lays out the sheet for `site` and returns the text its path line shows, which must equal
  /// `expected` when that is given.
  private static String checkSitePath(Path site, String expected) {
    var scaffold = TrustDialog.createScaffold(site);
    scaffold.setSize(scaffold.getPreferredSize());
    layout(scaffold);
    var field = (PathText) named(scaffold, "trustSitePath");
    var shown = field.getText();
    if (expected != null) assertEquals(expected, shown);
    assertTrue(
        field.getFontMetrics(field.getFont()).stringWidth(shown) <= field.getWidth(),
        "the path fits on its one line: " + shown);
    assertEquals(
        field.getFontMetrics(field.getFont()).getHeight(),
        field.getPreferredSize().height,
        "the path takes one line");
    assertEquals(site.toString(), field.getToolTipText());
    assertEquals(site.toString(), field.getAccessibleContext().getAccessibleDescription());
    assertEquals("Site path", field.getAccessibleContext().getAccessibleName());
    assertTrue(field.isFocusable(), "the full path is reachable from the keyboard");
    var clipboard = new Clipboard("trust");
    field.selectAll();
    field.getTransferHandler().exportToClipboard(field, clipboard, TransferHandler.COPY);
    try {
      assertEquals(site.toString(), clipboard.getData(DataFlavor.stringFlavor));
    } catch (UnsupportedFlavorException | IOException failure) {
      throw new AssertionError(failure);
    }
    return shown;
  }

  private static Component named(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = named(nested, name);
        if (found != null) return found;
      }
    }
    return null;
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
