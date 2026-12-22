package org.assemblyengine.studio.theme;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.FlatLightLaf;
import com.formdev.flatlaf.fonts.jetbrains_mono.FlatJetBrainsMonoFont;
import java.awt.AWTEvent;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.ContainerEvent;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.Popup;
import javax.swing.PopupFactory;
import javax.swing.UIManager;
import javax.swing.plaf.FontUIResource;
import javax.swing.plaf.UIResource;

/// Installs FlatLaf with the design system's tokens and keeps token-colored components in step when
/// the theme changes.
///
/// Standard components take their colors from `UIManager` keys set here. A component colored with a
/// token directly records the token name with [#fg] or [#bg], so [#switchTo] can color it again.
///
/// The state here is process-wide and, like Swing, meant for the event dispatch thread.
public final class StudioTheme {
  private static final String FG = "studio.fg";
  private static final String BG = "studio.bg";

  private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
  private static Theme current = Theme.DARK;
  private static boolean fontsInstalled;
  private static boolean attachmentListenerInstalled;
  private static boolean refreshingTree;

  private StudioTheme() {}

  /// The theme currently installed in Studio's windows.
  public static Theme current() {
    return current;
  }

  /// The color a token names in the installed theme.
  ///
  /// @throws IllegalArgumentException if no color token has that name
  public static Color color(String token) {
    return Tokens.get().color(token, current);
  }

  /// A token's color as `#rrggbb`, for the HTML of labels and tooltips.
  ///
  /// The alpha channel of a translucent token is dropped.
  public static String hex(String token) {
    return toHex(color(token));
  }

  /// A spacing, size, radius or stroke token in pixels at 100% scale.
  ///
  /// @throws NullPointerException if no size token has that name
  public static int px(String token) {
    return Tokens.get().px(token);
  }

  /// The family, size and weight named by a typography token.
  public static Font font(String token) {
    var type = Tokens.get().type(token);
    int style = type.weight() >= 600 ? Font.BOLD : Font.PLAIN;
    if (type.family().equals("mono")) return mono(type.size()).deriveFont(style);
    var regular = ui(Font.PLAIN, type.size());
    if (style == Font.PLAIN) return regular;
    var semibold = UiFaces.semibold(regular);
    return semibold == null ? ui(style, type.size()) : semibold;
  }

  /// The bundled monospace face at the given size, rounded to whole points.
  public static Font mono(float size) {
    return new Font(FlatJetBrainsMonoFont.FAMILY, Font.PLAIN, Math.round(size));
  }

  /// The interface font of the installed look and feel, in the given [Font] style and size.
  public static Font ui(int style, float size) {
    return UIManager.getFont("defaultFont").deriveFont(style, size);
  }

  /// Colors a component's text with a token and records the token, so a theme switch colors it
  /// again.
  ///
  /// @return the same component, for chaining
  public static <T extends JComponent> T fg(T component, String token) {
    component.putClientProperty(FG, token);
    component.setForeground(color(token));
    return component;
  }

  /// Fills a component's background with a token and records the token, so a theme switch colors it
  /// again.
  ///
  /// The component is made opaque, since a background that is not painted would not show.
  ///
  /// @return the same component, for chaining
  public static <T extends JComponent> T bg(T component, String token) {
    component.putClientProperty(BG, token);
    component.setBackground(color(token));
    component.setOpaque(true);
    return component;
  }

  /// Takes back a fill that [#bg] gave a button, so it draws its own resting state again.
  ///
  /// FlatLaf paints any background the app set, even on a button that is not opaque. Only the look
  /// and feel's own color, a [UIResource], leaves the button unfilled.
  public static void clearBg(AbstractButton button) {
    button.putClientProperty(BG, null);
    button.setBackground(UIManager.getColor(button.getUIClassID().replace("UI", ".background")));
    button.setOpaque(false);
  }

