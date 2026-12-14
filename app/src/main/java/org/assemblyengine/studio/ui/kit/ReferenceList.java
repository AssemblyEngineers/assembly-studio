package org.assemblyengine.studio.ui.kit;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.StudioPanel;

/// References remain visible when missing; the owner applies add and remove requests.
public final class ReferenceList extends StudioPanel {
  public record Reference(String name, String kind, String description, boolean missing) {}

  private final DefaultListModel<Reference> model = new DefaultListModel<>();
  private final JList<Reference> list = new JList<>(model);
  private final JButton remove =
      Buttons.quiet(
          org.assemblyengine.studio.ui.Icons.get("close", StudioTheme.px("icon-sm"), "text-muted"),
          "Remove reference",
          Buttons.Height.COMPACT);
  private final ReferenceRows rows = new ReferenceRows();
  private int removeIndex = -1;
  private final JButton add = Buttons.secondary("+  Add element…", Buttons.Height.COMPACT);
  private final JToggleButton pick = Buttons.quietToggle("Pick from view", Buttons.Height.COMPACT);
  private final JLabel message = StudioTheme.fg(new JLabel(), "danger-text");
  private final JLabel status = StudioTheme.fg(new JLabel(), "text-secondary");
  private final StudioPanel notices = new StudioPanel(new java.awt.GridLayout(0, 1));
  private final JLabel empty = StudioTheme.fg(new JLabel("No elements."), "text-secondary");
  private final JLabel prompt = new JLabel("Pick an element.");
  private final StudioPanel banner =
      new StudioPanel(new BorderLayout(StudioTheme.px("space-8"), 0)) {
        @Override
        public java.awt.Dimension getMaximumSize() {
          return new java.awt.Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }
      };
  private Consumer<List<Reference>> commit = value -> {};
  private Consumer<Boolean> pickHandler = active -> {};
  private List<Reference> candidates = List.of();
  private int hovered = -1;
  private boolean pending;
  private String disabledReason;
  private String pickDisabledReason;

