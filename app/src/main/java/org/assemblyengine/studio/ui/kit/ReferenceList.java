package org.assemblyengine.studio.ui.kit;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import javax.swing.AbstractAction;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPopupMenu;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// References remain visible when missing; the owner applies add and remove requests.
public final class ReferenceList extends StudioPanel implements Refusable {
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
  private final JButton cancel = Buttons.secondary("Cancel", Buttons.Height.COMPACT);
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
  private Runnable chosen = () -> {};
  private List<Reference> candidates = List.of();
  private UnaryOperator<String> identity = UnaryOperator.identity();
  private int hovered = -1;
  private boolean pending;
  private @Nullable String disabledReason;
  private @Nullable String invalidMessage;
  private @Nullable String pickDisabledReason;
  private @Nullable ChoicePopup<Reference> searchPopup;
  private @Nullable Pick pickSession;

  private static final class Pick {
    private boolean delivering;
  }

  public ReferenceList(String name) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    setOpaque(false);
    configureRows(name);
    add(referenceContents(), BorderLayout.CENTER);
    add(referenceActions(), BorderLayout.SOUTH);
    configurePickBanner();
    getAccessibleContext().setAccessibleName(name);
  }

  private void configureRows(String name) {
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
  }

  private JComponent referenceContents() {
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
    return center;
  }

  private JComponent referenceActions() {
    var actions = new StudioPanel(new FlowLayout(FlowLayout.LEADING, StudioTheme.px("space-4"), 0));
    actions.setOpaque(false);
    actions.add(add);
    actions.add(pick);
    add.setActionCommand("inspector.addReference");
    add.putClientProperty("studio.actionId", "inspector.addReference");
    add.getAccessibleContext().setAccessibleName("Add element");
    pick.putClientProperty("JButton.buttonType", null);
    pick.setActionCommand("inspector.pickReference");
    pick.putClientProperty("studio.actionId", "inspector.pickReference");
    add.addActionListener(e -> openSearch());
    pick.addActionListener(e -> setPicking(pick.isSelected()));
    return actions;
  }

  private void configurePickBanner() {
    StudioTheme.bg(banner, "info-bg");
    cancel.setEnabled(false);
    cancel.setActionCommand("inspector.cancelPick");
    cancel.putClientProperty("studio.actionId", "inspector.cancelPick");
    cancel.addActionListener(e -> setPicking(false));
    banner.add(prompt, BorderLayout.CENTER);
    banner.add(cancel, BorderLayout.EAST);
    bind(banner, "ESCAPE", "inspector.cancelPick", () -> setPicking(false));
    banner.setVisible(false);
  }

  public void onCommit(Consumer<List<Reference>> listener) {
    commit = listener;
  }

  public JComponent focusTarget() {
    return model.isEmpty() ? add : list;
  }

  public void setPickDisabledReason(@Nullable String reason) {
    pickDisabledReason = reason;
    updateEnabled();
  }

  public boolean canRunAction(String id) {
    return switch (id) {
      case "inspector.addReference" -> add.isEnabled();
      case "inspector.removeReference" -> list.isEnabled() && list.getSelectedIndex() >= 0;
      case "inspector.pickReference" -> pick.isEnabled() && pickSession == null;
      case "inspector.cancelPick" -> pickSession != null;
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

  /// Whether the builder is partway through adding a reference here, in the search popup or by
  /// picking from the view. Replacing the list then would lose what they are doing.
  public boolean choosing() {
    return pickSession != null || searchPopup != null && !searchPopup.dismissed();
  }

  /// Runs `listener` when the search popup closes or a pick from the view ends.
  public void onChosen(Runnable listener) {
    chosen = listener;
  }

  public void setPicking(boolean active) {
    if (active && !pick.isEnabled()) {
      pick.setSelected(false);
      return;
    }
    pick.setSelected(active);
    if (active == (pickSession != null)) return;
    pickSession = active ? new Pick() : null;
    cancel.setEnabled(active);
    banner.setVisible(active);
    pickHandler.accept(active);
    if (!active && pickSession == null && pick.isEnabled()) pick.requestFocusInWindow();
    if (!active) chosen.run();
  }

  /// Whether the current pick can receive a viewport selection.
  public boolean canAcceptPick() {
    return pick.isEnabled() && pickSession != null && !pickSession.delivering;
  }

  public void setPickPrompt(String text) {
    prompt.setText(text);
  }

  /// Called by the view when an eligible element is chosen.
  public void acceptPicked(Reference reference) {
    if (!canAcceptPick()) return;
    // canAcceptPick() has just found one.
    var session = Objects.requireNonNull(pickSession);
    session.delivering = true;
    try {
      requestAdd(reference);
    } finally {
      // The owner can end this pick or open a new one while handling the submission.
      if (pickSession == session) setPicking(false);
    }
  }

  public void setCandidates(List<Reference> values) {
    setCandidates(values, UnaryOperator.identity());
  }

  /// Resolve an exact design spelling before choosing among substring matches.
  public void setCandidates(List<Reference> values, UnaryOperator<String> identity) {
    candidates = List.copyOf(values);
    this.identity = identity;
  }

  public void setEmptyMessage(String text) {
    empty.setText(text);
  }

  private void requestAdd(Reference reference) {
    if (!add.isEnabled()) return;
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

  @Override
  public @Nullable String invalidMessage() {
    return invalidMessage;
  }

  public void setInvalidMessage(@Nullable String text) {
    var previous = invalidMessage;
    invalidMessage = text;
    message.setText(text == null ? "" : org.assemblyengine.studio.ui.Html.literal(text));
    message.getAccessibleContext().setAccessibleName(text);
    message.setVisible(text != null && !text.isEmpty());
    updateNotices();
    firePropertyChange("kit.invalidMessage", previous, text);
  }

  private void updateNotices() {
    notices.setVisible(message.isVisible() || status.isVisible());
  }

  public void setDisabledReason(@Nullable String reason) {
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
    if (!enabled && searchPopup != null) searchPopup.setVisible(false);
    add.setToolTipText(disabledReason);
    pick.setToolTipText(disabledReason == null ? pickDisabledReason : disabledReason);
    status.setText(disabledReason != null ? disabledReason : pending ? "Saving…" : "");
    updateRemove();
    status.setVisible(disabledReason != null || pending);
    updateNotices();
    revalidate();
    if (!pick.isEnabled()) setPicking(false);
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
    remove.setEnabled(visible);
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
    if (!add.isEnabled() || (searchPopup != null && searchPopup.isVisible())) return;
    var popup = createSearchPopup();
    popup.show(add, 0, add.getHeight());
    ((JTextField) popup.getClientProperty("kit.search")).requestFocusInWindow();
  }

  JPopupMenu createSearchPopup() {
    if (searchPopup != null) searchPopup.setVisible(false);
    var lines = new ArrayList<String>();
    for (var candidate : candidates) {
      lines.add(candidate.name());
      lines.add(candidate.description());
    }
    int width = Math.max(add.getWidth(), PopupText.width(this, lines));
    var noMatches =
        StudioTheme.fg(
            new JLabel("No elements match. Press Enter to use this name."), "text-secondary");
    noMatches.setFont(StudioTheme.font("ui-small"));
    var popup = new ChoicePopup<Reference>(width, true, noMatches);
    searchPopup = popup;
    popup.onDismiss(() -> chosen.run());
    var search = popup.search();
    var choices = popup.choices();
    popup.putClientProperty("kit.search", search);
    search.getAccessibleContext().setAccessibleName("Find an element");
    choices.getAccessibleContext().setAccessibleName("Elements to add");
    choices.setCellRenderer(new SearchRenderer(popup.textWidth()));

    popup.onQuery(query -> filterReferences(popup, query));
    Runnable accept = () -> acceptReference(popup);
    Runnable close =
        () -> {
          if (popup.dismissed()) return;
          popup.setVisible(false);
          add.requestFocusInWindow();
        };
    bind(search, "ENTER", "accept", accept);
    bind(choices, "ENTER", "accept", accept);
    bind(search, "DOWN", "next", () -> popup.moveSelection(1));
    bind(search, "UP", "previous", () -> popup.moveSelection(-1));
    bind(search, "ESCAPE", "close", close);
    bind(choices, "ESCAPE", "close", close);
    popup.acceptOnRowClick(accept);
    filterReferences(popup, "");
    popup.setPopupSize(width, popup.getPreferredSize().height);
    return popup;
  }

  private void filterReferences(ChoicePopup<Reference> popup, String query) {
    var found =
        candidates.stream()
            .filter(ref ->
                (ref.name() + " " + ref.kind() + " " + ref.description())
                    .toLowerCase(Locale.ROOT)
                    .contains(query))
            .toList();
    var exact = identity.apply(query);
    var preferred = found.stream().filter(ref -> ref.name().equals(exact)).findFirst();
    popup.showMatches(found, preferred.orElse(null));
  }

  private void acceptReference(ChoicePopup<Reference> popup) {
    if (popup.dismissed() || !add.isEnabled()) return;
    var selected = popup.choices().getSelectedValue();
    String text = popup.search().getText();
    if (selected == null && !text.isBlank()) selected = new Reference(text, "", "", true);
    if (selected == null) return;
    popup.setVisible(false);
    requestAdd(selected);
    add.requestFocusInWindow();
  }

  private static final class SearchRenderer extends DefaultListCellRenderer {
    private final int textWidth;

    SearchRenderer(int textWidth) {
      this.textWidth = textWidth;
    }

    @Override
    public Component getListCellRendererComponent(
        JList<?> list, Object value, int index, boolean selected, boolean focus) {
      var ref = (Reference) value;
      var metrics = list.getFontMetrics(list.getFont());
      String text =
          "<html>"
              + PopupText.wrap(ref.name(), metrics, textWidth)
              + "<br><font color=\""
              + StudioTheme.hex(selected ? "text-secondary" : "text-muted")
              + "\">"
              + PopupText.wrap(ref.description(), metrics, textWidth)
              + "</font></html>";
      var rendered = super.getListCellRendererComponent(list, text, index, selected, focus);
      rendered.getAccessibleContext().setAccessibleName(ref.name());
      rendered.getAccessibleContext().setAccessibleDescription(ref.description());
      return rendered;
    }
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
