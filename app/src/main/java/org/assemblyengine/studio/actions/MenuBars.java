package org.assemblyengine.studio.actions;

import java.awt.Component;
import java.awt.Desktop;
import java.awt.EventQueue;
import java.awt.Frame;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowEvent;
import java.beans.PropertyChangeListener;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.swing.AbstractAction;
import javax.swing.ButtonGroup;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JPasswordField;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JRootPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;
import javax.swing.text.JTextComponent;
import javax.swing.undo.UndoManager;
import org.assemblyengine.studio.actions.ActionContext.CommandTargets;
import org.assemblyengine.studio.actions.ActionContext.DisplayedTarget;
import org.assemblyengine.studio.actions.FieldHistory.Direction;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/// Builds a window's menu bar.
///
/// Plan holds what never talks to a server, Server holds what does. macOS keeps Settings, About and
/// Quit in the app menu; Windows and Linux put Settings and Exit in File and About in Help.
public final class MenuBars {
  /// In a list of action ids, stands for a separator line.
  private static final String SEPARATOR = "-";

  /// The View submenu that arranges panes and the workspace. It is placeable by this title alone
  /// because no top-level menu shares it.
  static final String LAYOUT_MENU = "Layout";

  /// The menus a [SiteActions] action may ask for. Window and Demo come and go with the platform
  /// and the site, so an action placed there could have no menu to appear in. [#LAYOUT_MENU] is
  /// View › Layout.
  static final Set<String> PLACEABLE_MENUS =
      Set.of("File", "Edit", "View", "Go", "Plan", "Server", "Agent", "Help", LAYOUT_MENU);

  /// The View menu's panes, in one order on every platform: the left panes, then the Run and
  /// Findings drawer, then the preview and the editor. Their digit keys differ by platform, so the
  /// keys cannot give the order. Explore is a layer action that only the desk registers.
  private static final List<String> PANE_ORDER =
      List.of(
          "view.site",
          "view.inspector",
          "view.review",
          "view.plan",
          "view.agent",
          "view.annotations",
          "studio.explore",
          "view.runs",
          "view.findings",
          "view.profile-panel",
          "view.3d",
          "view.editor");

  /// The groups of View › Layout. Its items come from two layers, the dock and the desk, which
  /// register in their own order, so the menu orders them here. A layer action placed in Layout
  /// that no group names follows the groups in registration order.
  private static final List<List<String>> LAYOUT_GROUPS =
      List.of(
          List.of(
              "studio.layouts",
              "studio.source",
              "studio.preview",
              "studio.inspect",
              "studio.review-plan",
              "studio.restore-work",
              "studio.expand-drawer",
              "studio.close-drawer"),
          List.of(
              "studio.save-arrangement",
              "studio.open-arrangement",
              "window.save-layout",
              "window.restore-layout"),
          List.of(
              "pane.move-left",
              "pane.move-right",
              "pane.move-bottom",
              "pane.move-center",
              "pane.float",
              "pane.dock",
              "pane.close",
              "pane.reopen",
              "pane.maximize",
              "pane.restore"),
          List.of("view.workspace-labels", "view.preview-labels"));

  /// Marks the items and separator that a menu took from the window's [SiteActions], so the menu
  /// can replace them when the layer changes.
  private static final String LAYER_ITEM = "studio.layerItem";

  private static final String ACTION_CONTEXT = "studio.actionContext";
  private static final String EDIT_MENU_FOCUS = "studio.editMenuFocus";
  private static final String WINDOW_LIST_ITEM = "studio.windowListItem";
  private static final String FULL_SCREEN = "studio.fullScreen";
  private static final String CLOSE_TAB = "file.close-tab";
  private static final String CLOSE_WINDOW = "window.close";
  private static final String WELCOME_WINDOW = "window.welcome";
  private static final String TOGGLE_FULL_SCREEN = "window.full-screen";
  // The close-tab action is registered with a key on every platform.
  private static final KeyStroke PRIMARY_CLOSE_KEY =
      Objects.requireNonNull(Actions.get(CLOSE_TAB).keyStroke());
  private static final String PRIMARY_CLOSE_HINT = Actions.get(CLOSE_TAB).keyText();
  private static final String WINDOW_CLOSE_HINT = Actions.get(CLOSE_WINDOW).keyText();
  private static final Set<String> FOCUSED_TEXT_ACTIONS =
      Set.of(
          "edit.cut",
          "edit.copy",
          "edit.paste",
          "edit.delete",
          "edit.select-all",
          "edit.undo",
          "edit.redo");
  private static final Map<KeyStroke, String> TEXT_ACCELERATORS =
      FOCUSED_TEXT_ACTIONS.stream()
          .filter(id -> Actions.get(id).keyStroke() != null)
          .collect(Collectors.toUnmodifiableMap(id -> Actions.get(id).keyStroke(), id -> id));
  private static final Object TEXT_UNDO = new Object();
  private static final PropertyChangeListener FIELD_UNDO_FOCUS =
      event -> {
        if (event.getNewValue() instanceof JTextComponent text) installFieldUndo(text);
      };

  private static final class NativeFullScreen {
    private static final String PACKAGE = "com.apple.eawt";
    private static final boolean EXPORTED =
        Desktop.class.getModule().isExported(PACKAGE, MenuBars.class.getModule());
    private static final @Nullable NativeFullScreen ACCESS = load();
    private final Object application;
    private final Method toggle;
    private final Class<?> listenerType;
    private final Method addListener;

    private NativeFullScreen(
        Object application, Method toggle, Class<?> listenerType, Method addListener) {
      this.application = application;
      this.toggle = toggle;
      this.listenerType = listenerType;
      this.addListener = addListener;
    }

    private static @Nullable NativeFullScreen load() {
      if (!StudioAction.MAC || !EXPORTED || !Desktop.isDesktopSupported()) return null;
      try {
        var applicationType = Class.forName(PACKAGE + ".Application");
        var listenerType = Class.forName(PACKAGE + ".FullScreenListener");
        var utilities = Class.forName(PACKAGE + ".FullScreenUtilities");
        return new NativeFullScreen(
            applicationType.getMethod("getApplication").invoke(null),
            applicationType.getMethod("requestToggleFullScreen", Window.class),
            listenerType,
            utilities.getMethod("addFullScreenListenerTo", Window.class, listenerType));
      } catch (ReflectiveOperationException | LinkageError unavailable) {
        return null;
      }
    }

    private void track(JFrame frame, Runnable refresh) {
      var root = frame.getRootPane();
      if (root.getClientProperty(FULL_SCREEN) != null) return;
      var listener =
          Proxy.newProxyInstance(
              MenuBars.class.getClassLoader(),
              new Class<?>[] {listenerType},
              (self, method, args) -> {
                switch (method.getName()) {
                  case "windowEnteredFullScreen", "windowExitedFullScreen" -> {
                    boolean entered = method.getName().equals("windowEnteredFullScreen");
                    SwingUtilities.invokeLater(() -> {
                      root.putClientProperty(FULL_SCREEN, entered);
                      refresh.run();
                    });
                  }
                  case "hashCode" -> {
                    return System.identityHashCode(self);
                  }
                  case "equals" -> {
                    return self == args[0];
                  }
                  case "toString" -> {
                    return "Studio full screen listener";
                  }
                  default -> {}
                }
                return null;
              });
      try {
        addListener.invoke(null, frame, listener);
        root.putClientProperty(FULL_SCREEN, false);
      } catch (ReflectiveOperationException unavailable) {
        LoggerFactory.getLogger(MenuBars.class)
            .warn("Studio could not track full screen: {}", unavailable.toString());
      }
    }

    private void toggle(JFrame frame, ActionContext context) {
      try {
        toggle.invoke(application, frame);
      } catch (ReflectiveOperationException unavailable) {
        context.status("This window could not switch full screen.");
      }
    }
  }

  private MenuBars() {}

  /// Builds the menu bar for a window.
  ///
  /// Every item runs its action through the context, and shows the action's command line in the
  /// status bar while highlighted.
  public static JMenuBar build(ActionContext context) {
    return build(context, MenuBars::focusedComponent, usesScreenMenuBar());
  }

