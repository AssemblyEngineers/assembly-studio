package org.assemblyengine.studio.workspace.review;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.Scrollable;
import javax.swing.Timer;
import javax.swing.ToolTipManager;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.Availability;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.diff.TextDiff;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.FindingPlace;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.AddressList;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.assemblyengine.studio.workspace.findings.SeverityStyle;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.assemblyengine.studio.workspace.review.ProposedFileCheck.ReviewFindings;
import org.assemblyengine.studio.workspace.review.ProposedFileCheck.Standing;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Finish;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Presentation;
import org.jspecify.annotations.Nullable;

/// File choices and their status stay together. The editor owns the selected file's diff.
final class ProposalFiles extends StudioPanel {
  private final Prose applied = Prose.of("", "text-primary");
  private final Prose unreadBefore =
      Prose.small(
          "Studio couldn’t read the design before the agent’s change, so this shows the text difference.",
          "text-secondary");
  private final Prose savedAddresses = Prose.small("", "text-secondary");
  private final Prose fileHelp = Prose.small("", "text-secondary");
  private final Prose decisionHelp = Prose.small("", "text-primary");
  // Why the decision buttons are blocked, beside them: a disabled button takes no focus, so a
  // reason in its tooltip reaches only a pointer. A step that holds the buttons for a moment, as
  // each decision does, ends before the line would show, so it does not flash.
  private static final int BLOCKED_PAUSE_MILLIS = 600;
  private final Prose decisionBlocked = Prose.small("", "text-primary");
  private final Timer showBlocked =
      new Timer(BLOCKED_PAUSE_MILLIS, event -> decisionBlocked.setVisible(true));
  private final Prose conflictNote = Prose.of("", "text-primary");
  private final JButton openConflict;
  private final JPanel conflictCard;
  private @Nullable Path conflict;
  private final Prose cellResult = Prose.small("Cells pending a solve.", "text-primary");
  // Wraps: at the pane's narrowest the date and the file count do not fit on one line.
  private final Prose when = Prose.small("", "text-secondary");
  private final JLabel files = Ui.title("Files changed"),
      changesTitle = Ui.title("What changed"),
      remaining = Ui.small("", "text-secondary");
  private final Prose checked = Prose.small("", "text-primary");
  // How far through this review's files the builder is. The bar and its sentence say the same, so
  // the count reaches a screen reader and a reader who skips the bar.
  private final JProgressBar progress = new JProgressBar();
  private final JLabel decidedCount = Ui.small("", "text-secondary");
  private final JPanel progressRow = Ui.row(StudioTheme.px("space-8"), progress, decidedCount);
  // The step that has a stopped check run again, beside the line that says it stopped.
  private final JButton checkStep = Buttons.secondary("", Buttons.Height.COMPACT);
  private @Nullable String checkStepId;
  // The line and its step as one row of the footer. The step is in it only while there is one:
  // a column keeps the gap before a hidden child, which would push the footer over the list.
  private final JPanel checkBlock = Ui.column(0, checked);
  private final JPanel checkStepRow = Ui.row(0, checkStep);
  private final JLabel findingsTitle = Ui.title("Findings");
  private final JPanel findingRows = Ui.column(0);
  private List<Finding> findings = List.of();
  private final JPanel findingSection;
  // How many findings that stop a plan are in files the agent did not change, and the way to them.
  private final Prose elsewhere = Prose.small("", "text-primary");
  private final JButton showAll = Buttons.link("", Buttons.Height.COMPACT);
  private final JPanel elsewhereRow;
  // Why the list is not the check of the files as they are now, when it is not.
  private final Prose standingNote = Prose.small("", "text-secondary");
  private boolean known;
  // What keeping means while a finding stops a plan. Keep stays available: the files are the
  // builder's to keep, but it is no longer the step the pane recommends.
  private final Prose blocking = Prose.small("", "text-primary");
  // The sentence and the decision under it.
  private final JPanel decision;
  Consumer<Finding> findingActivated = finding -> {};
  BiConsumer<Diagnostic, FindingPlace> relatedActivated = (diagnostic, place) -> {};
  private final DefaultListModel<Review.FileDiff> rows = new DefaultListModel<>();
  private final JList<Review.FileDiff> list = new JList<>(rows);

  private record Counts(int added, int removed) {}

  private final Map<String, Counts> counts = new HashMap<>();
  private final JButton accept, reject, acceptAll, rejectAll;
  private final JButton closeUnchanged;
  private final JButton saveCopies;
  private final HeldKits heldKits;
  private final JButton undoKeep, redoKeep;
  private final JPanel fileActions, keptFileActions;
  private final JPanel comments = new StudioPanel(new BorderLayout());
  private final ActionContext actions;
  private Map<String, FileDecision> decisions = Map.of();
  private boolean changing;
  private @Nullable Review review;
  private Review.@Nullable FileDiff diffFile;
  private @Nullable JLabel diffSource;
  private @Nullable JComponent diff;
  Runnable selected = () -> {};
  Consumer<AddressChanges.Change> addressSelected = change -> {};
  private boolean reopened;
  private @Nullable String redoKeepPath;
  private final AddressList addresses = new AddressList();
  private List<AddressChanges.Change> displayedAddresses = List.of();

