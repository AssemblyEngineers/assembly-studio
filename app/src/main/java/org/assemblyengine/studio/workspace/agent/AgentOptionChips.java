package org.assemblyengine.studio.workspace.agent;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.LayoutManager;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingConstants;
import org.assemblyengine.studio.agent.AgentProtocol.ConfigOption;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;

/// One chip for each option the agent advertises, in the agent's order, each saying what is chosen
/// and opening its menu. The line that says why a change was refused is the dock's to place, since
/// the chips sit in its footer row, which has no room under them.
///
/// When the pane is narrower than `agent-narrow-width` only the first model option keeps its chip,
/// and the rest sit behind one button, "Thinking and mode", that opens a menu of submenus. An agent
/// that advertises nothing shows nothing.
final class AgentOptionChips extends StudioPanel {
  private static final int LEAST_WIDTH = 48;
  private static final String FOLD = "Thinking and mode";

  private final AgentOptions options;
  private final Map<String, JButton> chips = new LinkedHashMap<>();
  private final StudioPanel strip = new StudioPanel(new Strip());
  private final JButton fold = Buttons.quiet(Icons.get("settings"), FOLD, Buttons.Height.COMPACT);
  private final Prose problem = Prose.small("", "danger-text");
  private boolean narrow;
  private List<String> shown = List.of();

  AgentOptionChips(AgentOptions options) {
    super(new BorderLayout());
    this.options = options;
    setOpaque(false);
    setName("agentOptions.chips");
    strip.setOpaque(false);
    fold.setName("agentOptionsFold");
    fold.setFocusable(true);
    fold.addActionListener(event -> showFolded());
    problem.setName("agentOptionProblem");
    problem.setVisible(false);
    add(strip, BorderLayout.CENTER);
    refresh();
  }

  /// Tells the chips how wide the pane is, in pixels at 100% scale.
  void paneWidth(int width) {
    boolean now = width < StudioTheme.px("agent-narrow-width");
    if (now == narrow) return;
    narrow = now;
    refresh();
  }

  /// Says why a change was refused, or clears the line when `line` is empty.
  void problem(String line) {
    problem.setText(line);
    problem.getAccessibleContext().setAccessibleName(line);
    problem.setVisible(!line.isBlank());
    problem.revalidate();
    problem.repaint();
  }

  /// Shows what the options say now.
  void refresh() {
    var all = options.all();
    // A narrow pane keeps the first model option, and folds the rest.
    var model = narrow ? options.first("model").map(ConfigOption::id).orElse("") : null;
    var kept = new ArrayList<ConfigOption>();
    var folded = new ArrayList<ConfigOption>();
    for (var option : all) {
      if (model == null || option.id().equals(model)) kept.add(option);
      else folded.add(option);
    }
    if (!kept.stream().map(ConfigOption::id).toList().equals(shown)) rebuild(kept);
    for (var option : kept) describe(chips.get(option.id()), option);
    fold.setVisible(!folded.isEmpty());
    strip.setVisible(!kept.isEmpty() || !folded.isEmpty());
    setVisible(!all.isEmpty());
    revalidate();
    repaint();
  }

  private void rebuild(List<ConfigOption> kept) {
    strip.removeAll();
    chips.clear();
    for (var option : kept) {
      // The words are the agent's, so they are set once the chip is made, never as its first text.
      var chip = AgentThread.agentButton(Buttons.secondary("", Buttons.Height.COMPACT), "");
      chip.setName("agentOptionChip:" + option.id());
      chip.setIcon(Icons.get("chevron-down", StudioTheme.px("icon-sm"), "text-secondary"));
      chip.setHorizontalTextPosition(SwingConstants.LEADING);
      chip.setIconTextGap(StudioTheme.px("space-4"));
      chip.addActionListener(event -> open(option.id()));
      chips.put(option.id(), chip);
      strip.add(chip);
    }
    strip.add(fold);
    shown = kept.stream().map(ConfigOption::id).toList();
  }

  private static void describe(JButton chip, ConfigOption option) {
    var label = AgentOptionRows.chipLabel(option);
    var name = AgentOptionRows.optionName(option);
    chip.setText(label);
    chip.setToolTipText(AgentText.tip(name + ": " + label));
    chip.getAccessibleContext().setAccessibleName(name + ": " + label);
    chip.getAccessibleContext().setAccessibleDescription("Choose " + name);
  }