  static JMenuBar build(ActionContext context, Supplier<Component> focusOwner) {
    return build(context, focusOwner, false);
  }

  /// Whether the menu bar lives in the macOS screen menu bar, which is where a stale disabled item
  /// can swallow its key.
  static boolean usesScreenMenuBar() {
    return StudioAction.MAC && Boolean.getBoolean("apple.laf.useScreenMenuBar");
  }

  /// What a menu needs to build its items: where focus is, and whether disabled items must release
  /// their native key equivalents.
  private record Surface(
      Supplier<Component> focusOwner, boolean screenMenu, boolean windowBar, boolean pathsOnly) {
    private Surface(Supplier<Component> focusOwner, boolean screenMenu, boolean windowBar) {
      this(focusOwner, screenMenu, windowBar, false);
    }
  }

  /// A native callback can outlive the item in the popup. Its target travels with that item.
  private record MenuChoice(JMenu menu, DisplayedTarget target) {
    private @Nullable String refusal(JMenuItem item, ActionContext context, String id) {
      // A Swing accelerator runs during its shortcut key event. A mouse or keyboard menu choice
      // uses the displayed target, including when Aqua delivers it later as an action event.
      if (EventQueue.getCurrentEvent() instanceof KeyEvent key
          && KeyStroke.getKeyStrokeForEvent(key).equals(item.getClientProperty(KeyStroke.class)))
        return null;
      if (target.isAbsent()) {
        var unavailable = context.unavailableReason(id);
        if (unavailable != null) return unavailable;
      }
      // A replaced item may still receive the callback even if its target comes back later.
      var reason =
          item.getParent() == menu.getPopupMenu()
              ? target.unavailableReason()
              : target.changedReason();
      return reason == null ? null : reason + " Reopen the " + barMenu(menu).getText() + " menu.";
    }

    /// The bar menu a submenu opens from, since the bar is where the user starts again.
    private static JMenu barMenu(JMenu menu) {
      var shown = menu;
      while (shown.getParent() instanceof JPopupMenu popup
          && popup.getInvoker() instanceof JMenu parent) shown = parent;
      return shown;
    }
  }

  static JMenuBar build(ActionContext context, Supplier<Component> focusOwner, boolean screenMenu) {
    return build(context, new Surface(focusOwner, screenMenu, true));
  }

  private static JMenuBar build(ActionContext context, Surface surface) {
    var bar = availabilityBar(context, surface);
    bar.putClientProperty(ACTION_CONTEXT, context);
    bar.add(fileMenu(context, surface));
    bar.add(editMenu(context, surface));
    bar.add(viewMenu(context, surface));
    bar.add(goMenu(context, surface));
    var plan = planMenu(context, surface);
    if (plan.getItemCount() > 0) bar.add(plan);
    bar.add(serverMenu(context, surface));
    var agent =
        menu(
            "Agent",
            'A',
            context,
            surface,
            "agent.start",
            "agent.configure",
            "agent.stop",
            "agent.new-conversation",
            SEPARATOR,
            "agent.choose-model",
            "agent.choose-thinking",
            "agent.choose-mode",
            SEPARATOR,
            "agent.about-turns",
            "agent.show-sent",
            SEPARATOR,
            "proposal.review",
            "proposal.open-conflicting-file",
            "proposal.open-kit",
            "proposal.refresh",
            SEPARATOR,
            "review.reveal-change",
            "review.accept-change",
            "review.reject-change",
            "review.undo-keep",
            "review.redo-keep",
            "review.return-to-chat",
            SEPARATOR,
            "proposal.accept",
            "proposal.cancel-accept",
            "proposal.reject",
            "review.close-unchanged",
            "review.save-copies");
    if (agent.getItemCount() > 0) bar.add(agent);
    // Before Help, which macOS keeps last. Only demo windows offer commands for recorded data.
    if (context.demo() || surface.pathsOnly()) {
      bar.add(
          menu(
              "Demo",
              'D',
              context,
              surface,
              "demo.ready",
              "demo.paused",
              "demo.reloading",
              "demo.stopped"));
    }
    bar.add(windowMenu(context, surface));
    bar.add(helpMenu(context, surface));

    return bar;
  }

  private static JMenuBar availabilityBar(ActionContext context, Surface surface) {
    return new JMenuBar() {
      private Runnable unsubscribe = () -> {};
      private final PropertyChangeListener focusChanged = event -> refresh();

      @Override
      public void addNotify() {
        super.addNotify();
        unsubscribe.run();
        unsubscribe = context.onAvailabilityChanged(this::refresh);
        var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
        keys.addPropertyChangeListener("focusedWindow", focusChanged);
        keys.addPropertyChangeListener("focusOwner", focusChanged);
        keys.addPropertyChangeListener("permanentFocusOwner", focusChanged);
        if (NativeFullScreen.ACCESS != null
            && SwingUtilities.getWindowAncestor(this) instanceof JFrame frame) {
          NativeFullScreen.ACCESS.track(frame, this::refresh);
        }
        refresh();
      }

      private void refresh() {
        for (int index = 0; index < getMenuCount(); index++) {
          var menu = getMenu(index);
          if (menu != null) refreshAvailability(menu, context, surface);
        }
      }

      @Override
      public void removeNotify() {
        var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
        keys.removePropertyChangeListener("focusedWindow", focusChanged);
        keys.removePropertyChangeListener("focusOwner", focusChanged);
        keys.removePropertyChangeListener("permanentFocusOwner", focusChanged);
        unsubscribe.run();
        unsubscribe = () -> {};
        super.removeNotify();
      }
    };
  }

  /// Uses the actual menu tree so nested menus and extension placements stay in sync.
  static Map<String, String> actionPaths(ActionContext context) {
    var paths = new LinkedHashMap<String, String>();
    var bar = build(context, new Surface(() -> null, false, true, true));
    for (int i = 0; i < bar.getMenuCount(); i++) {
      var menu = bar.getMenu(i);
      collectActionPaths(menu, menu.getText(), paths);
    }
    if (StudioAction.MAC) {
      for (var id : List.of("app.settings", "help.about", "app.quit")) {
        paths.put(id, "Assembly Studio");
      }
    }
    return paths;
  }

  private static void collectActionPaths(JMenu menu, String path, Map<String, String> paths) {
    for (var part : menu.getMenuComponents()) {
      if (part instanceof JMenu submenu) {
        collectActionPaths(submenu, path + " › " + submenu.getText(), paths);
      } else if (part instanceof JMenuItem item
          && item.getClientProperty("studio.actionId") instanceof String id) {
        paths.putIfAbsent(id, path);
      }
    }
  }

  private static JMenu fileMenu(ActionContext context, Surface surface) {
    var file =
        menu(
            "File",
            'F',
            context,
            surface,
            "file.new-design",
            "file.add-example-design",
            "kit.new",
            SEPARATOR,
            "file.open-site",
            "file.open-kit",
            "file.open-plan",
            "file.start-from-server",
            "file.refresh-site",
            SEPARATOR,
            "file.save",
            "file.save-all",
            "file.reload",
            SEPARATOR,
            "checkpoint.save",
            "checkpoint.recover",
            SEPARATOR,
            CLOSE_TAB,
            "file.move-tab-left",
            "file.move-tab-right",
            CLOSE_WINDOW);
    if (!StudioAction.MAC) {
      file.addSeparator();
      file.add(item("app.settings", context, surface));
      var exit = item("app.quit", context, surface);
      exit.setText("Exit");
      file.add(exit);
    }
    return file;
  }

  private static void editItems(JMenu menu, ActionContext context, Surface surface) {
    addItems(
        menu,
        context,
        surface,
        "edit.undo",
        "edit.redo",
        SEPARATOR,
        "edit.cut",
        "edit.copy",
        "edit.paste",
        "edit.delete",
        "edit.select-all",
        SEPARATOR,
        "edit.find",
        "edit.replace",
        "edit.rename-element");
    addItems(
        menu,
        context,
        surface,
        SEPARATOR,
        "annotations.add-by-click",
        "annotations.add-box",
        "annotations.add-at");
    var kit =
        menu(
            "Kit",
            'K',
            context,
            surface,
            "kit.new-section",
            "kit.duplicate-section",
            "kit.rename-section",
            "kit.delete-section",
            SEPARATOR,
            "kit.add-role");
    if (kit.getMenuComponentCount() > 0) separate(menu);
    addSubmenu(menu, kit);
    addItems(
        menu,
        context,
        surface,
        SEPARATOR,
        "edit.complete",
        "edit.format-document",
        "edit.format",
        "edit.check-format",
        "edit.toggle-comment");
  }

