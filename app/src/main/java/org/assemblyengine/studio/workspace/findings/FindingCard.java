package org.assemblyengine.studio.workspace.findings;

import java.awt.BorderLayout;
import java.awt.KeyboardFocusManager;
import java.util.List;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.inspector.DesignMessage;
import org.assemblyengine.studio.workspace.inspector.DesignMessagePanel;
import org.jspecify.annotations.Nullable;

final class FindingCard extends StudioPanel {
  private final DesignMessagePanel content;
  private final javax.swing.AbstractButton fold;

  FindingCard(DesignMessage message, Runnable close) {
    super(new BorderLayout(StudioTheme.px("space-4"), 0));
    setFocusable(true);
    setName("inlineFinding");
    getAccessibleContext().setAccessibleName(message.text());
    int inset = StudioTheme.px("space-6");
    setBorder(
        BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(
                StudioTheme.color("border-subtle"), StudioTheme.px("stroke-hairline"), true),
            Ui.pad(inset, inset, inset, inset)));
    StudioTheme.bg(this, "surface-raised");
    content = new DesignMessagePanel(message);
    content.setBorder(null);
    add(content, BorderLayout.CENTER);
    fold =
        Buttons.quiet(
            Icons.get("close", StudioTheme.px("icon-sm"), "text-secondary"),
            "Close finding",
            Buttons.Height.COMPACT);
    fold.setActionCommand("finding.close");
    fold.setFocusable(true);
    fold.addActionListener(e -> close.run());
    add(fold, BorderLayout.EAST);
    setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, java.util.Set.of());
    getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke("TAB"), "focus-first-action");
    getActionMap()
        .put(
            "focus-first-action",
            new AbstractAction() {
              @Override
              public void actionPerformed(java.awt.event.ActionEvent event) {
                content.focusFirstAction();
              }
            });
  }

  record RelatedAction(String label, Runnable open) {}

  void links(Diagnostic diagnostic, FindingNavigation navigation, List<RelatedAction> others) {
    if (diagnostic.related().isEmpty() && diagnostic.primaryLabel().isBlank() && others.isEmpty())
      return;
    var links = Ui.column(StudioTheme.px("space-2"));
    if (!diagnostic.primaryLabel().isBlank())
      links.add(Prose.small(diagnostic.primaryLabel(), "text-secondary"));
    for (var place : diagnostic.related()) {
      if (!place.confirmed()) {
        links.add(Prose.small(place.label(), "text-secondary"));
        continue;
      }
      var button = Buttons.link(place.label(), Buttons.Height.COMPACT);
      button.setName("findingRelatedSource");
      button.setActionCommand("finding.go-to-source");
      button.setToolTipText(place.file() + " (" + (place.range().line() + 1) + ")");
      button.addActionListener(e -> navigation.related(diagnostic, place));
      links.add(button);
    }
    for (var other : others) {
      var button = Buttons.link(other.label(), Buttons.Height.COMPACT);
      button.setName("findingOnSameLine");
      button.setActionCommand("finding.go-to-source");
      button.addActionListener(e -> other.open().run());
      links.add(button);
    }
    add(links, BorderLayout.SOUTH);
  }

  void refreshMove(DesignMessage.@Nullable Action action) {
    content.refreshMove(action);
  }

  // The editor sets the card's width and then asks for its height. The message wraps in what the
  // close button leaves of that width, so it is measured and laid out at exactly that.
  @Override
  public java.awt.Dimension getPreferredSize() {
    content.widthHint(contentWidth());
    return super.getPreferredSize();
  }

  @Override
  public void doLayout() {
    content.widthHint(contentWidth());
    super.doLayout();
  }

  private int contentWidth() {
    if (getWidth() <= 0) return 0;
    var insets = getInsets();
    int beside = ((BorderLayout) getLayout()).getHgap() + fold.getPreferredSize().width;
    return Math.max(1, getWidth() - insets.left - insets.right - beside);
  }

  void bindFindingKeys(java.util.function.Consumer<String> run) {
    for (String id : java.util.List.of("go.next-finding", "go.prev-finding")) {
      var key = org.assemblyengine.studio.actions.Actions.get(id).keyStroke();
      if (key == null) continue;
      getInputMap(WHEN_FOCUSED).put(key, id);
      getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(key, id);
      getActionMap()
          .put(
              id,
              new AbstractAction() {
                public void actionPerformed(java.awt.event.ActionEvent event) {
                  run.accept(id);
                }
              });
    }
  }
}
