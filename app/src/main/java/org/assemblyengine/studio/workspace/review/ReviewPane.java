package org.assemblyengine.studio.workspace.review;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.beans.PropertyChangeListener;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import javax.swing.AbstractAction;
import javax.swing.Box;
import javax.swing.ButtonGroup;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.Availability;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.diff.TextDiff;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.FindingPlace;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.proposal.SolverAcceptance.DesignText;
import org.assemblyengine.studio.proposal.SolverAcceptance.FileSummary;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.review.AddressList;
import org.assemblyengine.studio.review.ChangeTree;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.findings.SeverityStyle;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.assemblyengine.studio.workspace.review.ReviewScene.CellNotice;
import org.assemblyengine.studio.workspace.run.JobReport;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// The changes waiting for a decision, including the source, files and findings. Only an agent
/// review has a comment and a way to send the changes back.
///
/// Decisions use the same action ids as the menu and keymap. Everything runs on the event thread.
final class ReviewPane extends ToolWindow {
  /// What the owner of the pane does with what the reviewer picks.
  interface Host {
    /// Open was pressed on a kit the review proposes, which accepting would write at `file`.
    void openProposedKit(Path file);

    /// A row of the change list was selected, by click or key.
    void changeSelected(ChangeTree.Target target);

    /// A row of the change list was activated, by double click or Enter.
    void changeActivated(ChangeTree.Target target);

    /// A file was activated: the editor opens it at `line`, 1-based.
    void fileActivated(Review.FileDiff file, int line);

    /// The reviewer asked to compare the selected checkpoint file.
    default void checkpointFileSelected() {}

    /// The text of `file` in an open tab, or null when it has none.
    default @Nullable String openText(Path file) {
      return null;
    }

    /// A finding was activated: the editor opens its place.
    void findingActivated(Finding finding);

    void relatedActivated(Diagnostic diagnostic, FindingPlace place);

    /// The reviewer chose what the 3D view shows.
    void viewChosen(ReviewView view);

    /// A change listed by address was selected, by click or key.
    void addressSelected(AddressChanges.Change change);

    /// What the builder has to do before Accept can take the open review set, or null when nothing
    /// is asked of them: Accept is available, or it waits on a step or on the out of date banner.
    default @Nullable String setAcceptNotice() {
      return null;
    }

    /// The action that solves the selected element, or null while it is not offered.
    default @Nullable String solveAction() {
      return null;
    }

    /// Why Solve is not offered for the workspace's selection.
    default @Nullable String solveUnavailableReason() {
      return ElementSelection.SELECT_TO_SOLVE;
    }
  }

  record Source(String title, String extension) {
    static final Source AGENT = new Source("Changes from the agent", "");
    static final Source CHECKPOINT = new Source("Changes since your checkpoint", "");
    static final Source JOB = new Source("Job result", "");
  }

  private static final String NO_REVIEW = "Changes from the agent or a solve appear here.";
  private static final String REVIEW_CARD = "review";
  private static final String NONE_CARD = "none";
  private static final String ACCEPT = "proposal.accept";
  private static final String SEND_BACK = "proposal.send-back";
  private static final String REJECT = "proposal.reject";
  private static final String REFRESH = "proposal.refresh";
  private static final String REVIEW_FILES = "proposal.review-files";
  private static final int COMMENT_ROWS = 3;
  // The most file rows the list shows before it scrolls.
  private static final int FILE_ROWS = 5;
  private static final int EMBEDDED_DIFF_LINES = 5;
  private static final String SOLVE_SAFETY =
      "Accept saves files in this site. It does not change the world.";
  private static final KeyStroke ESCAPE = KeyStroke.getKeyStroke("ESCAPE");

  private final ActionContext context;
  private final boolean world;
  private final Host host;
  private final CardLayout cards = new CardLayout();
  private final JPanel content = new StudioPanel(cards);
  private final JPanel storeReview = new StudioPanel(new BorderLayout());
  private final JLabel acceptedAt = Ui.small("", "text-secondary");
  private final JLabel emptyTitle = Ui.heading("Nothing to review");
  private final JLabel emptyMessage = Ui.small(NO_REVIEW, "text-secondary");
  private final JButton emptyNext = Buttons.secondary("Save checkpoint", Buttons.Height.COMPACT);
  private String emptyNextAction = ProposalController.SAVE_CHECKPOINT;
  private final JButton undoSolve = Buttons.secondary("Undo Accept solve", Buttons.Height.COMPACT);
  private final JButton acceptStore = Buttons.primary("Accept", Buttons.Height.COMPACT);
  private final JButton declineStore = Buttons.quiet("Reject", Buttons.Height.COMPACT);
  private final Prose solveDecisionNotice = Prose.small(SOLVE_SAFETY, "text-secondary");
  // Why a review set cannot be accepted now, said in Review and not only in Accept's tooltip, since
  // closing a design file is something the builder has to do before Accept works.
  private final Prose acceptBlocked = Prose.small("", "warning-text");
  private boolean showingSet;
  // The notice row of a solve Review: its design changed after the solve, with Solve to redo it.
  private final JPanel outOfDate = new StudioPanel(new BorderLayout());
  private final JButton solveAgain = Buttons.secondary("Solve", Buttons.Height.COMPACT);
  private final Prose solveAgainReason = Prose.small("", "text-secondary");
  private final JToggleButton previewBefore =
      Buttons.quietToggle("Before: last accepted solve", Buttons.Height.COMPACT);
  private final JToggleButton previewProposed =
      Buttons.quietToggle("Proposed: this solve", Buttons.Height.COMPACT);
  private final ButtonGroup previewSides = new ButtonGroup();
  private final Prose solveSummary = Prose.of("", "text-primary");
  private final JPanel previewChoice =
      new WrapRow(StudioTheme.px("space-4"), previewBefore, previewProposed);
  private Jobs.@Nullable PreviewSide solveSide;
  private final JLabel reviewTitle = sourceTitle("");
  private final JLabel extension = Ui.small("", "text-secondary");
  private final AddressList changeAddresses = new AddressList();
  private final CappedScroll addressScroll = new CappedScroll(changeAddresses);
  // The comments are for an agent, so a job's result has none to write.
  private final JPanel decisionFooter = new StudioPanel(new BorderLayout());
  private final JPanel commentBox = new StudioPanel(new BorderLayout());
  private final JLabel checkpointLabel = Ui.small("", "text-secondary");
  private final JLabel checkpointSavedAt = Ui.small("", "text-secondary");
  private final JLabel summary = Ui.small("", "text-primary");
  private final Prose designNote = Prose.small("", "text-secondary");
  private final HeldKits heldKits;
  private final Map<ReviewView, JToggleButton> viewButtons = new EnumMap<>(ReviewView.class);
  private final JButton refreshButton =
      Buttons.quiet(Icons.get("reload"), "Refresh", Buttons.Height.COMPACT);
  private final JTabbedPane tabs = Tabs.create();
  private final ChangeTree changes = new ChangeTree();
  private final CardLayout findingCards = new CardLayout();
  private final JPanel findings = new StudioPanel(findingCards);
  private final JButton reviewFiles = Buttons.secondary("Show files", Buttons.Height.COMPACT);
  private final JButton engineSettings =
      Buttons.quiet(Actions.get("engine.settings").name(), Buttons.Height.COMPACT);
  private final PaneContent comparisonActions =
      PaneContent.header(Ui.row(StudioTheme.px("space-4"), reviewFiles, engineSettings));
  private final Map<FileChange.Kind, Icon> fileIcons =
      Map.of(
          FileChange.Kind.ADDED, fileIcon("success-text"),
          FileChange.Kind.DELETED, fileIcon("danger-text"),
          FileChange.Kind.CHANGED, fileIcon("warning-text"));
  private final DefaultListModel<Review.FileDiff> fileModel = new DefaultListModel<>();
  private final JList<Review.FileDiff> fileList = fitList(fileModel);
  private final JScrollPane fileScroll = new JScrollPane(fileList);
  private final JPanel files = new StudioPanel(new BorderLayout());
  private final JComponent fileTab = PaneContent.fill(files);
  private final JPanel diffHolder = new StudioPanel(new BorderLayout());
  private final JButton resumeComparison =
      Buttons.secondary(ProposalController.RESUME_COMPARISON, Buttons.Height.COMPACT);
  private final JComponent resumeBar = PaneContent.bar(Ui.row(0, resumeComparison));
  private final DefaultListModel<Finding> findingModel = new DefaultListModel<>();
  private final JList<Finding> findingList = fitList(findingModel);
  private final JPanel findingSelection = new StudioPanel(new BorderLayout());
  private final JTextArea comment = new JTextArea(COMMENT_ROWS, 20);
  // Wraps: a long file name is read whole, not cut short with the rest on hover.
  private final Prose about = Prose.small("", "text-secondary");
  private final Map<String, JButton> buttons = new LinkedHashMap<>();
  private @Nullable Review review;
  private final ReviewFileComparison fileComparison = new ReviewFileComparison();
  private boolean checkpointSourceRequested;
  // The initial tab is chosen from the first useful evidence or an explicit choice, whichever
  // comes first. A later publication can fill the other tabs without taking the reviewer there.
  private boolean checkpointTabSettled;
  private @Nullable Source reviewSource;
  private ReviewView view = ReviewView.CHANGES;
  private boolean quiet;
  final ProposalFiles proposalFiles;
  private boolean agentReview;

