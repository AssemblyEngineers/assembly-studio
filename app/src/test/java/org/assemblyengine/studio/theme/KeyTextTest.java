package org.assemblyengine.studio.theme;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.awt.event.KeyEvent;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JMenuItem;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

class KeyTextTest {
  @Test
  void pageAndHomeKeysAreSpelledOnEveryPlatform() {
    var moveTabLeft = KeyStroke.getKeyStroke("ctrl shift PAGE_UP");
    assertEquals("⌃⇧Page Up", KeyText.of(moveTabLeft, true));
    assertEquals("Ctrl+Shift+Page Up", KeyText.of(moveTabLeft, false));
    assertEquals("⌃⇧Page Down", KeyText.of(KeyStroke.getKeyStroke("ctrl shift PAGE_DOWN"), true));
    assertEquals("⌥Home", KeyText.of(KeyStroke.getKeyStroke("alt HOME"), true));
    assertEquals("⌥End", KeyText.of(KeyStroke.getKeyStroke("alt END"), true));
  }

  @Test
  void otherKeysKeepThePlatformName() {
    var up = KeyStroke.getKeyStroke("alt meta UP");
    assertEquals("⌥⌘" + KeyEvent.getKeyText(KeyEvent.VK_UP), KeyText.of(up, true));
    assertEquals("⌘S", KeyText.of(KeyStroke.getKeyStroke("meta S"), true));
    assertEquals("Ctrl+S", KeyText.of(KeyStroke.getKeyStroke("ctrl S"), false));
  }

  @Test
  void menuItemsWriteTheirShortcutAsTheShortcutsDialogDoes() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var accelerator = KeyStroke.getKeyStroke("ctrl shift PAGE_UP");
      for (var item :
          new JMenuItem[] {
            new JMenuItem("Move tab left"),
            new JCheckBoxMenuItem("Move tab left"),
            new JRadioButtonMenuItem("Move tab left")
          }) {
        item.setAccelerator(accelerator);
        var renderer = new MenuKeysUI.Renderer(item, null, null, item.getFont(), "+");
        assertEquals(KeyText.of(accelerator), renderer.getTextForAccelerator(accelerator));
      }
      assertInstanceOf(MenuKeysUI.Plain.class, new JMenuItem().getUI());
      assertInstanceOf(MenuKeysUI.CheckBox.class, new JCheckBoxMenuItem().getUI());
      assertInstanceOf(MenuKeysUI.Radio.class, new JRadioButtonMenuItem().getUI());
    });
  }
}
