package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.swing.Box;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.JViewport;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.border.Border;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.Availability;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.extensions.ExtensionSession.Recovery;
import org.assemblyengine.studio.extensions.ExtensionSession.UnavailableExtension;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.drawing.ToolBlocker;
import org.jspecify.annotations.Nullable;

final class Explore extends StudioPanel {
  private static final String STUDIO = "Studio";

  /// One tool. `group` says what it is for, `contributor` who provides it, and `purpose` stays the
  /// same whether or not the tool can run now. Readiness is asked of the registry on every refresh.
  private record Entry(
      String group, String contributor, String id, String name, String icon, String purpose) {
    Entry(String group, String id, String name, String icon, String purpose) {
      this(group, STUDIO, id, name, icon, purpose);
    }

    /// Entries of one section are contiguous. A contributor's tools never mix into another's.
    String section() {
      return group + "\0" + contributor;
    }

    boolean fromExtension() {
      return !contributor.equals(STUDIO);
    }

    boolean matches(String query) {
      return (group + " " + contributor + " " + name + " " + purpose + " " + id)
          .toLowerCase(Locale.ROOT)
          .contains(query);
    }
  }

  private static final Entry MANAGE =
      new Entry(
          "Studio",
          "extensions.manage",
          "Manage extensions",
          "extension",
          "Review saved load permissions and choose which decisions to forget.");
  private static final Entry FIND_ACTION =
      new Entry(
          "Studio",
          "app.palette",
          "Find any action",
          "keyboard",
          "Search all commands and keyboard shortcuts.");
  private static final List<Entry> BUILTINS =
      List.of(
          new Entry(
              "Design",
              "go.element",
              "Find an element",
              "search",
              "Jump to its source, then frame it in the preview."),
          new Entry(
              "Design",
              "file.new-design",
              "New design file",
              "design-file",
              "Start another part of this site."),
          new Entry(
              "Design",
              "file.add-example-design",
              "Add an example floor",
              "block-pack",
              "Try a small floor you can move or edit in Inspector."),
          new Entry(
              "Design",
              "view.show-selection",
              "Frame selection",
              "frame",
              "Move the camera to the selected geometry."),
          new Entry(
              "Feedback",
              "annotations.add-by-click",
              "Annotate on canvas",
              "annotation",
              "Click anywhere in 3D, Top or Side to drop a note."),
          new Entry(
              "Feedback",
              "annotations.add-box",
              "Annotate box on canvas",
              "area",
              "Mark a 3D range or build area directly on the canvas."),
          new Entry(
              "Feedback",
              "annotations.add-at",
              "Note at coordinates",
              "go-to",
              "Use an exact block position."),
          new Entry(
              "Feedback",
              "view.agent",
              "Work with an agent",
              "agent",
              "Connect an agent, attach a note and discuss changes."),
          new Entry(
              "Feedback",
              "view.review",
              "Review changes",
              "proposal",
              "Compare proposals with the design and decide what to keep."),
          new Entry(
              "World",
              "view.plan",
              "Plan and applied changes",
              "plan",
              "Check proposed changes or revisit an earlier operation."),
          new Entry(
              "World",
              "site.snapshot-details",
              "World snapshot",
              "snapshot",
              "Inspect the saved blocks used by this site."),
          new Entry(
              "World",
              "studio.results",
              "Operation results",
              "receipt",
              "See which applied changes matched the refreshed world and what still needs checking."),
          new Entry(
              "Textures",
              "scene.choose-assets",
              "Choose an asset archive",
              "block-pack",
              "Use textures you already built for this game version."),
          new Entry(
              "Textures",
              WorkspaceTextures.BUILD,
              "Build textures",
              "block-pack",
              "Create an archive for the preview and renders from your local game files."));
  private final WorkspaceView owner;
  private final Runnable refreshDesk;
  private final JTextField search = new JTextField();
  private final Prose directions = StudioKit.copy("");
  private final JLabel activeTool = Ui.title("Drawing in preview");
  private final JPanel drawing;
  private final StudioKit.Command cancel;
  private final JLabel noMatches = Ui.title("");
  private final JLabel extensionStatus = Ui.title("");
  private final Prose extensionHelp = StudioKit.copy("");
  private final StudioKit.Command trust;
  private final StudioKit.Command manage;
  private final StudioKit.Command findAction;
  private final JPanel guidance = Ui.stack(px("space-2"));
  private final JToggleButton fold = Buttons.quietToggle("", Buttons.Height.COMPACT);
  private final JPanel column = Ui.stack(px("space-2"));
  private final JPanel results =
      new StudioPanel(new BorderLayout()) {
        @Override
        public Dimension getPreferredSize() {
          if (!(getParent() instanceof JViewport host)) return super.getPreferredSize();
          int width = host.getExtentSize().width;
          fitCopy(width);
          var size = super.getPreferredSize();
          size.width = width;
          return size;
        }

        @Override
        public void doLayout() {
          // The scrollbar can narrow the view after its preferred size was measured.
          fitCopy(getWidth());
          super.doLayout();
        }
      };

