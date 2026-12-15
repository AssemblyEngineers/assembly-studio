package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.extensions.ExtensionSession.Recovery;
import org.assemblyengine.studio.extensions.ExtensionSession.UnavailableExtension;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

final class Explore extends StudioPanel {
  private record Entry(String group, String id, String name, String icon, String purpose) {
    boolean matches(String query) {
      return (group + " " + name + " " + purpose + " " + id)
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
              "axes",
              "Move the camera to the selected geometry."),
          new Entry(
              "Feedback",
              "annotations.add-by-click",
              "Pin a note",
              "annotation",
              "Pick a place in the preview to leave feedback."),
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
              "Plans and receipts",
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
              "See which receipts matched the refreshed world and what still needs checking."),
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
  private final JLabel noMatches = Ui.title("No matching tools");
  private final Prose extensionHelp = StudioKit.copy("");
  private final StudioKit.Command trust;
  private final StudioKit.Command manage;
  private final StudioKit.Command findAction;
  private final JPanel guidance = Ui.stack(px("space-2"));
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

  private record Result(StudioKit.Command command, Prose availability) {
    void refresh() {
      String reason = command.refresh();
      if (!availability.getText().equals(reason)) {
        availability.setText(reason);
        availability.getAccessibleContext().setAccessibleName(reason);
      }
      availability.setVisible(!reason.isEmpty());
    }
  }