  private static JMenu editMenu(ActionContext context, Surface surface) {
    var edit = menu("Edit", 'E', context, surface, menu -> editItems(menu, context, surface));
    if (surface.pathsOnly()) return edit;
    edit.addMenuListener(
        new MenuListener() {
          @Override
          public void menuSelected(MenuEvent event) {
            edit.putClientProperty(EDIT_MENU_FOCUS, surface.focusOwner().get());
            refreshAvailability(edit, context, surface);
          }

          @Override
          public void menuDeselected(MenuEvent event) {
            // Swing clears the menu selection before delivering the chosen item's action.
            var origin = edit.getClientProperty(EDIT_MENU_FOCUS);
            SwingUtilities.invokeLater(() -> {
              if (!edit.isSelected() && edit.getClientProperty(EDIT_MENU_FOCUS) == origin)
                edit.putClientProperty(EDIT_MENU_FOCUS, null);
            });
          }

          @Override
          public void menuCanceled(MenuEvent event) {
            edit.putClientProperty(EDIT_MENU_FOCUS, null);
          }
        });
    return edit;
  }

  /// View lists the panes first, then what acts on the panes and the preview, then the window's own
  /// settings. Layer actions placed in View follow at the end, after a separator.
  private static JMenu viewMenu(ActionContext context, Surface surface) {
    return menu(
        "View",
        'V',
        context,
        surface,
        view -> {
          addItems(view, context, surface, paneIds(context));
          // Stop and Remove act on the Run drawer, so they sit under the panes that open it.
          addSubmenu(view, menu("Run", 'R', context, surface, "run.cancel", "run.clear-finished"));
          addItems(
              view,
              context,
              surface,
              "view.material",
              SEPARATOR,
              "view.pin-inspector",
              "view.inspector-follow");
          // The Inspector's own commands act on the pane, not on the focused text, so they sit
          // with the pane's options rather than in Edit.
          addSubmenu(view, inspectorMenu(context, surface));
          separate(view);
          addSubmenu(view, previewMenu(context, surface));
          // Layout holds only layer actions, which can arrive after the bar is built, so it is
          // added even when empty and hides itself until it has items.
          view.add(menu(LAYOUT_MENU, 'L', context, surface));
          addItems(
              view,
              context,
              surface,
              SEPARATOR,
              "kit.switch-view",
              "view.soft-wrap-source",
              "view.show-commands");
          var themes =
              menu(
                  "Theme",
                  'T',
                  context,
                  surface,
                  "view.theme-dark",
                  "view.theme-light",
                  "view.theme-hc");
          groupRadios(themes);
          addSubmenu(view, themes);
          addItems(view, context, surface, TOGGLE_FULL_SCREEN);
        });
  }

  /// The commands that change the element or site settings the Inspector shows.
  private static JMenu inspectorMenu(ActionContext context, Surface surface) {
    return menu(
        "Inspector",
        'I',
        context,
        surface,
        "inspector.addShape",
        "inspector.addSiteSetting",
        "inspector.removeSiteSetting",
        SEPARATOR,
        "inspector.saveRequiredSiteSettings",
        "inspector.cancelRequiredSiteSettings");
  }

  /// The panes in [#PANE_ORDER], then any other pane the window registers, in its order. A pane
  /// whose action belongs to the layer appears in the layer's block unless the order names it.
  private static String[] paneIds(ActionContext context) {
    var ids = new ArrayList<String>();
    for (var id : context.viewPaneActions()) {
      if (!context.siteActions().has(id) || PANE_ORDER.contains(id)) ids.add(id);
    }
    // Both can be registered after the bar is built.
    for (var late : List.of("view.findings", "view.profile-panel"))
      if (!ids.contains(late)) ids.add(late);
    ids.sort(Comparator.comparingInt(MenuBars::paneOrder));
    return ids.toArray(String[]::new);
  }

  private static int paneOrder(String id) {
    int index = PANE_ORDER.indexOf(id);
    return index < 0 ? Integer.MAX_VALUE : index;
  }

  /// Everything that acts on the preview: its mode, what it shows, where the camera looks and the
  /// assets it draws with.
  private static JMenu previewMenu(ActionContext context, Surface surface) {
    return menu(
        "Preview",
        'P',
        context,
        surface,
        preview -> {
          addItems(
              preview,
              context,
              surface,
              "scene.mode-3d",
              "scene.mode-plan",
              "scene.mode-elevation",
              "scene.mode-render",
              "scene.mode-profile");
          groupRadios(preview);
          addSubmenu(preview, showMenu(context, surface));
          addSubmenu(preview, planChangesMenu(context, surface));
          addItems(
              preview,
              context,
              surface,
              "view.overlay-layers",
              "view.pick-overlay-item",
              "view.pick-profile-marker",
              SEPARATOR,
              "view.zoom-in",
              "view.zoom-out",
              "view.zoom-reset",
              "view.show-selection",
              "view.reveal-selection",
              "view.restore-reveal",
              SEPARATOR,
              "scene.toggle-see-through",
              "scene.see-through-selection",
              "view.nearest-design-layer",
              "view.nearest-changed-layer",
              SEPARATOR,
              "scene.show-finding",
              "scene.select-at-target",
              "scene.next-shape",
              "scene.previous-shape",
              "view.copy-position");
          separate(preview);
          addSubmenu(preview, cameraMenu(context, surface));
          addSubmenu(preview, renderCameraMenu(context, surface));
          addItems(
              preview,
              context,
              surface,
              SEPARATOR,
              "scene.choose-assets",
              "view.show-new-elements",
              "view.dismiss-new-elements");
        });
  }

  /// The layers the preview's Show submenu turns on and off, in the menu bar and on the canvas,
  /// with `-` for a separator.
  public static final List<String> SHOW_LAYERS =
      List.of(
          "scene.toggle-world",
          "scene.toggle-design",
          "scene.toggle-plan",
          "scene.toggle-findings",
          "scene.toggle-outlines",
          // The pin toggles report no state, so they keep their names and sit apart from the
          // checks.
          SEPARATOR,
          "scene.toggle-annotations",
          "annotations.toggle-through-terrain");

  private static JMenu showMenu(ActionContext context, Surface surface) {
    return menu("Show", 'S', context, surface, SHOW_LAYERS.toArray(String[]::new));
  }

  /// The sides of the open plan and the way through its changes.
  private static JMenu planChangesMenu(ActionContext context, Surface surface) {
    return menu(
        "Plan changes",
        'L',
        context,
        surface,
        changes -> {
          addItems(
              changes,
              context,
              surface,
              "scene.show-before",
              "scene.show-after",
              "scene.show-split");
          groupRadios(changes);
          addItems(
              changes,
              context,
              surface,
              "scene.flip-plan",
              SEPARATOR,
              "scene.next-change",
              "scene.previous-change",
              SEPARATOR,
              "scene.toggle-highlight");
        });
  }

  private static JMenu renderCameraMenu(ActionContext context, Surface surface) {
    return menu(
        "Render camera",
        'M',
        context,
        surface,
        "render.orbit-left",
        "render.orbit-right",
        "render.tilt-up",
        "render.tilt-down",
        SEPARATOR,
        "render.move-closer",
        "render.move-farther",
        SEPARATOR,
        "render.pan-left",
        "render.pan-right",
        "render.pan-forward",
        "render.pan-back",
        "render.raise-target",
        "render.lower-target",
        SEPARATOR,
        "render.reset-camera");
  }

