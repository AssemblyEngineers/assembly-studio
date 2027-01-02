package org.assemblyengine.studio.workspace;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.geom.RoundRectangle2D;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.AbstractAction;
import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.Availability;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.api.Contributions.SolveStanding;
import org.assemblyengine.studio.api.Contributions.SolveStatus;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.AnchorPlacement;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandFlowFacts;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.drawing.ExtensionCommand;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.jspecify.annotations.Nullable;

/// Site and snapshot choices stay on the left; only actionable next steps appear on the right.
final class WorkspaceToolbar extends StudioPanel {
  private static final String CANCEL_SOLVE = "solve.cancel";
  // Selects and solves the element last selected, while none is.
  private static final String LAST_SOLVE = "solve.last-element";
  private static final KeyStroke ESCAPE = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0);
  private final ToolRail extensionArea = new ToolRail();
  private final AbstractButton select = Buttons.quietToggle("");
  private final JButton solve = Buttons.quiet("", Buttons.Height.COMPACT);
  private final JButton solveMenu = Buttons.quiet("", Buttons.Height.COMPACT);
  private @Nullable JPopupMenu solvePopup;
  private @Nullable SolveChoices solveChoices;
  private Consumer<JPopupMenu> solvePopupDisplay =
      menu -> {
        if (solveMenu.isShowing()) menu.show(solveMenu, 0, solveMenu.getHeight());
        else retireSolvePopup(menu);
      };
  private final JLabel solveStanding = new JLabel();
  private final JPanel runWidget = new TitleCapsule(new BorderLayout());
  private @Nullable SolveStatus solveStatus;
  private @Nullable String solveBlocked;
  private boolean solveWaiting;
  private @Nullable Unselected unselected;
  private final JLabel solveWait = Ui.small(EditorPanel.SOLVE_ADMISSION_WAIT, "text-secondary");
  // Beside the capsule, not in it, so that only the words give way on a narrow window.
  private final JLabel solveReason = Ui.small("", "text-secondary");
  private final Map<ExtensionCommand, ToolEntry> extensionButtons = new LinkedHashMap<>();
  private final ButtonGroup extensionTools = new ButtonGroup();
  private Runnable drawingToolsChanged = () -> {};
  private boolean drawingTools;
  private final ToolEntry selectEntry;
  private final ActionContext context;
  private final JButton siteButton;
  private final JButton snapshot = Buttons.quiet("", Buttons.Height.COMPACT);
  private final JPanel snapshotChip = new TitleCapsule(new BorderLayout());
  private @Nullable String shownSelector;
  private StoredInputs.@Nullable Stored shownSnapshot;
  private boolean shownLoading;
  private final Map<String, JButton> steps = new LinkedHashMap<>();
  private final Map<String, JButton> history = new LinkedHashMap<>();
  private final Mode mode;
  private List<ExtensionGroup> extensionGroups = List.of();

  /// What Solve offers while no element is selected.
  ///
  /// @param action the registered action the button runs
  /// @param hint what pressing it does, for the tooltip
  record Unselected(String label, String action, String hint) {
    /// The last solve, run again.
    static Unselected last(String element) {
      return one(element, LAST_SOLVE);
    }

    /// The one element the design waits for a solve of.
    static Unselected needed(String element) {
      return one(element, "solve.for-plan");
    }

    /// Several elements that need a solve, under the name of the command that solves them.
    static Unselected allNeeded() {
      var action = Actions.get("solve.out-of-date");
      return new Unselected(
          action.name(), action.id(), "Nothing changes until you accept the results.");
    }

    private static Unselected one(String element, String action) {
      return new Unselected("Solve " + element, action, "Selects " + element + " and solves it.");
    }
  }

  record ExtensionGroup(String componentId, String title, List<ExtensionCommand> commands) {
    ExtensionGroup {
      commands = List.copyOf(commands);
    }
  }

  enum Mode {
    RECORDED_DEMO,
    LOCAL
  }

  /// @param siteName the name shown on the site button
  /// @param mode identifies recorded demo data without implying real engine state
  /// @param context supplies action availability and command previews
  WorkspaceToolbar(String siteName, Mode mode, ActionContext context) {
    this.context = context;
    this.mode = mode;
    setLayout(new BoxLayout(this, BoxLayout.X_AXIS));
    StudioTheme.bg(this, "surface-base");
    // The leading inset puts the site's icon over the rail's icons below it.
    setBorder(
        Ui.pad(
            StudioTheme.px("space-4"),
            StudioTheme.px("space-4"),
            StudioTheme.px("space-4"),
            StudioTheme.px("space-12")));

    siteButton = createSiteButton(siteName);
    add(siteButton);
    add(Box.createHorizontalStrut(StudioTheme.px("space-8")));
    snapshot.setName("workspaceSnapshot");
    snapshot.setIcon(Icons.get("snapshot", StudioTheme.px("icon-sm"), "text-secondary"));
    StudioTheme.fg(snapshot, "text-secondary");
    bind(snapshot, "site.snapshots");
    snapshot.setVisible(false);
    snapshotChip.add(snapshot, BorderLayout.CENTER);
    snapshotChip.setVisible(false);
    add(snapshotChip);
    if (mode == Mode.RECORDED_DEMO) add(sampleCapsule());
    add(Box.createHorizontalStrut(StudioTheme.px("space-6")));
    // Back and Forward sit with the title, where a builder following definitions and findings
    // looks for the way back, and where the bar would otherwise hold nothing but the site's name.
    history("chevron-left", "go.back", "workspaceBack");
    history("chevron-right", "go.forward", "workspaceForward");
    add(Box.createHorizontalStrut(StudioTheme.px("space-6")));
    extensionArea.getAccessibleContext().setAccessibleName("Preview tools");
    extensionArea.setToolTipText("Preview tools");
    selectEntry =
        new ToolEntry(
            select, new ExtensionCommand("tools.select", "Select", "", "cursor", "Esc", null));
    extensionTools.add(select);
    select.setSelected(true);
    extensionArea.add(selectEntry);
    configureRunWidget();
    add(runWidget);
    solveReason.setName("workspaceSolveReason");
    solveReason.setBorder(Ui.pad(0, StudioTheme.px("space-8"), 0, 0));
    solveReason.setVisible(false);
    add(solveReason);
    add(Box.createHorizontalGlue());
    step(CommandFlow.NEW_DESIGN, "workspaceNewDesign", true);
    step(CommandFlow.FETCH, "workspaceFetchWorld", true);
    step(CommandFlow.PLAN, "workspacePlanAgain", true);
    step(CommandFlow.RENDER, "workspaceRender", false);
    step(CommandFlow.APPLY, "workspaceApply", true);
    add(Box.createHorizontalStrut(StudioTheme.px("space-8")));
    icon("search", "app.palette");
    icon("settings", "app.settings");
    refreshAvailability();
    context.onAvailabilityChanged(this::refreshAvailability);
  }

  private JButton createSiteButton(String siteName) {
    var label =
        siteName.codePointCount(0, siteName.length()) <= 24
            ? siteName
            : siteName.substring(0, siteName.offsetByCodePoints(0, 23)) + "…";
    var button = Buttons.quiet(label);
    // The site's name is the window's title: medium weight in primary ink, with its capsules of
    // state beside it, where it used to be a secondary label lost at the corner.
    button.setIcon(Icons.get("folder", StudioTheme.px("icon-md"), "text-secondary"));
    button.setFont(StudioTheme.font("ui-title"));
    button.setFocusable(true);
    StudioTheme.fg(button, "text-primary");
    button.setName("workspaceSite");
    button.setToolTipText(siteName);
    // Under the pointer, the full name covered the view tabs below the bar. Beside the button it
    // stays on the bar, where it only passes over controls the person is not reading.
    AnchorPlacement.tipOn(button, AnchorPlacement.Side.BESIDE);
    button
        .getAccessibleContext()
        .setAccessibleName((context.worldWorkspace() ? "World: " : "Sites: ") + siteName);
    bind(button, "file.choose-recent-site");
    return button;
  }

  private void configureRunWidget() {
    solve.setName("workspaceSolve");
    solve.setIcon(Icons.get("solve"));
    solve.setFocusable(true);
    solve.setLayout(new BorderLayout());
    solve.setHorizontalAlignment(SwingConstants.LEADING);
    solveStanding.setIcon(new SolveStandingIcon());
    solveStanding.setVerticalAlignment(SwingConstants.CENTER);
    solveStanding.setBorder(Ui.pad(0, StudioTheme.px("space-6"), 0, 0));
    solve.add(solveStanding, BorderLayout.LINE_END);
    // The button runs what it shows: the element's solve, or Cancel solve while one waits.
    solve.addActionListener(event -> {
      if (solve.getClientProperty("studio.actionId") instanceof String id)
        MenuBars.dispatch(context, id);
    });
    solveMenu.setFocusable(true);
    solveMenu.setIcon(Icons.get("chevron-down"));
    solveMenu.getAccessibleContext().setAccessibleName("Solve options");
    bind(solveMenu, "solve.options");
    int stroke = StudioTheme.px("stroke-hairline");
    var split = new StudioPanel(new BorderLayout());
    split.setOpaque(false);
    split.setBorder(Ui.line(0, stroke, 0, 0));
    split.add(solveMenu, BorderLayout.CENTER);
    solveWait.setName("workspaceSolveWait");
    solveWait.setBorder(Ui.pad(0, StudioTheme.px("space-8"), 0, StudioTheme.px("space-8")));
    solveWait.setVisible(false);
    runWidget.add(solveWait, BorderLayout.LINE_START);
    runWidget.add(solve, BorderLayout.CENTER);
    runWidget.add(split, BorderLayout.LINE_END);
    runWidget
        .getActionMap()
        .put(
            CANCEL_SOLVE,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                MenuBars.dispatch(context, CANCEL_SOLVE);
              }
            });
    runWidget.setVisible(false);
    // Solve is disabled the moment a solve starts; a click on it never sends focus down the
    // toolbar.
    FocusReturn.install(runWidget);
  }

  private final class SolveStandingIcon implements Icon {
    @Override
    public int getIconWidth() {
      return StudioTheme.px("space-8");
    }

    @Override
    public int getIconHeight() {
      return getIconWidth();
    }

    @Override
    public void paintIcon(Component component, Graphics graphics, int x, int y) {
      if (solveStatus == null) return;
      String token =
          switch (solveStatus.state()) {
            case SOLVED -> "success-text";
            case NEEDS_SOLVE -> "warning-text";
            case SOLVING -> "accent-text";
            case STOPPED, FAILED -> "danger-text";
            case UNAVAILABLE -> "text-secondary";
          };
      graphics.setColor(StudioTheme.color(token));
      graphics.fillOval(x, y, getIconWidth(), getIconHeight());
    }
  }

  private void bind(JButton button, String id) {
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(e -> context.run(id));
  }

  /// Says that the site is the recorded sample, so nobody takes its findings and plans for the
  /// state of a world of their own.
  private JPanel sampleCapsule() {
    var label = new JLabel("Sample");
    label.setName("workspaceSample");
    label.setFont(StudioTheme.font("ui-small"));
    StudioTheme.fg(label, "text-secondary");
    label.setToolTipText("Recorded sample. Edits are temporary until you quit.");
    label.setBorder(Ui.pad(0, StudioTheme.px("space-4"), 0, StudioTheme.px("space-4")));
    var capsule = new TitleCapsule(new BorderLayout());
    capsule.add(label, BorderLayout.CENTER);
    return capsule;
  }

  private void history(String icon, String id, String name) {
    var button =
        Buttons.quiet(
            Icons.get(icon, StudioTheme.px("icon-md"), "text-secondary"), Actions.get(id).name());
    button.setName(name);
    button.setFocusable(true);
    button.setToolTipText(tooltip(id));
    bind(button, id);
    history.put(id, button);
    add(button);
  }

  private void icon(String icon, String id) {
    var button = Buttons.quiet(Icons.get(icon), Actions.get(id).name());
    button.setFocusable(true);
    button.setToolTipText(tooltip(id));
    bind(button, id);
    add(button);
  }

  private static String tooltip(String id) {
    var action = Actions.get(id);
    return action.name() + (action.keyText().isBlank() ? "" : " (" + action.keyText() + ")");
  }

  private void step(String id, String name, boolean primary) {
    String label = id.equals(CommandFlow.APPLY) ? "Apply…" : Actions.get(id).name();
    var button = primary ? Buttons.primary(label) : Buttons.secondary(label);
    if (id.equals(CommandFlow.FETCH) || id.equals(CommandFlow.PLAN))
      button.setIcon(
          Icons.get(
              id.equals(CommandFlow.FETCH) ? "snapshot" : "plan",
              StudioTheme.px("icon-sm"),
              "on-accent"));
    if (id.equals(CommandFlow.APPLY)) add(Box.createHorizontalStrut(StudioTheme.px("space-4")));
    button.setName(name);
    button.setToolTipText(tooltip(id));
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(event -> context.runToolbarCommand(id));
    steps.put(id, button);
    add(button);
  }

  /// `loading` while the engine starts and no snapshot is known yet, which is not the same as none
  /// being selected.
  void snapshot(
      @Nullable String selector,
      StoredInputs.@Nullable Stored file,
      boolean hasSaved,
      boolean loading) {
    boolean visible = selector != null || hasSaved;
    if (visible == snapshot.isVisible()
        && Objects.equals(selector, shownSelector)
        && Objects.equals(file, shownSnapshot)
        && loading == shownLoading) return;
    shownSelector = selector;
    shownSnapshot = file;
    shownLoading = loading;
    snapshot.setVisible(visible);
    snapshotChip.setVisible(visible);
    if (!visible) return;
    if (selector == null && loading) {
      snapshot.setText("World snapshot · Loading… ▾");
      snapshot.setToolTipText(
          "Studio is finding out which world snapshot the engine uses. It shows here when the engine has it.");
    } else if (selector == null) {
      snapshot.setText("No world snapshot selected ▾");
      snapshot.setToolTipText("Choose a saved world snapshot");
    } else if (file == null) {
      snapshot.setText("World snapshot · " + CommandDefaults.shortId(selector) + " ▾");
      snapshot.setToolTipText("The saved file for world snapshot " + selector + " is unavailable.");
    } else {
      String date =
          file.modified() == null || Instant.EPOCH.equals(file.modified())
              ? "file date unavailable"
              // Every fetch of a day had the same label with the day alone.
              : "file modified " + Dates.dayAndTime(file.modified());
      snapshot.setText("World snapshot · " + date + " ▾");
      snapshot.setToolTipText(ArtifactDate.fileTime(file.modified()) + " · " + selector);
    }
    snapshot.getAccessibleContext().setAccessibleDescription(snapshot.getToolTipText());
  }

  JPopupMenu siteMenu(List<Path> recents, Path current, Consumer<Path> open) {
    var menu = new JPopupMenu();
    for (Path path : recents) {
      var row =
          new JRadioButtonMenuItem(
              path.getFileName() == null ? path.toString() : path.getFileName().toString(),
              path.equals(current));
      row.setToolTipText(path.toString());
      row.addActionListener(e -> open.accept(path));
      menu.add(row);
    }
    if (!recents.isEmpty()) menu.addSeparator();
    menuItem(menu, "file.open-site");
    menuItem(menu, "file.start-from-server");
    return menu;
  }

  void showSites(List<Path> recents, Path current, Consumer<Path> open) {
    siteMenu(recents, current, open).show(siteButton, 0, siteButton.getHeight());
  }

  void showSnapshots(
      List<StoredInputs.Stored> files,
      @Nullable String selector,
      Consumer<StoredInputs.Stored> use) {
    snapshotMenu(files, selector, use).show(snapshot, 0, snapshot.getHeight());
  }

  private boolean groupSnapshots;

  private Predicate<String> promoted = id -> true;

  void focusCurrentDesign(Predicate<String> promoted) {
    this.promoted = promoted;
    groupSnapshots = true;
    refreshAvailability();
  }

  JPopupMenu snapshotMenu(
      List<StoredInputs.Stored> files,
      @Nullable String selector,
      Consumer<StoredInputs.Stored> use) {
    var menu = new JPopupMenu();
    var reason = context.unavailableReason("engine.change-snapshot");
    var selected = CommandFlowFacts.acceptedSnapshot(files, selector);
    var history = groupSnapshots && selected != null ? new JMenu("Other saved snapshots") : null;
    var ids = new TreeSet<String>();
    for (var file : files) ids.add(file.digest());
    var group = new ButtonGroup();
    for (var file : files) {
      var item =
          new JRadioButtonMenuItem(
              ArtifactDate.fileTime(file.modified())
                  + " · "
                  + (file.kind().equals("manifest")
                      ? (context.worldWorkspace() ? "Full fetch" : "Whole site")
                      : "Tile")
                  + " · "
                  + snapshotId(file.digest(), ids),
              file.equals(selected));
      var description = reason == null ? file.digest() : file.digest() + ". " + reason;
      item.setToolTipText(description);
      item.getAccessibleContext().setAccessibleDescription(description);
      item.putClientProperty("studio.actionId", "engine.change-snapshot");
      item.setEnabled(reason == null);
      item.addActionListener(e -> use.accept(file));
      group.add(item);
      if (history != null && !file.equals(selected)) history.add(item);
      else menu.add(item);
    }
    if (!files.isEmpty()) menu.addSeparator();
    menuItem(menu, CommandFlow.FETCH);
    if (selector != null) menuItem(menu, "site.snapshot-details");
    if (history != null && history.getItemCount() > 0) menu.add(history);
    return menu;
  }

  private static String snapshotId(String digest, TreeSet<String> ids) {
    int length =
        Math.max(
            12,
            1
                + Math.max(
                    commonPrefix(digest, ids.lower(digest)),
                    commonPrefix(digest, ids.higher(digest))));
    return digest.substring(0, Math.min(digest.length(), length));
  }

  private static int commonPrefix(String digest, @Nullable String other) {
    if (other == null) return 0;
    int end = Math.min(digest.length(), other.length());
    int i = 0;
    while (i < end && digest.charAt(i) == other.charAt(i)) i++;
    return i;
  }

  private void menuItem(JPopupMenu menu, String id) {
    var availability = Availability.of(context, id);
    if (availability instanceof Availability.Hidden) return;
    var item = new JMenuItem(context.actionName(Actions.get(id)));
    var reason = availability.reason();
    item.setEnabled(reason == null);
    item.setToolTipText(reason);
    item.getAccessibleContext().setAccessibleDescription(reason);
    item.addActionListener(e -> MenuBars.dispatch(context, id));
    menu.add(item);
  }

  @Override
  public Dimension getPreferredSize() {
    var size = super.getPreferredSize();
    size.height = StudioTheme.px("toolbar-height");
    return size;
  }

  JPanel previewTools() {
    return extensionArea;
  }

  void previewLabels(boolean show) {
    var previous = extensionArea.below;
    if (Objects.equals(previous, show)) return;
    extensionArea.below = show;
    extensionArea.labeled = show;
    extensionArea.offersChoice(extensionArea.several);
    for (var entry : extensionArea.entries) {
      entry.layoutForLabels(show);
      if (previous == null) entry.updateTooltip();
    }
    extensionArea.invalidate();
    extensionArea.revalidate();
    extensionArea.repaint();
  }

  void solveStatus(@Nullable SolveStatus current) {
    solveStatus(current, null, false, null);
  }

  void solveStatus(@Nullable SolveStatus current, @Nullable String blocked) {
    solveStatus(current, blocked, false, null);
  }

  /// @param current the selected element's solve standing, or null when no element is selected
  /// @param blocked why Solve cannot run, or null when it can; with no standing, a reason keeps the
  ///   widget in its place, disabled, and no reason hides it
  /// @param waiting whether a solve is held until the design check settles: the widget says so and
  ///   offers Cancel solve, as Review does for an Accept that waits for the same check
  /// @param offer what Solve runs while none is selected, or null
  void solveStatus(
      @Nullable SolveStatus current,
      @Nullable String blocked,
      boolean waiting,
      @Nullable Unselected offer) {
    closeOutdatedSolveMenu();
    solveBlocked = blocked;
    solveStatus = current;
    unselected = current == null ? offer : null;
    if (solveWaiting != waiting) {
      solveWaiting = waiting;
      solveWait.setVisible(waiting);
      var keys = runWidget.getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
      if (waiting) keys.put(ESCAPE, CANCEL_SOLVE);
      else keys.remove(ESCAPE);
    }
    runWidget.setVisible(current != null || blocked != null || waiting || unselected != null);
    refreshSolve();
  }

  private void refreshSolve() {
    var current = solveStatus;
    if (!runWidget.isVisible()) {
      presentSolve(null, false, null, "Solve");
      sayWhy(null);
      return;
    }
    String label = solveLabel(current);
    resizeSolveButton(label);
    solveStanding.repaint();
    refreshSolveMenu(current);
    if (solveWaiting) {
      String reason = context.unavailableReason(CANCEL_SOLVE);
      String hint = EditorPanel.SOLVE_ADMISSION_WAIT;
      presentSolve(CANCEL_SOLVE, reason == null, hint, label + ". " + hint);
      // The wait has its own words beside Cancel solve.
      sayWhy(null);
    } else if (current != null) {
      refreshSelectedSolve(current, label);
    } else {
      refreshUnselectedSolve(label);
    }
  }

  private void refreshSolveMenu(@Nullable SolveStatus current) {
    if (current == null) {
      solveMenu.setEnabled(false);
      return;
    }
    String reason = context.unavailableReason("solve.options");
    solveMenu.setEnabled(reason == null);
    solveMenu.setToolTipText(reason == null ? "Solve options for " + current.element() : reason);
  }

  private String solveLabel(@Nullable SolveStatus current) {
    if (solveWaiting) return context.actionName(Actions.get(CANCEL_SOLVE));
    if (current != null) return "Solve " + current.element();
    return unselected == null ? "Solve" : unselected.label();
  }

  private void resizeSolveButton(String label) {
    if (label.equals(solve.getText())) return;
    solve.setText(label);
    int inset = StudioTheme.px("space-8");
    int width =
        3 * inset
            + StudioTheme.px("space-6")
            + solve.getIcon().getIconWidth()
            + solve.getIconTextGap()
            + solve.getFontMetrics(solve.getFont()).stringWidth(label);
    solve.setPreferredSize(new Dimension(width, solve.getPreferredSize().height));
    runWidget.revalidate();
    revalidate();
  }

  private void refreshUnselectedSolve(String label) {
    var offer = unselected;
    if (offer != null) {
      var reason = solveBlocked != null ? solveBlocked : context.unavailableReason(offer.action());
      String hint = reason != null ? reason : offer.hint();
      presentSolve(
          reason == null ? offer.action() : null, reason == null, hint, label + ". " + hint);
      solveMenu.setToolTipText(context.unavailableReason("solve.options"));
      sayWhy(reason);
    } else {
      presentSolve(null, false, solveBlocked, label + ". " + solveBlocked);
      solveMenu.setToolTipText(solveBlocked);
      sayWhy(solveBlocked);
    }
  }

  private void refreshSelectedSolve(SolveStatus current, String label) {
    var id = current.solveAction().orElse(null);
    String reason = id == null ? solveBlocked : context.unavailableReason(id);
    var standing = current.state().label();
    var hint = reason == null ? standing : standing + ". " + reason;
    if (id == null && reason != null && current.state() == SolveStanding.UNAVAILABLE)
      presentSolve(null, false, reason, reason);
    else presentSolve(id, id != null && reason == null, hint, label + ". " + hint);
    // Without a reason, the standing is what leaves Solve with nothing to run.
    sayWhy(solve.isEnabled() ? null : reason != null ? reason : standing);
  }

  /// Writes why Solve is off beside it. A long reason ends in an ellipsis, and gives up its room
  /// before any control on the bar does.
  private void sayWhy(@Nullable String why) {
    boolean shown = why != null;
    if (why != null && !why.equals(solveReason.getText())) {
      solveReason.setText(why);
      solveReason.setToolTipText(why);
      solveReason.setPreferredSize(null);
      var size = solveReason.getPreferredSize();
      size.width = Math.min(size.width, StudioTheme.px("toolbar-reason-max-width"));
      solveReason.setPreferredSize(size);
      solveReason.setMaximumSize(size);
      solveReason.setMinimumSize(new Dimension(0, size.height));
      revalidate();
    }
    if (solveReason.isVisible() != shown) {
      solveReason.setVisible(shown);
      revalidate();
    }
  }

  private void presentSolve(
      @Nullable String id, boolean enabled, @Nullable String hint, String accessibleName) {
    solve.putClientProperty("studio.actionId", id);
    solve.setEnabled(enabled);
    solve.setToolTipText(hint);
    solve.getAccessibleContext().setAccessibleName(accessibleName);
  }

  /// What an open Solve options menu offers, and the words it opened with.
  ///
  /// @param current whether the solve the menu was opened for is still the one on offer
  private record SolveChoices(
      List<StudioAction> actions, BooleanSupplier current, List<String> words) {}

  private List<String> solveWords(List<StudioAction> actions) {
    return actions.stream()
        .map(action -> context.actionName(action) + "\n" + context.unavailableReason(action.id()))
        .toList();
  }

  /// Closes an open menu whose solve or words have changed. Background refreshes are frequent, and
  /// one that changes neither must not take the menu from under the pointer.
  private void closeOutdatedSolveMenu() {
    var choices = solveChoices;
    if (solvePopup == null || choices == null) return;
    if (!choices.current().getAsBoolean() || !choices.words().equals(solveWords(choices.actions())))
      closeSolveMenu();
  }

  /// @param current whether the solve these actions belong to is still the one on offer
  void showSolveMenu(
      List<StudioAction> actions, BooleanSupplier current, Consumer<StudioAction> invoke) {
    if (actions.isEmpty()) return;
    closeSolveMenu();
    var menu = new JPopupMenu();
    solvePopup = menu;
    solveChoices = new SolveChoices(actions, current, solveWords(actions));
    menu.addPopupMenuListener(
        new PopupMenuListener() {
          @Override
          public void popupMenuWillBecomeVisible(PopupMenuEvent event) {}

          @Override
          public void popupMenuWillBecomeInvisible(PopupMenuEvent event) {
            // Swing clears the menu path before firing the selected item's action in the same turn.
            SwingUtilities.invokeLater(() -> retireSolvePopup(menu));
          }

          @Override
          public void popupMenuCanceled(PopupMenuEvent event) {
            retireSolvePopup(menu);
          }
        });
    for (var action : actions) {
      if (solvePopup != menu) return;
      menu.add(solveMenuItem(menu, action, invoke));
    }
    if (solvePopup == menu) solvePopupDisplay.accept(menu);
  }

  void solvePopupDisplayForTest(Consumer<JPopupMenu> display) {
    solvePopupDisplay = display;
  }

  private JMenuItem solveMenuItem(
      JPopupMenu menu, StudioAction action, Consumer<StudioAction> invoke) {
    var item = new JMenuItem(context.actionName(action));
    item.putClientProperty("studio.actionId", action.id());
    var reason = context.unavailableReason(action.id());
    item.setEnabled(reason == null);
    item.setToolTipText(reason);
    item.getAccessibleContext().setAccessibleDescription(reason);
    item.addActionListener(event -> {
      if (solvePopup != menu) return;
      closeSolveMenu();
      invoke.accept(action);
    });
    return item;
  }

  private void retireSolvePopup(JPopupMenu menu) {
    if (solvePopup != menu) return;
    solvePopup = null;
    solveChoices = null;
  }

  void closeSolveMenu() {
    var menu = solvePopup;
    solvePopup = null;
    solveChoices = null;
    if (menu != null) menu.setVisible(false);
  }

  void refreshAvailability() {
    var visible = mode == Mode.LOCAL ? context.toolbarCommands() : List.of();
    boolean local = mode == Mode.LOCAL;
    steps.forEach((id, button) -> {
      // A step that waits for the engine keeps its place, blocked, and says what it waits for.
      // Blocked rather than disabled, so a keyboard user still reaches it and hears why.
      String waiting = local ? context.toolbarWaitReason(id) : null;
      button.setVisible(
          promoted.test(id)
              && (waiting != null
                  || visible.contains(id) && context.unavailableReason(id) == null));
      Buttons.block(button, waiting);
      if (waiting == null) button.setToolTipText(tooltip(id));
    });
    history.forEach((id, button) -> {
      String reason = context.unavailableReason(id);
      button.setEnabled(reason == null);
      button.setToolTipText(reason == null ? tooltip(id) : Actions.get(id).name() + ": " + reason);
    });
    refreshExtensionAvailability();
    refreshSolve();
  }

  /// Extension tools keep their registered order, separate from the Studio tools.
  List<ExtensionGroup> extensionGroups() {
    return extensionGroups;
  }

  void extensionGroups(List<ExtensionGroup> groups) {
    if (extensionGroups.equals(groups)) return;
    extensionGroups = List.copyOf(groups);
    extensionArea.removeAll();
    extensionButtons.values().forEach(entry -> extensionTools.remove(entry.button));
    extensionButtons.clear();
    extensionTools.add(select);
    extensionArea.add(selectEntry);
    var sections = new ArrayList<ExtensionCommand>();
    var commands = new ArrayList<ExtensionCommand>();
    for (var group : groups) {
      for (var command : group.commands()) {
        if (command.id().endsWith(".section")) sections.add(command);
        else commands.add(command);
      }
    }
    drawingTools = !commands.isEmpty();
    extensionArea.offersChoice(drawingTools || !sections.isEmpty());
    if (drawingTools) {
      extensionArea.addSeparator();
      commands.forEach(this::addTool);
    }
    if (!sections.isEmpty()) {
      extensionArea.addSeparator();
      sections.forEach(this::addTool);
    }
    refreshExtensionAvailability();
    extensionArea.revalidate();
    extensionArea.repaint();
    drawingToolsChanged.run();
  }

  /// Whether the rail beside the preview offers a tool to draw with. Select is Studio's own and a
  /// section command draws nothing; every other tool is an extension's, so a site with no extension
  /// has nothing to draw with.
  boolean hasDrawingTools() {
    return drawingTools;
  }

  /// Runs when tools join or leave the rail, so a sentence that names them can be said again.
  void onDrawingToolsChanged(Runnable listener) {
    drawingToolsChanged = listener;
  }

  private void addTool(ExtensionCommand command) {
    AbstractButton button = command.active() == null ? Buttons.quiet("") : Buttons.quietToggle("");
    var entry = new ToolEntry(button, command);
    extensionTools.add(button);
    extensionButtons.put(command, entry);
    extensionArea.add(entry);
  }

  void refreshExtensionAvailability() {
    boolean drawingToolActive = false;
    for (var item : extensionButtons.entrySet()) {
      var command = item.getKey();
      boolean active = command.active() != null && command.active().getAsBoolean();
      drawingToolActive |= active;
      item.getValue().state(context.unavailableReason(command.id()), active);
    }
    selectEntry.state(context.unavailableReason("tools.select"), !drawingToolActive);
  }

  private final class ToolRail extends StudioPanel {
    private final List<ToolEntry> entries = new ArrayList<>();
    private final List<RailSeparator> separators = new ArrayList<>();
    private boolean labeled;
    private @Nullable Boolean below;
    private boolean several;

    ToolRail() {
      setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
      setOpaque(false);
      int edge = StudioTheme.px("space-6");
      int side = StudioTheme.px("space-4");
      setBorder(Ui.pad(edge, side, edge, side));
    }

    /// The tools float over the scene as a raised palette, which is all the rail paints.
    @Override
    protected void paintComponent(Graphics graphics) {
      var g = (Graphics2D) graphics.create();
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      float arc = StudioTheme.px("radius-pane") * 2f;
      var palette = new RoundRectangle2D.Float(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
      g.setColor(StudioTheme.color("surface-raised"));
      g.fill(palette);
      g.setColor(StudioTheme.color("border-subtle"));
      g.draw(palette);
      g.dispose();
    }

    /// In the desk the rail stands over the scene's width, so it shows only when there is a tool to
    /// choose. With none, Select is what the pointer already does.
    void offersChoice(boolean several) {
      this.several = several;
      if (below != null) setVisible(several);
    }

    void add(ToolEntry entry) {
      addGap();
      entries.add(entry);
      entry.layoutForLabels(labeled);
      super.add(entry);
    }

    void addSeparator() {
      addGap();
      var separator = new RailSeparator();
      separators.add(separator);
      super.add(separator);
    }

    private void addGap() {
      if (getComponentCount() > 0)
        super.add(Box.createRigidArea(new Dimension(0, StudioTheme.px("space-4"))));
    }

    /// BoxLayout fits each child around its horizontal alignment, so a child that does not share
    /// the others' alignment can be given less than the rail's width; every child lines up on the
    /// leading edge and gets the whole of it.
    @Override
    protected void addImpl(Component component, Object constraints, int index) {
      if (component instanceof JComponent child) child.setAlignmentX(Component.LEFT_ALIGNMENT);
      super.addImpl(component, constraints, index);
    }

    @Override
    public void removeAll() {
      entries.clear();
      separators.clear();
      super.removeAll();
    }

    /// The parent's layout asks for this size before it sets the rail's bounds, so the mode is
    /// chosen here. Choosing it in doLayout, after the bounds are set, left labels in a rail sized
    /// for icons: the revalidate it raised arrives during the parent's own layout and is dropped.
    @Override
    public Dimension getPreferredSize() {
      synchronizeMode();
      var size = super.getPreferredSize();
      size.width = railWidth();
      return size;
    }

    private void synchronizeMode() {
      if (below != null) return;
      boolean next =
          getParent() != null
              && getParent().getWidth()
                  >= StudioTheme.px("dock-preview-min-width") + requiredLabeledWidth();
      if (labeled == next) return;
      labeled = next;
      entries.forEach(entry -> entry.layoutForLabels(next));
      // The parent may already have asked for this rail's minimum size, and BoxLayout keeps the
      // entry widths it read then until the rail itself is invalidated.
      invalidate();
    }

    private int requiredLabeledWidth() {
      int width = StudioTheme.px("toolbar-button");
      for (var entry : entries) width = Math.max(width, entry.labeledWidth());
      var insets = getInsets();
      return width + insets.left + insets.right;
    }

    private int railWidth() {
      if (Boolean.TRUE.equals(below)) {
        int width = StudioTheme.px("stripe-width");
        for (var entry : entries) {
          var metrics = entry.button.getFontMetrics(entry.button.getFont());
          width =
              Math.max(
                  width,
                  metrics.stringWidth(entry.command.title()) + 2 * StudioTheme.px("space-8"));
        }
        return width + getInsets().left + getInsets().right;
      }
      return labeled ? requiredLabeledWidth() : StudioTheme.px("stripe-width");
    }

    private int contentWidth() {
      return Math.max(1, railWidth() - getInsets().left - getInsets().right);
    }

    private final class RailSeparator extends JComponent {
      RailSeparator() {
        setOpaque(false);
      }

      @Override
      public Dimension getPreferredSize() {
        return new Dimension(
            contentWidth(), 2 * StudioTheme.px("space-2") + StudioTheme.px("stroke-hairline"));
      }

      @Override
      public Dimension getMaximumSize() {
        return getPreferredSize();
      }

      @Override
      protected void paintComponent(Graphics graphics) {
        var g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(StudioTheme.color("border-subtle"));
        int inset = StudioTheme.px("space-6");
        int y = getHeight() / 2;
        g.fillRect(
            inset, y, Math.max(0, getWidth() - 2 * inset), StudioTheme.px("stroke-hairline"));
        g.dispose();
      }
    }
  }

  private enum ToolInk {
    IDLE("text-secondary"),
    ACTIVE("text-primary"),
    UNAVAILABLE("text-disabled");

    private final String token;

    ToolInk(String token) {
      this.token = token;
    }
  }

  private final class ToolEntry extends StudioPanel {
    private final AbstractButton button;
    private final ExtensionCommand command;
    private final String description;
    private final String tooltipLabel;
    private final JLabel key = new JLabel();
    // Each registration fixes the name and the design token fixes the logical size. Icons resolve
    // theme colors and FlatLaf scale at use, so each mounted entry needs at most three variants.
    private final EnumMap<ToolInk, Icon> icons = new EnumMap<>(ToolInk.class);
    private @Nullable String reason;
    private boolean active;
    private int labeledWidth = -1;
    private float labeledScale;

    ToolEntry(AbstractButton button, ExtensionCommand command) {
      this.button = button;
      this.command = command;
      description = command.description() == null ? "" : command.description();
      String shortcut = command.shortcut() == null ? "" : command.shortcut();
      tooltipLabel = command.title() + (shortcut.isBlank() ? "" : " (" + shortcut + ")");
      var id = command.id();
      button.putClientProperty("studio.toolIcon", command.icon());
      button.setFocusable(true);
      button.getAccessibleContext().setAccessibleName(command.title());
      button.putClientProperty("studio.actionId", id);
      button.setName("extension-action-" + id);
      // Keep unavailable tools in the focus order so their explanations can be reached.
      button.addActionListener(event -> {
        // A check can begin between the pointer going down and up. The refusal then has to be said,
        // or the press looks lost.
        MenuBars.dispatch(context, id);
        refreshExtensionAvailability();
      });
      setLayout(null);
      setOpaque(false);
      add(button);
      key.setFont(StudioTheme.font("ui-caption"));
      key.setHorizontalAlignment(SwingConstants.CENTER);
      key.setBorder(
          BorderFactory.createCompoundBorder(
              Ui.line(
                  StudioTheme.px("stroke-hairline"),
                  StudioTheme.px("stroke-hairline"),
                  StudioTheme.px("stroke-hairline"),
                  StudioTheme.px("stroke-hairline")),
              Ui.pad(
                  StudioTheme.px("space-2"),
                  StudioTheme.px("space-4"),
                  StudioTheme.px("space-2"),
                  StudioTheme.px("space-4"))));
      key.setText(shortcut);
      key.setVisible(false);
      add(key);
    }

    void state(@Nullable String unavailable, boolean selected) {
      boolean explanationChanged = button.getIcon() == null || !Objects.equals(reason, unavailable);
      boolean activeChanged = active != selected;
      reason = unavailable;
      active = selected;
      // A click can select a Swing toggle before its tool accepts activation.
      if (!selected && extensionTools.getSelection() == button.getModel())
        extensionTools.clearSelection();
      button.setSelected(selected);
      if (explanationChanged || activeChanged) updateInk();
      if (explanationChanged) {
        updateTooltip();
        String explanation =
            reason == null
                ? description
                : (description.isBlank() ? command.title() + "." : description) + " " + reason;
        button.getAccessibleContext().setAccessibleDescription(explanation);
      }
      if (activeChanged) repaint();
    }

    private void updateInk() {
      var ink = reason != null ? ToolInk.UNAVAILABLE : active ? ToolInk.ACTIVE : ToolInk.IDLE;
      var icon = icons.get(ink);
      if (icon == null) {
        icon = Icons.get(command.icon(), StudioTheme.px("icon-md"), ink.token);
        icons.put(ink, icon);
      }
      if (button.getIcon() == icon) return;
      if (button.getIcon() == null) labeledWidth = -1;
      button.setIcon(icon);
      StudioTheme.fg(button, ink.token);
      StudioTheme.fg(key, ink == ToolInk.UNAVAILABLE ? ink.token : "text-muted");
      if (ink == ToolInk.ACTIVE) StudioTheme.bg(button, "surface-pressed");
      else StudioTheme.clearBg(button);
    }

    void updateTooltip() {
      button.setToolTipText(tooltip());
    }

    private String tooltip() {
      if (extensionArea.below == null)
        return reason == null ? tooltipLabel : tooltipLabel + "\n" + reason;
      if (description.isBlank() && reason == null) return Html.literal(tooltipLabel);
      return "<html>"
          + Html.escape(tooltipLabel)
          + (description.isBlank() ? "" : "<br>" + Html.escape(description))
          + (reason == null ? "" : "<br>" + Html.escape(reason))
          + "</html>";
    }

    void layoutForLabels(boolean labeled) {
      boolean belowIcon = extensionArea.below != null;
      boolean inline = labeled && !belowIcon;
      button.setText(labeled ? command.title() : "");
      int size = StudioTheme.px("toolbar-button");
      var bounds = labeled ? null : new Dimension(size, size);
      button.setMinimumSize(bounds);
      button.setPreferredSize(bounds);
      button.setMaximumSize(bounds);
      button.setHorizontalAlignment(inline ? SwingConstants.LEADING : SwingConstants.CENTER);
      button.setHorizontalTextPosition(belowIcon ? SwingConstants.CENTER : SwingConstants.TRAILING);
      button.setVerticalTextPosition(belowIcon ? SwingConstants.BOTTOM : SwingConstants.CENTER);
      button.setIconTextGap(StudioTheme.px(belowIcon ? "space-4" : "space-8"));
      int inset = labeled ? StudioTheme.px("space-4") : 0;
      button.setMargin(new Insets(0, inset, 0, inset));
      key.setVisible(inline && showsShortcut());
      if (belowIcon) {
        button.setFont(StudioTheme.font("ui-small"));
        button.setBorder(Ui.pad(0, 0, 0, 0));
      }
      revalidate();
    }

    private boolean showsShortcut() {
      return button != select && !key.getText().isBlank();
    }

    /// The width the entry needs to show its whole name, measured on a button styled as the labeled
    /// one is. Adding up font metrics and insets by hand missed the look and feel's own padding, so
    /// names were cut in a rail that believed they fit.
    int labeledWidth() {
      float scale = UIScale.getUserScaleFactor();
      if (labeledWidth < 0 || labeledScale != scale) {
        AbstractButton probe =
            button instanceof JToggleButton
                ? Buttons.quietToggle(command.title())
                : Buttons.quiet(command.title());
        probe.setFont(button.getFont());
        probe.setIcon(button.getIcon());
        probe.setIconTextGap(StudioTheme.px("space-8"));
        probe.setMargin(new Insets(0, StudioTheme.px("space-4"), 0, StudioTheme.px("space-4")));
        labeledWidth = probe.getPreferredSize().width;
        labeledScale = scale;
        if (showsShortcut())
          labeledWidth += key.getPreferredSize().width + StudioTheme.px("space-4");
      }
      return labeledWidth;
    }

    @Override
    public void updateUI() {
      super.updateUI();
      // Fonts and padding change with the theme, so the measured width does too.
      labeledWidth = -1;
      if (button == null) return;
      key.setFont(StudioTheme.font("ui-caption"));
      if (extensionArea.below != null) button.setFont(StudioTheme.font("ui-small"));
    }

    @Override
    public Dimension getPreferredSize() {
      int height = StudioTheme.px("toolbar-button");
      if (Boolean.TRUE.equals(extensionArea.below))
        height += button.getFontMetrics(button.getFont()).getHeight() + StudioTheme.px("space-4");
      return new Dimension(extensionArea.contentWidth(), height);
    }

    @Override
    public Dimension getMaximumSize() {
      return getPreferredSize();
    }

    @Override
    public void doLayout() {
      int width = getWidth();
      int height = getHeight();
      if (extensionArea.labeled) {
        int keyWidth =
            key.isVisible() ? key.getPreferredSize().width + StudioTheme.px("space-4") : 0;
        button.setBounds(0, 0, Math.max(1, width - keyWidth), height);
        if (key.isVisible())
          key.setBounds(
              width - keyWidth + StudioTheme.px("space-4"),
              0,
              key.getPreferredSize().width,
              height);
      } else {
        int side = StudioTheme.px("toolbar-button");
        button.setBounds((width - side) / 2, 0, side, height);
      }
    }

    @Override
    protected void paintChildren(Graphics graphics) {
      super.paintChildren(graphics);
      if (!active) return;
      var g = (Graphics2D) graphics.create();
      g.setColor(StudioTheme.color("accent"));
      int inset = StudioTheme.px("space-4");
      g.fillRect(0, inset, StudioTheme.px("stroke-focus"), Math.max(0, getHeight() - 2 * inset));
      g.dispose();
    }
  }
}