  public ReferenceList(String name) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    setOpaque(false);
    list.getAccessibleContext().setAccessibleName(name);
    list.setOpaque(false);
    list.setFixedCellHeight(StudioTheme.px("row-height-compact"));
    list.setVisible(false);
    list.setCellRenderer(new ReferenceRenderer());
    bind(list, "DELETE", "inspector.removeReference", this::removeSelected);
    remove.setFocusable(true);
    remove.setActionCommand("inspector.removeReference");
    remove.putClientProperty("studio.actionId", "inspector.removeReference");
    remove.addActionListener(e -> removeAt(removeIndex));
    remove.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseExited(MouseEvent e) {
            hovered = -1;
            updateRemove();
          }
        });
    var focusListener =
        new java.awt.event.FocusAdapter() {
          @Override
          public void focusGained(java.awt.event.FocusEvent e) {
            updateRemove();
          }

          @Override
          public void focusLost(java.awt.event.FocusEvent e) {
            javax.swing.SwingUtilities.invokeLater(() -> updateRemove());
          }
        };
    list.addFocusListener(focusListener);
    remove.addFocusListener(focusListener);
    list.addListSelectionListener(e -> updateRemove());
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseExited(MouseEvent e) {
            if (!remove.getBounds().contains(e.getPoint())) hovered = -1;
            updateRemove();
            list.repaint();
          }
        });
    list.addMouseMotionListener(
        new java.awt.event.MouseMotionAdapter() {
          @Override
          public void mouseMoved(MouseEvent e) {
            int index = list.locationToIndex(e.getPoint());
            hovered =
                index >= 0 && list.getCellBounds(index, index).contains(e.getPoint()) ? index : -1;
            updateRemove();
            list.repaint();
          }
        });
    var center = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-4")));
    center.setOpaque(false);
    empty.setFont(StudioTheme.font("ui-small"));
    center.add(empty, BorderLayout.NORTH);
    center.add(rows, BorderLayout.CENTER);
    message.setFont(StudioTheme.font("ui-small"));
    message.setIcon(
        org.assemblyengine.studio.ui.Icons.get("error", StudioTheme.px("icon-sm"), "danger-text"));
    message.setIconTextGap(StudioTheme.px("space-4"));
    message.setVisible(false);
    status.setFont(StudioTheme.font("ui-small"));
    status.setVisible(false);
    notices.setOpaque(false);
    notices.add(message);
    notices.add(status);
    notices.setVisible(false);
    center.add(notices, BorderLayout.SOUTH);
    add(center, BorderLayout.CENTER);
    var actions = new StudioPanel(new FlowLayout(FlowLayout.LEADING, StudioTheme.px("space-4"), 0));
    actions.setOpaque(false);
    actions.add(add);
    actions.add(pick);
    add(actions, BorderLayout.SOUTH);
    add.setActionCommand("inspector.addReference");
    add.putClientProperty("studio.actionId", "inspector.addReference");
    add.getAccessibleContext().setAccessibleName("Add element");
    pick.putClientProperty("JButton.buttonType", null);
    pick.setActionCommand("inspector.pickReference");
    pick.putClientProperty("studio.actionId", "inspector.pickReference");
    add.addActionListener(e -> openSearch());
    pick.addActionListener(e -> setPicking(pick.isSelected()));
    StudioTheme.bg(banner, "info-bg");
    var cancel = Buttons.secondary("Cancel", Buttons.Height.COMPACT);
    cancel.setActionCommand("inspector.cancelPick");
    cancel.putClientProperty("studio.actionId", "inspector.cancelPick");
    cancel.addActionListener(e -> setPicking(false));
    banner.add(prompt, BorderLayout.CENTER);
    banner.add(cancel, BorderLayout.EAST);
    bind(banner, "ESCAPE", "inspector.cancelPick", () -> setPicking(false));
    banner.setVisible(false);
    getAccessibleContext().setAccessibleName(name);
  }

  public void onCommit(Consumer<List<Reference>> listener) {
    commit = listener;
  }

  public JComponent focusTarget() {
    return model.isEmpty() ? add : list;
  }

  public void setPickDisabledReason(String reason) {
    pickDisabledReason = reason;
    updateEnabled();
  }

  public boolean canRunAction(String id) {
    return switch (id) {
      case "inspector.addReference" -> add.isEnabled();
      case "inspector.removeReference" -> list.isEnabled() && list.getSelectedIndex() >= 0;
      case "inspector.pickReference" -> pick.isEnabled() && !pick.isSelected();
      case "inspector.cancelPick" -> pick.isSelected();
      default -> false;
    };
  }

  public void runAction(String id) {
    if (!canRunAction(id)) return;
    switch (id) {
      case "inspector.addReference" -> add.doClick(0);
      case "inspector.removeReference" -> removeSelected();
      case "inspector.pickReference" -> pick.doClick(0);
      case "inspector.cancelPick" -> setPicking(false);
      default -> throw new IllegalArgumentException(id);
    }
  }

  public void onPick(Consumer<Boolean> handler) {
    pickHandler = handler;
  }

  public JComponent pickBanner() {
    return banner;
  }

  public void setPicking(boolean active) {
    pick.setSelected(active);
    banner.setVisible(active);
    pickHandler.accept(active);
    if (!active) pick.requestFocusInWindow();
  }

  public void setPickPrompt(String text) {
    prompt.setText(text);
  }

  /// Called by the view when an eligible element is chosen.
  public void acceptPicked(Reference reference) {
    if (!pick.isSelected()) return;
    requestAdd(reference);
    setPicking(false);
  }

  public void setCandidates(List<Reference> values) {
    candidates = List.copyOf(values);
  }

  public void setEmptyMessage(String text) {
    empty.setText(text);
  }

  private void requestAdd(Reference reference) {
    var next = new java.util.ArrayList<>(values());
    next.add(reference);
    commit.accept(List.copyOf(next));
  }

  public void setReferences(List<Reference> values) {
    model.clear();
    values.forEach(model::addElement);
    list.setVisibleRowCount(values.size());
    list.setVisible(!values.isEmpty());
    rows.setVisible(!values.isEmpty());
    empty.setVisible(values.isEmpty());
    var missing = values.stream().filter(Reference::missing).findFirst();
    setInvalidMessage(
        missing
            .map(
                r -> "No element named " + r.name() + " in this site. Choose another or remove it.")
            .orElse(null));
    updateRemove();
    rows.revalidate();
    revalidate();
  }

  public void setInvalidMessage(String text) {
    message.setText(text == null ? "" : org.assemblyengine.studio.ui.Html.literal(text));
    message.getAccessibleContext().setAccessibleName(text);
    message.setVisible(text != null && !text.isEmpty());
    updateNotices();
  }

  private void updateNotices() {
    notices.setVisible(message.isVisible() || status.isVisible());
  }

  public void setDisabledReason(String reason) {
    disabledReason = reason;
    updateEnabled();
  }

  public void setPending(boolean pending) {
    this.pending = pending;
    updateEnabled();
  }

  private void updateEnabled() {
    boolean enabled = disabledReason == null && !pending;
    list.setEnabled(enabled);
    add.setEnabled(enabled);
    pick.setEnabled(enabled && pickDisabledReason == null);
    add.setToolTipText(disabledReason);
    pick.setToolTipText(disabledReason == null ? pickDisabledReason : disabledReason);
    status.setText(disabledReason != null ? disabledReason : pending ? "Saving…" : "");
    updateRemove();
    status.setVisible(disabledReason != null || pending);
    updateNotices();
    revalidate();
  }

  private List<Reference> values() {
    return java.util.Collections.list(model.elements());
  }

  private void removeSelected() {
    removeAt(list.getSelectedIndex());
  }

  private void removeAt(int index) {
    if (index < 0 || index >= model.size() || !list.isEnabled()) return;
    var next = new java.util.ArrayList<>(values());
    next.remove(index);
    commit.accept(List.copyOf(next));
  }

  JList<Reference> listControl() {
    return list;
  }

  private void updateRemove() {
    int index = hovered;
    if (index < 0 && list.hasFocus()) index = list.getSelectedIndex();
    if (index < 0 && remove.hasFocus()) index = removeIndex;
    if (index < 0)
      for (int i = 0; i < model.size(); i++) {
        if (model.get(i).missing()) {
          index = i;
          break;
        }
      }
    removeIndex = index;
    boolean visible = list.isEnabled() && index >= 0 && index < model.size();
    remove.setVisible(visible);
    if (visible) {
      String name = "Remove " + model.get(index).name();
      remove.setToolTipText(name);
      remove.getAccessibleContext().setAccessibleName(name);
    }
    rows.revalidate();
    rows.repaint();
  }

  private final class ReferenceRows extends org.assemblyengine.studio.ui.StudioLayers {
    ReferenceRows() {
      setOpaque(false);
      add(list, javax.swing.JLayeredPane.DEFAULT_LAYER);
      add(remove, javax.swing.JLayeredPane.PALETTE_LAYER);
      remove.setVisible(false);
      setVisible(false);
    }

    @Override
    public java.awt.Dimension getPreferredSize() {
      var size = list.getPreferredSize();
      size.height = model.size() * list.getFixedCellHeight();
      return size;
    }

    @Override
    public void doLayout() {
      list.setBounds(0, 0, getWidth(), getHeight());
      if (removeIndex >= 0 && removeIndex < model.size()) {
        var cell = list.getCellBounds(removeIndex, removeIndex);
        if (cell != null) {
          int side = StudioTheme.px("control-height-compact");
          remove.setBounds(getWidth() - side, cell.y + (cell.height - side) / 2, side, side);
        }
      }
    }
  }

  private void openSearch() {
    var popup = createSearchPopup();
    popup.show(add, 0, add.getHeight());
    ((JTextField) popup.getClientProperty("kit.search")).requestFocusInWindow();
  }

  JPopupMenu createSearchPopup() {
    var lines = new java.util.ArrayList<String>();
    for (var candidate : candidates) {
      lines.add(candidate.name());
      lines.add(candidate.description());
    }
    int width = Math.max(add.getWidth(), PopupText.width(this, lines));
    int cellWidth = Math.max(1, width - StudioTheme.px("space-24"));
    int textWidth = Math.max(1, cellWidth - StudioTheme.px("space-12"));
    var popup = new JPopupMenu();
    var panel = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-4")));
    var search = new JTextField();
    popup.putClientProperty("kit.search", search);
    search.getAccessibleContext().setAccessibleName("Find an element");
    var matches = new DefaultListModel<Reference>();
    var choices = new JList<>(matches);
    choices.setFixedCellWidth(cellWidth);
    choices.getAccessibleContext().setAccessibleName("Elements to add");
    var noMatches =
        StudioTheme.fg(
            new JLabel("No elements match. Press Enter to use this name."), "text-secondary");
    noMatches.setFont(StudioTheme.font("ui-small"));
    choices.setCellRenderer(
        new DefaultListCellRenderer() {
          @Override
          public Component getListCellRendererComponent(
              JList<?> list, Object value, int index, boolean selected, boolean focus) {
            var ref = (Reference) value;
            String text =
                "<html>"
                    + PopupText.wrap(ref.name(), list.getFontMetrics(list.getFont()), textWidth)
                    + "<br><font color=\""
                    + StudioTheme.hex(selected ? "text-secondary" : "text-muted")
                    + "\">"
                    + PopupText.wrap(
                        ref.description(), list.getFontMetrics(list.getFont()), textWidth)
                    + "</font></html>";
            var rendered = super.getListCellRendererComponent(list, text, index, selected, focus);
            rendered.getAccessibleContext().setAccessibleName(ref.name());
            rendered.getAccessibleContext().setAccessibleDescription(ref.description());
            return rendered;
          }
        });
    Runnable filter =
        () -> {
          String query = search.getText().strip().toLowerCase(Locale.ROOT);
          matches.clear();
          for (var ref : candidates)
            if ((ref.name() + " " + ref.kind() + " " + ref.description())
                .toLowerCase(Locale.ROOT)
                .contains(query)) matches.addElement(ref);
          if (!matches.isEmpty()) choices.setSelectedIndex(0);
          choices.setVisibleRowCount(Math.max(1, Math.min(5, matches.size())));
          noMatches.setVisible(matches.isEmpty());
        };
    search
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent e) {
                filter.run();
              }

              public void removeUpdate(DocumentEvent e) {
                filter.run();
              }

              public void changedUpdate(DocumentEvent e) {
                filter.run();
              }
            });
    Runnable accept =
        () -> {
          var selected = choices.getSelectedValue();
          if (selected == null && !search.getText().isBlank())
            selected = new Reference(search.getText(), "", "", true);
          if (selected == null) return;
          popup.setVisible(false);
          requestAdd(selected);
          add.requestFocusInWindow();
        };
    bind(search, "ENTER", "accept", accept);
    bind(choices, "ENTER", "accept", accept);
    bind(
        search,
        "DOWN",
        "next",
        () -> {
          if (!matches.isEmpty())
            choices.setSelectedIndex(Math.min(matches.size() - 1, choices.getSelectedIndex() + 1));
        });
    bind(
        search,
        "UP",
        "previous",
        () -> {
          if (!matches.isEmpty())
            choices.setSelectedIndex(Math.max(0, choices.getSelectedIndex() - 1));
        });
    bind(
        search,
        "ESCAPE",
        "close",
        () -> {
          popup.setVisible(false);
          add.requestFocusInWindow();
        });
    bind(
        choices,
        "ESCAPE",
        "close",
        () -> {
          popup.setVisible(false);
          add.requestFocusInWindow();
        });
    choices.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            int index = choices.locationToIndex(e.getPoint());
            if (index >= 0 && choices.getCellBounds(index, index).contains(e.getPoint()))
              accept.run();
          }
        });
    filter.run();
    panel.add(search, BorderLayout.NORTH);
    panel.add(new JScrollPane(choices), BorderLayout.CENTER);
    panel.add(noMatches, BorderLayout.SOUTH);
    popup.add(panel);
    popup.setPopupSize(width, popup.getPreferredSize().height);
    return popup;
  }

  private final class ReferenceRenderer extends DefaultListCellRenderer {
    private final javax.swing.Icon elementIcon =
        org.assemblyengine.studio.ui.Icons.get("element", StudioTheme.px("icon-sm"), "text-muted");
    private final javax.swing.Icon errorIcon =
        org.assemblyengine.studio.ui.Icons.get("error", StudioTheme.px("icon-sm"), "danger-text");

    @Override
    public Component getListCellRendererComponent(
        JList<?> items, Object value, int index, boolean selected, boolean focus) {
      var reference = (Reference) value;
      super.getListCellRendererComponent(
          items,
          org.assemblyengine.studio.ui.Html.literal(
              reference.name() + "  " + (reference.missing() ? "Not found" : reference.kind())),
          index,
          selected,
          focus);
      setFont(StudioTheme.font("code-small"));
      setIcon(reference.missing() ? errorIcon : elementIcon);
      setIconTextGap(StudioTheme.px("space-6"));
      if (reference.missing() && !selected) setForeground(StudioTheme.color("danger-text"));
      if (index == hovered && !selected) setBackground(StudioTheme.color("surface-hover"));
      setOpaque(selected || index == hovered);
      var padding =
          javax.swing.BorderFactory.createEmptyBorder(
              0, StudioTheme.px("space-6"), 0, StudioTheme.px("toolbar-button"));
      setBorder(
          focus
              ? javax.swing.BorderFactory.createCompoundBorder(
                  javax.swing.BorderFactory.createLineBorder(
                      StudioTheme.color("focus-ring"), StudioTheme.px("stroke-focus")),
                  padding)
              : padding);
      getAccessibleContext()
          .setAccessibleName(
              reference.name() + ", " + (reference.missing() ? "Not found" : reference.kind()));
      return this;
    }

    @Override
    public java.awt.Dimension getPreferredSize() {
      var size = super.getPreferredSize();
      size.height = Math.max(size.height, StudioTheme.px("row-height-compact"));
      return size;
    }
  }

  private static void bind(JComponent component, String key, String name, Runnable action) {
    component
        .getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke(key), name);
    component.getInputMap().put(KeyStroke.getKeyStroke(key), name);
    component
        .getActionMap()
        .put(
            name,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent e) {
                action.run();
              }
            });
  }
}