  private static JMenu cameraMenu(ActionContext context, Surface surface) {
    return menu(
        "3D camera",
        'C',
        context,
        surface,
        "camera.orbit-left",
        "camera.orbit-right",
        "camera.orbit-up",
        "camera.orbit-down",
        SEPARATOR,
        "camera.pan-left",
        "camera.pan-right",
        "camera.pan-up",
        "camera.pan-down",
        SEPARATOR,
        "camera.zoom-in",
        "camera.zoom-out",
        SEPARATOR,
        "camera.fly-forward",
        "camera.fly-back",
        "camera.fly-left",
        "camera.fly-right",
        "camera.fly-up",
        "camera.fly-down",
        SEPARATOR,
        "camera.toggle-walk",
        "camera.walk-from-here",
        "camera.walk-inside-selection",
        SEPARATOR,
        "camera.go-to",
        "camera.reset",
        SEPARATOR,
        "camera.cut-above",
        "camera.cut-raise",
        "camera.cut-lower",
        "camera.cut-clear",
        "camera.cut-selection",
        "camera.cut-section");
  }

  private static void groupRadios(JMenu menu) {
    var group = new ButtonGroup();
    for (var part : menu.getMenuComponents()) {
      if (part instanceof JRadioButtonMenuItem radio) group.add(radio);
    }
  }

  private static JMenu goMenu(ActionContext context, Surface surface) {
    return menu(
        "Go",
        'G',
        context,
        surface,
        "go.file",
        "go.source-change",
        "go.element",
        "go.line",
        "go.newest-plan",
        "go.newest-receipt",
        SEPARATOR,
        "go.definition",
        "go.references",
        "go.hover",
        "go.select-element-in-preview",
        SEPARATOR,
        "finding.open-element",
        "finding.open-line",
        "go.next-finding",
        "go.prev-finding",
        "finding.review-fixes",
        "finding.apply-reviewed-fix",
        "finding.open-reviewed-source",
        "finding.close-fix-review",
        SEPARATOR,
        "diff.next-change",
        "diff.prev-change",
        SEPARATOR,
        "go.back",
        "go.forward");
  }

  private static JMenu planMenu(ActionContext context, Surface surface) {
    return menu(
        "Plan",
        'P',
        context,
        surface,
        "plan.again",
        "plan.staging",
        "plan.repeat",
        "plan.render",
        SEPARATOR,
        "solve.out-of-date",
        "job.preview-result",
        SEPARATOR,
        "plan.note",
        SEPARATOR,
        "plan.compare",
        "plan.show-history",
        "plan.show-in-preview");
  }

  private static JMenu serverMenu(ActionContext context, Surface surface) {
    return menu(
        "Server",
        'S',
        context,
        surface,
        "server.fetch-world",
        SEPARATOR,
        "server.settle",
        "server.apply-dry-run",
        "server.apply",
        "server.rollback",
        SEPARATOR,
        "server.check",
        "operation.verify",
        "server.servers",
        // The engine is what every server command runs, and where builders look first to restart
        // it, so its commands sit here rather than among the views.
        SEPARATOR,
        "engine.settings",
        "language.restart",
        "language.disconnect",
        "engine.output",
        "engine.connection",
        "language.trust",
        "language.forget-trust");
  }

  private static JMenu helpMenu(ActionContext context, Surface surface) {
    var help =
        menu(
            "Help",
            'H',
            context,
            surface,
            "app.palette",
            SEPARATOR,
            "help.keymap",
            "help.view-controls",
            "help.findings",
            "help.engine");
    if (!StudioAction.MAC) {
      help.addSeparator();
      help.add(item("help.about", context, surface));
    }
    return help;
  }

  private static JMenu windowMenu(ActionContext context, Surface surface) {
    var window =
        menu(
            "Window",
            'W',
            context,
            surface,
            "window.minimize",
            "window.zoom",
            "window.bring-all-to-front",
            "window.next",
            SEPARATOR,
            "window.welcome",
            "window.resize-panes",
            "window.reset-layout");
    window.addMenuListener(
        new MenuListener() {
          @Override
          public void menuSelected(MenuEvent event) {
            for (int i = window.getMenuComponentCount() - 1; i >= 0; i--) {
              if (window.getMenuComponent(i) instanceof JComponent part
                  && part.getClientProperty(WINDOW_LIST_ITEM) != null) window.remove(i);
            }
            var current = studioFrame(actionWindow(context));
            var separator = new JPopupMenu.Separator();
            separator.putClientProperty(WINDOW_LIST_ITEM, true);
            for (var frame : Frame.getFrames()) {
              if (!(frame instanceof JFrame target) || !isOpenStudioFrame(target)) continue;
              if (separator.getParent() == null) window.add(separator);
              var item = new JCheckBoxMenuItem(target.getTitle(), target == current);
              item.putClientProperty(WINDOW_LIST_ITEM, true);
              item.putClientProperty("studio.actionId", "window.next");
              item.addActionListener(choice -> activate(target));
              window.add(item);
            }
          }

          @Override
          public void menuDeselected(MenuEvent event) {}

          @Override
          public void menuCanceled(MenuEvent event) {}
        });
    return window;
  }

  /// Installs text editing hooks once per focus manager and sets the macOS app menu handlers.
  public static void installNativeAppMenu() {
    var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    synchronized (keys) {
      // The listener marks the registration on its owner, without retaining replaced managers.
      if (!Arrays.asList(keys.getPropertyChangeListeners("focusOwner"))
          .contains(FIELD_UNDO_FOCUS)) {
        keys.addPropertyChangeListener("focusOwner", FIELD_UNDO_FOCUS);
        if (StudioAction.MAC) keys.addKeyEventDispatcher(MenuBars::dispatchDialogEditAccelerator);
      }
    }
    if (!StudioAction.MAC || !Desktop.isDesktopSupported()) return;
    var desktop = Desktop.getDesktop();
    if (desktop.isSupported(Desktop.Action.APP_PREFERENCES)) {
      desktop.setPreferencesHandler(event -> dispatchAppMenu("app.settings"));
    }
    if (desktop.isSupported(Desktop.Action.APP_ABOUT)) {
      desktop.setAboutHandler(event -> dispatchAppMenu("help.about"));
    }
  }

  private static void dispatchAppMenu(String id) {
    var frame = studioFrame(activeWindow());
    // A Studio frame is one whose menu bar holds a context.
    if (frame != null) dispatch(Objects.requireNonNull(frameContext(frame)), id);
  }

  private static Window activeWindow() {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var focused = focus.getFocusedWindow();
    return focused == null ? focus.getActiveWindow() : focused;
  }

  static @Nullable Component focusedComponent() {
    var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var focusedWindow = keyboardWindow(keys);
    if (focusedWindow == null)
      return GraphicsEnvironment.isHeadless() ? keys.getFocusOwner() : null;
    return focusedComponent(
        keys.getFocusOwner(),
        keys.getPermanentFocusOwner(),
        candidate ->
            candidate.isShowing() && SwingUtilities.getWindowAncestor(candidate) == focusedWindow);
  }

  static @Nullable Component focusedComponent(
      @Nullable Component current,
      @Nullable Component permanent,
      Predicate<Component> inFocusedWindow) {
    // AppKit can invoke a frame's menu while an owned dialog has focus. Its former focus owner
    // must not receive the native command, even during the handoff between the two windows.
    if (current != null
        && !(current instanceof JRootPane)
        && !(current instanceof JMenuItem)
        && inFocusedWindow.test(current)) return current;
    return permanent != null && inFocusedWindow.test(permanent) ? permanent : null;
  }

  private static boolean dispatchDialogEditAccelerator(KeyEvent event) {
    if (event.isConsumed() || event.getID() != KeyEvent.KEY_PRESSED || !event.isMetaDown())
      return false;
    // A menu mode can change while the same focus manager is still in use.
    if (!usesScreenMenuBar()) return false;
    var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    if (!(keyboardWindow(keys) instanceof JDialog dialog)
        || !(focusedComponent() instanceof JTextComponent text)) return false;
    var id = TEXT_ACCELERATORS.get(KeyStroke.getKeyStrokeForEvent(event));
    if (id == null) return false;
    // A design field already binds both directions on the focused input, including in a dialog.
    if (Direction.forAction(id) != null && FieldHistory.at(text) != null) return false;
    // The frame's Swing accelerators are registered on its own window. Route the same registry
    // shortcut here when the system sends the keystroke to an owned dialog.
    var frame = studioFrame(dialog);
    var context = frame == null ? null : frameContext(frame);
    if (focusedTextUnavailableReason(id, context, text) == null) editText(id, text);
    event.consume();
    return true;
  }

