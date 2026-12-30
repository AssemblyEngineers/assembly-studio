package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;

import java.awt.BorderLayout;
import javax.swing.Box;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.jspecify.annotations.Nullable;

final class NoteHandoff extends StudioPanel {
  private final WorkspaceView owner;
  private final AnnotationsPanel notes;
  private final Prose explanation = StudioKit.copy("");
  private final StudioKit.Command attach;
  private final Prose summary = Prose.of("", "text-primary");
  private @Nullable Annotation staged;

  NoteHandoff(WorkspaceView owner, AnnotationsPanel notes, Runnable showAgent) {
    super(new BorderLayout());
    this.owner = owner;
    this.notes = notes;
    summary.setName("noteSummary");
    var actions = owner.siteActions();
    actions.register(
        SiteAction.of(
                "studio.discuss-note",
                "Discuss selected annotation with agent",
                () -> {
                  staged = notes.selectedNote();
                  refresh();
                  showAgent.run();
                })
            .availableWhen(() -> notes.selectedNote() == null ? "Select a note first." : null));
    actions.register(
        SiteAction.of(
                "studio.attach-note",
                "Attach this note to the draft",
                () -> {
                  owner.run("agent.attach-annotation");
                  clear();
                })
            .availableWhen(this::unavailable));
    actions.register(
        SiteAction.of("studio.dismiss-note", "Dismiss note from agent pane", this::clear)
            .availableWhen(() -> staged == null ? "There is no note to dismiss." : null));
    attach = StudioKit.command(owner, "studio.attach-note", "Attach to draft", "annotation");
    var dismiss = StudioKit.command(owner, "studio.dismiss-note", "Dismiss", "close");
    StudioTheme.bg(this, "surface-raised");
    int pad = px("space-12");
    setBorder(Ui.pad(pad, pad, pad, pad));
    var text =
        new javax.swing.JScrollPane(summary) {
          @Override
          public java.awt.Dimension getPreferredSize() {
            int width = Math.max(px("dock-properties-min-width") - 2 * pad, getWidth());
            summary.setWidthHint(width - getVerticalScrollBar().getPreferredSize().width);
            return new java.awt.Dimension(
                width, Math.min(summary.getPreferredSize().height, px("row-height") * 3));
          }
        };
    text.setBorder(null);
    text.setHorizontalScrollBarPolicy(javax.swing.JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    StudioTheme.bg(text.getViewport(), "surface-raised");
    add(
        Ui.stack(
            px("space-6"),
            Ui.title("Discuss this note"),
            text,
            explanation,
            Ui.row(0, attach, Box.createHorizontalGlue(), dismiss)));
    setVisible(false);
  }

  private @Nullable String unavailable() {
    if (staged == null) return "Choose a note to discuss first.";
    if (!staged.equals(notes.selectedNote()))
      return "The note or selection changed. Choose the note again.";
    return owner.unavailableReason("agent.attach-annotation");
  }

  private void clear() {
    staged = null;
    setVisible(false);
  }

  void refresh() {
    if (staged == null) return;
    String label = AnnotationsPanel.copyText(staged);
    if (!summary.getText().equals(label)) {
      summary.setText(label);
      summary.setCaretPosition(0);
    }
    String reason = unavailable();
    var help =
        reason == null ? "Attach the note to your draft. You decide when to send it." : reason;
    if (!explanation.getText().equals(help)) explanation.setText(help);
    attach.refresh();
    setVisible(true);
  }
}