  /// Installs the look and feel for a theme, with the tokens as its defaults.
  ///
  /// This only sets up the look and feel. Windows that are already open need [#switchTo] to take
  /// the change.
  public static void install(Theme theme) {
    FocusTips.install();
    installAttachmentListener();
    installFonts();
    current = theme;
    FlatLaf.setGlobalExtraDefaults(defaults(theme));

    if (theme.isDark()) {
      FlatDarkLaf.setup();
    } else {
      FlatLightLaf.setup();
    }

    // FlatLaf installs its own factory each time. Wrap it after setup so detached popup contents,
    // including cached menu items and tooltips, are refreshed just before they are displayed.
    PopupFactory.setSharedInstance(new ThemedPopupFactory(PopupFactory.getSharedInstance()));

    // The look and feel owns the scroll bar look, so it is set after the look and feel is up.
    UIManager.put(StudioScrollBarUI.UI_KEY, StudioScrollBarUI.class.getName());
    UIManager.put("PopupMenu.border", new PopupSurface());
    MenuKeysUI.install();

    // A split pane binds F8 to start resizing its divider for every component inside it, which took
    // Next finding away from a tree, a list or a docked pane. Resize panes keeps a keyboard path.
    if (UIManager.get("SplitPane.ancestorInputMap") instanceof javax.swing.InputMap splits) {
      var kept = new javax.swing.plaf.InputMapUIResource();
      var keys = splits.allKeys();
      if (keys != null)
        for (var key : keys)
          if (key.getKeyCode() != java.awt.event.KeyEvent.VK_F8) kept.put(key, splits.get(key));
      UIManager.put("SplitPane.ancestorInputMap", kept);
    }

    var base = UIManager.getFont("defaultFont");
    UIManager.put(
        "defaultFont",
        new FontUIResource(base.deriveFont((float) Tokens.get().type("ui-body").size())));
  }

  /// Changes the theme of every open window, then runs the [#onSwitch] listeners.
  public static void switchTo(Theme theme) {
    install(theme);
    FlatLaf.updateUI();

    for (var window : Window.getWindows()) {
      recolor(window);
    }
    for (var listener : LISTENERS) {
      listener.run();
    }
    for (var window : Window.getWindows()) {
      window.repaint();
    }
  }

  /// Updates a detached component tree before it is shown in the current theme.
  public static void refreshTree(JComponent component) {
    boolean wasRefreshing = refreshingTree;
    refreshingTree = true;
    try {
      javax.swing.SwingUtilities.updateComponentTreeUI(component);
      recolor(component);
    } finally {
      refreshingTree = wasRefreshing;
    }
  }

  // Cards and controls can be cached outside every window while the theme changes. Refresh their
  // subtree when it rejoins a displayable tree, including token-colored descendants.
  private static void installAttachmentListener() {
    if (attachmentListenerInstalled) return;
    Toolkit.getDefaultToolkit()
        .addAWTEventListener(
            event -> {
              if (!refreshingTree
                  && event instanceof ContainerEvent added
                  && added.getID() == ContainerEvent.COMPONENT_ADDED
                  && added.getContainer().isDisplayable()
                  && added.getChild() instanceof JComponent child) {
                refreshTree(child);
              }
            },
            AWTEvent.CONTAINER_EVENT_MASK);
    attachmentListenerInstalled = true;
  }

  private static final class ThemedPopupFactory extends PopupFactory {
    private final PopupFactory delegate;

    ThemedPopupFactory(PopupFactory delegate) {
      this.delegate = delegate;
    }

    @Override
    public Popup getPopup(Component owner, Component contents, int x, int y) {
      if (contents instanceof JComponent component) refreshTree(component);
      var popup = delegate.getPopup(owner, contents, x, y);
      PopupSurface.prepare(contents);
      return popup;
    }
  }

