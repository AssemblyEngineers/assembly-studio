package org.assemblyengine.studio.workspace.findings;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.CommandPalette;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.editor.DiagnosticLocation;
import org.assemblyengine.studio.workspace.editor.EditorComparison;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.RetainedDeclaration;
import org.assemblyengine.studio.workspace.inspector.DeclarationAttribution;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// Findings owns selection and filtering. This presenter holds the editor comparison and the
/// published row objects for one invocation. FindingFixReview owns every request and decision.
public final class FindingFixPresenter implements AutoCloseable {
  static final String REVIEW = "finding.review-fixes";
  static final String APPLY = "finding.apply-reviewed-fix";
  static final String SOURCE = "finding.open-reviewed-source";
  static final String CLOSE = EditorComparison.CLOSE_FINDING_FIX;
  private static final int FOCUS_WAIT_MILLIS = 1000;

  private final AllFindings findings;
  private final EditorPanel editor;
  private final ElementSelection selection;
  private final DockHost dock;
  private final ActionContext actions;
  private final Consumer<Finding> openSource;
  private final Supplier<@Nullable Finding> inlineFinding;
  private final LanguageServer server;
  private final FindingFixReview review;
  private final FindingFixComparison comparison;
  private final boolean demo;
  private final Runnable unsubscribe;
  private final Runnable unsubscribeSelection;
  private final Timer focusWait = new Timer(FOCUS_WAIT_MILLIS, event -> focusTimedOut());
  private @Nullable Session session;

  /// @param inlineFinding the finding whose card is open in the editor, or null, which Next and
  ///   Previous finding step from
  public FindingFixPresenter(
      DemoSite site,
      AllFindings findings,
      EditorPanel editor,
      ElementSelection selection,
      DockHost dock,
      ActionContext actions,
      Consumer<Finding> openSource,
      Supplier<@Nullable Finding> inlineFinding) {
    this.findings = findings;
    this.editor = editor;
    this.selection = selection;
    this.dock = dock;
    this.actions = actions;
    this.openSource = openSource;
    this.inlineFinding = inlineFinding;
    server = site.lsp();
    demo = site.isDemo();
    comparison = new FindingFixComparison(actions::run);
    focusWait.setRepeats(false);
    review = new FindingFixReview(server, editor, site.root(), this::eligible, this::updated);
    findings.reviewActions(actions::run, this::findingsChanged, this::comparingFixes);
    unsubscribe = actions.onAvailabilityChanged(this::placementChanged);
    unsubscribeSelection =
        selection.onChange(unused -> {
          if (comparingFixes()) showSelection();
        });
  }

  public void bind(CommandBindings commands) {
    commands.bind(REVIEW, this::start, this::startReason);
    commands.bind(APPLY, this::apply, this::applyReason);
    commands.bind(SOURCE, this::openSource, this::sourceReason);
    commands.bind(CLOSE, this::closeToSource, this::closedReason);
    commands.bind(
        "go.next-finding", () -> navigate(1, inlineFinding.get()), this::navigationReason);
    commands.bind(
        "go.prev-finding", () -> navigate(-1, inlineFinding.get()), this::navigationReason);
    refreshControls();
  }

  private @Nullable String navigationReason() {
    var busy = editor.busyReason();
    if (busy != null) return busy;
    if (findings.canNavigateFinding()) return null;
    return findings.filterText().isEmpty()
        ? "No visible findings to navigate."
        : "No findings match the filter " + findings.filterText() + ".";
  }

  private @Nullable String startReason() {
    if (demo) return "Recorded findings have no live fixes.";
    // Choosing the Live source still leaves every live finding in the site in scope.
    if (findings.filter().words().isEmpty()) return "Enter a filter to narrow the live findings.";
    if (findings.navigable().isEmpty()) return "No live findings match the filter.";
    if (session != null && session.deciding) return "The selected fix is being rechecked.";
    if (session == null && editor.comparing()) return "Pause the open comparison to review fixes.";
    if (dock.bottomExpanded()) return "Restore the Findings drawer to see the editor.";
    var maximized = dock.maximizedPane();
    if (maximized != null && !maximized.equals("editor"))
      return "Restore the expanded pane to see the editor.";
    var busy = editor.busyReason();
    if (busy != null) return busy;
    if (waitingForCheck()) return "Wait for the engine to finish checking the design.";
    return null;
  }