  private Map<String, Result> visibleResults = Map.of();
  private List<Entry> catalog = List.of();
  private Map<String, Boolean> shownReadiness = Map.of();
  private @Nullable ExtensionSession session;
  private int extensionRows;
  private int availableRows;
  private final JScrollPane scroll =
      new JScrollPane(
          results,
          JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
          JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);

  Explore(WorkspaceView owner, Runnable refreshDesk) {
    super(new BorderLayout());
    this.owner = owner;
    this.refreshDesk = refreshDesk;
    StudioTheme.bg(results, "surface-panel");
    search.putClientProperty("JTextField.placeholderText", "Search tools and extensions");
    search.getAccessibleContext().setAccessibleName("Search tools and extensions");
    search.addActionListener(
        event -> visibleResults.values().stream().findFirst().ifPresent(Result::choose));
    search
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent event) {
                filter();
              }

              public void removeUpdate(DocumentEvent event) {
                filter();
              }

              public void changedUpdate(DocumentEvent event) {
                filter();
              }
            });
    var box = StudioKit.surface(new BorderLayout(), "surface-panel");
    int pad = px("space-12");
    box.setBorder(Ui.pad(0, pad, pad, pad));
    box.add(search);
    cancel = StudioKit.command(owner, "tools.cancel", "Cancel", "close");
    directions.setName("drawingGuide");
    drawing =
        Ui.stack(
            px("space-4"), Ui.row(0, activeTool, Box.createHorizontalGlue(), cancel), directions);
    drawing.setBorder(Ui.pad(px("space-8"), 0, 0, 0));
    drawing.setVisible(false);
    box.add(drawing, BorderLayout.SOUTH);
    add(box, BorderLayout.NORTH);
    trust = recoveryCommand("language.trust", "lock-file");
    manage = recoveryCommand(MANAGE.id(), "settings");
    findAction = recoveryCommand(FIND_ACTION.id(), FIND_ACTION.icon());
    mountResults();
    scroll.setBorder(null);
    scroll.getVerticalScrollBar().setUnitIncrement(px("row-height"));
    add(scroll);
  }

  private StudioKit.Command recoveryCommand(String id, String icon) {
    var button = StudioKit.command(owner, id, Actions.get(id).name(), icon);
    button.setHorizontalAlignment(SwingConstants.LEADING);
    return button;
  }

  private void mountResults() {
    int inset = px("space-8");
    noMatches.setName("exploreNoMatches");
    noMatches.setBorder(Ui.pad(0, inset, 0, inset));
    extensionStatus.setName("exploreExtensionStatus");
    extensionStatus.setBorder(Ui.pad(px("space-8"), inset, 0, inset));
    extensionHelp.setName("exploreExtensionHelp");
    extensionHelp.setBorder(Ui.pad(0, inset, 0, inset));
    mountFold();
    for (var item : List.of(noMatches, extensionStatus, extensionHelp, trust, manage, findAction)) {
      item.setVisible(false);
      guidance.add(item);
    }
    guidance.setVisible(false);
    column.add(guidance);
    column.setBorder(Ui.pad(0, inset, px("space-16"), inset));
    results.add(column, BorderLayout.NORTH);
  }

  /// The fold starts closed each time the pane is built, so a builder first sees what runs now.
  private void mountFold() {
    fold.setName("exploreUnavailable");
    fold.setFont(StudioTheme.font("ui-title"));
    StudioTheme.fg(fold, "text-secondary");
    fold.setIcon(Icons.get("chevron-right", px("icon-sm"), "text-secondary"));
    fold.setSelectedIcon(Icons.get("chevron-down", px("icon-sm"), "text-secondary"));
    fold.setIconTextGap(px("space-4"));
    fold.setHorizontalAlignment(SwingConstants.LEADING);
    fold.addActionListener(event -> reconcileResults());
  }

  void refresh() {
    observeSession();
    var entries = collectEntries();
    var readiness = readiness(entries);
    if (!catalog.equals(entries) || !readiness.equals(shownReadiness)) {
      shownReadiness = readiness;
      catalog = entries;
      reconcileResults();
    } else {
      visibleResults.values().forEach(Result::refresh);
      int position = updateGuidance(availableRows);
      if (column.getComponentZOrder(guidance) != position) {
        column.setComponentZOrder(guidance, position);
        column.revalidate();
        column.repaint();
      }
      updateDrawing();
    }
  }

  /// The tools this site has a use for, which changes when a site is trusted or its engine starts,
  /// and whether each can run now. A tool that becomes ready leaves the fold, so either change
  /// rebuilds the rows.
  private Map<String, Boolean> readiness(List<Entry> entries) {
    var shown = new LinkedHashMap<String, Boolean>();
    for (var entry : entries) {
      var availability = Availability.of(owner, entry.id());
      if (!(availability instanceof Availability.Hidden))
        shown.put(entry.id(), availability.equals(Availability.READY));
    }
    return shown;
  }

  private void observeSession() {
    if (session != null) return;
    session = owner.extensionSession();
    if (session != null) session.onAvailabilityChanged(refreshDesk);
  }

  private List<Entry> collectEntries() {
    var contributed = new ArrayList<Entry>();
    var seen = new HashSet<String>();
    var groups = new LinkedHashMap<String, String>();
    var toolbar = owner.workspaceToolbar();
    if (toolbar != null)
      for (var group : toolbar.extensionGroups())
        for (var tool : group.commands()) {
          if (!owner.siteActions().has(tool.id()) || !seen.add(tool.id())) continue;
          String who = contributorOf(tool.id());
          groups.putIfAbsent(who, group.title());
          contributed.add(
              new Entry(
                  group.title(), who, tool.id(), tool.title(), tool.icon(), tool.description()));
        }
    var declared = declaredDescriptions();
    for (var action : owner.siteActions().actions()) {
      if (!ModuleContext.contributed(action.id()) || !seen.add(action.id())) continue;
      var tool = owner.toolCommand(action.id());
      String who = contributorOf(action.id());
      String description =
          tool != null ? tool.description() : declared.getOrDefault(action.id(), "");
      placeBeside(
          contributed,
          new Entry(
              groups.getOrDefault(who, who),
              who,
              action.id(),
              action.name(),
              tool == null ? "extension" : tool.icon(),
              description));
    }
    var entries = new LinkedHashMap<String, Entry>();
    for (var entry : contributed) entries.put(entry.id(), entry);
    for (var entry : BUILTINS) entries.put(entry.id(), entry);
    if (session != null) entries.put(MANAGE.id(), MANAGE);
    entries.put(FIND_ACTION.id(), FIND_ACTION);
    return List.copyOf(entries.values());
  }

  /// A tool the contributor left off its toolbar still belongs with the tools it extends: "Landform
  /// line" goes after "Landform", where a builder looking for one finds the other. A tool with no
  /// relative joins the end of its contributor's section.
  private static void placeBeside(List<Entry> entries, Entry extra) {
    int at = -1;
    int base = 0;
    int end = -1;
    for (int index = 0; index < entries.size(); index++) {
      var other = entries.get(index);
      if (!other.section().equals(extra.section())) continue;
      end = index;
      String name = other.name().toLowerCase(Locale.ROOT);
      if (extra.name().toLowerCase(Locale.ROOT).startsWith(name + " ") && name.length() > base) {
        at = index;
        base = name.length();
      }
    }
    if (at >= 0) {
      String prefix = entries.get(at).name().toLowerCase(Locale.ROOT) + " ";
      end = at;
      while (end + 1 < entries.size()
          && entries.get(end + 1).section().equals(extra.section())
          && entries.get(end + 1).name().toLowerCase(Locale.ROOT).startsWith(prefix)) end++;
    }
    if (end < 0) entries.add(extra);
    else entries.add(end + 1, extra);
  }

  /// Descriptions the contributor declared for actions that no registered tool describes.
  private Map<String, String> declaredDescriptions() {
    var found = new LinkedHashMap<String, String>();
    if (session == null) return found;
    for (var module : session.loadedModules())
      for (var action : module.context().actions())
        found.put(ModuleContext.actionId(module.name(), action.id()), action.description());
    return found;
  }

  /// Who provides an action, named from the component in its id.
  private static String contributorOf(String id) {
    if (!ModuleContext.contributed(id)) return STUDIO;
    String name =
        ModuleContext.contributor(id)
            .orElse("")
            .replace('.', ' ')
            .replace('-', ' ')
            .replace('_', ' ');
    return name.isEmpty() ? "Extension" : Character.toUpperCase(name.charAt(0)) + name.substring(1);
  }

  private void updateDrawing() {
    String guide = owner.drawingGuide();
    String current = null;
    for (var entry : catalog) {
      var tool = owner.toolCommand(entry.id());
      if (tool != null && tool.active() != null && tool.active().getAsBoolean()) {
        current = entry.id();
        activeTool.setText(Html.literal(tool.title()));
        break;
      }
    }
    for (var item : visibleResults.values())
      item.command.setSelected(item.entry.id().equals(current));
    if (current == null) activeTool.setText("Drawing in preview");
    if (!guide.equals(directions.getText())) {
      directions.setText(guide);
      directions.getAccessibleContext().setAccessibleName(guide);
    }
    drawing.setVisible(!guide.isBlank());
    if (drawing.isVisible()) cancel.refresh();
  }

  private void filter() {
    reconcileResults();
    scroll.getViewport().setViewPosition(new Point());
  }

  private void reconcileResults() {
    var query = search.getText().strip().toLowerCase(Locale.ROOT);
    boolean browsing = query.isEmpty();
    var next = new LinkedHashMap<String, Result>();
    var rows = new ArrayList<Component>();
    var folded = new ArrayList<Result>();
    extensionRows = 0;
    String group = null;
    for (var entry : catalog) {
      if (!entry.matches(query)) continue;
      // Browsing gives permissions a contextual action. Searching by name still finds the command.
      if (browsing && entry == MANAGE) continue;
      // A command with no use in this site hides itself. Its description would stay behind alone.
      if (Availability.of(owner, entry.id()) instanceof Availability.Hidden) continue;
      var result = visibleResults.get(entry.id());
      if (result == null) result = new Result(entry);
      else result.present(entry);
      result.refresh();
      next.put(entry.id(), result);
      // Browsing leads with what runs now. A search shows each match in its own section.
      if (browsing && result.blocked()) {
        folded.add(result);
        continue;
      }
      result.appendRows(rows, !entry.section().equals(group));
      group = entry.section();
      if (ModuleContext.contributed(entry.id())) extensionRows = rows.size();
    }
    visibleResults = next;
    availableRows = rows.size();
    rows.add(updateGuidance(availableRows), guidance);
    appendFold(rows, folded);
    mountRows(rows);
    updateDrawing();
  }

  /// The blocked tools go last, behind one toggle named for what they wait for. Opened, each keeps
  /// its own reason, since the shared label can only summarize.
  private void appendFold(List<Component> rows, List<Result> folded) {
    if (folded.isEmpty()) return;
    String label = ExploreFold.label(folded.stream().map(Result::reason).toList());
    if (!label.equals(fold.getText())) {
      fold.setText(label);
      fold.getAccessibleContext().setAccessibleName(label);
    }
    rows.add(fold);
    if (fold.isSelected()) for (var result : folded) result.appendRows(rows, false);
  }

  private void mountRows(List<Component> rows) {
    var retained = Set.copyOf(rows);
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    boolean lostResult = focus != null && focus.getParent() == column && !retained.contains(focus);

    for (var row : column.getComponents()) if (!retained.contains(row)) column.remove(row);
    for (int index = 0; index < rows.size(); index++) {
      var row = rows.get(index);
      // Changing the order within the same parent keeps a surviving focus owner mounted.
      if (row.getParent() != column) column.add(row, index);
      else if (column.getComponentZOrder(row) != index) column.setComponentZOrder(row, index);
    }
    column.revalidate();
    column.repaint();
    // Ask after removal, so Swing's automatic focus transfer cannot supersede this request.
    if (lostResult) FocusReturn.request(search);
    else if (focus instanceof JComponent item
        && retained.contains(item)
        && !item.getVisibleRect().isEmpty())
      SwingUtilities.invokeLater(() -> {
        if (item.isFocusOwner() && item.getParent() == column)
          item.scrollRectToVisible(new Rectangle(item.getSize()));
      });
  }

  private int updateGuidance(int resultRows) {
    boolean browsing = search.getText().isBlank();
    boolean emptySearch = !browsing && visibleResults.isEmpty();
    var extension = extensionGuidance(browsing, emptySearch);
    String help = extension.text();
    updateCopy(extensionHelp, help);
    noMatches.setText(Html.literal("No tools match “" + search.getText().strip() + "”."));
    noMatches.setVisible(emptySearch);
    extensionStatus.setText(Html.literal(extension.heading()));
    extensionStatus.setVisible(!help.isEmpty());
    showRecovery(extensionHelp, !help.isEmpty());
    showRecovery(trust, extension.trust());
    showRecovery(manage, extension.manage());
    showRecovery(findAction, emptySearch && findAction.refresh().isEmpty());
    guidance.setVisible(emptySearch || extension.manage() || !help.isEmpty());
    // Show live extension tools first. Keep general settings after the catalog on a healthy site.
    return emptySearch ? 0 : help.isEmpty() ? resultRows : extensionRows;
  }

  /// `heading` names what is wrong, apart from a search that found nothing.
  private record ExtensionGuidance(String heading, String text, boolean trust, boolean manage) {}

  private ExtensionGuidance extensionGuidance(boolean browsing, boolean emptySearch) {
    if (session == null || !browsing && !emptySearch)
      return new ExtensionGuidance("", "", false, false);
    var availability = session.availability();
    boolean offerTrust = trust.refresh().isEmpty();
    boolean checking = availability.checking();
    boolean offerManage = (browsing || !offerTrust && !checking) && manage.refresh().isEmpty();
    if (offerTrust)
      return new ExtensionGuidance(
          "Extensions are waiting for trust",
          "Studio checks for extension tools after you trust this site.",
          true,
          offerManage);
    if (checking)
      return new ExtensionGuidance(
          "Checking extensions", "Studio is checking for extension tools.", false, offerManage);
    return new ExtensionGuidance(
        "Extensions that didn’t load",
        extensionHelp(availability.unavailable()),
        false,
        offerManage);
  }

  private static String extensionHelp(List<UnavailableExtension> unavailable) {
    // These are site load outcomes. An empty query result does not establish why a tool is absent.
    var messages = new ArrayList<String>();
    var refused = recoveryNames(unavailable, Recovery.FORGET_DECISION);
    if (!refused.isEmpty()) {
      String permission = refused.size() == 1 ? "its saved permission" : "their saved permissions";
      messages.add(
          "Studio didn’t load "
              + String.join(", ", refused)
              + ". Forget "
              + permission
              + " in Manage extensions, then close and reopen this site.");
    }
    String reopen = String.join(", ", recoveryNames(unavailable, Recovery.REOPEN_SITE));
    if (!reopen.isEmpty()) {
      messages.add("Close and reopen this site to check for " + reopen + " again.");
    } else if (unavailable.stream().anyMatch(item -> item.recovery() == Recovery.REOPEN_SITE)) {
      messages.add("Close and reopen this site to check its extensions again.");
    }
    var failed = recoveryNames(unavailable, Recovery.REVIEW_NOTICE);
    if (!failed.isEmpty()) messages.add("Studio couldn’t load " + String.join(", ", failed) + ".");
    if (unavailable.stream().anyMatch(item -> item.recovery() == Recovery.REVIEW_NOTICE))
      messages.add("See the workspace notice for extension details.");
    return String.join(" ", messages);
  }

  private static List<String> recoveryNames(
      List<UnavailableExtension> unavailable, Recovery recovery) {
    return unavailable.stream()
        .filter(item -> item.recovery() == recovery)
        .map(UnavailableExtension::name)
        .flatMap(Optional::stream)
        .sorted()
        .toList();
  }

  private void showRecovery(Component item, boolean visible) {
    if (!visible && item.isFocusOwner()) FocusReturn.request(search);
    item.setVisible(visible);
  }

  private final class Result {
    private final StudioKit.Command command;
    private final Prose availability;
    private Entry entry;
    private @Nullable JLabel heading;
    private @Nullable JLabel contributor;
    private @Nullable Prose purpose;
    private String reason = "";

    Result(Entry entry) {
      this.entry = entry;
      // The command resolves dispatch and eligibility through the registry, including replacements.
      command = StudioKit.command(owner, entry.id(), entry.name(), entry.icon());
      command.beforeDispatch(() -> command.getParent() != column);
      command.setHorizontalAlignment(SwingConstants.LEADING);
      command.addMouseListener(pressed());
      command.addKeyListener(answersKeys());
      availability = Prose.small("", "text-muted");
      availability.setName(entry.id() + ".reason");
      availability.setBorder(underName());
    }

    void present(Entry next) {
      if (!entry.name().equals(next.name())) {
        command.setText(Html.literal(next.name()));
        command.getAccessibleContext().setAccessibleName(next.name());
        command.describe(next.name());
      }
      if (!entry.icon().equals(next.icon()))
        command.setIcon(Icons.get(next.icon(), px("icon-md"), "text-primary"));
      if (heading != null && !entry.group().equals(next.group()))
        heading.setText(Html.literal(next.group()));
      if (contributor != null) contributor.setText(Html.literal(contributorLine(next)));
      if (purpose != null) updateCopy(purpose, next.purpose());
      entry = next;
    }

    void appendRows(List<Component> rows, boolean startsGroup) {
      if (startsGroup) {
        if (heading == null) {
          heading = Ui.title(Html.literal(entry.group()));
          heading.setBorder(Ui.pad(px("space-12"), px("space-8"), 0, 0));
        }
        rows.add(heading);
        if (showsContributor(entry)) {
          if (contributor == null) {
            contributor = Ui.small(Html.literal(contributorLine(entry)), "text-muted");
            contributor.setName("exploreContributor");
            contributor.setBorder(Ui.pad(0, px("space-8"), 0, 0));
          }
          rows.add(contributor);
        }
      }
      rows.add(command);
      if (!entry.purpose().isBlank()) {
        if (purpose == null) purpose = description(entry, command, this::choose);
        rows.add(purpose);
      }
      rows.add(availability);
    }

    boolean blocked() {
      return !reason.isEmpty();
    }

    String reason() {
      return reason;
    }

    void refresh() {
      reason = command.refresh();
      var step = nextStep();
      updateCopy(availability, step.isEmpty() ? reason : reason + " Press to " + step.get() + ".");
      availability.setVisible(!reason.isEmpty());
    }

    /// Where a blocked tool leads, when Studio knows the step that unblocks it.
    private Optional<String> nextStep() {
      return ToolBlocker.of(reason).map(ToolBlocker::step);
    }

    /// Every press answers. A ready tool starts. A blocked one moves to the step that unblocks it
    /// when there is one, and says why in the status line either way.
    void choose() {
      if (Buttons.acts(command)) {
        command.doClick(0);
        return;
      }
      var blocker = ToolBlocker.of(reason);
      if (blocker.isEmpty()
          || !Availability.of(owner, blocker.get().prerequisite()).equals(Availability.READY)) {
        owner.status(reason);
        return;
      }
      String id = blocker.get().prerequisite();
      owner.status(reason + " " + blocker.get().opening());
      MenuBars.dispatch(owner, id);
    }

    /// A blocked command ignores its own keys, so Enter and Space lead where a click does.
    private KeyAdapter answersKeys() {
      return new KeyAdapter() {
        @Override
        public void keyPressed(KeyEvent event) {
          boolean press =
              event.getKeyCode() == KeyEvent.VK_ENTER || event.getKeyCode() == KeyEvent.VK_SPACE;
          if (!press || Buttons.acts(command)) return;
          event.consume();
          choose();
        }
      };
    }

    private MouseAdapter pressed() {
      return new MouseAdapter() {
        @Override
        public void mouseClicked(MouseEvent event) {
          if (!Buttons.acts(command) && SwingUtilities.isLeftMouseButton(event)) choose();
        }
      };
    }
  }

  private static boolean showsContributor(Entry entry) {
    return entry.fromExtension() && !entry.contributor().equals(entry.group());
  }

  private static String contributorLine(Entry entry) {
    return "From " + entry.contributor();
  }

  private static void updateCopy(Prose prose, String text) {
    if (prose.getText().equals(text)) return;
    prose.setText(text);
    prose.getAccessibleContext().setAccessibleName(text);
  }

  private static Prose description(Entry entry, StudioKit.Command button, Runnable choose) {
    var detail = StudioKit.copy(entry.purpose());
    detail.setName(entry.id() + ".description");
    // Every press answers, so the text is always a place to press.
    detail.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    detail.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseEntered(MouseEvent event) {
            if (Buttons.acts(button)) button.getModel().setRollover(true);
          }

          @Override
          public void mouseExited(MouseEvent event) {
            button.getModel().setRollover(false);
          }

          @Override
          public void mouseClicked(MouseEvent event) {
            if (event.getClickCount() == 1
                && SwingUtilities.isLeftMouseButton(event)
                && detail.getSelectedText() == null) choose.run();
          }
        });
    detail.setBorder(underName());
    return detail;
  }

  /// Sets text in to where the command's name starts, past its padding and icon.
  private static Border underName() {
    int name = px("space-8") + px("icon-md") + px("space-4");
    return Ui.pad(0, name, px("space-4"), px("space-8"));
  }

  private void fitCopy(int panelWidth) {
    int width = panelWidth - column.getInsets().left - column.getInsets().right;
    if (width <= 0) return;
    extensionHelp.setWidthHint(width);
    for (var item : column.getComponents())
      if (item instanceof Prose prose) prose.setWidthHint(width);
  }

  void focusSearch() {
    search.requestFocusInWindow();
    search.selectAll();
  }
}
