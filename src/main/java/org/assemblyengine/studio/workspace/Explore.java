package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
              "Create an archive for the preview and renders from your local game files."),
          new Entry(
              "Studio",
              "extensions.manage",
              "Manage extensions",
              "extension",
              "See which Studio contributions are available."),
          new Entry(
              "Studio",
              "app.palette",
              "Find any action",
              "keyboard",
              "Search all commands and keyboard shortcuts."));
  private final WorkspaceView owner;
  private final JTextField search = new JTextField();
  private final Prose directions = StudioKit.copy("");
  private final JLabel activeTool = Ui.title("Drawing in preview");
  private final JPanel drawing;
  private final StudioKit.Command cancel;
  private final JPanel results =
      new StudioPanel(new BorderLayout()) {
        @Override
        public Dimension getPreferredSize() {
          var size = super.getPreferredSize();
          if (getParent() instanceof JViewport host) size.width = host.getExtentSize().width;
          return size;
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
  private List<Entry> catalog = List.of();
  private final JScrollPane scroll =
      new JScrollPane(
          results,
          JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
          JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);

  Explore(WorkspaceView owner) {
    super(new BorderLayout());
    this.owner = owner;
    org.assemblyengine.studio.theme.StudioTheme.bg(results, "surface-panel");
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
    scroll.setBorder(null);
    scroll.getVerticalScrollBar().setUnitIncrement(px("row-height"));
    add(scroll);
  }

  void refresh() {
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
    if (!catalog.equals(entries)) {
      catalog = List.copyOf(entries);
      filter();
    } else {
      buttons.forEach(Result::refresh);
      updateDrawing();
    }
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
    var rows = new ArrayList<Component>();
    String group = null;
    for (var entry : catalog) {
      if (!entry.matches(query)) continue;
      if (!entry.group().equals(group)) {
        group = entry.group();
        var heading = Ui.title(Html.literal(group));
        heading.setBorder(Ui.pad(px("space-12"), px("space-8"), 0, 0));
        rows.add(heading);
      }
      addResult(entry, rows);
    }
    if (rows.isEmpty())
      rows.add(StudioKit.copy("No matching tools. Try a different name or open Find action."));
    showResults(rows);
    updateDrawing();
  }

  private void addResult(Entry entry, List<Component> rows) {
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

  private void showResults(List<Component> rows) {
    results.removeAll();
    var column = Ui.stack(px("space-2"), rows.toArray(Component[]::new));
    int margin = px("space-8");
    column.addComponentListener(
        new ComponentAdapter() {
          @Override
          public void componentResized(ComponentEvent event) {
            int width = column.getWidth() - 2 * margin;
            if (width <= 0) return;
            for (var item : rows) if (item instanceof Prose prose) prose.setWidthHint(width);
            column.revalidate();
          }
        });
    column.setBorder(Ui.pad(0, px("space-8"), px("space-16"), px("space-8")));
    results.add(column, BorderLayout.NORTH);
    results.revalidate();
    results.repaint();
    scroll.getViewport().setViewPosition(new Point());
  }

  void focusSearch() {
    search.requestFocusInWindow();
    search.selectAll();
  }
}
