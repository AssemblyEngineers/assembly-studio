package org.assemblyengine.studio.actions;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.RowFilter;
import javax.swing.SwingConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableModel;
import javax.swing.table.TableRowSorter;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// Local help views sourced from the action registry and Studio's actual boundaries.
public final class HelpDialogs {
  /// The rows of the shortcut table the dialog shows before it scrolls.
  private static final int SHORTCUT_ROWS = 14;

  private HelpDialogs() {}

  /// Shows the current platform's shortcuts and palette access for every registered action.
  public static void showShortcuts(@Nullable Component parent, ActionContext context) {
    createShortcutsPanel(context).show(parent, "Keyboard shortcuts");
  }

  /// Shows what the mouse and the trackpad do in the preview, which no shortcut list can: the
  /// pointer's controls have no keys.
  public static void showViewControls(@Nullable Component parent, ActionContext context) {
    createViewControlsPanel(() -> showShortcuts(parent, context))
        .show(parent, "Mouse and trackpad controls");
  }

  /// Shows a concise description of this local Studio application.
  public static void showAbout(@Nullable Component parent) {
    createAboutPanel().show(parent, "About Assembly Studio");
  }

  /// Shows the pinned Engine contracts with an offline summary and copyable source links.
  public static void showEngineDocumentation(@Nullable Component parent) {
    createEngineDocumentationPanel().show(parent, "Engine documentation");
  }

  /// Shows how to read findings and look up their codes.
  public static void showFindingDocumentation(@Nullable Component parent) {
    createFindingDocumentationPanel().show(parent, "Finding documentation");
  }

  public static DialogScaffold createShortcutsPanel(ActionContext context) {
    var table =
        new JTable(new ShortcutModel(context)) {
          // Whole rows at the live row height, so the list never ends on half a row that reads
          // as the end of the list. A longer list shows its scroll bar instead.
          @Override
          public Dimension getPreferredScrollableViewportSize() {
            return new Dimension(
                super.getPreferredScrollableViewportSize().width, SHORTCUT_ROWS * getRowHeight());
          }
        };
    table.setName("helpShortcutsTable");
    leadingHeaders(table);
    table.setFillsViewportHeight(true);
    table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    table.setFocusTraversalKeysEnabled(true);
    table.setFocusTraversalKeys(
        KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, Set.of(KeyStroke.getKeyStroke("TAB")));
    table.setFocusTraversalKeys(
        KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, Set.of(KeyStroke.getKeyStroke("shift TAB")));
    table.getAccessibleContext().setAccessibleName("Keyboard shortcuts");
    var sorter = new TableRowSorter<>(table.getModel());
    table.setRowSorter(sorter);
    var filter = new JTextField();
    filter.putClientProperty("JTextField.placeholderText", "Find an action or shortcut");
    filter.getAccessibleContext().setAccessibleName("Find an action or shortcut");
    filter
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent e) {
                update();
              }

              public void removeUpdate(DocumentEvent e) {
                update();
              }

              public void changedUpdate(DocumentEvent e) {
                update();
              }

