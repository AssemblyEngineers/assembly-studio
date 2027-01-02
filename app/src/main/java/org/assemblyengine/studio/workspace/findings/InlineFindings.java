package org.assemblyengine.studio.workspace.findings;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.editor.AeEditor.FindingMark;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.inspector.DesignMessage;
import org.assemblyengine.studio.workspace.inspector.DesignMessages;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.jspecify.annotations.Nullable;

/// The finding card open in the source editor, and the finding marks beside its lines.
///
/// At most one card is open. It belongs to one finding in one editor at one line, and it closes
/// when the editor changes, the finding moves to another line, or the engine stops reporting it.
/// Its Apply fix button acts only while the card still shows the finding it was made for.
public final class InlineFindings {
  private final EditorPanel editor;
  private final LanguageServer lsp;
  private final AllFindings findings;
  private final DesignMessages messages;
  private final Consumer<String> run;
  private final Consumer<Findings.Finding> open;
  private @Nullable FindingNavigation navigation;

  public void navigation(FindingNavigation navigation) {
    this.navigation = navigation;
  }

  private Findings.@Nullable Finding finding;
  private @Nullable FindingCard card;
  private @Nullable AeEditor shownIn;
  private int line;

  /// @param run runs a window action, as a key or button in the card would
  /// @param open opens a finding from its mark
  public InlineFindings(
      EditorPanel editor,
      LanguageServer lsp,
      AllFindings findings,
      DesignMessages messages,
      Consumer<String> run,
      Consumer<Findings.Finding> open) {
    this.editor = editor;
    this.lsp = lsp;
    this.findings = findings;
    this.messages = messages;
    this.run = run;
    this.open = open;
  }

  /// The finding whose card is open, or null.
  public Findings.@Nullable Finding finding() {
    return finding;
  }

  /// Closes a card that no longer matches the selected editor or the engine's findings, and
  /// refreshes the marks in the selected editor.
  public void sync() {
    var active = editor.selectedEditor();
    var text = active == null ? null : repairText(active);
    if (shownIn != null && (shownIn != active || !current(text))) {
      shownIn.hideCard();
      shownIn = null;
      finding = null;
      card = null;
    }
    if (card != null && active != null && active.cardOpen())
      card.refreshMove(messages.finding(Objects.requireNonNull(finding)).action());
    for (var tab : editor.openTabs()) {
      if (tab.editor == active) syncMarks(tab.editor, text);
      else syncMarks(tab.editor, repairText(tab.editor));
    }
  }

  /// Keep the line that led to the card across an asynchronous jump to another file.
  record MarkedLine(AeEditor editor, int line) {}

  /// Opens the card for `shown` at the caret, if its file is the selected editor's.
  ///
  /// @return the card, or null when the finding is in another file
  @Nullable FindingCard show(Findings.Finding shown, @Nullable MarkedLine origin) {
    var active = editor.selectedEditor();
    if (active == null || !active.file().toString().equals(diagnosticOf(shown).file())) return null;
    if (shownIn != null && shownIn != active) shownIn.hideCard();
    finding = shown;
    shownIn = active;
    line = active.area().getCaretLineNumber();
    var opened = new FindingCard(message(shown), () -> run.accept("finding.close"));
    card = opened;
    if (navigation != null) {
      var marked = origin == null ? new MarkedLine(active, line) : origin;
      opened.links(diagnosticOf(shown), navigation, relatedAt(marked, shown));
    }
    opened.bindFindingKeys(run::accept);
    active.showCard(line, opened, false);
    opened.scrollRectToVisible(new Rectangle(opened.getSize()));
    return opened;
  }

  public void close() {
    // Bound with closeReason, which refuses without a card.
    Objects.requireNonNull(shownIn).closeCard();
  }

  public @Nullable String closeReason() {
    return shownIn == null || finding == null || !shownIn.cardOpen() ? "No finding is open." : null;
  }

  public @Nullable String fixReason() {
    var reason = closeReason();
    if (reason != null) return reason;
    if (diagnosticOf(finding).fixTitle().isBlank()) return "This finding has no fix.";
    if (editor.comparing()) return "Open the working file to use its inline fix.";
    return editor.busyReason();
  }

  public void fix() {
    editor.applyFindingFix(diagnosticOf(finding));
  }

  /// Binds the open card's Close and Apply fix.
  public void bind(CommandBindings commands) {
    commands.bind("finding.close", this::close, this::closeReason);
    commands.bind("finding.fix", this::fix, this::fixReason);
  }