  private boolean waitingForCheck() {
    var state = server.state();
    return (state != LanguageServer.State.READY && state != LanguageServer.State.PAUSED)
        || server.checkingDesign()
        || server.holdingBackErrors()
        || !server.checkedWithChosenInputs()
        || server.checkStop().isPresent();
  }

  private void start() {
    if (session != null && !session.terminal()) {
      focusComparison();
      return;
    }
    end(null);
    if (!drawerVisible()) dock.showPane("findings");
    if (!dock.isOpen("editor")) dock.showPane("editor");
    boolean fromReview = reviewSelected();
    session = new Session(findings.filter(), editor.sourceRevision(), fromReview);
    if (!editor.showFindingComparison(comparison, this::yieldComparison)) {
      end("Pause the open comparison to review fixes.");
      return;
    }
    if (findings.selectedLiveFinding() == null) findings.step(1, null);
    review.refresh();
    focusComparison();
  }

  private void focusComparison() {
    if (!placementCurrent()) return;
    var target = comparison.controlsFocusTarget();
    var destination = SwingUtilities.getWindowAncestor(target);
    var focusedWindow = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow();
    // Only the floating drawer can hand focus across windows. A popup or another workspace
    // may still hold the keyboard while the comparison opens.
    if (destination != null
        && focusedWindow != null
        && destination != focusedWindow
        && dock.isFloating("findings")
        && focusedWindow == SwingUtilities.getWindowAncestor(findings.surface())) {
      if (target.isShowing()) target.requestFocus();
    } else FocusReturn.request(target);
  }

  private boolean drawerVisible() {
    return "findings".equals(dock.selectedDrawerPane()) || dock.isFloating("findings");
  }

  private boolean reviewSelected() {
    return "review".equals(dock.selectedTaskPane());
  }

  private boolean placementCurrent() {
    return session != null
        && drawerVisible()
        && !dock.bottomExpanded()
        && dock.isOpen("editor")
        && (dock.maximizedPane() == null || "editor".equals(dock.maximizedPane()))
        && (!session.deciding || !editor.comparing())
        && (session.fromReview || !reviewSelected());
  }

  private List<Diagnostic> eligible() {
    var session = this.session;
    if (session == null || !placementCurrent() || !session.filter.equals(findings.filter()))
      return List.of();
    // Once accepted, the model can mount the target file as part of that decision.
    if (!session.deciding && !session.source.equals(editor.sourceRevision())) return List.of();
    return findings.navigable().stream().map(Finding::diagnostic).toList();
  }

  private void findingsChanged() {
    if (session != null && !session.filter.equals(findings.filter()))
      end("The filter changed. Review fixes again.");
    else if (session != null && !session.deciding) {
      var handoff = session.handoff;
      if (handoff != null && !Objects.equals(handoff.finding(), findings.selectedLiveFinding()))
        retireHandoff();
      showSelection();
    }
    refreshControls();
  }

  public void commandStarted() {
    retireHandoff();
  }

  public void placementChanged() {
    if (session != null && !placementCurrent()) end(null);
    if (session != null
        && session.handoff != null
        && !session.handoff.source().equals(editor.sourceRevision())) retireHandoff();
    refreshControls();
  }

  public void focusChanged(Component focus) {
    var current = session;
    if (current == null) return;
    var handoff = current.handoff;
    if (handoff != null && focus == handoff.target()) {
      SwingUtilities.invokeLater(() -> finishHandoff(current, handoff));
      return;
    }
    if (handoff != null && focus != handoff.paletteOrigin()) retireHandoff();
    var pane = dock.paneContaining(focus);
    if (pane != null && !pane.equals("findings") && !pane.equals("editor"))
      end(current.deciding ? "The fix review closed when you switched panes." : null);
  }

  private void updated(FindingFixReview.Update update) {
    if (session == null) return;
    if (!placementCurrent()) {
      end(null);
      return;
    }
    session.update = update;
    if (session.deciding) {
      // A busy update always says what it is doing.
      if (update.busy()) actions.status(Objects.requireNonNull(update.message()));
      else end(update.message());
    } else showSelection();
    refreshControls();
  }

