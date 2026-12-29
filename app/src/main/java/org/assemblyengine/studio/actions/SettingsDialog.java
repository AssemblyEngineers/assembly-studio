package org.assemblyengine.studio.actions;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.AbstractButton;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.PaneCard;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// Studio's settings: one window with a page for each kind of preference, the way a JetBrains IDE
/// has one. The window is a rounded card in the family of the sheets, centred over the window that
/// opened it, and is moved by its title. The pages are General, which says whether Studio reopens
/// sites at startup, Appearance, Engine and Agent. A page applies its change at once, so the window
/// has Close and nothing to save.
///
/// The Appearance page uses the same registered actions as the View menu.
public final class SettingsDialog {
  /// The pages, in the order the list shows them.
  public enum Page {
    GENERAL("General"),
    APPEARANCE("Appearance"),
    ENGINE("Engine"),
    AGENT("Agent");

    private final String label;

    Page(String label) {
      this.label = label;
    }

    public String label() {
      return label;
    }
  }

  private static @Nullable SettingsPanel shown;
  // The page Settings opens on again, as it does in an IDE.
  private static Page last = Page.APPEARANCE;

  private SettingsDialog() {}

  /// Opens Settings on `page`, or on the page last shown when `page` is null. A window that is
  /// already open comes forward showing that page.
  public static void show(
      Component parent,
      ActionContext context,
      EngineChoice engine,
      Supplier<@Nullable String> agent,
      @Nullable Page page) {
    var wanted = page == null ? last : page;
    var owner = parent instanceof Window window ? window : SwingUtilities.getWindowAncestor(parent);
    StudioDiagnostics.record("settings window requested page=" + wanted + " from " + caller());
    if (shown != null && shown.dialog() != null && shown.dialog().isDisplayable()) {
      // A window left from a closed owner must not come back over another window.
      if (shown.dialog().getOwner() == owner && shown.dialog().isShowing()) {
        shown.use(context, engine, agent);
        shown.select(wanted);
        shown.dialog().toFront();
        return;
      }
      shown.dialog().dispose();
      shown = null;
    }
    var panel = createPanel(context, engine, agent);
    panel.select(wanted);
    shown = panel;
    panel.onDismiss(() -> {
      if (panel.selected() != null) last = panel.selected();
      if (shown == panel) shown = null;
    });
    var window = panel.showCard(parent, "Settings");
    window.addWindowFocusListener(
        new WindowAdapter() {
          @Override
          public void windowGainedFocus(WindowEvent event) {
            panel.refresh();
          }
        });
  }

  /// The window Settings shows now, or null when there is none, for tests.
  static @Nullable JDialog window() {
    return shown == null ? null : shown.dialog();
  }

  /// The Studio classes that led to opening Settings, for the launch log.
  private static String caller() {
    var frames = new Throwable().getStackTrace();
    var from = new ArrayList<String>();
    for (var frame : frames) {
      var name = frame.getClassName();
      if (name.startsWith("org.assemblyengine.studio.") && !name.endsWith("SettingsDialog"))
        from.add(name.substring(name.lastIndexOf('.') + 1) + "." + frame.getMethodName());
      if (from.size() == 4) break;
    }
    return String.join(" < ", from);
  }

  /// Builds settings content without opening a native window.
  public static DialogScaffold createPanel(ActionContext context) {
    return createPanel(context, EngineChoice.none(), () -> null);
  }

  /// Builds settings content showing `page`, without opening a native window.
  public static DialogScaffold createPanel(
      ActionContext context, EngineChoice engine, Supplier<@Nullable String> agent, Page page) {
    var panel = createPanel(context, engine, agent);
    panel.select(page);
    return panel;
  }