  private final List<Result> buttons = new ArrayList<>();
  private final List<Component> rows = new ArrayList<>();
  private List<Entry> catalog = List.of();
  private ExtensionSession session;
  private int extensionRows;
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
    search.addActionListener(event ->
        buttons.stream()
            .findFirst()
            .map(Result::command)
            .filter(Component::isEnabled)
            .ifPresent(button -> button.doClick(0)));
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
    noMatches.setBorder(Ui.pad(0, inset, 0, inset));
    extensionHelp.setName("exploreExtensionHelp");
    extensionHelp.setBorder(Ui.pad(0, inset, 0, inset));
    for (var item : List.of(noMatches, extensionHelp, trust, manage, findAction)) {
      item.setVisible(false);
      guidance.add(item);
    }
    guidance.setVisible(false);
    column.add(guidance);
    column.setBorder(Ui.pad(0, inset, px("space-16"), inset));
    results.add(column, BorderLayout.NORTH);
  }

  void refresh() {
    observeSession();
    var entries = collectEntries();
    if (!catalog.equals(entries)) {
      catalog = List.copyOf(entries);
      filter();
    } else {
      buttons.forEach(Result::refresh);
      updateGuidance();
      updateDrawing();
    }
  }

  private void observeSession() {
    if (session != null) return;
    session = owner.extensionSession();
    if (session != null) session.onAvailabilityChanged(refreshDesk);
  }

  private List<Entry> collectEntries() {
    var entries = new ArrayList<Entry>();
    var toolbar = owner.workspaceToolbar();
    if (toolbar != null)
      for (var group : toolbar.extensionGroups())
        for (var tool : group.commands()) {
          if (owner.siteActions().has(tool.id()))
            entries.add(
                new Entry(group.title(), tool.id(), tool.title(), tool.icon(), tool.description()));
        }
    for (var action : owner.siteActions().actions()) {
      if (!action.id().startsWith("extension.")
          || entries.stream().anyMatch(entry -> entry.id.equals(action.id()))) continue;
      var tool = owner.toolCommand(action.id());
      entries.add(
          new Entry(
              "More extension tools",
              action.id(),
              action.name(),
              tool == null ? "extension" : tool.icon(),
              tool == null ? "" : tool.description()));
    }
    entries.addAll(BUILTINS);
    if (session != null) entries.add(MANAGE);
    entries.add(FIND_ACTION);
    return entries;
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
    for (var item : buttons) item.command().setSelected(item.command().getName().equals(current));
    if (current == null) activeTool.setText("Drawing in preview");
    if (!guide.equals(directions.getText())) {
      directions.setText(guide);
      directions.getAccessibleContext().setAccessibleName(guide);
    }
    drawing.setVisible(!guide.isBlank());
    if (drawing.isVisible()) cancel.refresh();
  }

  private void filter() {
    var query = search.getText().strip().toLowerCase(Locale.ROOT);
    buttons.clear();
    rows.forEach(column::remove);
    rows.clear();
    extensionRows = 0;
    String group = null;
    for (var entry : catalog) {
      if (!entry.matches(query)) continue;
      // Browsing gives permissions a contextual action. Searching by name still finds the command.
      if (query.isEmpty() && entry == MANAGE) continue;
      if (!entry.group().equals(group)) {
        group = entry.group();
        var heading = Ui.title(Html.literal(group));
        heading.setBorder(Ui.pad(px("space-12"), px("space-8"), 0, 0));
        rows.add(heading);
      }
      addResult(entry);
      if (entry.id().startsWith("extension.")) extensionRows = rows.size();
    }
    rows.forEach(column::add);
    updateGuidance();
    column.repaint();
    scroll.getViewport().setViewPosition(new Point());
    updateDrawing();
  }

  private void updateGuidance() {
    boolean browsing = search.getText().isBlank();
    boolean emptySearch = !browsing && buttons.isEmpty();
    var extension = extensionGuidance(browsing, emptySearch);
    String help = extension.text();
    if (!extensionHelp.getText().equals(help)) {
      extensionHelp.setText(help);
      extensionHelp.getAccessibleContext().setAccessibleName(help);
    }
    noMatches.setVisible(emptySearch);
    showRecovery(extensionHelp, !help.isEmpty());
    showRecovery(trust, extension.trust());
    showRecovery(manage, extension.manage());
    showRecovery(findAction, emptySearch && findAction.refresh().isEmpty());
    guidance.setVisible(emptySearch || extension.manage() || !help.isEmpty());
    // Show live extension tools first. Keep general settings after the catalog on a healthy site.
    int position = emptySearch ? 0 : help.isEmpty() ? rows.size() : extensionRows;
    if (column.getComponentZOrder(guidance) != position) {
      column.setComponentZOrder(guidance, position);
      column.revalidate();
      column.repaint();
    }
  }

  private record ExtensionGuidance(String text, boolean trust, boolean manage) {}

  private ExtensionGuidance extensionGuidance(boolean browsing, boolean emptySearch) {
    if (session == null || !browsing && !emptySearch)
      return new ExtensionGuidance("", false, false);
    var availability = session.availability();
    boolean offerTrust = trust.refresh().isEmpty();
    boolean checking = availability.checking();
    boolean offerManage = (browsing || !offerTrust && !checking) && manage.refresh().isEmpty();
    if (offerTrust)
      return new ExtensionGuidance(
          "Studio checks for extension tools after you trust this site.", true, offerManage);
    if (checking)
      return new ExtensionGuidance("Studio is checking for extension tools.", false, offerManage);
    return new ExtensionGuidance(extensionHelp(availability.unavailable()), false, offerManage);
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
    if (!visible && item.isFocusOwner()) search.requestFocusInWindow();
    item.setVisible(visible);
  }

  private void addResult(Entry entry) {
    var button = StudioKit.command(owner, entry.id(), entry.name(), entry.icon());
    button.setHorizontalAlignment(SwingConstants.LEADING);
    button.putClientProperty("FlatLaf.style", "disabledText: $Label.foreground");
    var why = Prose.small("", "text-muted");
    why.setName(entry.id() + ".reason");
    why.setBorder(
        BorderFactory.createCompoundBorder(
            Ui.pad(0, px("space-8"), px("space-6"), px("space-8")),
            BorderFactory.createCompoundBorder(
                Ui.line(0, px("stroke-hairline"), 0, 0), Ui.pad(0, px("space-6"), 0, 0))));
    var result = new Result(button, why);
    result.refresh();
    buttons.add(result);
    rows.add(button);
    if (!entry.purpose().isBlank()) rows.add(description(entry, button));
    rows.add(why);
  }

  private static Prose description(Entry entry, StudioKit.Command button) {
    var detail = StudioKit.copy(entry.purpose());
    detail.setName(entry.id() + ".description");
    Runnable pointer =
        () ->
            detail.setCursor(
                Cursor.getPredefinedCursor(
                    button.isEnabled() ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
    pointer.run();
    button.addPropertyChangeListener("enabled", event -> pointer.run());
    detail.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseEntered(MouseEvent event) {
            if (button.isEnabled()) button.getModel().setRollover(true);
          }

          @Override
          public void mouseExited(MouseEvent event) {
            button.getModel().setRollover(false);
          }

          @Override
          public void mouseClicked(MouseEvent event) {
            if (event.getClickCount() == 1
                && SwingUtilities.isLeftMouseButton(event)
                && detail.getSelectedText() == null
                && button.isEnabled()) button.doClick(0);
          }
        });
    detail.setBorder(Ui.pad(0, px("space-8"), px("space-4"), px("space-8")));
    return detail;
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
