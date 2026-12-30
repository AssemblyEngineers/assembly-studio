package org.assemblyengine.studio.workspace.agent;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.agent.AgentProtocol.ConfigOption;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Popover;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.agent.AgentOptionRows.Choice;
import org.assemblyengine.studio.workspace.agent.AgentOptionRows.Group;
import org.assemblyengine.studio.workspace.agent.AgentOptionRows.Heading;
import org.assemblyengine.studio.workspace.agent.AgentOptionRows.Row;
import org.jspecify.annotations.Nullable;

/// The menu for one option the agent advertises: a filter when the list is long, the choices made
/// lately, then every choice, in groups when the agent grouped them or their values name a
/// provider.
///
/// Up and Down move between choices, Return chooses, Escape closes, and what is typed goes to the
/// filter. The choice in force carries a check mark. Rows scroll, so a list of hundreds costs one
/// screenful.
final class AgentOptionMenu {
  private static final int VISIBLE_ROWS = 10;

  private final ConfigOption option;
  private final List<String> recent;
  private final AgentOptionRows.Grouping grouping;
  private final Consumer<String> chosen;
  private final Set<String> open = new HashSet<>();
  private final DefaultListModel<Row> model = new DefaultListModel<>();
  private final JList<Row> list = new JList<>(model);
  private final JTextField filter = new JTextField();
  private final boolean filtered;
  private final StudioPanel content;
  private final Popover popover;
  private @Nullable JComponent anchor;

  /// @param recent the values the builder chose lately, newest first
  /// @param agent the agent as Studio names it, for the line at the foot
  /// @param chosen takes the value of the choice the builder made
  AgentOptionMenu(ConfigOption option, List<String> recent, String agent, Consumer<String> chosen) {
    this.option = option;
    this.recent = recent;
    this.chosen = chosen;
    var choices = AgentOptionRows.choices(option);
    grouping = AgentOptionRows.group(choices);
    filtered = choices.size() > AgentOptionRows.FILTER_AFTER;
    var inGroup = AgentOptionRows.groupOfCurrent(option, grouping);
    if (!inGroup.isEmpty()) open.add(inGroup);
    int pad = StudioTheme.px("space-8");
    content = new StudioPanel(new BorderLayout(0, pad));
    content.setOpaque(false);
    content.setBorder(Ui.pad(pad, pad, pad, pad));
    content.setName("agentOptionMenu");
    if (filtered) content.add(filterField(choices.size()), BorderLayout.NORTH);
    content.add(scroll(), BorderLayout.CENTER);
    content.add(footer(agent), BorderLayout.SOUTH);
    install();
    refill();
    selectCurrent();
    popover = new Popover("agent-option-menu-width", content);
  }