  ProposalFiles(ActionContext actions) {
    super(new BorderLayout());
    this.actions = actions;
    StudioTheme.bg(this, "surface-panel");
    int gap = StudioTheme.px("space-8");
    accept = action("proposal.accept-file", Buttons.secondary("Keep file", Buttons.Height.COMPACT));
    reject = action("proposal.reject-file", Buttons.quiet("Undo file…", Buttons.Height.COMPACT));
    undoKeep = keepAction(ProposalController.UNDO_KEEP, false);
    redoKeep = keepAction(ProposalController.REDO_KEEP, true);
    fileActions = new WrapRow(gap, accept, redoKeep, reject);
    keptFileActions = Ui.row(0, undoKeep);
    acceptAll = action("proposal.accept", Buttons.primary("Keep changes", Buttons.Height.COMPACT));
    rejectAll = action("proposal.reject", Buttons.quiet("Undo changes…", Buttons.Height.COMPACT));
    closeUnchanged =
        action(
            ProposalController.CLOSE_UNCHANGED,
            Buttons.primary(
                Actions.get(ProposalController.CLOSE_UNCHANGED).name(), Buttons.Height.COMPACT));
    saveCopies =
        action(
            ProposalController.SAVE_COPIES,
            Buttons.secondary(
                Actions.get(ProposalController.SAVE_COPIES).name(), Buttons.Height.COMPACT));
    heldKits = new HeldKits(saveCopies);
    heldKits.setName("agentHeldKits");
    addresses.onSelect(change -> addressSelected.accept(change));
    changesTitle.setName("agentChangesTitle");
    setupFileList();

    elsewhereRow = createElsewhereRow();
    findingSection = createFindingSection(gap);
    blocking.setName("agentKeepMeaning");
    blocking.setVisible(false);
    decisionHelp.setName("agentDecisionHelp");
    decisionBlocked.setName("agentDecisionBlocked");
    decisionBlocked.setVisible(false);
    showBlocked.setRepeats(false);
    decision =
        Ui.stack(
            gap,
            blocking,
            decisionHelp,
            decisionBlocked,
            new WrapRow(gap, acceptAll, rejectAll, closeUnchanged));
    setupCheckAction();

    conflictNote.setName("agentEditConflict");
    openConflict =
        action(
            "proposal.open-conflicting-file",
            Buttons.secondary("Open your edits", Buttons.Height.COMPACT));
    conflictCard = Ui.column(StudioTheme.px("space-4"), conflictNote, Ui.row(0, openConflict));
    conflictCard.setVisible(false);
    add(reviewPage(gap));
    add(decisionFooter(gap), BorderLayout.SOUTH);
  }

  private void setupFileList() {
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setName("proposalFiles");
    list.setFixedCellHeight(ListRows.height());
    list.setCellRenderer(new ChangeRow());
    ToolTipManager.sharedInstance().registerComponent(list);
    StudioTheme.bg(list, "surface-panel");
    list.addListSelectionListener(e -> {
      if (!changing && !e.getValueIsAdjusting()) selection();
    });
  }

  private JPanel createElsewhereRow() {
    elsewhere.setName("agentFindingsElsewhere");
    showAll.setName("agentFindingsAll");
    showAll.setText(Actions.get("view.findings").name());
    showAll.putClientProperty("studio.actionId", "view.findings");
    showAll.addActionListener(e -> actions.run("view.findings"));
    return Ui.stack(StudioTheme.px("space-4"), elsewhere, Ui.row(0, showAll));
  }

  private JPanel createFindingSection(int gap) {
    findingsTitle.setName("agentFindingsTitle");
    findingRows.setName("agentFindings");
    findingRows.setOpaque(false);
    standingNote.setName("agentFindingsStanding");
    var section = Ui.stack(gap, findingsTitle, standingNote, findingRows, elsewhereRow);
    section.setName("agentFindingSection");
    section.setOpaque(false);
    section.setVisible(false);
    return section;
  }

  private void setupCheckAction() {
    checkStep.setName("agentCheckStep");
    checkStepRow.setBorder(BorderFactory.createEmptyBorder(StudioTheme.px("space-4"), 0, 0, 0));
    checkStepRow.setAlignmentX(LEFT_ALIGNMENT);
    checkStep.addActionListener(e -> {
      if (checkStepId != null) actions.run(checkStepId);
    });
  }

