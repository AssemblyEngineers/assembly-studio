package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Rectangle;
import java.util.List;
import java.util.Map;
import javax.swing.Box;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.Scrollable;
import javax.swing.ToolTipManager;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.diff.TextDiff;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.findings.Findings.Finding;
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
import org.assemblyengine.studio.workspace.ProposedFileCheck.Standing;

/// File choices and their status stay together. The editor owns the selected file's diff.
final class ProposalFiles extends StudioPanel {
  private final Prose applied = Prose.of("", "text-primary");
  private final Prose unreadBefore =
      Prose.small(
          "Studio couldn’t read the design before the agent’s change, so this shows the text difference.",
          "text-secondary");
  private final Prose savedAddresses = Prose.small("", "text-secondary");
  private final Prose conflictNote = Prose.of("", "text-primary");
  private final JButton openConflict;
  private final JPanel conflictCard;
  private java.nio.file.Path conflict;
  private final Prose cellResult = Prose.small("Cells pending a solve.", "text-primary");
  private final JLabel when = Ui.small("", "text-secondary"),
      files = Ui.title("Files changed"),
      changesTitle = Ui.title("What changed"),
      remaining = Ui.small("", "text-secondary");
  private final Prose checked = Prose.small("", "text-primary");
  // The step that has a stopped check run again, beside the line that says it stopped.
  private final JButton checkStep = Buttons.secondary("", Buttons.Height.COMPACT);
  private String checkStepId;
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
  private long stoppingElsewhere;
  private boolean known;
  // What keeping means while a finding stops a plan. Keep stays available: the files are the
  // builder's to keep, but it is no longer the step the pane recommends.
  private final Prose blocking = Prose.small("", "text-primary");
  // The sentence and the decision under it.
  private final JPanel decision;
  java.util.function.Consumer<Finding> findingActivated = finding -> {};
  private final DefaultListModel<Review.FileDiff> rows = new DefaultListModel<>();
  private final JList<Review.FileDiff> list = new JList<>(rows);

  private record Counts(int added, int removed) {}

  private final Map<String, Counts> counts = new java.util.HashMap<>();
  private final JButton accept, reject, acceptAll, rejectAll;
  private final JPanel comments = new StudioPanel(new BorderLayout());
  private final ActionContext actions;
  private Map<String, FileDecision> decisions = Map.of();
  private boolean changing;
  private Review review;
  private Review.FileDiff diffFile;
  private JComponent diff;
  Runnable selected = () -> {};
  java.util.function.Consumer<AddressChanges.Change> addressSelected = change -> {};
  private boolean reopened;
  private final AddressList addresses = new AddressList();
  private List<AddressChanges.Change> displayedAddresses = List.of();

  ProposalFiles(ActionContext actions) {
    super(new BorderLayout());
    this.actions = actions;
    StudioTheme.bg(this, "surface-panel");
    int gap = StudioTheme.px("space-8");
    accept = action("proposal.accept-file", Buttons.secondary("Keep file", Buttons.Height.COMPACT));
    reject = action("proposal.reject-file", Buttons.quiet("Undo file…", Buttons.Height.COMPACT));
    acceptAll = action("proposal.accept", Buttons.primary("Keep changes", Buttons.Height.COMPACT));
    rejectAll = action("proposal.reject", Buttons.quiet("Undo changes…", Buttons.Height.COMPACT));
    addresses.onSelect(change -> addressSelected.accept(change));
    changesTitle.setName("agentChangesTitle");
    setupFileList();

    elsewhereRow = createElsewhereRow();
    findingSection = createFindingSection(gap);
    blocking.setName("agentKeepMeaning");
    blocking.setVisible(false);
    decision = Ui.stack(gap, blocking, Ui.row(gap, acceptAll, rejectAll));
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
    list.getAccessibleContext().setAccessibleName("Changed design files");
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
    checkStepRow.setBorder(
        javax.swing.BorderFactory.createEmptyBorder(StudioTheme.px("space-4"), 0, 0, 0));
    checkStepRow.setAlignmentX(LEFT_ALIGNMENT);
    checkStep.addActionListener(e -> {
      if (checkStepId != null) actions.run(checkStepId);
    });
  }