  void showAgent(
      Review next,
      int saved,
      Map<String, Proposal.FileDecision> decisions,
      String checked,
      @Nullable String checkAction,
      boolean reopened,
      boolean cellsPending) {
    showAgent(
        next,
        saved,
        new ReviewDecisions.Presentation(decisions, reopened, ""),
        checked,
        checkAction,
        cellsPending);
  }

  void showAgent(
      Review next,
      int saved,
      ReviewDecisions.Presentation decisions,
      String checked,
      @Nullable String checkAction,
      boolean cellsPending) {
    forgetCheckpointSource();
    proposalFiles.showComments(commentBox);
    review = next;
    agentReview = true;
    proposalFiles.showReview(next, saved, decisions, checked, checkAction, cellsPending);
    updateAbout();
    cards.show(content, "agentReview");
  }

  boolean showingAgent() {
    return agentReview && review != null;
  }

  boolean showingCheckpoint() {
    return review != null && !agentReview && reviewSource == Source.CHECKPOINT;
  }

  @Nullable JComponent checkpointComparison() {
    return showingCheckpoint() && checkpointSourceRequested ? fileComparison.body() : null;
  }

  Review.@Nullable FileDiff checkpointFile() {
    return showingCheckpoint() ? fileList.getSelectedValue() : null;
  }

  void showResumeBar(boolean visible) {
    resumeBar.setVisible(visible);
  }

  /// Find action uses the same decision captions as the buttons on the active review card.
  String actionCaption(String actionId) {
    if (review == null) return "";
    return switch (actionId) {
      case ACCEPT, REJECT -> decisionCaption(actionId);
      default -> "";
    };
  }

  private String decisionCaption(String actionId) {
    if (showingAgent()) return proposalFiles.decisionCaption(actionId);
    if (reviewSource != Source.CHECKPOINT && reviewSource != Source.AGENT) return "";
    // The decision on an empty comparison closes it without restoring files.
    // Outside the agent's changes, this is asked for only while a review is shown.
    if (actionId.equals(REJECT) && Objects.requireNonNull(review).files().isEmpty()) return "";
    return button(actionId).getText();
  }

  ReviewPane(ActionContext context, Host host) {
    this(context, host, false);
  }

  ReviewPane(ActionContext context, Host host, boolean world) {
    super("review", "Review", "proposal");
    this.context = context;
    this.world = world;
    this.host = host;
    proposalFiles = new ProposalFiles(context);
    proposalFiles.addressSelected = change -> host.addressSelected(change);
    proposalFiles.findingActivated = host::findingActivated;
    proposalFiles.relatedActivated = host::relatedActivated;
    setName("reviewPane");
    var gap = StudioTheme.px("space-6");
    var saveCopies =
        Buttons.secondary(
            Actions.get(ProposalController.SAVE_COPIES).name(), Buttons.Height.COMPACT);
    heldKits =
        new HeldKits(actionButton(ProposalController.SAVE_COPIES, saveCopies, "reviewSaveCopies"));
    heldKits.setName("reviewHeldKits");

    var nonePanel = emptyCard();
    reviewTitle.setName("reviewSourceTitle");
    extension.setName("reviewSourceExtension");

    content.setOpaque(false);
    content.add(nonePanel, NONE_CARD);
    acceptedAt.setName("solveAcceptedAt");
    undoSolve.putClientProperty("studio.actionId", ProposalController.UNDO_ACCEPT);
    actionButton(ProposalController.UNDO_ACCEPT, undoSolve, "undoAcceptedSolve");
    content.add(
        PaneContent.top(Ui.column(StudioTheme.px("space-8"), acceptedAt, Ui.row(0, undoSolve))),
        "acceptedSolve");
    content.add(reviewCard(gap), REVIEW_CARD);
    content.add(storeReview, "solverStore");
    setupSolveReview();
    content.add(proposalFiles, "agentReview");
    setupResumeComparison();
    body().add(resumeBar, BorderLayout.NORTH);
    body().add(content, BorderLayout.CENTER);
    setPreferredSize(new Dimension(440, 640));
    // The pane shares a tab group with the agent, and a minimum of its own would stop the dividers
    // around that group from moving; its content scrolls when there is little room.
    setMinimumSize(new Dimension(0, 0));
    cards.show(content, NONE_CARD);
  }