  private JComponent reviewPage(int gap) {
    applied.setName("agentApplied");
    cellResult.setName("agentCellResult");
    cellResult.setVisible(false);
    fileHelp.setName("agentFileHelp");
    var fullList = new StudioPanel(new BorderLayout());
    fullList.setOpaque(false);
    fullList.add(list);
    var addressSection = Ui.column(gap, changesTitle, addresses);
    addressSection.setName("agentAddressSection");
    addressSection.setOpaque(false);
    addressSection.setVisible(false);
    savedAddresses.setVisible(false);
    unreadBefore.setName("agentBeforeUnavailable");
    unreadBefore.setVisible(false);
    var banner =
        new Banner(Banner.Kind.INFO, "", "Review decisions affect only local files.", null, null);
    // A stack, so the sections that are hidden, which is most of them most of the time, leave no
    // band of empty gaps between the ones that show.
    var page =
        Ui.stack(
            gap,
            Ui.title(ReviewPane.Source.AGENT.title()),
            heldKits,
            findingSection,
            conflictCard,
            addressSection,
            savedAddresses,
            unreadBefore,
            cellResult,
            applied,
            when,
            files,
            fullList,
            fileActions,
            keptFileActions,
            fileHelp,
            // With the page, not in the footer: it is the same for every review, and the footer
            // is for what this one needs decided.
            banner);
    var section = PaneContent.top(page);
    var main = new Page();
    main.add(section);
    var scroll =
        new JScrollPane(
            main, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.setBorder(null);
    StudioTheme.bg(scroll.getViewport(), "surface-panel");
    return scroll;
  }

  private JComponent decisionFooter(int gap) {
    comments.setOpaque(false);
    comments.setName("agentReviewComments");
    remaining.setName("agentRemaining");
    progress.setName("agentProgress");
    progress.setStringPainted(false);
    progress.getAccessibleContext().setAccessibleName("Review progress");
    decidedCount.setName("agentDecidedCount");
    var footer =
        Ui.stack(
            gap,
            Ui.row(gap, Ui.title("Your decision"), Box.createHorizontalGlue(), remaining),
            progressRow,
            checkBlock,
            comments,
            decision);
    footer.setName("agentDecision");
    return PaneContent.fill(footer);
  }

  void showComments(JComponent editor) {
    if (editor.getParent() != comments) comments.add(editor);
    editor.setVisible(true);
  }

  String decisionCaption(String actionId) {
    var button =
        switch (actionId) {
          case ProposalController.ACCEPT -> acceptAll;
          case ProposalController.REJECT -> rejectAll;
          default -> null;
        };
    return button != null && button.isVisible() ? button.getText() : "";
  }

  private JButton action(String id, JButton button) {
    button.setName(id);
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(e -> actions.run(id));
    return button;
  }

  private JButton keepAction(String id, boolean keeps) {
    var label = Actions.get(id).name();
    return action(
        id,
        keeps
            ? Buttons.secondary(label, Buttons.Height.COMPACT)
            : Buttons.quiet(label, Buttons.Height.COMPACT));
  }

  private final class ChangeRow extends StudioPanel implements ListCellRenderer<Review.FileDiff> {
    final JLabel name = Ui.label("", "text-primary"),
        state = Ui.small("", "text-secondary"),
        plus = Ui.small("", "success-text"),
        minus = Ui.small("", "danger-text");
    boolean selectedRow;
    private final int gap = StudioTheme.px("space-6");
    private String path = "";

    ChangeRow() {
      super(null);
      setOpaque(false);
      name.setFont(StudioTheme.font("code-small"));
      name.setIcon(Icons.get("design-file"));
      add(name);
      add(state);
      add(plus);
      add(minus);
    }

    public Component getListCellRendererComponent(
        JList<? extends Review.FileDiff> list,
        Review.FileDiff file,
        int index,
        boolean selected,
        boolean focus) {
      selectedRow = selected;
      path = file.path();
      var standing = rowStanding(file);
      state.setText(standing);
      getAccessibleContext()
          .setAccessibleName(standing.isEmpty() ? file.path() : file.path() + ", " + standing);
      var delta = counts.get(file.path());
      plus.setText(delta == null || delta.added() == 0 ? "" : "+" + delta.added());
      minus.setText(delta == null || delta.removed() == 0 ? "" : "−" + delta.removed());
      // A detached renderer can outlive a theme switch in the list that uses it.
      name.setForeground(StudioTheme.color("text-primary"));
      state.setForeground(StudioTheme.color("text-secondary"));
      plus.setForeground(StudioTheme.color("success-text"));
      minus.setForeground(StudioTheme.color("danger-text"));
      setToolTipText(file.path());
      // Lists reuse the same renderer, including when the dock has no display peer.
      setBounds(0, 0, Math.max(list.getWidth(), 1), ListRows.height());
      doLayout();
      return this;
    }

    // The same four labels paint every row. Measure their current strings, not the previous
    // row's layout cache, so a decision or a negative count cannot be clipped away.
    @Override
    public void doLayout() {
      int right = place(minus, getWidth() - gap);
      right = place(plus, right);
      right = place(state, right);
      int width = Math.max(0, right - gap);
      name.setText(visiblePath(width));
      name.setBounds(gap, 0, width, getHeight());
    }

    private String visiblePath(int width) {
      int slash = path.lastIndexOf('/');
      if (slash < 0) return path;
      var insets = name.getInsets();
      int room =
          width
              - insets.left
              - insets.right
              - name.getIcon().getIconWidth()
              - name.getIconTextGap();
      var metrics = name.getFontMetrics(name.getFont());
      if (metrics.stringWidth(path) <= room) return path;
      // Folders nearest the file help distinguish matching names. Keep those that fit after
      // reserving room for the file name. The tooltip and accessible name carry the full path.
      var shown = path.substring(slash + 1);
      while (slash >= 0) {
        var suffix = "…" + path.substring(slash);
        if (metrics.stringWidth(suffix) > room) break;
        shown = suffix;
        slash = path.lastIndexOf('/', slash - 1);
      }
      return shown;
    }

    private int place(JLabel label, int right) {
      int width = label.getPreferredSize().width;
      label.setBounds(right - width, 0, width, getHeight());
      return width == 0 ? right : right - width - gap;
    }

    @Override
    public Dimension getPreferredSize() {
      return new Dimension(
          name.getPreferredSize().width
              + state.getPreferredSize().width
              + plus.getPreferredSize().width
              + minus.getPreferredSize().width
              + 5 * gap,
          ListRows.height());
    }

    @Override
    protected void paintComponent(Graphics g) {
      if (selectedRow) ListRows.paintSelection(g, getWidth(), getHeight(), false);
      super.paintComponent(g);
    }
  }

  private String rowStanding(Review.FileDiff file) {
    return switch (decisions.get(file.path())) {
      case KEPT -> "Kept";
      case UNDONE -> "Undone";
      case null ->
          switch (file.kind()) {
            case ADDED -> "Added";
            case DELETED -> "Removed";
            case CHANGED -> file.text() || file.lost() ? "" : "Non-text file";
          };
    };
  }

  /// The page of the pane: it takes the pane's width, so wrapped sentences get a width to wrap in.
  private static final class Page extends StudioPanel implements Scrollable {
    Page() {
      super(new BorderLayout());
      setOpaque(false);
    }

    public Dimension getPreferredScrollableViewportSize() {
      return getPreferredSize();
    }

    public boolean getScrollableTracksViewportWidth() {
      return true;
    }

    public boolean getScrollableTracksViewportHeight() {
      return false;
    }

    public int getScrollableUnitIncrement(Rectangle bounds, int orientation, int direction) {
      return ListRows.height();
    }

    public int getScrollableBlockIncrement(Rectangle bounds, int orientation, int direction) {
      return Math.max(ListRows.height(), bounds.height - ListRows.height());
    }
  }

  private static String files(int n) {
    return n + (n == 1 ? " file" : " files");
  }

  void showReview(
      Review next,
      int saved,
      Presentation shown,
      String check,
      @Nullable String checkAction,
      boolean cellsPending) {
    boolean newReview = review == null || next.checkpoint() != review.checkpoint();
    var selectedFile = list.getSelectedValue();
    String path = newReview || selectedFile == null ? null : selectedFile.path();
    if (newReview) diffFile = null;
    boolean filesChanged = newReview || review == null || !review.files().equals(next.files());
    review = next;
    decisions = shown.files();
    reopened = shown.reopened();
    changing = true;
    try {
      if (filesChanged) replaceFileRows(next.files(), path);
      else list.repaint();
    } finally {
      changing = false;
    }
    showReviewSummary(next, saved, cellsPending);
    if (newReview) {
      setAddresses(List.of());
      forgetFindings();
    }
    showDecisionScope(shown.finishAdvice());
    if (closeUnchanged.isVisible()) showCheck("", null);
    else showCheck(check, checkAction);
    selection();
  }

  private void replaceFileRows(List<Review.FileDiff> files, @Nullable String selectedPath) {
    rows.clear();
    counts.clear();
    int selectedIndex = 0;
    for (var file : files) {
      if (file.path().equals(selectedPath)) selectedIndex = rows.size();
      rows.addElement(file);
      if (file.text()) {
        var delta =
            TextDiff.of(
                file.before() == null ? "" : file.before(),
                file.after() == null ? "" : file.after());
        counts.put(file.path(), new Counts(delta.added(), delta.removed()));
      }
    }
    if (!rows.isEmpty()) list.setSelectedIndex(selectedIndex);
  }

  private void showReviewSummary(Review next, int saved, boolean cellsPending) {
    applied.setText(reopened ? savedReviewSummary(next) : agentTurnSummary(next));
    cellResult.setVisible(cellsPending);
    when.setText(
        "Checkpoint saved "
            + Dates.format(next.created())
            + " · "
            + saved
            + " local design "
            + (saved == 1 ? "file" : "files"));
    files.setText((reopened ? "Files in this review  " : "Files changed  ") + rows.size());
    list.getAccessibleContext()
        .setAccessibleName(reopened ? "Files in the saved review" : "Changed files");
  }

  private static String agentTurnSummary(Review review) {
    String summary = "Checkpoint " + review.checkpoint() + " keeps the files from before the turn.";
    return ReviewPane.withReferences(
        review.files().isEmpty() ? summary : "The agent made these changes on disk. " + summary,
        review);
  }

  private static String savedReviewSummary(Review review) {
    String summary =
        "These changes were undone. This review shows the saved changes you previously kept.";
    var inputs = review.compared().referencedData();
    if (inputs.isEmpty()) return summary;
    String paths = String.join(", ", new TreeSet<>(inputs.keySet()));
    return summary + "\nThe saved design uses " + paths + ". Those existing files stay in place.";
  }

  private void showDecisionScope(String finishAdvice) {
    // Only show() comes here, after it has set the review.
    var review = Objects.requireNonNull(this.review);
    var held = review.compared().unrestored();
    heldKits.show(
        held,
        "Undo changes",
        "Undo " + DesignHistory.acceptanceTitle(Proposal.AcceptanceKind.AGENT),
        reopened ? review.files().size() : 0);
    var pending = pending();
    int undecided = pending.size();
    var finish = reopened ? null : ReviewDecisions.finish(pending, decisions, !held.isEmpty());
    remaining.setText(files(undecided) + " to decide");
    remaining.setVisible(!reopened && finish == null);
    showProgress(rows.size() - undecided, rows.size(), !reopened && finish == null);
    rejectAll.setText(reopened ? "Undo changes" : "Undo changes…");
    acceptAll.setVisible(finish != Finish.UNCHANGED);
    rejectAll.setVisible(finish == null || finish == Finish.UNRESTORED);
    closeUnchanged.setVisible(finish == Finish.UNCHANGED);
    // A reopened review has no Send back command. Keep the draft in the shared comment editor.
    comments.setVisible(!reopened);
    String help = "";
    if (reopened)
      help =
          "Keep changes puts back all the saved changes in this review. It can also bring back"
              + " unsaved edits undone at the same time. "
              + (held.isEmpty()
                  ? "Undo changes closes this review and leaves your files and open edits as they"
                      + " are."
                  : "Undo changes puts back the kits it can and closes this review once none is"
                      + " missing.");
    else if (finish == Finish.UNCHANGED)
      help = "The saved files match the checkpoint. You can close this review and keep working.";
    else if (finish == Finish.UNRESTORED)
      help =
          "The checkpoint has files that Studio couldn’t put back. Clear what is in their way and"
              + " choose Undo changes, or choose Keep changes to close this review without them.";
    else if (finish == Finish.KEPT)
      help =
          "Keep changes records the kept versions shown here. Save or undo any open edits to those"
              + " files first.";
    else if (undecided < rows.size())
      help = "Keep changes and Undo changes apply only to files still to decide.";
    if (!finishAdvice.isEmpty()) help = finishAdvice + "\n" + help;
    decisionHelp.setText(help);
    decisionHelp.setVisible(!help.isEmpty());
  }

  private void showProgress(int decided, int total, boolean deciding) {
    progress.setMaximum(total);
    progress.setValue(decided);
    progress
        .getAccessibleContext()
        .setAccessibleDescription(decided + " of " + files(total) + " decided");
    // The heading row already says how many files are left, so the bar's own line stays short.
    decidedCount.setText(decided + " of " + total + " decided");
    // One file has nothing to measure progress against. Its own Keep and Undo say enough.
    progressRow.setVisible(deciding && total > 1);
  }

  private void showCheck(String check, @Nullable String checkAction) {
    checked.setText(check);
    checkBlock.setVisible(!check.isBlank() || checkAction != null);
    checkStepId = checkAction;
    checkStep.putClientProperty("studio.actionId", checkAction);
    if (checkAction != null) checkStep.setText(Actions.get(checkAction).name());
    if ((checkAction != null) != (checkStepRow.getParent() == checkBlock)) {
      if (checkAction != null) checkBlock.add(checkStepRow);
      else checkBlock.remove(checkStepRow);
      checkBlock.revalidate();
    }
  }

  static final String STALE_NOTE =
      "The check is not current. These are what it last found: some may already be fixed, and"
          + " there may be others.";
  static final String HELD_NOTE =
      "Findings are unavailable for this saved review. The engine checks the files in use.";

  void setFindings(List<Finding> inFiles, long elsewhereStopping, Standing standing) {
    setFindings(new ReviewFindings(inFiles, elsewhereStopping, 0), standing);
  }

  /// Lists what the check found in the changed files, each with its code, message and places, and
  /// counts the findings that stop a plan in files the agent did not change. A change in one file
  /// can break another.
  ///
  /// While any finding here or there stops a plan, Keep changes is no longer the pane's main action
  /// and the footer says what keeping does. It stays available: the decision is the builder's.
  ///
  /// While the check is not current the pane holds what it last knew: the list, the sentence and
  /// where Keep stands do not fall back to a clean review because a check is running or has
  /// stopped. Until the first check of a review is current, Keep is not the main action. A held
  /// review shows no findings and says they are left out.
  void setFindings(ReviewFindings reviewed, Standing standing) {
    if (standing == Standing.STALE) {
      // Nothing known is thrown away and nothing unknown is claimed.
      standingNote.setText(STALE_NOTE);
      standingNote.setVisible(known && findingSection.isVisible());
      revalidate();
      repaint();
      return;
    }
    boolean held = standing == Standing.HELD;
    var next = held ? List.<Finding>of() : reviewed.inFiles();
    long stoppingElsewhere = held ? 0 : reviewed.outsideOnly();
    known = !held;
    if (!findings.equals(next)) {
      findings = next;
      findingRows.removeAll();
      for (var finding : findings) {
        if (findingRows.getComponentCount() > 0)
          findingRows.add(Box.createVerticalStrut(StudioTheme.px("space-4")));
        var row = row(finding);
        row.setAlignmentX(LEFT_ALIGNMENT);
        findingRows.add(row);
      }
    }
    // A pending solve is listed but is not a finding, so the heading does not count it.
    long counted =
        findings.stream()
            .filter(finding -> !Findings.NEEDS_SOLVE.equals(finding.severity()))
            .count();
    findingsTitle.setText(held ? "Findings" : "Findings  " + counted);
    findingRows.setVisible(!findings.isEmpty());
    standingNote.setText(held ? HELD_NOTE : "");
    standingNote.setVisible(held);
    elsewhere.setText(elsewhereText(stoppingElsewhere, held ? 0 : reviewed.sharedStopping()));
    elsewhereRow.setVisible(!elsewhere.getText().isEmpty());
    var why = Availability.of(actions, "view.findings").reason();
    Buttons.block(showAll, why);
    findingSection.setVisible(held || !findings.isEmpty() || stoppingElsewhere > 0);
    long stopping = findings.stream().filter(Finding::stopsPlan).count();
    // Keep is the pane's main action only once a current check has found nothing that stops a
    // plan. Before the first check is in, nothing is known, and nothing is recommended.
    Buttons.main(acceptAll, known && stopping + stoppingElsewhere == 0);
    blocking.setText(keepMeaning(stopping, stoppingElsewhere));
    blocking.setVisible(acceptAll.isVisible() && stopping + stoppingElsewhere > 0);
    revalidate();
    repaint();
  }

  /// Forgets the findings of the review before, for a new one that nothing is known of yet.
  private void forgetFindings() {
    setFindings(List.of(), 0, Standing.CURRENT);
    known = false;
    // No check of this review is in yet, so nothing recommends keeping it.
    Buttons.main(acceptAll, false);
  }

  /// How many findings outside the changed files stop a plan: in other files, or of the site as a
  /// whole.
  static String elsewhereText(long stopping) {
    if (stopping == 0) return "";
    return stopping == 1
        ? "1 more outside these files stops a plan."
        : stopping + " more outside these files stop a plan.";
  }

  private static String elsewhereText(long outsideOnly, long shared) {
    var additional = elsewhereText(outsideOnly);
    if (shared == 0) return additional;
    var linked =
        shared == 1
            ? "1 finding here also points outside these files."
            : shared + " findings here also point outside these files.";
    return additional.isEmpty() ? linked : linked + " " + additional;
  }

  /// One finding as the Findings pane words it: its severity, code and place on a line that opens
  /// it in its file, and its message under that, on as many lines as it takes.
  private JComponent row(Finding finding) {
    var facts =
        finding.code().isBlank() ? finding.place() : finding.code() + " · " + finding.place();
    var open = Buttons.link(facts, Buttons.Height.COMPACT);
    open.setName("agentFinding");
    open.setIcon(
        Icons.get(
            SeverityStyle.iconName(finding),
            StudioTheme.px("icon-md"),
            SeverityStyle.textToken(finding)));
    open.setIconTextGap(StudioTheme.px("space-6"));
    open.setToolTipText("Open " + finding.place());
    var title = FindingCopy.title(finding);
    open.getAccessibleContext().setAccessibleName(title + " · " + facts);
    open.setActionCommand("finding.go-to-source");
    open.addActionListener(event -> findingActivated.accept(finding));
    var message = Prose.of(title, "text-primary");
    message.setName("agentFindingMessage");
    // Under the code, clear of the severity icon, as the Findings pane sets a message.
    message.setBorder(
        BorderFactory.createEmptyBorder(
            0,
            open.getInsets().left + StudioTheme.px("icon-md") + StudioTheme.px("space-6"),
            0,
            0));
    message.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent event) {
            findingActivated.accept(finding);
          }
        });
    var parts = new ArrayList<JComponent>();
    parts.add(Ui.row(0, open));
    parts.add(message);
    var diagnostic = finding.diagnostic();
    if (diagnostic != null) addPlaces(parts, diagnostic);
    return Ui.column(0, parts.toArray(JComponent[]::new));
  }

  private void addPlaces(List<JComponent> parts, Diagnostic diagnostic) {
    if (!diagnostic.primaryLabel().isBlank())
      parts.add(Prose.small(diagnostic.primaryLabel(), "text-secondary"));
    for (var place : diagnostic.related()) {
      if (!place.confirmed()) continue;
      var label = Prose.small(place.label(), "text-secondary");
      label.setName("agentFindingRelatedLabel");
      parts.add(label);
      var range = place.range();
      var location =
          SitePath.slashed(place.file()) + ":" + (range.line() + 1) + ":" + (range.start() + 1);
      var open = Buttons.link(location, Buttons.Height.COMPACT);
      open.setName("agentFindingRelated");
      open.setActionCommand("finding.go-to-source");
      open.setToolTipText("Open " + location);
      open.getAccessibleContext().setAccessibleName(place.label() + " · " + location);
      open.addActionListener(event -> relatedActivated.accept(diagnostic, place));
      parts.add(Ui.row(0, open));
    }
  }

  /// What keeping the changes means while findings stop a plan, in the changed files or in others,
  /// or nothing when none does.
  static String keepMeaning(long here, long elsewhere) {
    long all = here + elsewhere;
    if (all == 0) return "";
    String lead;
    if (elsewhere == 0)
      lead =
          here == 1
              ? "1 finding in these files stops a plan."
              : here + " findings in these files stop a plan.";
    else if (here == 0)
      lead =
          elsewhere == 1
              ? "1 finding outside these files stops a plan."
              : elsewhere + " findings outside these files stop a plan.";
    else
      lead =
          (here == 1 ? "1 finding in these files and " : here + " findings in these files and ")
              + elsewhere
              + " outside them stop a plan.";
    return lead
        + " You can still keep the changes. Fix "
        + (all == 1 ? "the finding" : "the findings")
        + " before planning the site.";
  }

  /// Lists the changes by address above the files. They arrive after the review, when the engine
  /// has checked the changed files, and the list keeps the reviewer's place when they do.
  void setAddresses(List<AddressChanges.Change> changes) {
    if (displayedAddresses.equals(changes)) return;
    displayedAddresses = changes;
    addresses.setChanges(changes);
    if (addresses.selected() == null) {
      for (var change : changes) {
        if (change.before().isPresent() || change.after().isPresent()) {
          addresses.selectQuietly(change);
          break;
        }
      }
    }
    changesTitle.setText("What changed  " + changes.size());
    addresses.getParent().setVisible(!changes.isEmpty());
    revalidate();
  }

  private void selection() {
    var file = list.getSelectedValue();
    // A choice can change the standing of the same comparison. Keep its scroll position.
    if (!Objects.equals(diffFile, file)) {
      cancelFilePresses();
      diffFile = file;
      diffSource = null;
      diff = file == null ? null : comparison(file);
    }
    if (file != null)
      // A selected row comes from the review on screen, and building its diff made the label.
      Objects.requireNonNull(diffSource)
          .setText(
              "Checkpoint "
                  + Objects.requireNonNull(review).checkpoint()
                  + " compared with "
                  + comparedTo(file));
    refreshActions();
    selected.run();
  }

  /// A delayed release belongs to the row and pane that received the press.
  void cancelFilePresses() {
    for (var button : List.of(accept, reject, undoKeep, redoKeep)) Buttons.cancelPress(button);
  }

  private String fileHelp(Review.FileDiff file, boolean keepUndone) {
    if (reopened) return "Select a file to inspect its saved change.";
    if (keepUndone)
      return "This file needs review again. " + diskStatus(file) + " " + undoFileHelp(file);
    return switch (decisions.get(file.path())) {
      case KEPT ->
          "Undo keep clears your decision. You’ll need to review this file again. "
              + diskStatus(file);
      case UNDONE -> "You undid this change. The comparison shows the agent’s saved change.";
      case null ->
          switch (file.kind()) {
            case ADDED -> "Keep leaves the new file in place. Undo removes it.";
            case DELETED -> "Keep leaves the file deleted. Undo brings back the checkpoint copy.";
            case CHANGED ->
                "Keep leaves the saved file in place. Undo restores the checkpoint copy.";
          };
    };
  }

  private static String diskStatus(Review.FileDiff file) {
    return switch (file.kind()) {
      case ADDED -> "The new file stays on disk.";
      case DELETED -> "The file stays deleted.";
      case CHANGED -> "The saved file stays unchanged.";
    };
  }

  private static String undoFileHelp(Review.FileDiff file) {
    return switch (file.kind()) {
      case ADDED -> "Undo file removes the new file.";
      case CHANGED, DELETED -> "Undo file restores the checkpoint copy.";
    };
  }

  private String comparedTo(Review.FileDiff file) {
    if (reopened) return "the saved change you previously kept";
    return switch (decisions.get(file.path())) {
      case KEPT -> "the change you kept";
      case UNDONE -> "the saved change you undid";
      case null -> "the agent’s saved change";
    };
  }

  private JComponent comparison(Review.FileDiff file) {
    var panel = new StudioPanel(new BorderLayout());
    StudioTheme.bg(panel, "surface-editor");
    var path = Prose.mono(file.path(), "text-primary");
    path.setFont(StudioTheme.font("ui-title"));
    path.setFocusable(false);
    path.setToolTipText(file.path());
    diffSource = Ui.small("", "text-secondary");
    panel.add(
        PaneContent.header(Ui.stack(StudioTheme.px("space-4"), path, diffSource)),
        BorderLayout.NORTH);
    panel.add(
        file.text()
            ? new DiffView(file.path(), file.before(), file.after())
            : PaneContent.top(
                Prose.of("This file cannot be compared line by line.", "text-secondary")));
    return panel;
  }

  void reviewNotices(@Nullable Path conflict, boolean beforeUnavailable) {
    this.conflict = conflict;
    unreadBefore.setVisible(beforeUnavailable);
    conflictCard.setVisible(conflict != null);
    savedAddresses.setVisible(conflict != null && !savedAddresses.getText().isEmpty());
    if (conflict != null)
      conflictNote.setText(
          "You changed "
              + conflict
              + " while the agent was working."
              + " Your edits are still open. This comparison shows what the agent saved.");
    refreshActions();
  }

  void savedAddressesNote(String text) {
    savedAddresses.setText(text);
    savedAddresses.setVisible(conflict != null && !text.isEmpty());
  }

  void clear() {
    if (review == null) return;
    cancelFilePresses();
    changing = true;
    try {
      rows.clear();
      counts.clear();
      decisions = Map.of();
      redoKeepPath = null;
      review = null;
      diffFile = null;
      diffSource = null;
      diff = null;
      forgetFindings();
      reviewNotices(null, false);
    } finally {
      changing = false;
    }
  }

  void refreshActions() {
    var row = selectedRow();
    for (var button : List.of(accept, reject)) {
      var why = unavailableReason(button);
      Buttons.block(button, why);
      describeFileAction(button, row, why);
    }
    for (var b : List.of(acceptAll, rejectAll, openConflict, closeUnchanged, saveCopies)) {
      Buttons.block(b, unavailableReason(b));
    }
    showDecisionBlocked();
    refreshFileActions(row);
  }

  private void showDecisionBlocked() {
    var reasons = new LinkedHashSet<String>();
    for (var button : List.of(acceptAll, rejectAll, closeUnchanged)) {
      var why = button.isVisible() ? unavailableReason(button) : null;
      if (why != null) reasons.add(why);
    }
    var text = String.join("\n", reasons);
    if (!text.equals(decisionBlocked.getText())) decisionBlocked.setText(text);
    if (text.isEmpty()) {
      showBlocked.stop();
      decisionBlocked.setVisible(false);
    } else if (!decisionBlocked.isVisible() && !showBlocked.isRunning()) {
      showBlocked.start();
    }
  }

  void redoKeepPath(@Nullable String path) {
    redoKeepPath = path;
  }

  private void refreshFileActions(Review.@Nullable FileDiff row) {
    boolean kept = row != null && !reopened && decisions.get(row.path()) == FileDecision.KEPT;
    boolean pending = !reopened && ReviewDecisions.isPending(row, decisions);
    // Redo can be temporarily unavailable while the file still needs review again.
    boolean keepUndone = row != null && pending && row.path().equals(redoKeepPath);
    refreshKeepAction(undoKeep, row, kept);
    refreshKeepAction(redoKeep, row, keepUndone);
    accept.setVisible(pending && !redoKeep.isVisible());
    reject.setVisible(pending);
    fileActions.setVisible(pending);
    keptFileActions.setVisible(kept);
    fileHelp.setVisible(row != null);
    if (row != null) {
      var help = fileHelp(row, keepUndone);
      if (!help.equals(fileHelp.getText())) fileHelp.setText(help);
    }
  }

  private void refreshKeepAction(JButton button, Review.@Nullable FileDiff row, boolean applies) {
    var why = unavailableReason(button);
    if (why != null || !applies) Buttons.cancelPress(button);
    Buttons.block(button, why);
    button.setVisible(applies && (why == null || button == undoKeep));
    describeFileAction(button, row, why);
  }

  private @Nullable String unavailableReason(JButton button) {
    return Availability.of(actions, (String) button.getClientProperty("studio.actionId")).reason();
  }

  private static void describeFileAction(
      JButton button, Review.@Nullable FileDiff row, @Nullable String why) {
    var name = button.getText();
    var description = why;
    if (row != null) {
      name = name.replace("…", "") + " for " + row.path();
      description = why == null ? row.path() : why + "\n" + row.path();
    }
    button.setToolTipText(why == null ? name : why);
    button.getAccessibleContext().setAccessibleName(name);
    button.getAccessibleContext().setAccessibleDescription(description);
  }

  List<Review.FileDiff> pending() {
    return ReviewDecisions.pendingFiles(review, decisions);
  }

  @Nullable String selectedPath() {
    var file = selectedRow();
    return file == null ? null : file.path();
  }

  Review.@Nullable FileDiff selectedFile() {
    var f = selectedRow();
    return ReviewDecisions.isPending(f, decisions) ? f : null;
  }

  Review.@Nullable FileDiff selectedRow() {
    return list.getSelectedValue();
  }

  AddressList addresses() {
    return addresses;
  }

  @Nullable JComponent diff() {
    return diff;
  }
}