  private static Window keyboardWindow(KeyboardFocusManager keys) {
    var focused = keys.getFocusedWindow();
    return focused == null && keys.getActiveWindow() instanceof JDialog dialog ? dialog : focused;
  }

  private static boolean dialogOwnsKeyboard() {
    return keyboardWindow(KeyboardFocusManager.getCurrentKeyboardFocusManager()) instanceof JDialog;
  }

  private static @Nullable ActionContext frameContext(JFrame frame) {
    var bar = frame.getJMenuBar();
    return bar == null ? null : (ActionContext) bar.getClientProperty(ACTION_CONTEXT);
  }

  private static boolean isOpenStudioFrame(JFrame frame) {
    return frame.isDisplayable() && frame.isVisible() && frameContext(frame) != null;
  }

  private static @Nullable JFrame studioFrame(@Nullable Window window) {
    for (Window owner = window; owner != null; owner = owner.getOwner()) {
      if (owner instanceof JFrame frame && isOpenStudioFrame(frame)) return frame;
    }
    return null;
  }

  private static @Nullable Window actionWindow(ActionContext context) {
    var active = activeWindow();
    var frame = studioFrame(active);
    return frame != null && frameContext(frame) == context ? active : context.actionWindow();
  }

  private static void activate(JFrame frame) {
    if (!isOpenStudioFrame(frame)) return;
    int state = frame.getExtendedState();
    if ((state & Frame.ICONIFIED) != 0) frame.setExtendedState(state & ~Frame.ICONIFIED);
    frame.toFront();
  }

  /// Frame actions are available in both welcome and site windows; detached panes have the same
  /// context as their site but keep their own window controls.
  public static @Nullable String windowActionUnavailableReason(String id, ActionContext context) {
    var window = actionWindow(context);
    if (window == null || !window.isDisplayable()) return "There is no open window.";
    if (id.equals(CLOSE_WINDOW)) return null;
    if (id.equals(WELCOME_WINDOW)) return AppWindows.welcomeUnavailableReason();
    var frame = studioFrame(window);
    if (frame == null) return "There is no open Studio window.";
    return switch (id) {
      case "window.minimize" ->
          Toolkit.getDefaultToolkit().isFrameStateSupported(Frame.ICONIFIED)
              ? null
              : "This system does not support minimizing windows.";
      case "window.zoom" ->
          frame.isResizable()
                  && Toolkit.getDefaultToolkit().isFrameStateSupported(Frame.MAXIMIZED_BOTH)
              ? null
              : "This window cannot be zoomed.";
      case TOGGLE_FULL_SCREEN -> fullScreenUnavailableReason(frame);
      case "window.next" ->
          nextStudioFrame(frame) == null ? "There is no other open Studio window." : null;
      case "window.bring-all-to-front" -> null;
      default -> throw new IllegalArgumentException(id);
    };
  }

  private static @Nullable String fullScreenUnavailableReason(JFrame frame) {
    if (!StudioAction.MAC) return "Native full screen is only available on macOS.";
    if (!NativeFullScreen.EXPORTED) {
      return "Full screen is turned off for this launch of Studio.";
    }
    if (NativeFullScreen.ACCESS == null) return "Native full screen is not available.";
    return frame.isResizable() ? null : "This window cannot enter full screen.";
  }

  public static void runWindowAction(String id, ActionContext context) {
    var window = actionWindow(context);
    if (id.equals(CLOSE_WINDOW)) {
      if (window != null && window.isDisplayable()) {
        window.dispatchEvent(new WindowEvent(window, WindowEvent.WINDOW_CLOSING));
      }
      return;
    }
    if (id.equals(WELCOME_WINDOW)) {
      AppWindows.showWelcome();
      return;
    }
    var frame = studioFrame(window);
    if (frame == null) return;
    switch (id) {
      case "window.minimize" -> frame.setExtendedState(frame.getExtendedState() | Frame.ICONIFIED);
      case "window.zoom" -> zoom(frame);
      case TOGGLE_FULL_SCREEN -> {
        if (NativeFullScreen.ACCESS != null) NativeFullScreen.ACCESS.toggle(frame, context);
      }
      case "window.next" -> {
        var next = nextStudioFrame(frame);
        if (next != null) activate(next);
      }
      case "window.bring-all-to-front" -> {
        for (var candidate : Frame.getFrames()) {
          if (candidate instanceof JFrame other
              && other != frame
              && isOpenStudioFrame(other)
              && (other.getExtendedState() & Frame.ICONIFIED) == 0) {
            other.toFront();
          }
        }
        activate(frame);
      }
      default -> throw new IllegalArgumentException(id);
    }
  }

  private static void zoom(JFrame frame) {
    var state = frame.getExtendedState();
    var mask = Frame.MAXIMIZED_BOTH;
    frame.setExtendedState((state & mask) == mask ? state & ~mask : state | mask);
  }

  private static @Nullable JFrame nextStudioFrame(JFrame current) {
    var frames = Frame.getFrames();
    for (int i = 0; i < frames.length; i++) {
      if (frames[i] != current) continue;
      for (int offset = 1; offset < frames.length; offset++) {
        if (frames[(i + offset) % frames.length] instanceof JFrame next
            && isOpenStudioFrame(next)) {
          return next;
        }
      }
      break;
    }
    return null;
  }

  /// A menu of the given actions, with the id `-` standing for a separator line.
  ///
  /// The mnemonic applies only off macOS, where menus are not driven by mnemonics.
  private static JMenu menu(
      String name, char mnemonic, ActionContext context, Surface surface, String... ids) {
    return menu(name, mnemonic, context, surface, menu -> addItems(menu, context, surface, ids));
  }

  /// A menu that `fill` builds from actions and submenus. The window's layer actions placed in it
  /// follow what `fill` added.
  private static JMenu menu(
      String name, char mnemonic, ActionContext context, Surface surface, Consumer<JMenu> fill) {
    var menu = new JMenu(name);
    if (!StudioAction.MAC) {
      menu.setMnemonic(mnemonic);
    }
    fill.accept(menu);
    // A group that ends in hidden actions leaves its separator behind.
    while (menu.getMenuComponentCount() > 0
        && menu.getMenuComponent(menu.getMenuComponentCount() - 1)
            instanceof JPopupMenu.Separator) {
      menu.remove(menu.getMenuComponentCount() - 1);
    }
    syncLayerItems(menu, name, context, surface);
    if (surface.pathsOnly()) return menu;
    menu.addMenuListener(
        new MenuListener() {
          @Override
          public void menuSelected(MenuEvent event) {
            presentMenuChoices(menu, context, surface);
            refreshAvailability(menu, context, surface);
          }

          @Override
          public void menuDeselected(MenuEvent event) {
            releaseScreenMenuKeys();
          }

          @Override
          public void menuCanceled(MenuEvent event) {
            releaseScreenMenuKeys();
          }

          private void releaseScreenMenuKeys() {
            // AppKit can deliver a bare action event for a native equivalent. With the menu
            // closed, leave these keys to KeyBindings so a delayed click keeps its own target.
            if (!surface.screenMenu()) return;
            for (var part : menu.getMenuComponents()) {
              if (part instanceof JMenuItem item
                  && item.getClientProperty(MenuChoice.class) != null) item.setAccelerator(null);
            }
          }
        });
    return menu;
  }

  /// Adds the actions this window shows, with `-` asking for a separator before the next shown
  /// action. Ids may name layer actions, for an action such as Explore that has a fixed place.
  private static void addItems(JMenu menu, ActionContext context, Surface surface, String... ids) {
    var targets = surface.pathsOnly() ? CommandTargets.LIVE : context.captureCommandTargets();
    boolean separator = false;
    for (var id : ids) {
      if (id.equals(SEPARATOR)) {
        separator = true;
      } else if (offered(context, surface, id)) {
        if (separator) separate(menu);
        separator = false;
        var action =
            Actions.has(id) ? Actions.get(id) : context.siteActions().find(id).orElseThrow();
        var target = targets.target(id);
        var choice = target == null ? null : new MenuChoice(menu, target);
        menu.add(item(action, context, surface, choice));
      }
    }
  }