  private JComponent reviewCard(int gap) {
    var page = new ReviewPage(PaneContent.header(header(gap)), PaneContent.fill(footer(gap)));
    page.add(buildTabs(), BorderLayout.CENTER);
    var scroll =
        new JScrollPane(
            page, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.setName("reviewPageScroll");
    scroll.getAccessibleContext().setAccessibleName("Review content");
    scroll.setBorder(null);
    scroll.setOpaque(false);
    scroll.getViewport().setOpaque(false);
    tabs.addChangeListener(event -> scroll.revalidate());
    return scroll;
  }

  private JComponent emptyCard() {
    emptyTitle.setName("reviewNoneTitle");
    emptyMessage.setName("reviewNone");
    emptyNext.setName("reviewEmptyNext");
    emptyNext.addActionListener(event -> context.run(emptyNextAction));
    return new EmptyState("proposal", emptyTitle, emptyMessage, emptyNext);
  }

  private void setupSolveReview() {
    acceptStore.setName("reviewSolveAccept");
    declineStore.setName("reviewSolveReject");
    solveAcceptanceButton(ACCEPT, "Accept");
    declineStore.putClientProperty("studio.actionId", REJECT);
    acceptStore.addActionListener(e -> context.run(e.getActionCommand()));
    declineStore.addActionListener(e -> context.run(REJECT));
    outOfDate.setOpaque(false);
    outOfDate.setVisible(false);
    solveAgain.setName("reviewSolveAgain");
    solveAgainReason.setName("reviewSolveAgainReason");
    solveAgainReason.setFocusable(false);
    solveAgainReason.setOpaque(true);
    StudioTheme.bg(solveAgainReason, "warning-bg");
    solveAgainReason.setBorder(
        Ui.pad(
            0, StudioTheme.px("space-12"), StudioTheme.px("space-8"), StudioTheme.px("space-12")));
    solveAgain.addActionListener(e -> {
      var id = (String) solveAgain.getClientProperty("studio.actionId");
      if (id != null) context.run(id);
    });
    getActionMap()
        .put(
            ProposalController.CANCEL_ACCEPT,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                context.run(ProposalController.CANCEL_ACCEPT);
              }
            });
    previewSides.add(previewBefore);
    previewSides.add(previewProposed);
    prepareChoice(previewBefore, Jobs.PreviewSide.BEFORE, "solvePreviewBefore");
    prepareChoice(previewProposed, Jobs.PreviewSide.PROPOSED, "solvePreviewProposed");
    solveSummary.setName("solvePreviewSummary");
    solveSummary.setFont(StudioTheme.font("ui-title"));
  }

  private void setupResumeComparison() {
    resumeComparison.setName("resumeComparison");
    resumeComparison.putClientProperty("studio.actionId", REVIEW_FILES);
    resumeComparison.addActionListener(e -> context.run(REVIEW_FILES));
    resumeBar.setVisible(false);
  }

  private JComponent header(int gap) {
    var state = new Chip("Awaiting decision", Chip.Kind.INFO);
    state.setName("reviewState");
    checkpointLabel.setName("reviewCheckpoint");
    checkpointSavedAt.setName("reviewCheckpointSavedAt");
    summary.setName("reviewSummary");
    designNote.setName("reviewDesignNote");

    var group = new ButtonGroup();
    var views = new ArrayList<Component>();
    views.add(Ui.small("3D view", "text-secondary"));
    for (var choice : ReviewView.values()) {
      var button = Buttons.quietToggle(choice.label(), Buttons.Height.COMPACT);
      button.setName("reviewView" + choice.label());
      button.setFont(StudioTheme.font("ui-small"));
      button.setSelected(choice == view);
      button.addActionListener(e -> {
        if (quiet) return;
        view = choice;
        host.viewChosen(choice);
      });
      group.add(button);
      viewButtons.put(choice, button);
      views.add(button);
    }
    refreshButton.setName("reviewRefresh");
    refreshButton.setFocusable(true);
    refreshButton.addActionListener(e -> context.run(REFRESH));
    buttons.put(REFRESH, refreshButton);

    var top = new StudioPanel(new BorderLayout(gap, 0));
    top.setOpaque(false);
    top.add(new WrapRow(gap, state, checkpointLabel), BorderLayout.CENTER);
    top.add(Ui.row(0, refreshButton), BorderLayout.EAST);
    var details = new WrapRow(StudioTheme.px("space-12"), checkpointSavedAt, summary);
    var switcher = new WrapRow(StudioTheme.px("space-4"), views.toArray(Component[]::new));
    return Ui.stack(gap, reviewTitle, extension, top, details, heldKits, designNote, switcher);
  }

  private static <T> JList<T> fitList(DefaultListModel<T> model) {
    return new JList<>(model) {
      @Override
      public boolean getScrollableTracksViewportWidth() {
        return true;
      }
    };
  }

  private JComponent buildTabs() {
    changes.onSelect(target -> {
      if (!quiet) host.changeSelected(target);
      updateAbout();
    });
    changes.onActivate(host::changeActivated);
    setupFileTab();
    setupFindingList();
    tabs.setName("reviewTabs");
    tabs.addTab("Changes", comparisonTab());
    tabs.addTab("Files", fileTab);
    tabs.addTab("Findings", findingTab());
    tabs.addChangeListener(e -> {
      if (!quiet && showingCheckpoint()) checkpointTabSettled = true;
      requestCheckpointFile();
      updateAbout();
    });
    tabs.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent event) {
            if (showingCheckpoint()
                && SwingUtilities.isLeftMouseButton(event)
                && tabs.indexAtLocation(event.getX(), event.getY()) >= 0)
              checkpointTabSettled = true;
          }
        });
    return tabs;
  }

  private JComponent comparisonTab() {
    var comparison = new StudioPanel(new BorderLayout());
    comparison.setOpaque(false);
    changeAddresses.onSelect(change -> host.addressSelected(change));
    addressScroll.setVisible(false);
    comparison.add(addressScroll, BorderLayout.NORTH);
    comparison.add(changes, BorderLayout.CENTER);
    actionButton(REVIEW_FILES, reviewFiles, "reviewFilesButton");
    actionButton("engine.settings", engineSettings, "reviewEngineSettings");
    comparisonActions.setVisible(false);
    comparison.add(comparisonActions, BorderLayout.SOUTH);
    return comparison;
  }

  private void setupFileTab() {
    fileList.setName("reviewFiles");
    fileList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    fileList.getAccessibleContext().setAccessibleName("Files changed since the checkpoint");
    ListRows.install(fileList, this::fileRow);
    StudioTheme.bg(fileList, "surface-panel");
    fileList.addListSelectionListener(e -> {
      if (!quiet && !e.getValueIsAdjusting()) {
        showDiff(fileList.getSelectedValue());
        requestCheckpointFile();
      }
      updateAbout();
    });
    fileList
        .getInputMap(JComponent.WHEN_FOCUSED)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "activateFile");
    fileList
        .getActionMap()
        .put(
            "activateFile",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                activateFile();
              }
            });
    fileList.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent event) {
            if (!SwingUtilities.isLeftMouseButton(event) || !clickedSelectedFile(event)) return;
            if (event.getClickCount() == 2) activateFile();
            else if (resumeBar.isVisible()) requestCheckpointFile();
          }
        });
    diffHolder.setOpaque(false);
    fileScroll.setName("reviewFilesScroll");
    fileScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    files.setOpaque(false);
  }

  private boolean clickedSelectedFile(MouseEvent event) {
    int index = fileList.getSelectedIndex();
    var bounds = index < 0 ? null : fileList.getCellBounds(index, index);
    return bounds != null && bounds.contains(event.getPoint());
  }

  private void requestCheckpointFile() {
    if (quiet || !showingCheckpoint() || tabs.getSelectedIndex() != 1) return;
    checkpointSourceRequested = true;
    host.checkpointFileSelected();
  }

  private void layoutFileTab() {
    boolean checkpoint = showingCheckpoint();
    files.removeAll();
    fileScroll.setBorder(checkpoint ? null : Ui.line(0, 0, 1, 0));
    fileList
        .getAccessibleContext()
        .setAccessibleName(checkpoint ? "Files changed since the checkpoint" : "Changed files");
    files.add(fileScroll, checkpoint ? BorderLayout.CENTER : BorderLayout.NORTH);
    files.add(diffHolder, checkpoint ? BorderLayout.NORTH : BorderLayout.CENTER);
  }

  private void setupFindingList() {
    findingList.setName("reviewFindings");
    findingList.getAccessibleContext().setAccessibleName("Findings in the changed files");
    findingList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    findingList.setCellRenderer(new FindingRenderer());
    findingList.setFixedCellHeight(2 * ListRows.height());
    findingList.setToolTipText("");
    StudioTheme.bg(findingList, "surface-panel");
    findingList
        .getInputMap(JComponent.WHEN_FOCUSED)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "activateFinding");
    findingList
        .getActionMap()
        .put(
            "activateFinding",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                activateFinding(findingList.getSelectedValue());
              }
            });
    findingList.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent event) {
            if (event.getClickCount() == 2) activateFinding(findingList.getSelectedValue());
          }
        });
    findingSelection.setOpaque(false);
    findingSelection.setVisible(false);
    findingList.addListSelectionListener(event -> {
      if (!event.getValueIsAdjusting()) showSelectedFinding(findingList.getSelectedValue());
    });
  }

  private JComponent findingTab() {
    var findingScroll = new JScrollPane(findingList);
    findingScroll.setBorder(null);
    findingScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    findings.setOpaque(false);
    var findingPanel = new StudioPanel(new BorderLayout());
    findingPanel.setOpaque(false);
    findingPanel.add(findingScroll);
    findingPanel.add(findingSelection, BorderLayout.SOUTH);
    findings.add(PaneContent.fill(findingPanel), "list");
    var message = Ui.small("No findings reported for these files.", "text-secondary");
    message.setName("reviewNoFindings");
    findings.add(new EmptyState("findings", Ui.heading("No findings"), message, null), "empty");
    var unavailable = Ui.heading("Findings unavailable");
    unavailable.setName("reviewFindingsUnavailable");
    findings.add(new EmptyState("findings", unavailable, null, null), "unavailable");
    findingCards.show(findings, "empty");
    return findings;
  }

  private JComponent footer(int gap) {
    comment.setName("reviewComment");
    comment.setLineWrap(true);
    comment.setWrapStyleWord(true);
    comment.setFont(StudioTheme.font("ui-body"));
    comment.getAccessibleContext().setAccessibleName("Comments to send back");
    about.setName("reviewAbout");

    var accept =
        actionButton(ACCEPT, Buttons.primary("Accept", Buttons.Height.COMPACT), "reviewAccept");
    var sendBack =
        actionButton(
            SEND_BACK, Buttons.secondary("Send back", Buttons.Height.COMPACT), "reviewSendBack");
    var reject =
        actionButton(REJECT, Buttons.quiet("Reject", Buttons.Height.COMPACT), "reviewReject");
    var buttonRow = new WrapRow(StudioTheme.px("space-4"), accept, reject);

    var footer = decisionFooter;
    ((BorderLayout) footer.getLayout()).setVgap(gap);
    footer.setOpaque(false);
    var label = new StudioPanel(new BorderLayout(gap, 0));
    label.setOpaque(false);
    label.add(Ui.small("Comments for the agent", "text-primary"), BorderLayout.WEST);
    label.add(about, BorderLayout.CENTER);
    footer.add(commentBox, BorderLayout.CENTER);
    commentBox.setOpaque(false);
    commentBox.setName("reviewAgentControls");
    ((BorderLayout) commentBox.getLayout()).setVgap(gap);
    commentBox.add(label, BorderLayout.NORTH);
    commentBox.add(new JScrollPane(comment), BorderLayout.CENTER);
    commentBox.add(Ui.row(StudioTheme.px("space-4"), sendBack), BorderLayout.SOUTH);
    footer.add(buttonRow, BorderLayout.SOUTH);
    return footer;
  }

  private JButton actionButton(String id, JButton button, String name) {
    button.setName(name);
    button.addActionListener(e -> context.run(id));
    buttons.put(id, button);
    return button;
  }

  private void prepareChoice(JToggleButton button, Jobs.PreviewSide side, String name) {
    button.setName(name);
    button.putClientProperty("studio.actionId", ProposalController.TOGGLE_PREVIEW);
    button.addActionListener(e -> {
      if (solveSide != side) context.run(ProposalController.TOGGLE_PREVIEW);
    });
  }

  void previewSide(Jobs.PreviewSide side) {
    solveSide = side;
    (side == Jobs.PreviewSide.BEFORE ? previewBefore : previewProposed).setSelected(true);
  }

  void clearSolvePreview() {
    solveSide = null;
    previewSides.clearSelection();
    previewChoice.setVisible(false);
    solveSummary.setVisible(false);
  }

  // ---- what the pane shows ----

  /// There are no changes waiting for a decision.
  void showNone(boolean checkpoint) {
    emptyTitle.setText(checkpoint ? "Checkpoint saved" : "Nothing to review");
    emptyMessage.setText(
        checkpoint
            ? (world
                ? "Compare the world’s saved files with this checkpoint."
                : "Compare the site’s saved files with this checkpoint.")
            : NO_REVIEW);
    emptyMessage.getAccessibleContext().setAccessibleName(emptyMessage.getText());
    emptyNextAction = checkpoint ? ProposalController.REVIEW : ProposalController.SAVE_CHECKPOINT;
    emptyNext.setText(checkpoint ? "Review changes" : "Save checkpoint");
    emptyNext.setActionCommand(emptyNextAction);
    forgetCheckpointSource();
    review = null;
    agentReview = false;
    proposalFiles.clear();
    clearComment();
    cards.show(content, NONE_CARD);
    refreshActions();
  }

  private void forgetCheckpointSource() {
    checkpointTabSettled = false;
    if (!showingCheckpoint()) return;
    checkpointSourceRequested = false;
    fileComparison.select(null);
  }

  void showAcceptedSolve(Proposal.AcceptedSolve solve) {
    showNone(false);
    acceptedAt.setText(solve.element() + " · Accepted " + Dates.format(solve.time()));
    undoSolve.setText(solve.survey() ? "Undo Accept survey" : "Undo Accept solve");
    cards.show(content, "acceptedSolve");
  }

  private static JLabel sourceTitle(String text) {
    var title = Ui.title("");
    title.putClientProperty("html.disable", true);
    title.setText(text);
    return title;
  }

  /// Review uses the files the solve will save, not the unchanged design text.
  void showStore(
      Source source,
      JobReport report,
      SolverOffer offer,
      List<FileSummary> summaries,
      List<DesignText> designs,
      Jobs.@Nullable Preview preview,
      boolean previewFailed) {
    forgetCheckpointSource();
    showingSet = false;
    review = null;
    agentReview = false;
    proposalFiles.clear();
    storeReview.removeAll();
    clearSolvePreview();
    if (preview != null) {
      // A survey proposes what was not there, so there is no earlier solve to set it beside.
      boolean survey = offer.design() == null;
      previewBefore.setText(
          survey
              ? (world ? "Before: the assembly now" : "Before: the site now")
              : "Before: last accepted solve");
      previewProposed.setText(survey ? "Proposed: this survey" : "Proposed: this solve");
      previewChoice.setVisible(true);
      String result = preview.summary();
      solveSummary.setText(result);
      solveSummary.setToolTipText(result);
      solveSummary.getAccessibleContext().setAccessibleName(result);
      solveSummary.setVisible(!result.isBlank());
    }
    var title = sourceTitle(source.title());
    title.setName("reviewResultTitle");
    if (solveSummary.isVisible()) {
      title.setFont(StudioTheme.font("ui-small"));
      StudioTheme.fg(title, "text-secondary");
    }
    var intro =
        Ui.column(
            StudioTheme.px("space-6"),
            solveSummary,
            title,
            Ui.small(source.extension(), "text-secondary"));
    var previewNotice =
        previewFailed
            ? Prose.small(
                "The extension couldn’t show the proposed preview. You can still review the"
                    + " files.",
                "text-secondary")
            : null;
    var sections =
        Ui.column(
            PaneContent.inset(),
            intro,
            previewChoice,
            previewNotice == null ? Box.createVerticalStrut(0) : previewNotice,
            new JobReportPanel(report),
            solveFiles(source, offer.store(), summaries),
            designChanges(designs, offer.design() == null));
    var scroll = new JScrollPane(new SolvePage(sections));
    scroll.setBorder(null);
    scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    storeReview.add(scroll, BorderLayout.CENTER);
    storeReview.add(solveFooter(), BorderLayout.SOUTH);
    outOfDate.removeAll();
    outOfDate.setVisible(false);
    storeReview.add(outOfDate, BorderLayout.NORTH);
    cards.show(content, "solverStore");
    refreshActions();
  }

  /// One proposal of a review set, as Review lists it.
  record SetEntry(
      String element,
      Source source,
      JobReport report,
      @Nullable Path store,
      List<FileSummary> files,
      List<DesignText> designs) {}

  /// Shows the proposals of one `ae solve --stale` run as one Review, in the order they were
  /// solved. Each was solved against the proposals before it, so Accept and Reject decide them all
  /// together; there is no control for one alone.
  void showStoreSet(List<SetEntry> entries) {
    showStoreSet(entries, List.of());
  }

  void showStoreSet(List<SetEntry> entries, List<StaleSolveEvents.Deferred> deferred) {
    forgetCheckpointSource();
    review = null;
    agentReview = false;
    proposalFiles.clear();
    storeReview.removeAll();
    clearSolvePreview();
    showingSet = true;
    int count = entries.size();
    var title = sourceTitle(count == 1 ? "Solve of 1 element" : "Solves of " + count + " elements");
    title.setName("reviewSetTitle");
    var note =
        Prose.small(
            count == 1
                ? "Solved because it was out of date. Accept or reject it."
                : "Solved in this order, each from the proposals before it, so they are accepted"
                    + " or rejected together.",
            "text-secondary");
    note.setName("reviewSetNote");
    var rows = new ArrayList<java.awt.Component>();
    rows.add(Ui.column(StudioTheme.px("space-6"), title, note));
    for (var waiting : deferred) {
      var line =
          Prose.small(
              waiting.element() + " waits for " + waiting.blockedBy() + ".", "text-secondary");
      line.setName("reviewSetDeferred");
      rows.add(line);
    }
    for (int i = 0; i < count; i++) {
      var entry = entries.get(i);
      var heading = sourceTitle((i + 1) + ". " + entry.element());
      heading.setName("reviewSetElement");
      var parts =
          new ArrayList<java.awt.Component>(
              List.of(
                  heading,
                  Ui.small(entry.source().extension(), "text-secondary"),
                  new JobReportPanel(entry.report()),
                  solveFiles(entry.source(), entry.store(), entry.files())));
      // An empty part would still take its gap, so a solve that edits nothing has none.
      if (!entry.designs().isEmpty()) parts.add(designChanges(entry.designs(), false));
      rows.add(Ui.column(StudioTheme.px("space-6"), parts.toArray(java.awt.Component[]::new)));
    }
    var sections = Ui.column(PaneContent.inset(), rows.toArray(java.awt.Component[]::new));
    var scroll = new JScrollPane(new SolvePage(sections));
    scroll.setBorder(null);
    scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    storeReview.add(scroll, BorderLayout.CENTER);
    storeReview.add(solveFooter(), BorderLayout.SOUTH);
    outOfDate.removeAll();
    outOfDate.setVisible(false);
    storeReview.add(outOfDate, BorderLayout.NORTH);
    cards.show(content, "solverStore");
    refreshActions();
  }

  /// Says at the top of a solve Review that the design changed after the solve it shows, which can
  /// no longer be accepted, and offers Solve to make a new one in its place.
  void solveOutOfDate(String text) {
    if (outOfDate.isVisible()) return;
    var banner = Banner.inline(Banner.Kind.WARN, text, null, solveAgain);
    banner.setName("reviewSolveOutOfDate");
    outOfDate.add(banner, BorderLayout.CENTER);
    outOfDate.add(solveAgainReason, BorderLayout.SOUTH);
    outOfDate.setVisible(true);
    storeReview.revalidate();
    storeReview.repaint();
    refreshActions();
  }

  void solveAcceptanceButton(String action, String label) {
    acceptStore.setText(label);
    acceptStore.setActionCommand(action);
    acceptStore.putClientProperty("studio.actionId", action);
    boolean cancel = action.equals(ProposalController.CANCEL_ACCEPT);
    solveDecisionNotice.setText(
        cancel
            ? EditorPanel.SOLVE_ADMISSION_WAIT
            : world
                ? "Accept saves local files in this world and its assembly. It does not change the server."
                : SOLVE_SAFETY);
    if (cancel) {
      getInputMap(WHEN_FOCUSED).put(ESCAPE, action);
      getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(ESCAPE, action);
    } else {
      getInputMap(WHEN_FOCUSED).remove(ESCAPE);
      getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).remove(ESCAPE);
    }
  }

  private JComponent solveFooter() {
    var buttons = Ui.row(StudioTheme.px("space-4"), acceptStore, declineStore);
    acceptBlocked.setName("reviewSetAcceptBlocked");
    acceptBlocked.setVisible(false);
    return PaneContent.fill(
        Ui.column(StudioTheme.px("space-6"), solveDecisionNotice, acceptBlocked, buttons));
  }

  private JPanel solveFiles(Source source, @Nullable Path store, List<FileSummary> files) {
    var grid = new StudioPanel(new GridBagLayout());
    grid.setOpaque(false);
    var c = new GridBagConstraints();
    c.gridy = 0;
    c.anchor = GridBagConstraints.LINE_START;
    c.fill = GridBagConstraints.HORIZONTAL;
    c.gridx = 0;
    c.gridwidth = GridBagConstraints.REMAINDER;
    c.weightx = 1;
    var heading = Ui.title("Accepting saves these files");
    int belowHeading = StudioTheme.px("space-6");
    heading.setBorder(Ui.pad(0, 0, belowHeading, 0));
    grid.add(heading, c);
    c.gridy++;
    boolean inStore = false;
    int gap = StudioTheme.px("space-8");
    for (var file : files) {
      var path = file.path();
      if (store != null && path.startsWith(store)) {
        if (!inStore) {
          var caption =
              Prose.small("Kept by " + source.extension() + " in " + store, "text-secondary");
          caption.setBorder(Ui.pad(gap, 0, StudioTheme.px("space-4"), 0));
          c.gridx = 0;
          c.gridwidth = GridBagConstraints.REMAINDER;
          grid.add(caption, c);
          c.gridy++;
          inStore = true;
        }
        path = store.relativize(path);
      }
      c.gridwidth = 1;
      c.gridx = 0;
      c.weightx = 1;
      var name = Prose.mono(path.toString(), "text-primary");
      name.setName("solveFilePath");
      name.setToolTipText(file.path().toString());
      name.getAccessibleContext().setAccessibleName(file.path().toString());
      grid.add(name, c);
      var status = Ui.small(fileStatus(file), "text-secondary");
      status.setName("solveFileStatus");
      status.setHorizontalAlignment(JLabel.TRAILING);
      status.setBorder(Ui.pad(0, gap, 0, 0));
      if (file.size() == null && !file.design())
        status.setToolTipText("The proposed file is missing. Solve again.");
      c.gridx++;
      c.weightx = 0;
      grid.add(status, c);
      c.gridy++;
      var before = file.previousSize() == null ? null : "Before " + fileSize(file.previousSize());
      var proposed = file.size() == null ? null : "Proposed " + fileSize(file.size());
      if (before != null || proposed != null) {
        var details =
            before == null ? proposed : proposed == null ? before : before + " · " + proposed;
        var sizes = Ui.small(details, "text-secondary");
        sizes.setName("solveFileSizes");
        sizes.setBorder(Ui.pad(0, 0, StudioTheme.px("space-4"), 0));
        c.gridx = 0;
        c.gridwidth = GridBagConstraints.REMAINDER;
        c.weightx = 1;
        grid.add(sizes, c);
        c.gridy++;
      }
      if (file.path().toString().endsWith(".aekit") && file.change().equals("New")) {
        c.gridx = 0;
        c.gridwidth = GridBagConstraints.REMAINDER;
        c.weightx = 1;
        c.fill = GridBagConstraints.NONE;
        grid.add(openKitButton(file.path()), c);
        c.fill = GridBagConstraints.HORIZONTAL;
        c.gridy++;
      }
    }
    return grid;
  }

  private JButton openKitButton(Path file) {
    var open = Buttons.link("Open kit", Buttons.Height.COMPACT);
    open.setName("reviewOpenKit");
    open.getAccessibleContext().setAccessibleName("Open proposed kit " + SitePath.slashed(file));
    open.putClientProperty("studio.actionId", ProposalController.OPEN_KIT);
    open.addActionListener(event -> host.openProposedKit(file));
    return open;
  }

  /// What accepting would do to each design file's text, one comparison a file.
  private JComponent designChanges(List<DesignText> designs, boolean survey) {
    var rows = new ArrayList<Component>();
    if (!designs.isEmpty()) rows.add(Ui.title("Design changes"));
    for (var design : designs) {
      var name = SitePath.slashed(design.file());
      if (design.shown()) {
        var diff = new DiffView(name, design.before(), design.after());
        diff.setName("reviewDesignDiff");
        diff.proposed();
        diff.scrollWithin();
        rows.add(diff);
        for (var block : ProposedBoxes.added(List.of(design)))
          if (!block.placed()) rows.add(unplaced(block));
        continue;
      }
      var note = Prose.small(misfit(design, name, survey), "warning-text");
      note.setName("reviewDesignMisfit");
      rows.add(note);
    }
    return Ui.column(StudioTheme.px("space-8"), rows.toArray(Component[]::new));
  }

  // Saying to solve again where only a save helps would bring the same result back.
  private String misfit(DesignText design, String name, boolean survey) {
    var again = survey ? "run the survey again" : "solve again";
    if (design.madeFrom(host.openText(design.file())))
      return name + " has unsaved text that the result was made from. Save it, then " + again + ".";
    return name
        + " is not the text this edit was made for, so Studio can’t show the edit. "
        + (survey ? "Run the survey again." : "Solve again.");
  }

  private static JComponent unplaced(ProposedBoxes.Added block) {
    var note =
        Prose.small(
            block.kind() + " " + block.name() + " has no box, so the 3D view can’t outline it.",
            "text-secondary");
    note.setName("reviewUnplaced");
    return note;
  }

  private static String fileStatus(FileSummary file) {
    if (file.design()) return file.change();
    if (file.size() == null) return "Missing";
    if (file.previousSize() == null) return "New";
    return file.change().equals("Unchanged") ? "Unchanged" : "Replaces existing file";
  }

  private static String fileSize(long bytes) {
    if (bytes < 1_000) return bytes + " B";
    if (bytes < 1_000_000) return "%.1f KB".formatted(bytes / 1_000.0);
    if (bytes < 1_000_000_000) return "%.1f MB".formatted(bytes / 1_000_000.0);
    return "%.1f GB".formatted(bytes / 1_000_000_000.0);
  }

  /// The most the changes listed by address take before they scroll, so the tree under them stays
  /// in view.
  private static final class CappedScroll extends JScrollPane {
    private static final int MOST_ROWS = 6;

    CappedScroll(JComponent view) {
      super(view, VERTICAL_SCROLLBAR_AS_NEEDED, HORIZONTAL_SCROLLBAR_NEVER);
      setBorder(Ui.line(0, 0, 1, 0));
      setOpaque(false);
      getViewport().setOpaque(false);
    }

    @Override
    public Dimension getPreferredSize() {
      var size = super.getPreferredSize();
      int most = MOST_ROWS * 2 * ListRows.height();
      var wanted = getViewport().getView().getPreferredSize().height;
      return new Dimension(size.width, Math.min(wanted, most));
    }
  }

  /// Files with an embedded comparison need room for both the list and the reading surface. Give
  /// that page a reading height so a short dock scrolls the review instead of clipping it.
  private final class ReviewPage extends StudioPanel implements Scrollable {
    private final JComponent header;
    private final JComponent footer;
    private final PropertyChangeListener revealFocus =
        event -> {
          if (event.getNewValue() instanceof Component focus) reveal(focus);
        };

    ReviewPage(JComponent header, JComponent footer) {
      super(new BorderLayout());
      this.header = header;
      this.footer = footer;
      setOpaque(false);
      add(header, BorderLayout.NORTH);
      add(footer, BorderLayout.SOUTH);
    }

    private boolean embeddedFiles() {
      return review != null
          && !agentReview
          && !showingCheckpoint()
          && tabs.getSelectedComponent() == fileTab;
    }

    @Override
    public Dimension getPreferredSize() {
      if (!embeddedFiles()) return super.getPreferredSize();
      var insets = fileTab.getInsets();
      var tabInsets = tabs.getInsets();
      int chromeHeight =
          UIScale.scale(StudioTheme.px("header-height"))
              + insets.top
              + insets.bottom
              + tabInsets.top
              + tabInsets.bottom;
      int listHeight = fileScroll.isVisible() ? fileScroll.getPreferredSize().height : 0;
      // The dock assigns the width. Hidden tabs and the diff's full document length have no say
      // in how far the Review page scrolls.
      return new Dimension(
          0,
          header.getPreferredSize().height
              + chromeHeight
              + listHeight
              + diffReadingHeight()
              + footer.getPreferredSize().height);
    }

    private int diffReadingHeight() {
      var diff = fileComparison.text();
      if (diff == null) return diffHolder.getPreferredSize().height;
      return diff.getMinimumSize().height
          + EMBEDDED_DIFF_LINES * getFontMetrics(StudioTheme.font("code")).getHeight();
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
      return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle bounds, int orientation, int direction) {
      return ListRows.height();
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle bounds, int orientation, int direction) {
      return Math.max(ListRows.height(), bounds.height - ListRows.height());
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
      return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
      return !embeddedFiles()
          || getParent() instanceof JViewport viewport
              && viewport.getHeight() >= getPreferredSize().height;
    }

    @Override
    public void addNotify() {
      super.addNotify();
      KeyboardFocusManager.getCurrentKeyboardFocusManager()
          .addPropertyChangeListener("focusOwner", revealFocus);
    }

    @Override
    public void removeNotify() {
      KeyboardFocusManager.getCurrentKeyboardFocusManager()
          .removePropertyChangeListener("focusOwner", revealFocus);
      super.removeNotify();
    }

    private void reveal(Component focus) {
      if (!embeddedFiles() || !SwingUtilities.isDescendingFrom(focus, this)) return;
      var innerViewport = SwingUtilities.getAncestorOfClass(JViewport.class, focus);
      // For a list or a text area, bring its viewport into view. Its own scrolling still owns
      // the selected row or line, which can be much farther down than the outer page.
      var target = innerViewport == null || innerViewport == getParent() ? focus : innerViewport;
      scrollRectToVisible(
          SwingUtilities.convertRectangle(target, new Rectangle(target.getSize()), this));
    }
  }

  private static final class SolvePage extends StudioPanel implements Scrollable {
    SolvePage(JComponent sections) {
      super(new BorderLayout());
      setOpaque(false);
      add(PaneContent.top(sections), BorderLayout.NORTH);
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

  private enum Refresh {
    SAME_FILES,
    SAME_REVIEW,
    NEW_REVIEW
  }

  /// Keeps the reviewer's selection, tab and comment on refresh.
  void showReview(Review next, Source source) {
    showReview(next, source, CellNotice.IN_REVIEW, false);
  }

  /// @param reopened whether these are changes that were kept and then undone
  void showReview(Review next, Source source, CellNotice notice, boolean reopened) {
    var refresh = refreshKind(next, source);
    if (refresh == Refresh.NEW_REVIEW && review != null) checkpointTabSettled = false;
    agentReview = false;
    reviewSource = source;
    proposalFiles.clear();
    showSource(source, !next.files().isEmpty());
    var selectedFile = fileList.getSelectedValue();
    var selectedPath =
        refresh == Refresh.NEW_REVIEW || selectedFile == null ? null : selectedFile.path();
    // Selection listeners must not act on a model that is still being replaced.
    quiet = true;
    try {
      review = next;
      if (refresh == Refresh.NEW_REVIEW) {
        checkpointSourceRequested = false;
        fileComparison.select(null);
        layoutFileTab();
      }
      showComparison(next, notice, reopened);
      showFiles(next.files(), refresh, selectedPath);
      showAvailableViews(next);
      chooseCheckpointTab(next);
    } finally {
      quiet = false;
    }
    cards.show(content, REVIEW_CARD);
    updateAbout();
    refreshActions();
  }

  private Refresh refreshKind(Review next, Source source) {
    if (review == null
        || agentReview
        || review.checkpoint() != next.checkpoint()
        || !source.equals(reviewSource)) return Refresh.NEW_REVIEW;
    return review.files().equals(next.files()) ? Refresh.SAME_FILES : Refresh.SAME_REVIEW;
  }

  private void showSource(Source source, boolean restores) {
    reviewTitle.setText(source.title());
    extension.setText(source.extension());
    extension.setVisible(!source.extension().isEmpty());
    commentBox.setVisible(source == Source.AGENT);
    if (source == Source.AGENT) decisionFooter.add(commentBox, BorderLayout.CENTER);
    boolean checkpoint = source == Source.CHECKPOINT;
    boolean agent = source == Source.AGENT;
    button(ACCEPT).setText(checkpoint || agent ? "Keep changes" : "Accept");
    button(REJECT)
        .setText(
            (checkpoint ? "Restore checkpoint" : agent ? "Undo changes" : "Reject")
                + (restores ? "…" : ""));
  }

  private void showComparison(Review next, CellNotice notice, boolean reopened) {
    showCheckpointIdentity(next);
    summary.setText(summaryText(next));
    var design = next.design().orElse(null);
    boolean checkpoint = showingCheckpoint();
    boolean compared = design != null && design.outcome() == DesignChanges.Outcome.COMPARED;
    boolean unsaved = notice == CellNotice.UNSAVED;
    String cellNote = checkpoint ? checkpointCellNote(next, design) : next.designNote();
    String guidance =
        unsaved
            ? "Review shows the saved files. Cells and findings are hidden. "
                + "Save or undo your unsaved edits to use "
                + button(ACCEPT).getText()
                + "."
            : cellNote;
    var note = withReferences(guidance, next);
    designNote.setText(note);
    designNote.getAccessibleContext().setAccessibleName(note);
    StudioTheme.fg(designNote, unsaved ? "warning-text" : "text-secondary");
    designNote.setVisible(!note.isEmpty());
    var undo = button(REJECT).getText().replace("…", "");
    heldKits.show(next.compared().unrestored(), undo, reopenCommand(), keptBefore(next, reopened));
    tabs.setToolTipTextAt(0, checkpoint && !compared && !cellNote.isBlank() ? cellNote : null);
    changes.setVisible(!checkpoint || compared);
    if (checkpoint && !compared) changes.showMessage("", "");
    else if (design != null) changes.setChanges(design);
    else changes.showMessage("Not compared", unsaved ? "" : next.designNote());
    reviewFiles.setVisible(!checkpoint && !compared);
    engineSettings.setVisible(next.after().isEmpty());
    comparisonActions.setVisible(reviewFiles.isVisible() || engineSettings.isVisible());
  }

  private static int keptBefore(Review next, boolean reopened) {
    return reopened ? next.files().size() : 0;
  }

  /// The command that undoes the accept a close by copies records, as the menu names it.
  private String reopenCommand() {
    var kind = Proposal.AcceptanceKind.EXTENSION;
    if (Source.CHECKPOINT.equals(reviewSource)) kind = Proposal.AcceptanceKind.CHECKPOINT;
    else if (Source.AGENT.equals(reviewSource)) kind = Proposal.AcceptanceKind.AGENT;
    return "Undo " + DesignHistory.acceptanceTitle(kind);
  }

  private void showCheckpointIdentity(Review next) {
    String identity = "Checkpoint " + next.checkpoint();
    String fullDate = "Saved " + Dates.format(next.created());
    String details = identity + " · " + fullDate;
    checkpointLabel.setText(identity);
    checkpointLabel.setToolTipText(details);
    checkpointSavedAt.setText("Saved " + Dates.dayAndTime(next.created()));
    checkpointSavedAt.setToolTipText(details);
    checkpointSavedAt.getAccessibleContext().setAccessibleName(fullDate);
  }

  /// The checkpoint header is the single place that presents the published cell reason.
  private static String checkpointCellNote(Review next, @Nullable DesignChanges design) {
    if (!next.designNote().isBlank()) return next.designNote();
    if (design == null) return "No cells are available to compare.";
    return switch (design.outcome()) {
      case NO_CHECKPOINT_CELLS -> "The checkpoint has no cells to compare.";
      case NO_COMMON_REGION -> "The design has moved outside the area saved in the checkpoint.";
      case COMPARED -> "";
    };
  }

  private void chooseCheckpointTab(Review next) {
    if (!showingCheckpoint()) return;
    if (!checkpointTabSettled) {
      boolean cellChanges =
          next.design()
              .filter(d -> d.outcome() == DesignChanges.Outcome.COMPARED && !d.isEmpty())
              .isPresent();
      tabs.setSelectedIndex(!cellChanges && !next.files().isEmpty() ? 1 : 0);
      checkpointTabSettled = cellChanges || !next.files().isEmpty();
    }
    if (tabs.getSelectedIndex() == 1) checkpointSourceRequested = true;
  }

  private void showFiles(
      List<Review.FileDiff> files, Refresh refresh, @Nullable String selectedPath) {
    if (refresh != Refresh.SAME_FILES) {
      fileModel.clear();
      for (var file : files) fileModel.addElement(file);
    }
    fileScroll.setVisible(!files.isEmpty());
    fileScroll.setPreferredSize(
        new Dimension(0, ListRows.height() * Math.min(files.size(), FILE_ROWS) + 1));
    tabs.setTitleAt(1, files.isEmpty() ? "Files" : "Files " + files.size());
    if (refresh == Refresh.SAME_FILES) {
      // With no file to select, what the empty page says can still change.
      if (files.isEmpty()) showDiff(null);
      return;
    }
    if (selectedPath != null) selectFile(selectedPath);
    if (fileList.isSelectionEmpty() && !files.isEmpty()) fileList.setSelectedIndex(0);
    showDiff(fileList.getSelectedValue());
  }

  private void showAvailableViews(Review next) {
    viewAvailability(ReviewView.BEFORE, next.before().isPresent(), "The checkpoint has no cells.");
    viewAvailability(
        ReviewView.AFTER,
        next.after().isPresent(),
        next.designNote().isEmpty() ? "The engine has not provided cells yet." : next.designNote());
    if (!viewButton(view).isEnabled()) view = ReviewView.CHANGES;
    viewButton(view).setSelected(true);
  }

  private JToggleButton viewButton(ReviewView side) {
    // There is one for every view.
    return Objects.requireNonNull(viewButtons.get(side));
  }

  private void viewAvailability(ReviewView side, boolean available, String reason) {
    var button = viewButton(side);
    button.setEnabled(available);
    button.setToolTipText(available ? null : reason);
    button.getAccessibleContext().setAccessibleDescription(available ? null : reason);
  }

  static String withReferences(String message, Review review) {
    // A held kit is named, with what to do about it, on its own.
    var held = review.compared().unrestored().stream().map(LeftAlone::path).toList();
    var left =
        review.compared().leftAlone().stream().filter(file -> !held.contains(file.path())).toList();
    if (!left.isEmpty()) {
      String kept =
          "Studio can’t restore these files and leaves them as they are:\n"
              + LeftAlone.list(left, 10, "\n");
      message = message.isBlank() ? kept : message + "\n" + kept;
    }
    var inputs = review.compared().referencedData();
    if (inputs.isEmpty()) return message;
    String paths = String.join(", ", new TreeSet<>(inputs.keySet()));
    String note =
        "This design now uses "
            + paths
            + ". Undo leaves "
            + (inputs.size() == 1 ? "this existing file" : "these existing files")
            + " in place.";
    return message.isBlank() ? note : message + "\n" + note;
  }

  private static String summaryText(Review review) {
    var counts = new EnumMap<FileChange.Kind, Integer>(FileChange.Kind.class);
    for (var file : review.files()) counts.merge(file.kind(), 1, Integer::sum);
    var parts = new ArrayList<String>();
    if (counts.containsKey(FileChange.Kind.CHANGED))
      parts.add(counts.get(FileChange.Kind.CHANGED) + " changed");
    if (counts.containsKey(FileChange.Kind.ADDED))
      parts.add(counts.get(FileChange.Kind.ADDED) + " added");
    if (counts.containsKey(FileChange.Kind.DELETED))
      parts.add(counts.get(FileChange.Kind.DELETED) + " deleted");
    var files =
        review.files().isEmpty()
            ? "No design file has changed"
            : review.files().size()
                + (review.files().size() == 1 ? " file" : " files")
                + ": "
                + String.join(", ", parts);
    return files + ".";
  }

  /// Lists the changes by address on the screen that shows: the agent's, or the Changes tab.
  void setAddresses(List<AddressChanges.Change> changes) {
    if (showingAgent()) proposalFiles.setAddresses(changes);
    else {
      changeAddresses.setChanges(changes);
      addressScroll.setVisible(!changes.isEmpty());
      addressScroll.revalidate();
    }
  }

  /// The list of changes by address that is showing, for tests and for the owner's selection.
  AddressList addresses() {
    return showingAgent() ? proposalFiles.addresses() : changeAddresses;
  }

  /// Shows the current findings of the changed files, which the reviewer reads next to the changes.
  void setFindings(List<Finding> findings) {
    setFindings(findings, true);
  }

  void setFindings(List<Finding> findings, boolean current) {
    findingModel.clear();
    if (!current) {
      findingCards.show(this.findings, "unavailable");
      tabs.setTitleAt(2, "Findings");
      return;
    }
    for (var finding : findings) findingModel.addElement(finding);
    findingCards.show(this.findings, findings.isEmpty() ? "empty" : "list");
    // A pending solve is listed but is not a finding, so the tab does not count it.
    long counted =
        findings.stream()
            .filter(finding -> !Findings.NEEDS_SOLVE.equals(finding.severity()))
            .count();
    tabs.setTitleAt(2, counted == 0 ? "Findings" : "Findings " + counted);
  }

  private void activateFinding(@Nullable Finding finding) {
    if (finding != null && findingModel.contains(finding)) host.findingActivated(finding);
  }

  private void showSelectedFinding(@Nullable Finding finding) {
    findingSelection.removeAll();
    findingSelection.setVisible(finding != null);
    if (finding != null) {
      var go = Buttons.secondary("Open finding", Buttons.Height.COMPACT);
      go.setName("reviewOpenFinding");
      go.setActionCommand("finding.go-to-source");
      go.addActionListener(event -> activateFinding(finding));
      var detail = ProblemDetails.disclosure("reviewFindingDetails", FindingCopy.details(finding));
      findingSelection.add(Ui.column(StudioTheme.px("space-4"), Ui.row(0, go), detail));
    }
    findingSelection.revalidate();
    findingSelection.repaint();
  }

  private void showDiff(Review.@Nullable FileDiff file) {
    if (!fileComparison.select(file) && file != null) return;
    diffHolder.removeAll();
    if (file == null) {
      boolean unchanged = review != null && review.files().isEmpty();
      var heading = unchanged ? "No files changed" : "No file selected";
      var text =
          unchanged
              ? "No files changed since the checkpoint."
              : "Select a file to see its changes.";
      // Only a review on screen can be unchanged.
      if (unchanged && !Objects.requireNonNull(review).compared().unrestored().isEmpty()) {
        heading = "Kits held";
        text = "The kits named above are not back yet.";
      }
      diffHolder.add(
          new EmptyState(
              "design-file", Ui.heading(heading), Ui.small(text, "text-secondary"), null),
          BorderLayout.CENTER);
    } else if (!showingCheckpoint()) {
      diffHolder.add(fileComparison.body(), BorderLayout.CENTER);
    }
    diffHolder.revalidate();
    diffHolder.repaint();
  }

  private void activateFile() {
    var file = fileList.getSelectedValue();
    if (file != null) host.fileActivated(file, firstChangedLine(file));
  }

  /// The 1-based line of the file as it is now where its first change is, so the editor opens on
  /// it. A deleted file, or one with no change, gives line 1.
  static int firstChangedLine(Review.FileDiff file) {
    if (!file.text() || file.after() == null) return 1;
    var rows = TextDiff.of(file.before() == null ? "" : file.before(), file.after()).rows();
    for (int i = 0; i < rows.size(); i++) {
      if (rows.get(i).kind() == TextDiff.Kind.CONTEXT) continue;
      // A removed line has no number now, so the next line that has one stands in for it.
      for (int j = i; j < rows.size(); j++)
        if (rows.get(j).afterNumber() > 0) return rows.get(j).afterNumber();
      return Math.max(1, rows.get(Math.max(0, i - 1)).afterNumber());
    }
    return 1;
  }

  // ---- selection and comments ----

  /// Selects the row of an element, as a click in the 3D view does, without telling the host.
  void selectElementQuietly(String element) {
    quiet = true;
    try {
      changes.select(element);
    } finally {
      quiet = false;
    }
    updateAbout();
  }

  /// Selects the row of cells, as a click in the 3D view does, without telling the host.
  void selectCellsQuietly(String element, DesignChanges.CellChange cells) {
    quiet = true;
    try {
      changes.select(element, cells);
    } finally {
      quiet = false;
    }
    updateAbout();
  }

  /// Selects the file at `path` in the file list. Nothing happens when it is not listed.
  void selectFile(String path) {
    for (int i = 0; i < fileModel.size(); i++)
      if (fileModel.get(i).path().equals(path)) {
        fileList.setSelectedIndex(i);
        fileList.ensureIndexIsVisible(i);
        return;
      }
  }

  /// Keeps the change list in view while selecting the same file in the Files tab.
  @Nullable DiffView selectCheckpointSource(String path) {
    if (!showingCheckpoint()) return null;
    quiet = true;
    try {
      selectFile(path);
    } finally {
      quiet = false;
    }
    var file = checkpointFile();
    if (file == null || !file.path().equals(path) || !file.text()) return null;
    showDiff(file);
    checkpointSourceRequested = true;
    return diffView();
  }

  /// Shows the Changes tab, as a click on a change in the 3D view needs.
  void showChangesTab() {
    tabs.setSelectedIndex(0);
  }

  /// Records the file command even when the first checkpoint comparison is still being read.
  void showFilesTab() {
    if (review == null || showingCheckpoint()) checkpointTabSettled = true;
    tabs.setSelectedIndex(1);
  }

  private Optional<ChangeTree.Target> aboutChange() {
    return tabs.getSelectedIndex() == 0 ? changes.selected() : Optional.empty();
  }

  private Optional<Review.FileDiff> aboutFile() {
    return tabs.getSelectedIndex() == 1
        ? Optional.ofNullable(fileList.getSelectedValue())
        : Optional.empty();
  }

  void updateAbout() {
    var text =
        showingAgent()
            ? Optional.ofNullable(proposalFiles.selectedFile())
                .map(file -> "About " + file.path())
                .orElse("About the whole proposal")
            : aboutChange()
                .map(target -> "About element " + target.element())
                .or(() -> aboutFile().map(file -> "About " + file.path()))
                .orElse("About the whole proposal");
    about.setText(text);
  }

  /// The comment the reviewer wrote, about what is selected in the tab that is showing, or empty
  /// when the box holds no text.
  Optional<Proposal.Comment> comment() {
    var text = comment.getText().strip();
    if (text.isEmpty()) return Optional.empty();
    var element =
        showingAgent() ? Optional.<String>empty() : aboutChange().map(ChangeTree.Target::element);
    var file = showingAgent() ? Optional.ofNullable(proposalFiles.selectedFile()) : aboutFile();
    return Optional.of(
        new Proposal.Comment(
            element,
            file.map(Review.FileDiff::path),
            file.filter(f -> f.text() && f.after() != null).map(ReviewPane::firstChangedLine),
            text));
  }

  /// Empties the comment box, after its text was sent.
  void clearComment() {
    comment.setText("");
  }

  /// Puts the comment box in the reviewer's hands, for the Send back action.
  void focusComment() {
    comment.requestFocusInWindow();
  }

  /// Brings every button in line with whether its action is available now, saying why in the
  /// tooltip when it is not.
  void refreshActions() {
    var emptyReason = Availability.of(context, emptyNextAction).reason();
    emptyNext.setVisible(emptyReason == null);
    emptyNext.setEnabled(emptyReason == null);
    if (showingAgent() && resumeBar.isVisible()) {
      var reason = Availability.of(context, REVIEW_FILES).reason();
      Buttons.block(resumeComparison, reason);
    }
    if (storeReview.isVisible()) {
      var why = Availability.of(context, acceptStore.getActionCommand()).reason();
      Buttons.block(acceptStore, why);
      var notice = showingSet ? host.setAcceptNotice() : null;
      acceptBlocked.setText(notice == null ? "" : notice);
      acceptBlocked.setVisible(notice != null);
      why = Availability.of(context, REJECT).reason();
      Buttons.block(declineStore, why);
      why = Availability.of(context, ProposalController.TOGGLE_PREVIEW).reason();
      previewBefore.setEnabled(solveSide != null && why == null);
      previewProposed.setEnabled(solveSide != null && why == null);
      previewBefore.setToolTipText(why);
      previewProposed.setToolTipText(why);
    }
    if (outOfDate.isVisible()) {
      var id = host.solveAction();
      var why = id == null ? host.solveUnavailableReason() : Availability.of(context, id).reason();
      solveAgain.putClientProperty("studio.actionId", id);
      Buttons.block(solveAgain, why);
      solveAgainReason.setText(why == null ? "" : why);
      solveAgainReason.setVisible(why != null);
    }
    if (showingAgent()) proposalFiles.refreshActions();
    for (var entry : buttons.entrySet()) {
      var reason = Availability.of(context, entry.getKey()).reason();
      var button = entry.getValue();
      Buttons.block(button, reason);
      // The icon says nothing on its own, so its tooltip keeps the name beside the reason.
      if (button == refreshButton && reason != null) button.setToolTipText("Refresh. " + reason);
    }
  }

  /// The 3D view the reviewer chose.
  ReviewView view() {
    return view;
  }

  /// Chooses what the 3D view shows, as the buttons do, and tells the host.
  void chooseView(ReviewView next) {
    var button = viewButtons.get(next);
    if (button == null || !button.isEnabled()) return;
    view = next;
    quiet = true;
    try {
      button.setSelected(true);
    } finally {
      quiet = false;
    }
    host.viewChosen(next);
  }

  // ---- for tests and the owner ----

  /// The review being shown, or null when none is.
  @Nullable Review review() {
    return review;
  }

  ChangeTree changeTree() {
    return changes;
  }

  JList<Review.FileDiff> fileList() {
    return fileList;
  }

  JList<Finding> findingList() {
    return findingList;
  }

  /// The diff of the selected file, or null when the file has none to show.
  @Nullable DiffView diffView() {
    return fileComparison.text();
  }

  JTextArea commentArea() {
    return comment;
  }

  JTabbedPane tabs() {
    return tabs;
  }

  JButton button(String actionId) {
    // The constructor adds every button that is asked for.
    return Objects.requireNonNull(buttons.get(actionId));
  }

  // ---- renderers ----

  private static Icon fileIcon(String token) {
    return Icons.get("design-file", StudioTheme.px("icon-md"), token);
  }

  private ListRows.Cell fileRow(Review.FileDiff file) {
    var detail =
        switch (file.kind()) {
          case ADDED -> "Added";
          case DELETED -> "Deleted";
          case CHANGED -> "Changed";
        };
    return new ListRows.Cell(
        file.path(), detail, fileIcons.get(file.kind()), false, file.path() + " · " + detail);
  }

  /// Keeps a finding's message separate from its code and location, even in the narrow pane.
  private static final class FindingRenderer extends StudioPanel
      implements ListCellRenderer<Finding> {
    private final JLabel facts = Ui.small("", "text-secondary");
    private final JLabel message = Ui.label("", "text-primary");
    private final Map<String, Icon> icons = new HashMap<>();
    private boolean selected;
    private boolean focused;

    FindingRenderer() {
      super(new GridLayout(2, 1));
      int inset = StudioTheme.px("space-4") + StudioTheme.px("space-8");
      setBorder(Ui.pad(0, inset, 0, inset));
      setOpaque(false);
      facts.setFont(StudioTheme.font("code-small"));
      facts.setIconTextGap(StudioTheme.px("space-6"));
      message.setBorder(Ui.pad(0, StudioTheme.px("icon-md") + StudioTheme.px("space-6"), 0, 0));
      add(facts);
      add(message);
    }

    @Override
    public Component getListCellRendererComponent(
        JList<? extends Finding> list,
        Finding finding,
        int index,
        boolean selected,
        boolean focus) {
      this.selected = selected;
      focused = focus || list.hasFocus();
      var location = finding.place();
      facts.setText(location);
      var token = SeverityStyle.textToken(finding);
      var icon = icons.get(token);
      if (icon == null) {
        icon = Icons.get(SeverityStyle.iconName(finding), StudioTheme.px("icon-md"), token);
        icons.put(token, icon);
      }
      facts.setIcon(icon);
      var title = FindingCopy.title(finding);
      message.setText(title);
      var description = title + " · " + location;
      setToolTipText(description);
      getAccessibleContext().setAccessibleName(description);
      return this;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      super.paintComponent(graphics);
      if (selected) ListRows.paintSelection(graphics, getWidth(), getHeight(), focused);
    }

    @Override
    protected void paintChildren(Graphics graphics) {
      doLayout();
      super.paintChildren(graphics);
    }
  }
}