  static SettingsPanel createPanel(
      ActionContext context, EngineChoice engine, Supplier<@Nullable String> agent) {
    var panel = new SettingsPanel(context, engine, agent);
    var group = new ButtonGroup();
    for (var theme : Theme.values()) {
      String id = "view.theme-" + theme.id();
      var button = new JRadioButton(theme.label());
      button.setName(id);
      button.setOpaque(false);
      button.getAccessibleContext().setAccessibleName(theme.label() + " theme");
      panel.themeButtons.add(button);
      button.addActionListener(event -> panel.run(id));
      group.add(button);
    }
    int width = panel.pageWidth();
    var general =
        SettingsGroup.page(
            SettingsGroup.of("Startup", null, width, panel.reopenSites),
            SettingsGroup.of("Confirmations", null, width, panel.showCommands),
            SettingsGroup.of(
                "Solving",
                "A solve changes nothing in the site until you accept it.",
                width,
                panel.skipSolvePreview));
    var appearance = new ArrayList<Component>();
    appearance.add(
        SettingsGroup.of(
            "Theme",
            "Applies to every open Studio window.",
            width,
            Ui.row(StudioTheme.px("space-8"), panel.themeButtons.toArray(JRadioButton[]::new))));
    appearance.add(SettingsGroup.of("Keyboard shortcuts", null, width, panel.shortcuts.row()));
    appearance.add(
        SettingsGroup.of(
            "Motion", "Controls change at once instead of easing.", width, panel.reduceMotion));
    if (context.siteActions().has("view.workspace-labels")) {
      appearance.add(
          SettingsGroup.of(
              "Sidebar labels",
              null,
              width,
              panel.labelOption("view.workspace-labels", "Show names under workspace icons"),
              panel.labelOption("view.preview-labels", "Show names under preview tools")));
    }
    var agentPage =
        SettingsGroup.page(
            SettingsGroup.of(
                "Agent command",
                "Choose a command for the agent, then connect it to your site.",
                width,
                panel.agent.row()));
    panel.addPage(Page.GENERAL, general);
    panel.addPage(Page.APPEARANCE, SettingsGroup.page(appearance.toArray(Component[]::new)));
    panel.addPage(
        Page.ENGINE, SettingsGroup.page(SettingsGroup.untitled(panel.enginePage.component())));
    panel.addPage(Page.AGENT, agentPage);
    panel.use(context, engine, agent);
    panel.select(Page.APPEARANCE);
    return panel;
  }

  private record Setting(String id, JLabel value, JButton button, JPanel row) {
    void refresh(ActionContext context, String text) {
      value.setText(text);
      value.setToolTipText(text);
      value.getAccessibleContext().setAccessibleName(text);
      setAvailability(context, id, button);
    }
  }

  static void setAvailability(ActionContext context, String id, AbstractButton button) {
    setAvailability(context, id, button, true);
  }

  /// The page decides when it offers the button. An action with no use in this site is never shown,
  /// whatever the page decided, and the settings can follow a window of another kind.
  static void setAvailability(
      ActionContext context, String id, AbstractButton button, boolean offered) {
    var availability = Availability.of(context, id);
    button.setVisible(offered && !(availability instanceof Availability.Hidden));
    String reason = availability.reason();
    if (button instanceof JButton push) {
      Buttons.block(push, reason);
      return;
    }
    button.setEnabled(reason == null);
    button.setToolTipText(reason);
    button.getAccessibleContext().setAccessibleDescription(reason);
  }

  /// The pages in a card layout. The window grows to the tallest page it has shown and does not
  /// shrink again, so it does not jump when the Engine page changes state.
  private static final class Pages extends StudioPanel {
    private int tallest;

    Pages(CardLayout cards) {
      super(cards);
    }

    @Override
    public Dimension getPreferredSize() {
      var size = super.getPreferredSize();
      tallest = Math.max(tallest, size.height);
      return new Dimension(size.width, tallest);
    }
  }

  static final class SettingsPanel extends DialogScaffold {
    private final List<JRadioButton> themeButtons = new ArrayList<>();
    private final List<JCheckBox> labelOptions = new ArrayList<>();

    private JCheckBox labelOption(String id, String name) {
      var option = new JCheckBox(name);
      option.setName(id);
      option.setOpaque(false);
      option.putClientProperty("studio.actionId", id);
      option.addActionListener(event -> run(id));
      labelOptions.add(option);
      return option;
    }