  /// Whether a menu built for this surface shows the action. Paths name every action the window
  /// has, including those hidden in this kind of site.
  private static boolean offered(ActionContext context, Surface surface, String id) {
    if (!Actions.has(id) && !context.siteActions().has(id)) return false;
    return surface.pathsOnly() || Availability.hidden(context, id) == null;
  }

  /// Starts a new group, unless the menu is empty or a group has just ended.
  private static void separate(JMenu menu) {
    int count = menu.getMenuComponentCount();
    if (count > 0 && !(menu.getMenuComponent(count - 1) instanceof JPopupMenu.Separator)) {
      menu.addSeparator();
    }
  }

  /// Adds a submenu that has at least one item in this window.
  private static void addSubmenu(JMenu menu, JMenu submenu) {
    if (submenu.getMenuComponentCount() > 0) menu.add(submenu);
  }

  private static void presentMenuChoices(JMenu menu, ActionContext context, Surface surface) {
    var targets = context.captureCommandTargets();
    var popup = menu.getPopupMenu();
    for (int index = 0; index < menu.getItemCount(); index++) {
      var previous = menu.getItem(index);
      if (previous == null
          || !(previous.getClientProperty(StudioAction.class) instanceof StudioAction action))
        continue;
      var target = targets.target(action.id());
      if (previous.getClientProperty(MenuChoice.class) instanceof MenuChoice choice) {
        if (choice.target().sameBinding(target)) {
          updateReviewDecisionTitle(previous, context, action, choice.target());
          continue;
        }
      } else if (target == null) {
        continue;
      }
      var choice = target == null ? null : new MenuChoice(menu, target);
      var next = item(action, context, surface, choice);
      next.putClientProperty(LAYER_ITEM, previous.getClientProperty(LAYER_ITEM));
      // Insert at the same position without detaching the other Swing items. Aqua synchronizes
      // native menu order from the popup after the opening listener returns.
      popup.remove(index);
      popup.add(next, index);
    }
  }

  /// Makes the end of a menu show the window's layer actions that asked for it. Read when the menu
  /// opens, so an action registered after the bar was built still appears and one removed
  /// disappears, without the bar holding a listener on the layer.
  private static void syncLayerItems(
      JMenu menu, String title, ActionContext context, Surface surface) {
    // Only a placeable title takes actions, so a submenu such as Preview never reads the layer.
    if (!PLACEABLE_MENUS.contains(title)) return;
    var plan = layerPlan(menu, title, context);
    var shown = new ArrayList<String>();
    for (var part : menu.getMenuComponents()) {
      if (part instanceof JMenuItem item && item.getClientProperty(LAYER_ITEM) != null) {
        shown.add((String) item.getClientProperty("studio.actionId"));
      }
    }
    // Availability refreshes arrive on every selection change. Rebuilding native menu items each
    // time is slow enough on macOS to hold the event thread, so the items stay when their set does.
    if (!shown.equals(plan.stream().filter(id -> !id.equals(SEPARATOR)).toList())) {
      replaceLayerItems(menu, plan, context, surface);
    }
    // Layout has nothing of its own, so it shows only while the layer gives it items.
    if (title.equals(LAYOUT_MENU)) menu.setVisible(menu.getMenuComponentCount() > 0);
  }

  private static void replaceLayerItems(
      JMenu menu, List<String> plan, ActionContext context, Surface surface) {
    for (int index = menu.getMenuComponentCount() - 1; index >= 0; index--) {
      if (menu.getMenuComponent(index) instanceof JComponent part
          && part.getClientProperty(LAYER_ITEM) != null) {
        menu.remove(index);
      }
    }
    if (plan.isEmpty()) {
      return;
    }
    if (menu.getMenuComponentCount() > 0) plan = concat(SEPARATOR, plan);
    for (var id : plan) {
      if (id.equals(SEPARATOR)) {
        var separator = new JPopupMenu.Separator();
        separator.putClientProperty(LAYER_ITEM, true);
        menu.add(separator);
      } else {
        var item = item(context.siteActions().find(id).orElseThrow(), context, surface);
        item.putClientProperty(LAYER_ITEM, true);
        menu.add(item);
      }
    }
  }

  private static List<String> concat(String first, List<String> rest) {
    var all = new ArrayList<String>();
    all.add(first);
    all.addAll(rest);
    return all;
  }

  /// The layer ids a menu shows, in order, with `-` between groups. An action the menu already
  /// shows in a fixed place is left out. Only Layout has groups; elsewhere registration order
  /// holds.
  private static List<String> layerPlan(JMenu menu, String title, ActionContext context) {
    var fixed = new ArrayList<String>();
    for (var part : menu.getMenuComponents()) {
      if (part instanceof JMenuItem item
          && item.getClientProperty(LAYER_ITEM) == null
          && item.getClientProperty("studio.actionId") instanceof String id) fixed.add(id);
    }
    var placed =
        context.siteActions().inMenu(title).stream()
            .map(StudioAction::id)
            .filter(id -> !fixed.contains(id))
            .toList();
    var groups = title.equals(LAYOUT_MENU) ? LAYOUT_GROUPS : List.<List<String>>of();
    var plan = new ArrayList<String>();
    var rest = new ArrayList<>(placed);
    for (var group : groups) {
      var present = group.stream().filter(placed::contains).toList();
      if (present.isEmpty()) continue;
      if (!plan.isEmpty()) plan.add(SEPARATOR);
      plan.addAll(present);
      rest.removeAll(present);
    }
    if (!rest.isEmpty() && !plan.isEmpty()) plan.add(SEPARATOR);
    plan.addAll(rest);
    return plan;
  }

  /// An editor context menu has a fixed text target and keeps shortcut labels on disabled rows. A
  /// window's layer action, such as a desk pane's, is offered the same way as a built-in.
  public static JMenuItem contextItem(String id, ActionContext context, JComponent target) {
    var action =
        Actions.has(id)
            ? Actions.get(id)
            : context
                .siteActions()
                .find(id)
                .orElseThrow(() -> new IllegalArgumentException("no action " + id));
    return item(action, context, new Surface(() -> target, false, false));
  }

  private static JMenuItem item(String id, ActionContext context, Surface surface) {
    return item(Actions.get(id), context, surface);
  }

  /// One menu item. A disabled native item must release its key equivalent, or macOS swallows the
  /// key before [KeyBindings] can check whether the action has become available since the last
  /// refresh. Enabled items use real accelerators so the native title stays just the action's name.
  private static JMenuItem item(StudioAction action, ActionContext context, Surface surface) {
    return item(action, context, surface, null);
  }

  private static JMenuItem item(
      StudioAction action, ActionContext context, Surface surface, @Nullable MenuChoice choice) {
    var id = action.id();
    if (surface.pathsOnly()) {
      var placement = new JMenuItem();
      placement.putClientProperty("studio.actionId", id);
      return placement;
    }
    boolean layerAction = context.siteActions().has(id);
    var item = selectableItem(action, context);
    item.getAccessibleContext().setAccessibleName(item.getText());
    item.putClientProperty("studio.actionId", id);
    item.putClientProperty(StudioAction.class, action);
    item.putClientProperty(KeyStroke.class, action.keyStroke());
    if (choice != null) {
      item.putClientProperty(MenuChoice.class, choice);
      updateReviewDecisionTitle(item, context, action, choice.target());
    }
    updateAvailability(item, context, surface, surface.focusOwner().get());
    item.addActionListener(e -> {
      var refusal = choice == null ? null : choice.refusal(item, context, id);
      if (refusal != null) {
        context.status(refusal);
        return;
      }
      if (layerAction && !context.siteActions().has(id)) {
        item.setEnabled(false);
        context.status("This action is no longer available.");
      } else {
        var focus = menuActivationFocus(item, id, surface.focusOwner().get());
        if (surface.windowBar()) dispatchMenu(context, id, focus);
        else dispatch(context, id);
        if (item instanceof JRadioButtonMenuItem
            && item.getParent() instanceof JPopupMenu popup
            && popup.getInvoker() instanceof JMenu owner) {
          refreshAvailability(owner, context, surface);
        } else {
          updateAvailability(item, context, surface, focus);
        }
      }
    });
    return item;
  }