              private void update() {
                var query = filter.getText().strip().toLowerCase(Locale.ROOT);
                var key = normalizeKey(query);
                sorter.setRowFilter(
                    query.isEmpty()
                        ? null
                        : new RowFilter<>() {
                          @Override
                          public boolean include(
                              Entry<? extends TableModel, ? extends Integer> entry) {
                            return entry.getStringValue(0).toLowerCase(Locale.ROOT).contains(query)
                                || (!key.isEmpty()
                                    && normalizeKey(entry.getStringValue(1)).contains(key));
                          }
                        });
              }
            });
    var scaffold = new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
    scaffold.heading("Find the keys for an action.");
    scaffold.intro("Use Find action to look up commands without a shortcut.");
    var body = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-8")));
    body.setOpaque(false);
    body.add(filter, BorderLayout.NORTH);
    body.add(shortcutScroll(table));
    // A body, not a fill: a fill is sized as rows alone, so the find field above the table took
    // its height out of the table and cut the last row. As a body the dialog takes the table's
    // own whole-row height, and extra height never stretches the table to part of a row.
    scaffold.body(body);
    scaffold.initialFocus(filter);
    scaffold.closeButton().setName("helpCloseButton");
    return scaffold;
  }

  /// @param shortcuts opens Keyboard shortcuts, where the camera's keys are listed
  public static DialogScaffold createViewControlsPanel(Runnable shortcuts) {
    var rows = ViewControls.all();
    var table =
        new JTable(
            new AbstractTableModel() {
              @Override
              public int getRowCount() {
                return rows.size();
              }

              @Override
              public int getColumnCount() {
                return 3;
              }

              @Override
              public String getColumnName(int column) {
                return switch (column) {
                  case 0 -> "View";
                  case 1 -> "Control";
                  default -> "What it does";
                };
              }

              @Override
              public Object getValueAt(int row, int column) {
                var control = rows.get(row);
                return switch (column) {
                  case 0 -> control.views();
                  case 1 -> control.control();
                  default -> control.result();
                };
              }
            }) {
          // Every row whole at the live row height. Sized as rows of the row-height token alone,
          // the list lost the 2 px of its outline and clipped its last row.
          @Override
          public Dimension getPreferredScrollableViewportSize() {
            return new Dimension(
                super.getPreferredScrollableViewportSize().width, getRowCount() * getRowHeight());
          }
        };
    table.setName("helpViewControlsTable");
    leadingHeaders(table);
    table.setFillsViewportHeight(true);
    table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    table.setFocusTraversalKeysEnabled(true);
    table.setFocusTraversalKeys(
        KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, Set.of(KeyStroke.getKeyStroke("TAB")));
    table.setFocusTraversalKeys(
        KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, Set.of(KeyStroke.getKeyStroke("shift TAB")));
    table.getAccessibleContext().setAccessibleName("Mouse and trackpad controls");
    // The table shares its width by these weights. The view names are the shortest column.
    var columns = table.getColumnModel();
    int unit = StudioTheme.px("space-12");
    columns.getColumn(0).setPreferredWidth(10 * unit);
    columns.getColumn(1).setPreferredWidth(16 * unit);
    columns.getColumn(2).setPreferredWidth(16 * unit);
    var scroll = new JScrollPane(table);
    scroll.setColumnHeaderView(table.getTableHeader());
    scroll.getAccessibleContext().setAccessibleName("Mouse and trackpad controls");
    int line = StudioTheme.px("stroke-hairline");
    scroll.setBorder(Ui.line(line, line, line, line));
    var scaffold = new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
    scaffold.heading("Move around the preview with the mouse or trackpad.");
    scaffold.intro("The camera also has keys, listed with every other shortcut.");
    // A body, as in Keyboard shortcuts: the dialog takes the list's own height, outline included.
    scaffold.body(scroll);
    var keys = Buttons.secondary("Keyboard shortcuts…");
    keys.setName("helpOpenShortcutsButton");
    keys.addActionListener(event -> {
      // One help dialog at a time: this one closes before the list of keys opens.
      scaffold.dismiss();
      shortcuts.run();
    });
    scaffold.secondary(keys);
    scaffold.initialFocus(table);
    scaffold.closeButton().setName("helpCloseButton");
    return scaffold;
  }

  /// The outlined well of the shortcut table. The scroll pane, its viewport, the corner beside the
  /// header and the scroll bar's track all take the table's own surface, so the bar's column reads
  /// as part of the list rather than as a lighter band down the dialog's edge.
  private static JScrollPane shortcutScroll(JTable table) {
    var scroll = new JScrollPane(table);
    scroll.setColumnHeaderView(table.getTableHeader());
    scroll.getAccessibleContext().setAccessibleName("Keyboard shortcuts");
    // The quiet container line other lists have, not the table's own bright outline.
    int line = StudioTheme.px("stroke-hairline");
    scroll.setBorder(Ui.line(line, line, line, line));
    // Table.background is surface-panel. The theme's track is too, but the bar's own background
    // and its hover and pressed tracks would otherwise come from FlatLaf's defaults.
    var surface = StudioTheme.color("surface-panel");
    scroll.setBackground(surface);
    scroll.getViewport().setBackground(surface);
    var bar = scroll.getVerticalScrollBar();
    bar.setBackground(surface);
    bar.putClientProperty(
        FlatClientProperties.STYLE,
        Map.of("track", surface, "hoverTrackColor", surface, "pressedTrackColor", surface));
    return scroll;
  }

  /// Column titles start where their cells start, as in every other list.
  private static void leadingHeaders(JTable table) {
    var header = table.getTableHeader();
    var headerRenderer = header.getDefaultRenderer();
    header.setDefaultRenderer((owner, value, selected, focused, row, column) -> {
      var rendered =
          headerRenderer.getTableCellRendererComponent(
              owner, value, selected, focused, row, column);
      if (rendered instanceof JLabel label) {
        label.setHorizontalAlignment(SwingConstants.LEADING);
      }
      return rendered;
    });
  }

  private static String normalizeKey(String text) {
    return text.toLowerCase(Locale.ROOT)
        .replace("command", "cmd")
        .replace("⌘", "cmd")
        .replace("control", "ctrl")
        .replace("⌃", "ctrl")
        .replace("option", "alt")
        .replace("⌥", "alt")
        .replace("⇧", "shift")
        .replace("+", "")
        .replace(" ", "");
  }

  public static DialogScaffold createAboutPanel() {
    var scaffold = new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
    scaffold.heading("Design and preview changes before they reach your world.");
    var description =
        Prose.of(
            "Write design files, preview changes and review an agent’s work. Studio shows the "
                + "command before contacting a server or changing a world. Studio never writes to a world itself.",
            "text-primary");
    description.setName("helpAboutDescription");
    description.getAccessibleContext().setAccessibleName("About Assembly Studio");
    scaffold.body(
        Ui.column(
            StudioTheme.px("space-8"),
            Ui.small("The desktop app for Assembly Engine", "text-secondary"),
            description));
    scaffold.closeButton().setName("helpCloseButton");
    return scaffold;
  }

  public static DialogScaffold createEngineDocumentationPanel() {
    return EngineDocumentation.createPanel(EngineDocumentation::openInBrowser);
  }

  static DialogScaffold createEngineDocumentationPanel(EngineDocumentation.Browser browser) {
    return EngineDocumentation.createPanel(browser);
  }

  static DialogScaffold createFindingDocumentationPanel() {
    return FindingDocumentation.createPanel(DocumentationPanel::openInBrowser);
  }

  static DialogScaffold createFindingDocumentationPanel(DocumentationPanel.Browser browser) {
    return FindingDocumentation.createPanel(browser);
  }

  private static final class ShortcutModel extends AbstractTableModel {
    private final List<StudioAction> actions;

    ShortcutModel(ActionContext context) {
      var shown = new ArrayList<>(Actions.all());
      shown.addAll(context.siteActions().actions());
      shown.removeIf(action -> Availability.hidden(context, action.id()) != null);
      actions = shown.stream().filter(action -> !Actions.shortcuts(action).isEmpty()).toList();
    }

    @Override
    public int getRowCount() {
      return actions.size();
    }

    @Override
    public int getColumnCount() {
      return 2;
    }

    @Override
    public String getColumnName(int column) {
      return column == 0 ? "Action" : "Shortcut";
    }

    @Override
    public Object getValueAt(int row, int column) {
      var action = actions.get(row);
      return column == 0
          ? action.name()
          : String.join(
              " / ", Actions.shortcuts(action).stream().map(StudioAction::keyText).toList());
    }
  }
}