    private final JCheckBox reopenSites = new JCheckBox(Actions.get("app.reopen-sites").name());
    private final JCheckBox showCommands = new JCheckBox(Actions.get("view.show-commands").name());
    private final JCheckBox reduceMotion = new JCheckBox(Actions.get(ReduceMotion.ID).name());
    private final JCheckBox skipSolvePreview =
        new JCheckBox(Actions.get("app.skip-solve-preview").name());
    private final Setting shortcuts = setting("help.keymap", "View keyboard shortcuts");
    private final Setting agent = setting("agent.configure", "Set up agent…");
    private final CardLayout cards = new CardLayout();
    private final JPanel pages = new Pages(cards);
    private final JList<Page> list = new JList<>(Page.values());
    private EnginePage enginePage;
    private ActionContext context;
    private Supplier<@Nullable String> agentCommand;
    private @Nullable Runnable removeThemeListener;
    private @Nullable Runnable removeAvailabilityListener;

    private SettingsPanel(
        ActionContext context, EngineChoice engine, Supplier<@Nullable String> agentCommand) {
      super(Width.WIDE, Risk.ORDINARY);
      this.context = context;
      this.agentCommand = agentCommand;
      enginePage = new EnginePage(engine, context, this, SettingsGroup.contentWidth(pageWidth()));
      // The card has no title bar, so its heading names it.
      heading("Settings");
      intro("Choose how Studio looks and which tools it runs.");
      reopenSites.setOpaque(false);
      reopenSites.setName("reopenSitesAtStartup");
      reopenSites.putClientProperty("studio.actionId", "app.reopen-sites");
      reopenSites.addActionListener(event -> run("app.reopen-sites"));
      showCommands.setOpaque(false);
      showCommands.setName("showCommandsInConfirmations");
      showCommands.putClientProperty("studio.actionId", "view.show-commands");
      showCommands.addActionListener(event -> run("view.show-commands"));
      skipSolvePreview.setOpaque(false);
      skipSolvePreview.setName("skipSolvePreview");
      skipSolvePreview.putClientProperty("studio.actionId", "app.skip-solve-preview");
      skipSolvePreview.addActionListener(event -> run("app.skip-solve-preview"));
      reduceMotion.setOpaque(false);
      reduceMotion.setName("reduceMotion");
      reduceMotion.putClientProperty("studio.actionId", ReduceMotion.ID);
      reduceMotion.addActionListener(event -> run(ReduceMotion.ID));
      pages.setOpaque(false);
      list.setName("settingsPages");
      list.getAccessibleContext().setAccessibleName("Settings pages");
      list.setOpaque(false);
      ListRows.install(list, page -> new ListRows.Cell(page.label(), null));
      list.addListSelectionListener(event -> {
        if (event.getValueIsAdjusting() || list.getSelectedValue() == null) return;
        cards.show(pages, list.getSelectedValue().name());
        if (isDisplayable()) refresh();
      });
      // The list is a card of its own, as the workspace's task pane is. On the base itself a
      // selected row would vanish in Light, whose selection fill is the base's own tone.
      var sidebar = new PaneCard(new BorderLayout());
      StudioTheme.bg(sidebar, "surface-panel");
      int edge = StudioTheme.px("space-6");
      sidebar.setBorder(Ui.pad(edge, edge, edge, edge));
      sidebar.add(list, BorderLayout.NORTH);
      sidebar.setPreferredSize(new Dimension(sidebarWidth(), 0));
      var layout = new StudioPanel(new BorderLayout(StudioTheme.px("pane-gap"), 0));
      layout.setOpaque(false);
      layout.add(sidebar, BorderLayout.WEST);
      layout.add(pageCard(), BorderLayout.CENTER);
      body(layout);
    }

    /// The page is a region card beside the list, holding its groups as a pane holds the
    /// Inspector's.
    private JComponent pageCard() {
      var card = new PaneCard(new BorderLayout());
      StudioTheme.bg(card, "surface-panel");
      int inset = cardInset();
      card.setBorder(Ui.pad(inset, inset, inset, inset));
      card.add(pages, BorderLayout.CENTER);
      return card;
    }

    private static int cardInset() {
      return StudioTheme.px("space-12");
    }

    // Settings sits on the window's base surface like the workspace, not on the raised surface of a
    // sheet, so its region card and groups read as they do in the shell.
    @Override
    public void updateUI() {
      super.updateUI();
      setBackground(StudioTheme.color("surface-base"));
    }

