package org.assemblyengine.studio.workspace.agent;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import javax.swing.JLabel;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;

/// What Studio sends with every message, as a row of small chips: the selected element, the open
/// file and how many findings there are.
///
/// The chips are the short account. The whole text of the site details is kept for the "What Studio
/// sends" item of the agent options menu, so nothing that travels with a message is reachable only
/// by a pointer. A site with nothing selected, open or found has no chips and takes no room.
final class AgentContextChips extends StudioPanel {
  private final Supplier<String> context;
  private final WrapRow row = new WrapRow(StudioTheme.px("space-4"));
  private List<String> shown = List.of();
  // Whether the dock has room for the chips. A waiting request takes their place.
  private boolean allowed = true;

  AgentContextChips(Supplier<String> context) {
    super(new BorderLayout());
    this.context = context;
    setOpaque(false);
    setName("agentContextChips");
    row.setName("agentContextChipRow");
    add(row, BorderLayout.CENTER);
    setToolTipText(
        "Studio sends this with every message. “What Studio sends” in Agent options has"
            + " the whole text.");
    showIfAny();
  }

  /// Reads what a message would carry now. Chips that have not changed are left as they are.
  void refresh() {
    var parts = parts();
    if (parts.equals(shown)) return;
    shown = parts;
    row.removeAll();
    for (var part : parts) row.add(new Chip(part));
    showIfAny();
    revalidate();
    repaint();
  }

  /// Shows or hides the chips without forgetting them.
  void allowed(boolean allowed) {
    this.allowed = allowed;
    showIfAny();
    revalidate();
  }

  private void showIfAny() {
    setVisible(allowed && !shown.isEmpty());
  }

  /// The words of every chip now showing.
  List<String> chips() {
    return shown;
  }

  /// The whole text of the site details a message carries, as it would be sent now.
  String full() {
    return context.get();
  }

  /// One chip for each part of the site details that is not empty, in the order the agent reads
  /// them. A text that cannot be read gives no chips, and the full text is still sent.
  private List<String> parts() {
    var parts = new ArrayList<String>();
    try {
      var text = context.get();
      int start = text.indexOf('\n');
      var parsed = Json.parse(start < 0 ? text : text.substring(start + 1));
      var tree = Json.object(Objects.requireNonNull(parsed));
      if (tree.get("selection") instanceof String selected && !selected.isBlank())
        parts.add("Selected " + selected);
      if (tree.get("openFile") instanceof String open && !open.isBlank())
        parts.add("Open file " + open);
      if (tree.get("findings") instanceof List<?> findings && !findings.isEmpty())
        parts.add(findings.size() == 1 ? "1 finding" : findings.size() + " findings");
    } catch (RuntimeException unreadable) {
      parts.clear();
    }
    return parts;
  }

  /// One part, in code type inside a quiet outline. A name too long for the row is cut with an
  /// ellipsis, and the tooltip has it whole.
  private static final class Chip extends JLabel {
    Chip(String words) {
      super(words);
      setFont(StudioTheme.font("code-small"));
      StudioTheme.fg(this, "text-secondary");
      setName("agentContextChip");
      setToolTipText(words);
      int side = StudioTheme.px("space-6");
      setBorder(Ui.pad(StudioTheme.px("space-2"), side, StudioTheme.px("space-2"), side));
    }

    @Override
    public Dimension getMinimumSize() {
      return new Dimension(0, super.getMinimumSize().height);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      var g = (Graphics2D) graphics.create();
      try {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int arc = UIScale.scale(StudioTheme.px("radius-lg")) * 2;
        g.setColor(StudioTheme.color("border-subtle"));
        int edge = Math.max(1, UIScale.scale(StudioTheme.px("stroke-hairline")));
        g.drawRoundRect(0, 0, getWidth() - edge, getHeight() - edge, arc, arc);
      } finally {
        g.dispose();
      }
      super.paintComponent(graphics);
    }
  }
}