  private static Component menuActivationFocus(JMenuItem item, String id, Component focus) {
    if ((id.equals("edit.undo") || id.equals("edit.redo"))
        && item.getParent() instanceof JPopupMenu popup
        && popup.getInvoker() instanceof JMenu menu
        && menu.getClientProperty(EDIT_MENU_FOCUS) instanceof Component origin) {
      menu.putClientProperty(EDIT_MENU_FOCUS, null);
      // The native menu can move focus to the first control in the window on close.
      // Use its opening context, and hand focus back before rebuilt forms take over.
      if (origin.isShowing() && focus != origin) origin.requestFocusInWindow();
      return origin;
    }
    return focus;
  }

  private static JMenuItem selectableItem(StudioAction action, ActionContext context) {
    return switch (action.id()) {
      case "view.theme-dark",
          "view.theme-light",
          "view.theme-hc",
          "scene.mode-3d",
          "scene.mode-plan",
          "scene.mode-elevation",
          "scene.mode-render",
          "scene.mode-profile",
          "scene.show-before",
          "scene.show-after",
          "scene.show-split" ->
          new JRadioButtonMenuItem(action.name());
      case "scene.toggle-world" -> new JCheckBoxMenuItem("World");
      case "scene.toggle-design" -> new JCheckBoxMenuItem("Design");
      case "scene.toggle-plan" -> new JCheckBoxMenuItem("Plan changes");
      case "scene.toggle-findings" -> new JCheckBoxMenuItem("Finding markers");
      case "scene.toggle-outlines" -> new JCheckBoxMenuItem("Outlines");
      case "scene.see-through-selection",
          "view.soft-wrap-source",
          "view.show-commands",
          "view.pin-inspector",
          "view.inspector-follow",
          "scene.toggle-highlight" ->
          new JCheckBoxMenuItem(context.actionName(action));
      default -> new JMenuItem(context.actionName(action));
    };
  }

  private static boolean selected(String id, ActionContext context) {
    return switch (id) {
      case "view.theme-dark" -> StudioTheme.current() == Theme.DARK;
      case "view.theme-light" -> StudioTheme.current() == Theme.LIGHT;
      case "view.theme-hc" -> StudioTheme.current() == Theme.HIGH_CONTRAST;
      default -> context.isActionSelected(id);
    };
  }

  private static void refreshAvailability(JMenu menu, ActionContext context, Surface surface) {
    syncLayerItems(menu, menu.getText(), context, surface);
    var focus =
        menu.getClientProperty(EDIT_MENU_FOCUS) instanceof Component origin
            ? origin
            : surface.focusOwner().get();
    for (int index = 0; index < menu.getItemCount(); index++) {
      var item = menu.getItem(index);
      if (item instanceof JMenu submenu) {
        refreshAvailability(submenu, context, surface);
      } else if (item != null) {
        updateAvailability(item, context, surface, focus);
      }
    }
  }

  private static void updateAvailability(
      JMenuItem item, ActionContext context, Surface surface, Component focusOwner) {
    if (!(item.getClientProperty(StudioAction.class) instanceof StudioAction action)) return;
    var id = action.id();
    if (!Actions.has(id) && !context.siteActions().has(id)) {
      item.setEnabled(false);
      item.setToolTipText("This action is no longer available.");
      if (surface.screenMenu()) item.setAccelerator(null);
      return;
    }
    boolean focusedEdit = surface.windowBar() && isFocusedTextAction(id);
    var reason = actionReasonAtFocus(context, id, focusOwner, focusedEdit);
    updateActionTitle(item, context, action, focusOwner);
    item.setEnabled(reason == null);
    item.setToolTipText(reason == null ? focusedKeyHint(action) : reason);
    describe(item, action, reason);
    if (item instanceof JCheckBoxMenuItem || item instanceof JRadioButtonMenuItem) {
      item.setSelected(selected(id, context));
    }
    updateFullScreenTitle(item, context, action);
    updateAccelerator(item, context, surface, id, reason, focusedEdit);
  }

  /// What to say of a key that works only while one component has focus, or null for any other.
  private static @Nullable String focusedKeyHint(StudioAction action) {
    if (KeyBindings.renderShortcut(action.id()))
      return "Key " + action.keyText() + " while the render image has focus.";
    if (KeyBindings.kitShortcut(action.id()))
      return "Key " + action.keyText() + " while the kit preview has focus.";
    return null;
  }

  /// A screen reader names a disabled item without its tooltip, so the reason joins the shortcut in
  /// the description it reads.
  private static void describe(JMenuItem item, StudioAction action, @Nullable String reason) {
    var keys = Actions.shortcuts(action).stream().map(StudioAction::keyText).toList();
    var shortcut = String.join(" / ", keys);
    item.getAccessibleContext()
        .setAccessibleDescription(
            reason == null ? shortcut : shortcut.isEmpty() ? reason : reason + " " + shortcut);
  }

  private static void updateActionTitle(
      JMenuItem item, ActionContext context, StudioAction action, Component focusOwner) {
    var id = action.id();
    if (id.equals("edit.undo") || id.equals("edit.redo")) {
      String title = context.historyActionName(id.equals("edit.redo"), focusOwner);
      item.setText(title);
      item.getAccessibleContext().setAccessibleName(title);
    } else if (id.equals("file.reload")
        || id.equals("scene.toggle-see-through")
        || id.equals("inspector.addShape")
        // The dynamic label must agree with the number of elements in the notice.
        || id.equals("view.show-new-elements")) {
      String title = context.actionName(action);
      item.setText(title);
      item.getAccessibleContext().setAccessibleName(title);
    }
  }

  private static void updateReviewDecisionTitle(
      JMenuItem item, ActionContext context, StudioAction action, DisplayedTarget target) {
    if (!action.id().equals("proposal.accept") && !action.id().equals("proposal.reject")) return;
    // Read the caption when presenting this binding. Availability refreshes can see another review
    // while the original item is still open or waiting for a native callback.
    var title = target.isAbsent() ? action.name() : context.paletteActionName(action);
    item.setText(title);
    item.getAccessibleContext().setAccessibleName(title);
  }

  private static void updateFullScreenTitle(
      JMenuItem item, ActionContext context, StudioAction action) {
    var id = action.id();
    if (id.equals(TOGGLE_FULL_SCREEN)) {
      var frame = studioFrame(actionWindow(context));
      var title =
          frame != null && Boolean.TRUE.equals(frame.getRootPane().getClientProperty(FULL_SCREEN))
              ? "Exit full screen"
              : action.name();
      item.setText(title);
      item.getAccessibleContext().setAccessibleName(title);
    }
  }

  private static void updateAccelerator(
      JMenuItem item,
      ActionContext context,
      Surface surface,
      String id,
      @Nullable String reason,
      boolean focusedEdit) {
    var accelerator = (KeyStroke) item.getClientProperty(KeyStroke.class);
    // A key that moves a render camera or a kit preview acts only on the focused one. A menu
    // accelerator would offer the key to the window whatever has focus, so typing in the editor
    // would move the camera. The key shows as a tooltip hint instead.
    if (KeyBindings.renderShortcut(id) || KeyBindings.kitShortcut(id)) accelerator = null;
    if (surface.windowBar()) {
      if (id.equals(CLOSE_WINDOW)) {
        boolean tabOpen = context.hasOpenTab();
        item.getAccessibleContext()
            .setAccessibleDescription(tabOpen ? WINDOW_CLOSE_HINT : PRIMARY_CLOSE_HINT);
        if (!tabOpen) accelerator = PRIMARY_CLOSE_KEY;
      } else if (id.equals(CLOSE_TAB) && !context.hasOpenTab()) {
        accelerator = null;
      }
    }
    if (surface.screenMenu() && releasesNativeAccelerator(item, reason, focusedEdit))
      accelerator = null;
    if (!Objects.equals(item.getAccelerator(), accelerator)) {
      item.setAccelerator(accelerator);
    }
  }