  private JComponent filterField(int count) {
    filter.setName("agentOptionFilter");
    // The count is the real one, so the builder knows how much there is to search.
    var noun = option.category().equals("model") ? "models" : "choices";
    var placeholder = "Filter " + String.format("%,d", count) + " " + noun + "…";
    filter.putClientProperty("JTextField.placeholderText", placeholder);
    filter.putClientProperty("JTextField.leadingIcon", Icons.get("search"));
    filter.getAccessibleContext().setAccessibleName(placeholder);
    filter
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                filterChanged();
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                filterChanged();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {
                filterChanged();
              }
            });
    return filter;
  }

  private JScrollPane scroll() {
    list.setName("agentOptionChoices");
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setVisibleRowCount(VISIBLE_ROWS);
    // The filter field has the keys when there is one, and the selection still shows as active.
    ListRows.install(list, this::cell, () -> filtered && filter.hasFocus());
    list.setFocusable(!filtered);
    list.getAccessibleContext()
        .setAccessibleName(
            "Choices for " + (option.name().isBlank() ? option.id() : option.name().code()));
    var scroll =
        new JScrollPane(list) {
          @Override
          public Dimension getPreferredSize() {
            // The window is as tall as its rows, to ten of them, and then the list scrolls.
            int rows = Math.max(1, Math.min(model.size(), VISIBLE_ROWS));
            var size = super.getPreferredSize();
            size.height = rows * ListRows.height();
            return size;
          }
        };
    scroll.setBorder(null);
    scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.setOpaque(false);
    scroll.getViewport().setOpaque(false);
    return scroll;
  }

  private JComponent footer(String agent) {
    var line =
        Ui.small(
            "Offered by " + AgentSaid.code(agent) + ". Applies from the next message.",
            "text-secondary");
    line.setName("agentOptionFooter");
    line.setBorder(Ui.pad(0, StudioTheme.px("space-6"), 0, StudioTheme.px("space-6")));
    return line;
  }

  private void install() {
    var keys = keyTarget();
    bind(keys, "UP", "previous", () -> move(-1));
    bind(keys, "DOWN", "next", () -> move(1));
    bind(keys, "PAGE_UP", "pageUp", () -> move(-VISIBLE_ROWS));
    bind(keys, "PAGE_DOWN", "pageDown", () -> move(VISIBLE_ROWS));
    bind(keys, "ENTER", "choose", this::accept);
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseReleased(MouseEvent event) {
            int index = list.locationToIndex(event.getPoint());
            if (index < 0 || !list.getCellBounds(index, index).contains(event.getPoint())) return;
            if (model.get(index) instanceof Heading) return;
            list.setSelectedIndex(index);
            accept();
          }
        });
  }

  private JComponent keyTarget() {
    return filtered ? filter : list;
  }

  private static void bind(JComponent target, String key, String name, Runnable operation) {
    target.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(key), name);
    target
        .getActionMap()
        .put(
            name,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                operation.run();
              }
            });
  }

  private ListRows.Cell cell(Row row) {
    var small = StudioTheme.px("icon-md");
    return switch (row) {
      case Heading heading -> new ListRows.Cell(heading.text(), null, null, true, null);
      case Group group ->
          new ListRows.Cell(
              group.name(),
              String.format("%,d", group.count()),
              Icons.get(group.open() ? "chevron-down" : "chevron-right", small, "text-secondary"),
              false,
              group.name());
      case Choice choice ->
          new ListRows.Cell(
              choice.label(),
              choice.place().isEmpty() ? null : choice.place(),
              choice.current()
                  ? Icons.get("tick", small, "text-primary")
                  : new Gap(small + (choice.indented() ? StudioTheme.px("space-12") : 0)),
              false,
              choice.choice().description().isBlank()
                  ? null
                  : choice.choice().description().code());
    };
  }

  /// Space where a check mark would be, so the names of choices line up.
  private record Gap(int width) implements Icon {
    @Override
    public void paintIcon(java.awt.Component c, java.awt.Graphics g, int x, int y) {}

    @Override
    public int getIconWidth() {
      return width;
    }

    @Override
    public int getIconHeight() {
      return 1;
    }
  }

  private void filterChanged() {
    refill();
    selectFirst();
    refit();
  }

  private void refill() {
    model.clear();
    model.addAll(
        AgentOptionRows.rows(option, grouping, recent, filtered ? filter.getText() : "", open));
  }

  private void selectCurrent() {
    for (int at = 0; at < model.size(); at++)
      if (model.get(at) instanceof Choice choice && choice.current()) {
        select(at);
        return;
      }
    selectFirst();
  }

  private void selectFirst() {
    for (int at = 0; at < model.size(); at++)
      if (!(model.get(at) instanceof Heading)) {
        select(at);
        return;
      }
    list.clearSelection();
  }

  private void select(int index) {
    list.setSelectedIndex(index);
    if (list.isShowing()) list.ensureIndexIsVisible(index);
  }

  /// Moves to the next row that can be chosen, a heading being no more than a label. A step past
  /// the last one stays where it is.
  void move(int direction) {
    int step = direction < 0 ? -1 : 1;
    int at = list.getSelectedIndex();
    for (int count = Math.abs(direction); count > 0; count--) {
      int next = at + step;
      while (next >= 0 && next < model.size() && model.get(next) instanceof Heading) next += step;
      if (next < 0 || next >= model.size()) break;
      at = next;
    }
    if (at >= 0 && at < model.size()) select(at);
  }

  /// Chooses the selected row: a choice is taken and the menu closes, a group opens or closes.
  void accept() {
    var row = list.getSelectedValue();
    if (row instanceof Choice choice) {
      dismiss();
      chosen.accept(choice.choice().value());
    } else if (row instanceof Group group) {
      if (!open.remove(group.name())) open.add(group.name());
      int at = list.getSelectedIndex();
      refill();
      select(at);
      refit();
    }
  }

  private void refit() {
    if (anchor != null) popover.refit(anchor);
  }

  /// Shows the menu beside a control, with the keys in its filter or its list.
  void showAt(JComponent control) {
    anchor = control;
    popover.showAt(control, keyTarget());
    // The list has its size only now, and the choice in force must be in view when it opens.
    SwingUtilities.invokeLater(() -> list.ensureIndexIsVisible(list.getSelectedIndex()));
  }

  void dismiss() {
    popover.dismiss();
  }

  boolean isOpen() {
    return popover.isOpen();
  }

  JComponent content() {
    return content;
  }

  /// The filter field, or null when the list is short enough to need none.
  @Nullable JTextField filter() {
    return filtered ? filter : null;
  }

  JList<Row> list() {
    return list;
  }

  List<Row> rows() {
    return java.util.Collections.list(model.elements());
  }
}
