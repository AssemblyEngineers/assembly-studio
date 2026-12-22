package org.assemblyengine.studio.theme;

import com.formdev.flatlaf.ui.FlatCheckBoxMenuItemUI;
import com.formdev.flatlaf.ui.FlatMenuItemRenderer;
import com.formdev.flatlaf.ui.FlatMenuItemUI;
import com.formdev.flatlaf.ui.FlatRadioButtonMenuItemUI;
import java.awt.Font;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.KeyStroke;
import javax.swing.UIManager;
import javax.swing.plaf.ComponentUI;

/// The menu item looks of FlatLaf with one change: an item's shortcut is written by [KeyText].
///
/// FlatLaf writes accelerators with the platform's key names, which on macOS are glyphs such as ⇞
/// for Page Up. The Keyboard shortcuts dialog and the palette write [KeyText], so without this a
/// menu and the dialog would show one key two ways. The macOS screen menu bar is native and draws
/// its own accelerators; this changes the menus Swing paints, in the window and on right-click.
public final class MenuKeysUI {
  private MenuKeysUI() {}

  /// Puts these item looks in place of FlatLaf's. Run it after every FlatLaf setup, which resets
  /// the defaults.
  static void install() {
    UIManager.put("MenuItemUI", Plain.class.getName());
    UIManager.put("CheckBoxMenuItemUI", CheckBox.class.getName());
    UIManager.put("RadioButtonMenuItemUI", Radio.class.getName());
  }

  /// A plain menu item.
  public static final class Plain extends FlatMenuItemUI {
    public static ComponentUI createUI(JComponent component) {
      return new Plain();
    }

    @Override
    protected FlatMenuItemRenderer createRenderer() {
      return new Renderer(menuItem, checkIcon, arrowIcon, acceleratorFont, acceleratorDelimiter);
    }
  }

  /// A menu item with a check mark.
  public static final class CheckBox extends FlatCheckBoxMenuItemUI {
    public static ComponentUI createUI(JComponent component) {
      return new CheckBox();
    }

    @Override
    protected FlatMenuItemRenderer createRenderer() {
      return new Renderer(menuItem, checkIcon, arrowIcon, acceleratorFont, acceleratorDelimiter);
    }
  }

  /// A menu item that is one of a group of choices.
  public static final class Radio extends FlatRadioButtonMenuItemUI {
    public static ComponentUI createUI(JComponent component) {
      return new Radio();
    }

    @Override
    protected FlatMenuItemRenderer createRenderer() {
      return new Renderer(menuItem, checkIcon, arrowIcon, acceleratorFont, acceleratorDelimiter);
    }
  }

  /// FlatLaf's renderer, writing the accelerator with [KeyText]. A right to left menu keeps
  /// FlatLaf's order, since [KeyText] only writes left to right.
  static final class Renderer extends FlatMenuItemRenderer {
    Renderer(
        JMenuItem item, Icon checkIcon, Icon arrowIcon, Font acceleratorFont, String delimiter) {
      super(item, checkIcon, arrowIcon, acceleratorFont, delimiter);
    }

    @Override
    protected String getTextForAccelerator(KeyStroke accelerator) {
      if (!menuItem.getComponentOrientation().isLeftToRight() || accelerator.getKeyCode() == 0) {
        return super.getTextForAccelerator(accelerator);
      }
      return KeyText.of(accelerator);
    }
  }
}