  private void showSelection() {
    var finding = findings.selectedLiveFinding();
    var row = selectedRow();
    var elements = server.elements();
    // Every caller has found a review open.
    var session = Objects.requireNonNull(this.session);
    var declaration =
        finding == null
            ? null
            : DeclarationAttribution.declarationFor(
                elements, Objects.requireNonNull(finding.diagnostic()));
    comparison.show(
        finding,
        row,
        session.update,
        reviewedElement(row, declaration),
        finding == null ? null : previewContext(elements, declaration),
        applyReason(),
        sourceReason());
  }

  /// A name describes the proposed edit only if every replacement is within that declaration.
  private @Nullable String reviewedElement(
      FindingFixReview.@Nullable Row row, @Nullable Element declaration) {
    if (row == null || !row.applicable() || row.snippets().isEmpty() || declaration == null)
      return null;
    var retained =
        RetainedDeclaration.find(server, declaration.name(), Path.of(declaration.path()));
    if (retained == null || !retained.matches(declaration)) return null;
    return row.snippets().stream()
            .allMatch(edit -> DeclarationAttribution.containsRange(declaration, edit.range()))
        ? declaration.name()
        : null;
  }

  /// The comparison reviews a source edit without taking over the preview's working selection.
  private @Nullable String previewContext(List<Element> elements, @Nullable Element declaration) {
    var name = selection.current();
    if (name == null) return null;
    var selected = DeclarationAttribution.selectedDeclaration(elements, name, selection.file());
    if (selected != null && selected.equals(declaration)) return null;
    var file = selection.file();
    if (file == null && selected != null) file = Path.of(selected.path());
    var subject = file == null ? name : name + " in " + file;
    return "Preview selection stays on " + subject + ".";
  }

  private FindingFixReview.@Nullable Row selectedRow() {
    var selected = findings.selectedLiveFinding();
    if (session == null || selected == null) return null;
    return session.update.rows().stream()
        .filter(row -> row.diagnostic().equals(selected.diagnostic()))
        .findFirst()
        .orElse(null);
  }

  private @Nullable String closedReason() {
    return session == null ? "Open a fix review first." : null;
  }

  private @Nullable String applyReason() {
    if (session == null) return closedReason();
    if (session.update.busy() || session.deciding) return "Wait for the fix check to finish.";
    if (eligible().isEmpty()) return "The findings or design text changed. Review fixes again.";
    var busy = editor.busyReason();
    if (busy != null) return busy;
    var row = selectedRow();
    return row == null ? "Select a finding with a proposed fix." : row.reason();
  }

  private @Nullable String sourceReason() {
    if (session == null || session.deciding) return "Open a fix comparison first.";
    var busy = editor.busyReason();
    if (busy != null) return busy;
    var finding = findings.selectedLiveFinding();
    if (finding == null) return "Select a live finding in the drawer.";
    return DiagnosticLocation.fromFinding(finding).isEmpty()
        ? "This finding has no usable source location."
        : null;
  }

  private void apply() {
    var row = selectedRow();
    afterComparisonFocus(() -> apply(row));
  }

  private void apply(FindingFixReview.@Nullable Row row) {
    var reason = applyReason();
    if (reason != null || selectedRow() != row) {
      actions.status(reason == null ? "The selected fix changed. Review it again." : reason);
      return;
    }
    // No reason against applying means that a review is open.
    var accepted = Objects.requireNonNull(session);
    // A decision that needs an unopened file returns through the normal source workflow.
    // Keep the decision in Findings while that workflow owns the editor.
    editor.closeFindingComparison(comparison);
    if (session != accepted) return;
    accepted.deciding = true;
    if (placementCurrent()) review.accept(row);
    else end("The workspace changed. Review fixes again.");
  }

  private void openSource() {
    var selected = findings.selectedLiveFinding();
    afterComparisonFocus(() -> {
      var reason = sourceReason();
      if (reason != null || !Objects.equals(findings.selectedLiveFinding(), selected)) {
        actions.status(
            reason == null ? "The selected finding changed. Choose its source again." : reason);
        return;
      }
      end(null);
      // With no reason against it, a finding is selected, and it is the one asked about.
      openSource.accept(Objects.requireNonNull(selected));
    });
  }