  /// Runs after each theme switch, for components that hold token colors of their own.
  ///
  /// Listeners run after the components colored with [#fg] and [#bg] have taken the new theme, and
  /// stay registered until the returned removal callback runs. Owners remove their registration
  /// when their component is disposed.
  public static Runnable onSwitch(Runnable listener) {
    LISTENERS.add(listener);
    return () -> LISTENERS.remove(listener);
  }

  private static void installFonts() {
    if (fontsInstalled) {
      return;
    }

    FlatJetBrainsMonoFont.install();
    fontsInstalled = true;
  }

  private static void recolor(Component component) {
    if (component instanceof JComponent j) {
      if (j.getClientProperty(FG) instanceof String token) {
        j.setForeground(color(token));
      }
      if (j.getClientProperty(BG) instanceof String token) {
        j.setBackground(color(token));
      }
    }

    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        recolor(child);
      }
    }
  }

  /// Maps the tokens onto the `UIManager` keys FlatLaf reads, as the extra defaults it layers over
  /// its own. Values are strings, which is the form FlatLaf parses.
  private static Map<String, String> defaults(Theme theme) {
    var hex = hexByToken(theme);
    var defaults = new HashMap<String, String>();

    addGlobalDefaults(defaults, hex);
    addButtonDefaults(defaults, hex);
    addTextDefaults(defaults, hex);
    addCollectionDefaults(defaults, hex);
    addMenuDefaults(defaults, hex);
    addContainerDefaults(defaults, hex);
    addIndicatorDefaults(defaults, hex);
    // The docking library reads this key for its drop overlay. It keeps the token's alpha, which
    // the six-digit values in `hex` drop.
    defaults.put("Studio.dockOverlay", toHexWithAlpha(Tokens.get().color("dock-overlay", theme)));

    return defaults;
  }

  private static Map<String, String> hexByToken(Theme theme) {
    var tokens = Tokens.get();
    var hex = new HashMap<String, String>();

    for (var name : tokens.colorNames()) {
      hex.put(name, toHex(tokens.color(name, theme)));
    }

    return hex;
  }

  private static void addGlobalDefaults(Map<String, String> defaults, Map<String, String> hex) {
    defaults.put("@background", hex.get("surface-panel"));
    defaults.put("@foreground", hex.get("text-primary"));
    defaults.put("@accentColor", hex.get("accent"));
    defaults.put("@disabledForeground", hex.get("text-disabled"));
    defaults.put("Component.focusColor", hex.get("focus-ring"));
    defaults.put("Component.focusWidth", size("stroke-focus"));
    defaults.put("Component.innerFocusWidth", "0");
    defaults.put("Component.borderColor", hex.get("border-control"));
    defaults.put("Component.hoverBorderColor", hex.get("border-strong"));
    defaults.put("Component.arc", String.valueOf(px("radius-md") * 2));
    defaults.put("TextComponent.arc", String.valueOf(px("radius-md") * 2));
    defaults.put("Label.disabledForeground", hex.get("text-disabled"));
    defaults.put("Panel.background", hex.get("surface-panel"));
    defaults.put("RootPane.background", hex.get("surface-base"));
    defaults.put("TitlePane.background", hex.get("surface-base"));
    defaults.put("TitlePane.inactiveBackground", hex.get("surface-base"));
    defaults.put("ToolTip.background", hex.get("surface-raised"));
    defaults.put("ToolTip.foreground", hex.get("text-primary"));
  }

  private static void addButtonDefaults(Map<String, String> defaults, Map<String, String> hex) {
    defaults.put("Button.arc", String.valueOf(px("radius-md") * 2));
    defaults.put("Button.background", hex.get("surface-panel"));
    defaults.put("Button.borderColor", hex.get("border-control"));
    defaults.put("Button.hoverBorderColor", hex.get("border-strong"));
    defaults.put("Button.hoverBackground", hex.get("surface-hover"));
    defaults.put("Button.pressedBackground", hex.get("surface-pressed"));
    defaults.put("Button.minimumHeight", size("control-height"));
    defaults.put("ToggleButton.arc", String.valueOf(px("radius-md") * 2));
    defaults.put("ToggleButton.minimumHeight", size("control-height-compact"));

    // Being the window's default button (what Enter presses) never changes a button's fill or
    // weight: it keeps the secondary look with the strong outline. Only the primary role, a style
    // class below, is filled, so a dialog whose safe default is Close shows one filled button.
    defaults.put("Button.default.background", hex.get("surface-panel"));
    defaults.put("Button.default.foreground", hex.get("text-primary"));
    defaults.put("Button.default.hoverBackground", hex.get("surface-hover"));
    defaults.put("Button.default.pressedBackground", hex.get("surface-pressed"));
    defaults.put("Button.default.borderWidth", size("stroke-hairline"));
    defaults.put("Button.default.borderColor", hex.get("border-strong"));
    defaults.put("Button.default.hoverBorderColor", hex.get("border-strong"));
    defaults.put("Button.default.focusedBorderColor", hex.get("focus-ring"));
    defaults.put("Button.default.focusColor", hex.get("focus-ring"));
    defaults.put("Button.default.boldText", "false");

    defaults.put("[style]Button.primary", primaryButtonStyle(hex));

    defaults.put("Button.toolbar.hoverBackground", hex.get("surface-hover"));
    defaults.put("Button.toolbar.pressedBackground", hex.get("surface-pressed"));
    // A toolbar toggle that is on (a filter, the current view) reads as a selection, not a press.
    defaults.put("Button.toolbar.selectedBackground", hex.get("surface-selected"));
    defaults.put("ToggleButton.toolbar.selectedBackground", hex.get("surface-selected"));
  }

  private static void addTextDefaults(Map<String, String> defaults, Map<String, String> hex) {
    defaults.put("TextField.background", hex.get("surface-editor"));
    defaults.put("TextArea.background", hex.get("surface-editor"));
    defaults.put("EditorPane.background", hex.get("surface-editor"));
    defaults.put("ComboBox.background", hex.get("surface-editor"));
    defaults.put("TextField.placeholderForeground", hex.get("text-muted"));
    defaults.put("TextField.minimumHeight", size("control-height"));
    defaults.put("ComboBox.minimumHeight", size("control-height"));
  }

  private static void addCollectionDefaults(Map<String, String> defaults, Map<String, String> hex) {
    defaults.put("Tree.background", hex.get("surface-panel"));
    defaults.put("Tree.selectionBackground", hex.get("surface-selected-focus"));
    defaults.put("Tree.selectionInactiveBackground", hex.get("surface-selected"));
    defaults.put("Tree.selectionForeground", hex.get("text-primary"));
    defaults.put("Tree.selectionInactiveForeground", hex.get("text-primary"));
    defaults.put("Tree.rowHeight", size("row-height"));
    defaults.put("Tree.selectionArc", String.valueOf(px("radius-md") * 2));
    defaults.put("Tree.selectionInsets", "0," + size("space-4") + ",0," + size("space-4"));

    defaults.put("Table.background", hex.get("surface-panel"));
    defaults.put("Table.selectionBackground", hex.get("surface-selected-focus"));
    defaults.put("Table.selectionInactiveBackground", hex.get("surface-selected"));
    defaults.put("Table.selectionForeground", hex.get("text-primary"));
    defaults.put("Table.selectionInactiveForeground", hex.get("text-primary"));
    defaults.put("Table.gridColor", hex.get("border-subtle"));
    defaults.put("Table.rowHeight", size("row-height"));
    defaults.put("Table.showHorizontalLines", "false");
    defaults.put("Table.showVerticalLines", "false");
    defaults.put("TableHeader.background", hex.get("surface-header"));
    defaults.put("TableHeader.foreground", hex.get("text-secondary"));
    defaults.put("TableHeader.separatorColor", hex.get("border-subtle"));
    defaults.put("TableHeader.bottomSeparatorColor", hex.get("border-subtle"));

    defaults.put("List.background", hex.get("surface-raised"));
    defaults.put("List.selectionBackground", hex.get("surface-selected-focus"));
    defaults.put("List.selectionForeground", hex.get("text-primary"));
    // Lists and pickers select the way the tree does: a rounded bar inset from the edges.
    defaults.put("List.selectionInactiveBackground", hex.get("surface-selected"));
    defaults.put("List.selectionInactiveForeground", hex.get("text-primary"));
    defaults.put("List.selectionArc", String.valueOf(px("radius-md") * 2));
    defaults.put("List.selectionInsets", "0," + size("space-4") + ",0," + size("space-4"));
  }

  private static void addMenuDefaults(Map<String, String> defaults, Map<String, String> hex) {
    defaults.put("MenuBar.background", hex.get("surface-header"));
    defaults.put("MenuBar.borderColor", hex.get("border-subtle"));
    defaults.put("PopupMenu.background", hex.get("surface-raised"));
    defaults.put("PopupMenu.borderColor", hex.get("border-subtle"));
    defaults.put("MenuItem.selectionBackground", hex.get("accent-fill"));
    defaults.put("MenuItem.selectionForeground", hex.get("on-accent"));
    defaults.put("Menu.selectionBackground", hex.get("accent-fill"));
    defaults.put("Menu.selectionForeground", hex.get("on-accent"));
    defaults.put("MenuItem.acceleratorForeground", hex.get("text-muted"));
    defaults.put("MenuItem.acceleratorSelectionForeground", hex.get("on-accent"));
    defaults.put("Separator.foreground", hex.get("border-subtle"));

    // Menus, context menus and combo lists are rounded cards (see PopupSurface). The highlight is
    // a rounded bar that the popup's inner room keeps clear of the edge, concentric with it. Where
    // FlatLaf rounds a popup window natively, on macOS with a shadow, its radius is the card's.
    defaults.put("Popup.borderCornerRadius", size("radius-lg"));
    defaults.put("PopupMenu.borderCornerRadius", size("radius-lg"));
    defaults.put("ComboBox.borderCornerRadius", size("radius-lg"));
    defaults.put("MenuItem.selectionArc", String.valueOf(px("radius-md") * 2));
    defaults.put("MenuItem.selectionInsets", "0,0,0,0");
    defaults.put("ComboBox.selectionArc", String.valueOf(px("radius-md") * 2));
    defaults.put("ComboBox.selectionInsets", "0,0,0,0");
  }

  private static void addContainerDefaults(Map<String, String> defaults, Map<String, String> hex) {
    defaults.put("TabbedPane.background", hex.get("surface-header"));
    defaults.put("TabbedPane.selectedBackground", hex.get("surface-panel"));
    defaults.put("TabbedPane.underlineColor", hex.get("accent"));
    defaults.put("TabbedPane.inactiveUnderlineColor", hex.get("border-control"));
    defaults.put("TabbedPane.hoverColor", hex.get("surface-hover"));
    defaults.put("TabbedPane.focusColor", hex.get("surface-editor"));
    defaults.put("TabbedPane.contentAreaColor", hex.get("surface-panel"));
    defaults.put("TabbedPane.tabHeight", size("header-height"));
    defaults.put("TabbedPane.tabInsets", "0," + size("space-8") + ",0," + size("space-8"));
    defaults.put("TabbedPane.tabAreaInsets", "0,0,0,0");
    defaults.put("TabbedPane.contentSeparatorHeight", "0");
    defaults.put("TabbedPane.showTabSeparators", "false");
    defaults.put("TabbedPane.tabsOverlapBorder", "true");

    // A row of modes with no content under it (see Tabs.strip) is drawn as the same tabs.
    defaults.put("ToggleButton.tab.underlineHeight", size("stroke-selection"));
    defaults.put("ToggleButton.tab.underlineColor", hex.get("accent"));
    defaults.put("ToggleButton.tab.disabledUnderlineColor", hex.get("border-control"));
    defaults.put("ToggleButton.tab.selectedBackground", hex.get("surface-panel"));
    defaults.put("ToggleButton.tab.selectedForeground", hex.get("text-primary"));
    defaults.put("ToggleButton.tab.hoverBackground", hex.get("surface-hover"));
    defaults.put("ToggleButton.tab.focusBackground", hex.get("surface-panel"));

    // The frame itself separates panes, so neighbours never accumulate two box outlines.
    defaults.put("SplitPane.background", hex.get("surface-base"));
    defaults.put("SplitPaneDivider.draggingColor", hex.get("accent"));
    // A plain split pane, such as an extension's, has only its divider to grab.
    defaults.put("SplitPane.dividerSize", size("pane-grab"));

    defaults.put("ScrollBar.track", hex.get("surface-panel"));
    defaults.put("ScrollBar.thumb", hex.get("surface-pressed"));
    defaults.put("ScrollBar.hoverThumbColor", hex.get("border-control"));
    defaults.put("ScrollPane.border", "0,0,0,0");
    defaults.put("Popup.dropShadowPainted", String.valueOf(current != Theme.HIGH_CONTRAST));
  }

  private static void addIndicatorDefaults(Map<String, String> defaults, Map<String, String> hex) {
    defaults.put("CheckBox.icon.checkmarkColor", hex.get("on-accent"));
    defaults.put("CheckBox.icon.selectedBackground", hex.get("accent"));
    defaults.put("CheckBox.icon.selectedBorderColor", hex.get("accent"));
    defaults.put("ProgressBar.foreground", hex.get("accent"));
    defaults.put("ProgressBar.background", hex.get("border-subtle"));
  }

  /// A size token as the integer string FlatLaf reads for a pixel default.
  private static String size(String token) {
    return String.valueOf(px(token));
  }

  /// The FlatLaf style class of the one main action of a place: filled with the accent.
  private static String primaryButtonStyle(Map<String, String> hex) {
    var fill = hex.get("accent-fill");
    var hover = hex.get("accent-fill-hover");
    var onAccent = hex.get("on-accent");

    return "background: "
        + fill
        + "; foreground: "
        + onAccent
        + "; focusedBackground: "
        + fill
        + "; hoverBackground: "
        + hover
        + "; pressedBackground: "
        + hover
        + "; borderColor: "
        + fill
        + "; hoverBorderColor: "
        + hover
        // The focus-ring token matches the fill in Light. FlatLaf's inner focus stroke puts
        // contrast inside the border while preserving the button's layout insets.
        + "; innerFocusWidth: "
        + size("stroke-focus")
        + "; focusColor: "
        + onAccent
        + "; focusedBorderColor: "
        + hex.get("focus-ring")
        // A primary button that is also the default stays filled: the default colors above are
        // the secondary look, so the primary role names its own.
        + "; default.background: "
        + fill
        + "; default.foreground: "
        + onAccent
        + "; default.focusedBackground: "
        + fill
        + "; default.hoverBackground: "
        + hover
        + "; default.pressedBackground: "
        + hover
        + "; default.borderColor: "
        + fill
        + "; default.hoverBorderColor: "
        + hover
        + "; default.focusColor: "
        + onAccent
        + "; default.focusedBorderColor: "
        + hex.get("focus-ring");
  }

  private static String toHexWithAlpha(Color color) {
    return toHex(color) + String.format(Locale.ROOT, "%02x", color.getAlpha());
  }

  private static String toHex(Color color) {
    return String.format(
        Locale.ROOT, "#%02x%02x%02x", color.getRed(), color.getGreen(), color.getBlue());
  }
}