  private @Nullable String repairText(AeEditor active) {
    String path = active.file().toString();
    int length = active.area().getDocument().getLength();
    for (var live : findings.live()) {
      var diagnostic = diagnosticOf(live);
      if (!diagnostic.related().isEmpty() || diagnostic.endLine() != diagnostic.line())
        return active.area().getText();
      var repair = diagnostic.repairLocation();
      if (repair != null && repair.sourceLength() == length && path.equals(diagnostic.file()))
        return active.area().getText();
    }
    return null;
  }

  private void syncMarks(AeEditor active, @Nullable String text) {
    var byLine = new HashMap<Integer, Findings.Finding>();
    String path = active.file().toString();
    int lines = active.area().getLineCount();
    for (var live : findings.live()) {
      var diagnostic = diagnosticOf(live);
      if (text != null && !diagnostic.matchesSource(text)) continue;
      int at = diagnostic.displayRange(text).line();
      if (!diagnostic.positioned() || !path.equals(diagnostic.file()) || at < 0 || at >= lines)
        continue;
      byLine.merge(at, live, (first, next) -> !first.isError() && next.isError() ? next : first);
    }
    var lineMarks = new HashMap<Integer, FindingMark>();
    byLine.forEach((at, marked) -> {
      var icon =
          Icons.get(
              SeverityStyle.iconName(marked),
              StudioTheme.px("icon-sm"),
              SeverityStyle.textToken(marked));
      String title = messages.title(marked);
      lineMarks.put(
          at,
          new FindingMark(
              FindingCopy.inlineTitle(marked, title),
              FindingCopy.plain(title),
              icon,
              () -> open.accept(marked)));
    });
    if (text != null) addRelatedMarks(active, text, lineMarks);
    active.findingMarks(lineMarks);
  }

  /// A line has one gutter mark. Its card also offers every other finding linked to the line.
  private List<FindingCard.RelatedAction> relatedAt(MarkedLine marked, Findings.Finding shown) {
    var active = marked.editor();
    var others = new ArrayList<FindingCard.RelatedAction>();
    var text = active.area().getText();
    for (var live : findings.live()) {
      if (live.equals(shown)) continue;
      var diagnostic = diagnosticOf(live);
      for (var link : diagnostic.related()) {
        if (marked.line() != link.range().line()
            || !active.file().equals(link.file())
            || !link.matches(text)) continue;
        others.add(
            new FindingCard.RelatedAction(
                link.label(),
                () -> {
                  if (lsp.diagnostics().contains(diagnostic)
                      && link.matches(active.area().getText())) openFromMark(live, marked);
                }));
      }
    }
    return others;
  }

  private void addRelatedMarks(AeEditor active, String text, Map<Integer, FindingMark> lineMarks) {
    for (var live : findings.live()) {
      var diagnostic = diagnosticOf(live);
      for (var link : diagnostic.related()) {
        if (!active.file().equals(link.file()) || !link.matches(text)) continue;
        var icon = Icons.get("info", StudioTheme.px("icon-sm"), "text-secondary");
        lineMarks.putIfAbsent(
            link.range().line(),
            new FindingMark(
                link.label(),
                link.label(),
                icon,
                () -> {
                  if (lsp.diagnostics().contains(diagnostic)
                      && link.matches(active.area().getText()))
                    openFromMark(live, new MarkedLine(active, link.range().line()));
                }));
      }
    }
  }

  private void openFromMark(Findings.Finding live, MarkedLine marked) {
    if (navigation != null) navigation.open(live, marked);
  }

  private boolean current(@Nullable String text) {
    var diagnostic = diagnosticOf(finding);
    return (text == null || diagnostic.matchesSource(text))
        && diagnostic.displayRange(text).line() == line
        && lsp.diagnostics().contains(diagnostic);
  }

  /// The diagnostic of a live finding. Marks, cards and repair text are made from live ones only,
  /// and an editor with a card has its finding.
  private static LanguageServer.Diagnostic diagnosticOf(Findings.@Nullable Finding shown) {
    return Objects.requireNonNull(Objects.requireNonNull(shown).diagnostic());
  }

  private DesignMessage message(Findings.Finding shown) {
    var message = messages.finding(shown);
    if (diagnosticOf(shown).fixTitle().isBlank()
        || message.action() != null && !DesignMessages.GO_TO_SOURCE.equals(message.action().id()))
      return message;
    var fix =
        new DesignMessage.Action(
            "finding.fix",
            "Apply fix",
            () -> {
              if (finding == shown) run.accept("finding.fix");
            },
            "Apply the engine’s fix to the working file.");
    return new DesignMessage(
        message.kind(),
        FindingCopy.unlistedBlock(shown.diagnostic())
            ? FindingCopy.plain(diagnosticOf(shown).fixTitle())
            : message.text(),
        message.details(),
        fix,
        message.secondary());
  }
}