  private static boolean releasesNativeAccelerator(
      JMenuItem item, @Nullable String reason, boolean focusedEdit) {
    if (reason != null) return true;
    if (item.getClientProperty(MenuChoice.class) instanceof MenuChoice choice
        && !choice.menu().isSelected()) return true;
    // The frame's menu remains native when a dialog has focus. Its editing keys belong to the
    // dialog dispatcher while that dialog owns the keyboard.
    return focusedEdit && dialogOwnsKeyboard();
  }

  static @Nullable String actionReasonAtFocus(
      ActionContext context, String id, @Nullable Component focus, boolean focusedEdit) {
    var direction = Direction.forAction(id);
    var own = direction == null ? null : context.ownHistoryAt(focus);
    if (own != null) return own.unavailableReason(direction == Direction.REDO);
    if (focusedEdit) {
      var designEdit = contextualDesignEdit(id, context, focus);
      return designEdit == null
          ? focusedTextUnavailableReason(id, context, focus)
          : context.unavailableReason(designEdit);
    }
    var reason = KeyBindings.textFocusUnavailableReason(id, focus);
    return reason == null ? context.unavailableReason(id) : reason;
  }

  static void dispatchMenu(ActionContext context, String id, @Nullable Component focusOwner) {
    var direction = Direction.forAction(id);
    var own = direction == null ? null : context.ownHistoryAt(focusOwner);
    if (own != null) {
      step(context, own, direction == Direction.REDO);
      return;
    }
    var designEdit = contextualDesignEdit(id, context, focusOwner);
    if (designEdit != null) {
      dispatch(context, designEdit);
      return;
    }
    if (isFocusedTextAction(id)) {
      var reason = focusedTextUnavailableReason(id, context, focusOwner);
      // Only a text component has no reason against the action.
      if (reason == null) editText(id, (JTextComponent) Objects.requireNonNull(focusOwner));
      else context.status(reason);
      return;
    }
    var reason = KeyBindings.textFocusUnavailableReason(id, focusOwner);
    if (reason != null) {
      context.status(reason);
      return;
    }
    dispatch(context, id);
  }

  private static void step(ActionContext context, ActionContext.OwnHistory own, boolean redo) {
    var reason = own.unavailableReason(redo);
    if (reason == null) own.step(redo);
    else context.status(reason);
  }

  static @Nullable String contextualDesignEdit(
      String id, ActionContext context, @Nullable Component focus) {
    var direction = Direction.forAction(id);
    if (direction == null) return null;
    var history = FieldHistory.at(focus);
    boolean design =
        history == null
            ? context.designUndoAt(focus)
            : history.route(direction) == FieldHistory.Route.DESIGN;
    return design ? direction.designActionId : null;
  }

  static boolean isFocusedTextAction(String id) {
    return FOCUSED_TEXT_ACTIONS.contains(id);
  }

  static void dispatchCloseShortcut(ActionContext context) {
    dispatch(context, context.hasOpenTab() ? CLOSE_TAB : CLOSE_WINDOW);
  }

  private static @Nullable String focusedTextUnavailableReason(
      String id, @Nullable ActionContext context, @Nullable Component focusOwner) {
    if (!(focusOwner instanceof JTextComponent text) || !text.isEnabled()) {
      return "Focus a text field or editor first.";
    }
    if (copiesText(id)
        && text instanceof JPasswordField
        && text.getClientProperty("JPasswordField.cutCopyAllowed") != Boolean.TRUE)
      return "Protected text cannot be copied to the clipboard.";
    if (editsText(id)
        && (!text.isEditable() || (context != null && context.isTextEditLocked(text))))
      return "This text cannot be edited.";
    if ((copiesText(id) || id.equals("edit.delete"))
        && text.getSelectionStart() == text.getSelectionEnd()) return "Select text first.";
    if (id.equals("edit.undo") || id.equals("edit.redo")) return undoUnavailable(id, text);
    return null;
  }

  private static boolean copiesText(String id) {
    return id.equals("edit.cut") || id.equals("edit.copy");
  }

  private static boolean editsText(String id) {
    return id.equals("edit.cut")
        || id.equals("edit.paste")
        || id.equals("edit.delete")
        || id.equals("edit.undo")
        || id.equals("edit.redo");
  }

  private static void editText(String id, JTextComponent text) {
    switch (id) {
      case "edit.cut" -> text.cut();
      case "edit.copy" -> text.copy();
      case "edit.paste" -> text.paste();
      case "edit.delete" -> text.replaceSelection("");
      case "edit.select-all" -> text.selectAll();
      case "edit.undo", "edit.redo" -> undoText(id, text);
      default -> throw new IllegalArgumentException(id);
    }
  }

  private static @Nullable String undoUnavailable(String id, JTextComponent text) {
    var direction = Objects.requireNonNull(Direction.forAction(id));
    boolean redo = direction == Direction.REDO;
    var designField = FieldHistory.at(text);
    boolean available;
    if (designField != null) {
      available = designField.route(direction) == FieldHistory.Route.DRAFT;
    } else if (text instanceof RSyntaxTextArea area) {
      available = redo ? area.canRedo() : area.canUndo();
    } else {
      var history = fieldUndo(text);
      available = history != null && (redo ? history.canRedo() : history.canUndo());
    }
    return available ? null : redo ? "Nothing to redo." : "Nothing to undo.";
  }

  private static void undoText(String id, JTextComponent text) {
    var direction = Objects.requireNonNull(Direction.forAction(id));
    boolean redo = direction == Direction.REDO;
    var designField = FieldHistory.at(text);
    if (designField != null) {
      designField.stepDraft(direction);
    } else if (text instanceof RSyntaxTextArea area) {
      if (redo) area.redoLastAction();
      else area.undoLastAction();
    } else {
      // Callers edit only after undoUnavailable found a history with a step to take.
      var history = Objects.requireNonNull(fieldUndo(text));
      if (redo) history.redo();
      else history.undo();
    }
  }

  private static @Nullable UndoManager fieldUndo(JTextComponent text) {
    return text.getDocument().getProperty(TEXT_UNDO) instanceof UndoManager manager
        ? manager
        : null;
  }

  static void installFieldUndo(JTextComponent text) {
    if (!text.isEditable()
        || text instanceof RSyntaxTextArea
        || text instanceof JPasswordField
        || FieldHistory.at(text) != null) return;
    if (fieldUndo(text) == null) {
      var manager = new UndoManager();
      text.getDocument().putProperty(TEXT_UNDO, manager);
      text.getDocument().addUndoableEditListener(manager);
    }
    for (var id : List.of("edit.undo", "edit.redo")) {
      var key = Actions.get(id).keyStroke();
      if (key == null) continue;
      var bindings = text.getInputMap(JComponent.WHEN_FOCUSED);
      if (id.equals(bindings.get(key))) continue;
      bindings.put(key, id);
      text.getActionMap()
          .put(
              id,
              new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent event) {
                  if (text.isEditable() && undoUnavailable(id, text) == null) undoText(id, text);
                }
              });
    }
  }

  public static void dispatch(ActionContext context, String id) {
    var reason = Availability.of(context, id).reason();
    if (reason == null) {
      context.run(id);
    } else {
      reportRefusal(context, id, reason);
    }
  }

  static void reportRefusal(ActionContext context, String id, String reason) {
    context.status(reason);
    context.siteActions().refused(id);
    var problem = context.siteActions().availabilityFailure(id);
    if (problem == null) return;
    var owner = actionWindow(context);
    if (owner != null && owner.isDisplayable())
      actionFailureDetails(reason, problem).showModal(owner, "Extension action");
  }

  static DialogScaffold actionFailureDetails(String reason, Throwable problem) {
    var raw = problem.getMessage() == null ? problem.toString() : problem.getMessage();
    var details = ProblemDetails.disclosure("extensionActionDetails", raw);
    return new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
        .heading(reason)
        .body(details);
  }
}