  private JComponent reviewPage(int gap) {
    applied.setName("agentApplied");
    cellResult.setName("agentCellResult");
    cellResult.setVisible(false);
    var actionsRow = Ui.row(gap, accept, reject);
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
        new Banner(
            Banner.Kind.INFO,
            "",
            "Keep and Undo change only local files. Nothing changes in the world.",
            null,
            null);
    // A stack, so the sections that are hidden, which is most of them most of the time, leave no
    // band of empty gaps between the ones that show.
    var page =
        Ui.stack(
            gap,
            Ui.title(ReviewPane.Source.AGENT.title()),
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
            actionsRow,
            Prose.small(
                "Keep leaves this file as the agent wrote it. Undo puts it back as the checkpoint"
                    + " had it, or removes it if the agent added it.",
                "text-secondary"),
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
    var footer =
        Ui.column(
            gap,
            Ui.row(gap, Ui.title("Your decision"), Box.createHorizontalGlue(), remaining),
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

  private JButton action(String id, JButton button) {
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(e -> actions.run(id));
    return button;
  }

  private final class ChangeRow extends StudioPanel implements ListCellRenderer<Review.FileDiff> {
    final JLabel name = Ui.label("", "text-primary"),
        state = Ui.small("", "text-secondary"),
        plus = Ui.small("", "success-text"),
        minus = Ui.small("", "danger-text");
    boolean selectedRow;
    private final int gap = StudioTheme.px("space-6");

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
      name.setText(file.path());
      state.setText(
          switch (decisions.get(file.path())) {
            case KEPT -> "Kept";
            case UNDONE -> "Undone";
            case null -> file.text() ? "" : "Non-text file";
          });
      var delta = counts.get(file.path());
      plus.setText(delta == null || delta.added() == 0 ? "" : "+" + delta.added());
      minus.setText(delta == null || delta.removed() == 0 ? "" : "−" + delta.removed());
      setToolTipText(file.path());
      // Lists reuse the same renderer, including when the dock has no display peer.
      setBounds(0, 0, Math.max(list.getWidth(), 1), ListRows.height());
      doLayout();
      return this;
    }

    // The same four labels paint every row. Measure their current strings, not the previous
    // row's layout cache, so an Accepted state or a negative count cannot be clipped away.
    @Override
    public void doLayout() {
      int right = place(minus, getWidth() - gap);
      right = place(plus, right);
      right = place(state, right);
      name.setBounds(gap, 0, Math.max(0, right - gap), getHeight());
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
      Map<String, FileDecision> states,
      String check,
      String checkAction,
      boolean reopened,
      boolean cellsPending) {
    boolean newReview = review == null || next.checkpoint() != review.checkpoint();
    var selectedFile = list.getSelectedValue();
    String path = newReview || selectedFile == null ? null : selectedFile.path();
    if (newReview) diffFile = null;
    boolean filesChanged = newReview || !review.files().equals(next.files());
    review = next;
    decisions = Map.copyOf(states);
    this.reopened = reopened;
    changing = true;
    try {
      if (filesChanged) replaceFileRows(next.files(), path);
      else list.repaint();
    } finally {
      changing = false;
    }
    showReviewSummary(next, saved, reopened, cellsPending);
    if (newReview) {
      setAddresses(List.of());
      forgetFindings();
    }
    remaining.setText(files(pending().size()) + " to decide");
    showCheck(check, checkAction);
    selection();
  }

  private void replaceFileRows(List<Review.FileDiff> files, String selectedPath) {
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

  private void showReviewSummary(Review next, int saved, boolean reopened, boolean cellsPending) {
    applied.setText(
        ReviewPane.withReferences(
            reopened
                ? "Not in your files now. Keep changes puts them back."
                : "The agent saved these changes on disk. Checkpoint "
                    + next.checkpoint()
                    + " keeps the files from before the turn.",
            next));
    cellResult.setVisible(cellsPending);
    when.setText(
        "Saved "
            + Dates.format(next.created())
            + " · "
            + saved
            + " local design "
            + (saved == 1 ? "file" : "files"));
    files.setText("Files changed  " + rows.size());
  }

  private void showCheck(String check, String checkAction) {
    checked.setText(check);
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
      "Findings are left out. These changes are not in your files now, so they are not checked.";

  /// Lists what the check found in the changed files, each with its code, message and place, and
  /// counts the findings that stop a plan in files the agent did not change: a change in one file
  /// can break another.
  ///
  /// While any finding here or there stops a plan, Keep changes is no longer the pane's main action
  /// and the footer says what keeping does. It stays available: the decision is the builder's.
  ///
  /// While the check is not current the pane holds what it last knew: the list, the sentence and
  /// where Keep stands do not fall back to a clean review because a check is running or has
  /// stopped. Until the first check of a review is current, Keep is not the main action. A held
  /// review shows no findings and says they are left out.
  ///
  /// @param inFiles the findings in the changed files, from a current check
  /// @param elsewhereStopping how many findings in other files stop a plan, from a current check
  void setFindings(List<Finding> inFiles, long elsewhereStopping, Standing standing) {
    if (standing == Standing.STALE) {
      // Nothing known is thrown away and nothing unknown is claimed.
      standingNote.setText(STALE_NOTE);
      standingNote.setVisible(known && findingSection.isVisible());
      revalidate();
      repaint();
      return;
    }
    boolean held = standing == Standing.HELD;
    var next = held ? List.<Finding>of() : inFiles;
    stoppingElsewhere = held ? 0 : elsewhereStopping;
    known = !held;
    if (!findings.equals(next)) {
      findings = List.copyOf(next);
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
    elsewhere.setText(elsewhereText(stoppingElsewhere));
    elsewhereRow.setVisible(stoppingElsewhere > 0);
    var why = actions.unavailableReason("view.findings");
    showAll.setEnabled(why == null);
    showAll.setToolTipText(why);
    findingSection.setVisible(held || !findings.isEmpty() || stoppingElsewhere > 0);
    long stopping = findings.stream().filter(Finding::isError).count();
    // Keep is the pane's main action only once a current check has found nothing that stops a
    // plan. Before the first check is in, nothing is known, and nothing is recommended.
    Buttons.main(acceptAll, known && stopping + stoppingElsewhere == 0);
    blocking.setText(keepMeaning(stopping, stoppingElsewhere));
    blocking.setVisible(stopping + stoppingElsewhere > 0);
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
        javax.swing.BorderFactory.createEmptyBorder(
            0,
            open.getInsets().left + StudioTheme.px("icon-md") + StudioTheme.px("space-6"),
            0,
            0));
    message.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent event) {
            findingActivated.accept(finding);
          }
        });
    return Ui.column(0, Ui.row(0, open), message);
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
        + " Keep changes keeps the files as the agent wrote them, and the site cannot be planned"
        + " until "
        + (all == 1 ? "it is" : "they are")
        + " fixed.";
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
    if (file != null) {
      accept.setText("Keep " + file.path());
      reject.setText("Undo " + file.path() + "…");
    }
    boolean undecided = file != null && !decisions.containsKey(file.path()) && !reopened;
    accept.setVisible(undecided);
    reject.setVisible(undecided);
    if (!java.util.Objects.equals(diffFile, file)) {
      diffFile = file;
      if (file == null) diff = null;
      else {
        var panel = new StudioPanel(new BorderLayout());
        StudioTheme.bg(panel, "surface-editor");
        panel.add(
            PaneContent.header(
                Ui.column(
                    StudioTheme.px("space-4"),
                    Ui.title(file.path()),
                    Ui.small(
                        "Checkpoint " + review.checkpoint() + " compared with the agent’s file",
                        "text-secondary"))),
            BorderLayout.NORTH);
        panel.add(
            file.text()
                ? new DiffView(file.path(), file.before(), file.after())
                : PaneContent.top(
                    Prose.of("This file cannot be compared line by line.", "text-secondary")));
        diff = panel;
      }
    }
    refreshActions();
    selected.run();
  }

  java.nio.file.Path conflict() {
    return conflict;
  }

  void reviewNotices(java.nio.file.Path conflict, boolean beforeUnavailable) {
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
    changing = true;
    try {
      rows.clear();
      counts.clear();
      decisions = Map.of();
      review = null;
      diffFile = null;
      diff = null;
      forgetFindings();
      reviewNotices(null, false);
    } finally {
      changing = false;
    }
  }

  void refreshActions() {
    for (var b : List.of(accept, reject, acceptAll, rejectAll, openConflict)) {
      var why = actions.unavailableReason((String) b.getClientProperty("studio.actionId"));
      b.setEnabled(why == null);
      b.setToolTipText(why);
    }
  }

  List<Review.FileDiff> pending() {
    return review == null
        ? List.of()
        : review.files().stream().filter(f -> !decisions.containsKey(f.path())).toList();
  }

  /// The approval dialog and the availability check cover the same undecided files. Rows for
  /// decisions already made remain visible only so the builder can inspect their history.
  List<Review.FileDiff> decisionScope(boolean all) {
    if (all) return pending();
    var file = selectedFile();
    return file == null ? List.of() : List.of(file);
  }

  Review.FileDiff selectedFile() {
    var f = list.getSelectedValue();
    return f != null && !decisions.containsKey(f.path()) ? f : null;
  }

  AddressList addresses() {
    return addresses;
  }

  JComponent diff() {
    return diff;
  }
}