  /// Removing a focused Swing card can queue traversal to another pane. Give focus to the drawer
  /// first, so both the decision and a source jump start from a stable work surface.
  private void afterComparisonFocus(Runnable action) {
    retireHandoff();
    var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var focused = keys.getPermanentFocusOwner();
    var origin = CommandPalette.focusBeforePalette(focused);
    if (!editor.comparisonHasFocus(origin) && !editor.comparisonHasFocus(keys.getFocusOwner())) {
      action.run();
      return;
    }
    // The comparison only holds focus while a review is open.
    var current = Objects.requireNonNull(session);
    var handoff =
        new Handoff(
            findings.listFocusTarget(),
            origin == focused ? null : origin,
            findings.selectedLiveFinding(),
            editor.sourceRevision(),
            System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(FOCUS_WAIT_MILLIS),
            action);
    current.handoff = handoff;
    focusWait.start();
    if (origin == focused) requestHandoff(current, handoff);
    else SwingUtilities.invokeLater(() -> requestHandoff(current, handoff));
  }

  private void requestHandoff(Session current, Handoff handoff) {
    if (session != current || current.handoff != handoff) return;
    if (handoff.expired()) {
      focusTimedOut();
      return;
    }
    var target = handoff.target();
    var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    if (keys.getPermanentFocusOwner() == target && keys.getFocusOwner() == target) {
      finishHandoff(current, handoff);
      return;
    }
    var window = SwingUtilities.getWindowAncestor(target);
    if (window != null && window != SwingUtilities.getWindowAncestor(comparison)) {
      // A floating drawer belongs to another window and requires a cross-window request.
      target.requestFocus();
    } else FocusReturn.request(target);
  }

  private void finishHandoff(Session current, Handoff handoff) {
    if (session != current || current.handoff != handoff) return;
    if (handoff.expired()) {
      focusTimedOut();
      return;
    }
    retireHandoff();
    var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    if (placementCurrent()
        && handoff.source().equals(editor.sourceRevision())
        && keys.getPermanentFocusOwner() == handoff.target()
        && keys.getFocusOwner() == handoff.target()) handoff.action().run();
  }

  private void focusTimedOut() {
    if (session == null || session.handoff == null) return;
    if (!session.handoff.expired()) {
      focusWait.restart();
      return;
    }
    retireHandoff();
    actions.status("Studio couldn’t focus Findings. Run the command again.");
  }

  private void retireHandoff() {
    if (session != null) session.handoff = null;
    focusWait.stop();
  }

  private void closeToSource() {
    boolean moveFocus = placementCurrent();
    end(null);
    if (moveFocus) editor.focusText();
  }

  private void yieldComparison() {
    boolean focused =
        editor.comparisonHasFocus(
            java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
    end(null);
    if (focused && !reviewSelected()) editor.focusText();
  }

  public void navigate(int direction, @Nullable Finding current) {
    if (comparingFixes()) {
      findings.step(direction, findings.selectedLiveFinding());
      return;
    }
    if (session != null) end(null);
    var origin = "findings".equals(dock.focusedPane()) ? findings.selectedLiveFinding() : current;
    findings.navigate(direction, origin);
  }

  private boolean comparingFixes() {
    return session != null && !session.deciding;
  }

  private void end(@Nullable String message) {
    retireHandoff();
    if (session != null) {
      session = null;
      review.clear();
      editor.closeFindingComparison(comparison);
    }
    if (message != null) actions.status(message);
    refreshControls();
  }

  private void refreshControls() {
    findings.reviewControls(startReason(), session != null && session.deciding);
    comparison.availability(applyReason(), sourceReason());
  }

  @Override
  public void close() {
    unsubscribe.run();
    unsubscribeSelection.run();
    retireHandoff();
    session = null;
    review.close();
    editor.closeFindingComparison(comparison);
  }

  private static final class Session {
    private final AllFindings.Filter filter;
    private final EditorPanel.SourceRevision source;
    private final boolean fromReview;
    private FindingFixReview.Update update = new FindingFixReview.Update(List.of(), true, null);
    private @Nullable Handoff handoff;
    private boolean deciding;

    Session(AllFindings.Filter filter, EditorPanel.SourceRevision source, boolean fromReview) {
      this.filter = filter;
      this.source = source;
      this.fromReview = fromReview;
    }

    boolean terminal() {
      return !update.busy() && update.rows().isEmpty();
    }
  }

  private record Handoff(
      JComponent target,
      @Nullable Component paletteOrigin,
      @Nullable Finding finding,
      EditorPanel.SourceRevision source,
      long deadline,
      Runnable action) {
    boolean expired() {
      return System.nanoTime() - deadline >= 0;
    }
  }
}