  /// Opens the menu of an option, at its chip, or at the folded button when it has none.
  void open(String id) {
    var option = options.find(id);
    if (option.isEmpty()) return;
    var chip = chips.get(id);
    var anchor = chip != null && chip.isShowing() ? chip : fold;
    new AgentOptionMenu(
            option.get(), options.recent(id), options.agent(), value -> options.choose(id, value))
        .showAt(anchor);
  }

  private void showFolded() {
    foldedMenu().show(fold, 0, fold.getHeight());
  }

  /// The menu behind the folded button: one submenu for each option that has no chip. An option
  /// with a long list opens its own menu, which can filter, in place of a submenu that could not.
  /// It is made apart from showing it so a test can read it.
  JPopupMenu foldedMenu() {
    var menu = new JPopupMenu();
    menu.getAccessibleContext().setAccessibleName(FOLD);
    for (var option : options.all()) {
      if (chips.containsKey(option.id())) continue;
      var choices = AgentOptionRows.choices(option);
      var name = AgentOptionRows.optionName(option);
      if (choices.size() > AgentOptionRows.FILTER_AFTER) {
        var item = AgentThread.agentButton(new JMenuItem(), name + "…");
        item.addActionListener(event -> open(option.id()));
        menu.add(item);
        continue;
      }
      var submenu =
          AgentThread.agentButton(new JMenu(), name + ": " + AgentOptionRows.chipLabel(option));
      for (var choice : choices) {
        var row =
            new AgentOptionRows.Choice(
                choice, choice.value().equals(option.currentValue()), "", false);
        var item = AgentThread.agentButton(new JCheckBoxMenuItem(), row.label());
        item.setSelected(row.current());
        item.addActionListener(event -> options.choose(option.id(), choice.value()));
        submenu.add(item);
      }
      menu.add(submenu);
    }
    return menu;
  }

  /// The chip of an option, or null when it has none.
  JButton chip(String id) {
    return chips.get(id);
  }

  JButton foldButton() {
    return fold;
  }

  JComponent problemLine() {
    return problem;
  }

  /// Lays chips out in a row, each as wide as its words, and cuts the widest ones short, with an
  /// ellipsis, when the row is not wide enough for all.
  private static final class Strip implements LayoutManager {
    @Override
    public void addLayoutComponent(String name, Component component) {}

    @Override
    public void removeLayoutComponent(Component component) {}

    @Override
    public Dimension preferredLayoutSize(Container parent) {
      int width = 0;
      int height = 0;
      int gap = StudioTheme.px("space-4");
      for (var child : parent.getComponents()) {
        if (!child.isVisible()) continue;
        var size = child.getPreferredSize();
        width += size.width + (width > 0 ? gap : 0);
        height = Math.max(height, size.height);
      }
      return new Dimension(width, height);
    }

    @Override
    public Dimension minimumLayoutSize(Container parent) {
      var size = preferredLayoutSize(parent);
      return new Dimension(0, size.height);
    }

    @Override
    public void layoutContainer(Container parent) {
      int gap = StudioTheme.px("space-4");
      var children = new ArrayList<Component>();
      for (var child : parent.getComponents()) if (child.isVisible()) children.add(child);
      int[] widths = new int[children.size()];
      int total = 0;
      for (int at = 0; at < widths.length; at++) {
        widths[at] = children.get(at).getPreferredSize().width;
        total += widths[at];
      }
      int excess = total + gap * Math.max(0, widths.length - 1) - parent.getWidth();
      int least = Math.min(LEAST_WIDTH, StudioTheme.px("control-height-compact") * 2);
      while (excess > 0) {
        int widest = 0;
        for (int at = 1; at < widths.length; at++) if (widths[at] > widths[widest]) widest = at;
        if (widths.length == 0 || widths[widest] <= least) break;
        widths[widest]--;
        excess--;
      }
      int x = 0;
      for (int at = 0; at < widths.length; at++) {
        var child = children.get(at);
        int height = child.getPreferredSize().height;
        child.setBounds(x, (parent.getHeight() - height) / 2, widths[at], height);
        x += widths[at] + gap;
      }
    }
  }
}