    private static int sidebarWidth() {
      return StudioTheme.px("settings-sidebar-width");
    }

    /// The width a page's column has: the window less its insets, the list, the gap after it and
    /// the inset of the page's card.
    private int pageWidth() {
      return Width.WIDE.pixels()
          - 2 * inset()
          - sidebarWidth()
          - StudioTheme.px("pane-gap")
          - 2 * cardInset();
    }

    private void addPage(Page page, JComponent content) {
      var column = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-12")));
      column.setOpaque(false);
      var title = Ui.title(page.label());
      title.getAccessibleContext().setAccessibleName(page.label() + " settings");
      column.add(title, BorderLayout.NORTH);
      column.add(content, BorderLayout.CENTER);
      column.setName("settingsPage" + page.label());
      pages.add(column, page.name());
    }

    private Setting setting(String id, String label) {
      var value = Ui.label("", "text-primary");
      value.setName(id + ".value");
      var button = Buttons.secondary(label);
      button.putClientProperty("studio.actionId", id);
      button.addActionListener(event -> run(id));
      return new Setting(id, value, button, FormLayout.inline(value, button));
    }

    private void run(String id) {
      MenuBars.dispatch(context, id);
      refresh();
    }

    /// Shows `page`.
    void select(Page page) {
      list.setSelectedValue(page, true);
      cards.show(pages, page.name());
      refresh();
    }

    /// The page showing, for tests.
    Page selected() {
      return list.getSelectedValue();
    }

    /// The Engine page, for tests.
    EnginePage engine() {
      return enginePage;
    }

    private void use(
        ActionContext context, EngineChoice engine, Supplier<@Nullable String> agentCommand) {
      detachAvailability();
      this.context = context;
      this.agentCommand = agentCommand;
      enginePage.use(engine, context);
      if (isDisplayable()) attachAvailability();
      refresh();
    }

    private void refresh() {
      syncSelection();
      reopenSites.setSelected(context.isActionSelected("app.reopen-sites"));
      for (var option : labelOptions) {
        option.setSelected(context.isActionSelected(option.getName()));
        setAvailability(context, option.getName(), option);
      }
      showCommands.setSelected(context.isActionSelected("view.show-commands"));
      setAvailability(context, "app.reopen-sites", reopenSites);
      setAvailability(context, "view.show-commands", showCommands);
      skipSolvePreview.setSelected(context.isActionSelected("app.skip-solve-preview"));
      setAvailability(context, "app.skip-solve-preview", skipSolvePreview);
      // Read from the preference itself: a workspace answers this command without a handler of its
      // own, so its window cannot say whether it is selected.
      reduceMotion.setSelected(ReduceMotion.selected());
      setAvailability(context, ReduceMotion.ID, reduceMotion);
      for (var button : themeButtons) setAvailability(context, button.getName(), button);
      shortcuts.refresh(
          context, StudioAction.MAC ? "macOS shortcuts" : "Shortcuts for this system");
      var command = agentCommand.get();
      agent.refresh(context, command == null ? "No agent configured" : command);
      enginePage.refresh();
    }

    private void attachAvailability() {
      removeAvailabilityListener = context.onAvailabilityChanged(this::refresh);
    }

    private void detachAvailability() {
      if (removeAvailabilityListener != null) {
        removeAvailabilityListener.run();
        removeAvailabilityListener = null;
      }
    }

    private void syncSelection() {
      var current = StudioTheme.current();
      for (var button : themeButtons) {
        button.setSelected(button.getName().equals("view.theme-" + current.id()));
      }
    }

    @Override
    public void addNotify() {
      super.addNotify();
      if (removeThemeListener == null) {
        removeThemeListener = StudioTheme.onSwitch(this::syncSelection);
      }
      attachAvailability();
      enginePage.attach();
      refresh();
    }

    @Override
    public void removeNotify() {
      detachAvailability();
      enginePage.detach();
      if (removeThemeListener != null) {
        removeThemeListener.run();
        removeThemeListener = null;
      }
      super.removeNotify();
    }
  }
}
