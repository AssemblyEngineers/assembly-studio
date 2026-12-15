package org.assemblyengine.studio.workspace;

import java.awt.KeyboardFocusManager;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.documents.NewDesignFile;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.MemberValue.ElementsValue;
import org.assemblyengine.studio.serve.MemberValue.PositionsValue;
import org.assemblyengine.studio.serve.MemberValue.RecordsValue;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient.ElementTarget;
import org.assemblyengine.studio.serve.WorkspaceClient.Members;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.view3d.View3dPane;

/// Resolves current findings and solver stops to the same design addresses as the form and view.
final class DesignMessages {
  static final String GO_TO_SETTING = "finding.go-to-setting";
  static final String GO_TO_SOURCE = "finding.go-to-source";
  static final String SHOW_STOP = "solve.show-in-view";
  static final String MOVE_BLOCK = "finding.move-block";
  private static final String FETCH_WORLD = "server.fetch-world";
  private final ElementInspector inspector;
  private final Consumer<JComponent> viewport;
  private final LanguageServer lsp;
  private final EditorPanel editor;
  private final ElementSelection selection;
  private final BiConsumer<DesignAddress, String> runAt;
  private final Function<String, List<ExtensionJobs.ReportedStop>> stops;
  private final BiConsumer<Span, Span> showStop;
  private final Consumer<Findings.Finding> openFinding;
  private Consumer<Findings.Finding> showFinding;
  private BiConsumer<String, Diagnostic> newDesignFile;
  private Predicate<Path> designFileListed;
  private BiConsumer<Path, Diagnostic> moveToDesignFile;
  private Key shown;
  private AddressedMessage selectedMessage;
  private boolean selectingAddress;
  private DesignMessage.Action primary;
  private DesignMessage.Action secondary;
  private DesignMessagePanel inspectorPanel;
  private DesignAddress markedElement;
  private JobClient.Stop markedStop;
  private Refusal refusal;
  private java.util.function.Supplier<PlanHistory.World> snapshotWorld =
      () -> PlanHistory.World.UNKNOWN;
  private java.util.function.BooleanSupplier canFetch = () -> false;
  private Runnable fetch = () -> {};

  DesignMessages(
      ElementInspector inspector,
      Consumer<JComponent> viewport,
      LanguageServer lsp,
      EditorPanel editor,
      ElementSelection selection,
      BiConsumer<DesignAddress, String> runAt,
      Function<String, List<ExtensionJobs.ReportedStop>> stops,
      BiConsumer<Span, Span> showStop,
      Consumer<Findings.Finding> openFinding) {
    this.inspector = inspector;
    this.viewport = viewport;
    this.lsp = lsp;
    this.editor = editor;
    this.selection = selection;
    this.runAt = runAt;
    this.stops = stops;
    this.showStop = showStop;
    this.openFinding = openFinding;
  }

  /// Lets the Inspector know when the site's world snapshot is older than an Apply or a Roll back,
  /// as the Plan pane does, so it never says what the world holds from that snapshot.
  ///
  /// @param world what became of the world after the site's world snapshot was fetched
  /// @param canFetch whether Fetch world… can open now
  /// @param fetch opens Fetch world…, which shows its command before it runs
  void onSnapshotWorld(
      java.util.function.Supplier<PlanHistory.World> world,
      java.util.function.BooleanSupplier canFetch,
      Runnable fetch) {
    snapshotWorld = Objects.requireNonNull(world);
    this.canFetch = Objects.requireNonNull(canFetch);
    this.fetch = Objects.requireNonNull(fetch);
  }

  void onShowFinding(Consumer<Findings.Finding> callback) {
    showFinding = callback;
  }

  /// Lets a finding that tells the builder to move a block to a design file do the move: to a new
  /// file it names, or to the one the engine names when the site already has it.
  ///
  /// @param create asks for a new file, starting from the name the engine suggests or an empty
  ///   name, and moves the finding's block into it
  /// @param listed whether the site lists a design file, by its path relative to the site
  /// @param move moves the finding's block into a listed design file
  void onNewDesignFile(
      BiConsumer<String, Diagnostic> create,
      Predicate<Path> listed,
      BiConsumer<Path, Diagnostic> move) {
    newDesignFile = create;
    designFileListed = listed;
    moveToDesignFile = move;
  }

  private record Key(
      DesignMessage.Kind kind,
      String text,
      String details,
      DesignAddress address,
      boolean currentShape,
      Object source,
      String actionId,
      String actionLabel,
      String unavailable) {}

  private record AddressedMessage(DesignAddress address, Object source) {}

  private record ElementFindings(Diagnostic error, Diagnostic warning) {}

  /// Keeps transient feedback ahead of findings for the current selection.
  void refresh() {
    if (selectingAddress) return;
    clearExpiredFeedback();
    if (refusal != null) {
      publish(
          new DesignMessage(DesignMessage.Kind.WARNING, refusal.text(), "", null), null, refusal);
      inspector.stateNote(null);
      return;
    }
    if (refreshSelection()) return;
    var outside = outsideError();
    if (outside != null) {
      var finding = Findings.fromDiagnostic(outside);
      publish(outsideMessage(finding), null, outside);
      return;
    }
    publish(null, null, null);
  }

  /// A stop or refusal only belongs to the state that produced it.
  private void clearExpiredFeedback() {
    if (markedElement != null
        && stops.apply(markedElement.element()).stream()
            .noneMatch(stop -> stop.value().equals(markedStop))) {
      showStop.accept(null, null);
      markedElement = null;
      markedStop = null;
    }
    if (refusal != null
        && (!refusal.versions().equals(lsp.fileVersions())
            || !Objects.equals(refusal.element(), selection.current()))) refusal = null;
  }

  /// Shows the selected element's feedback before any error outside the selection.
  private boolean refreshSelection() {
    var elements = lsp.elements();
    var element = selectedDeclaration(elements, selection);
    if (element != null) return publishElementFeedback(element, elements);
    inspector.stateNote(null);
    return publishNameConflict(elements);
  }

  /// The name conflict itself can explain an ambiguous selection. Its source still identifies the
  /// declaration to open even when the selection cannot identify a settings form.
  private boolean publishNameConflict(List<Element> elements) {
    if (selection.current() == null) return false;
    for (var diagnostic : lsp.diagnostics()) {
      if (!"AE2001".equals(diagnostic.code()) || !SolveStanding.designError(diagnostic)) continue;
      var declaration = declarationFor(elements, diagnostic);
      if (declaration == null || !namesSelection(declaration, selection)) continue;
      var message =
          finding(Findings.fromDiagnostic(diagnostic), new DesignAddress(declaration.name(), null));
      publish(message, null, diagnostic);
      return true;
    }
    return false;
  }

  /// A design error takes precedence over a solver stop, then a warning or a quiet outcome.
  private boolean publishElementFeedback(Element element, List<Element> elements) {
    var findings = elementFindings(element, elements);
    if (findings.error() != null) {
      inspector.stateNote(null);
      publishFinding(findings.error(), element);
      return true;
    }
    if (publishSelectedStop(element.name(), members(element.name()))) return true;
    if (findings.warning() != null) {
      inspector.stateNote(null);
      publishFinding(findings.warning(), element);
      return true;
    }
    return publishSnapshotOutcome(element, elements);
  }

  /// A finding in the selection strip takes precedence within each severity.
  private ElementFindings elementFindings(Element element, List<Element> elements) {
    Diagnostic warning = null;
    Diagnostic error = null;
    for (var diagnostic : lsp.diagnostics()) {
      if (SolveStanding.of(diagnostic).needed()
          || !element.equals(declarationFor(elements, diagnostic))) continue;
      if (diagnostic.error()) {
        if (error == null || inSelectionStrip(address(element, diagnostic))) error = diagnostic;
      } else if (warning == null || inSelectionStrip(address(element, diagnostic)))
        warning = diagnostic;
    }
    return new ElementFindings(error, warning);
  }

  /// Uses the first stop in the selection strip, or the first reported stop if none is there.
  private boolean publishSelectedStop(String element, Members members) {
    var reported = stops.apply(element);
    if (reported.isEmpty()) return false;
    var stop = reported.getFirst();
    var address = stopAddress(element, members, stop.value());
    for (var candidate : reported) {
      var place = stopAddress(element, members, candidate.value());
      if (inSelectionStrip(place)) {
        stop = candidate;
        address = place;
        break;
      }
    }
    inspector.stateNote(null);
    publish(stop(members, address, stop), address, stop);
    return true;
  }

  /// Only a completed check of the current text and chosen inputs can confirm cells are in place. A
  /// missing outcome proves nothing, including when a plan adopts cells or the site is refused.
  private boolean publishSnapshotOutcome(Element element, List<Element> elements) {
    String note = null;
    for (var outcome : lsp.outcomes()) {
      if (!element.equals(declarationFor(elements, outcome))) continue;
      var world = snapshotWorld.get();
      if (world == null) break;
      if (world.kind() != PlanHistory.World.Kind.CURRENT) {
        inspector.stateNote(null);
        publish(olderSnapshot(world), null, world, false);
        return true;
      }
      if (lsp.designCurrent() && lsp.checkedWithChosenInputs() && !lsp.holdingBackErrors())
        note = FindingCopy.title(Findings.fromDiagnostic(outcome));
      break;
    }
    inspector.stateNote(note);
    return false;
  }

  /// The first source error without a resolved declaration, preferring the file the builder is
  /// looking at.
  private Diagnostic outsideError() {
    var current = selection.file();
    var elements = lsp.elements();
    Diagnostic any = null;
    for (var diagnostic : lsp.diagnostics()) {
      if (!SolveStanding.designError(diagnostic)
          || DiagnosticLocation.from(diagnostic).isEmpty()
          || declarationFor(elements, diagnostic) != null) continue;
      if (current != null && current.toString().equals(diagnostic.file())) return diagnostic;
      if (any == null) any = diagnostic;
    }
    return any;
  }

  private DesignMessage outsideMessage(Findings.Finding finding) {
    if (FindingCopy.statesExpectation(finding)) return finding(finding, null);
    var source =
        new DesignMessage.Action(GO_TO_SOURCE, "Go to source", () -> openFinding.accept(finding));
    // The preview and the Inspector offer the repair the source card offers, so it does not
    // depend on which of them the builder reads the finding in.
    var repair = designFileRepair(finding);
    return repair == null
        ? new DesignMessage(
            DesignMessage.Kind.FINDING,
            FindingCopy.headline(finding),
            FindingCopy.details(finding),
            source)
        : new DesignMessage(
            DesignMessage.Kind.FINDING,
            FindingCopy.headline(finding),
            FindingCopy.details(finding),
            repair,
            source);
  }

  /// Says in the preview and the Inspector why an out of order undo or redo changed nothing. It
  /// goes when the text, or the element the builder is on, changes.
  void refuse(String text) {
    refusal = new Refusal(text, Map.copyOf(lsp.fileVersions()), selection.current());
    refresh();
  }

  void clearRefusal() {
    if (refusal == null) return;
    refusal = null;
    refresh();
  }

  private record Refusal(String text, Map<String, Integer> versions, String element) {}

  private void publishFinding(Diagnostic diagnostic, Element element) {
    var finding = Findings.fromDiagnostic(diagnostic);
    var address = address(element, diagnostic);
    publish(finding(finding, address), address, diagnostic);
  }

  private boolean inSelectionStrip(DesignAddress address) {
    return address != null && inspector.messageInSelectionStrip(address.part());
  }

  /// A selection identifies a declaration only when its name and optional file are unique.
  static Element selectedDeclaration(List<Element> elements, ElementSelection selection) {
    var matches =
        elements.stream().filter(element -> namesSelection(element, selection)).limit(2).toList();
    return matches.size() == 1 ? matches.getFirst() : null;
  }

  private static boolean namesSelection(Element element, ElementSelection selection) {
    var file = selection.file();
    return element.name().equals(selection.current())
        && (file == null || element.path().equals(SitePath.slashed(file)));
  }

  /// The primary range wins over an anchor shared by declarations on the same line.
  static Element declarationFor(List<Element> elements, Diagnostic diagnostic) {
    if (diagnostic == null) return null;
    var inFile = elements.stream().filter(e -> e.path().equals(diagnostic.file())).toList();
    if (diagnostic.positioned()) {
      var range = findingRange(diagnostic);
      var exact = inFile.stream().filter(e -> containsRange(e, range)).limit(2).toList();
      if (!exact.isEmpty()) return exact.size() == 1 ? exact.getFirst() : null;
    }
    return anchoredDeclaration(inFile, diagnostic);
  }

  /// The engine can anchor a finding outside the declaration's range on its first line. When the
  /// engine supplies a name, the anchor must agree with it. A finding without a position needs a
  /// unique name in its file.
  private static Element anchoredDeclaration(List<Element> inFile, Diagnostic diagnostic) {
    var name = diagnostic.namedPart();
    boolean named = name != null && !name.isBlank();
    if (!diagnostic.positioned() && !named) return null;
    var matches =
        inFile.stream()
            .filter(e -> !diagnostic.positioned() || e.first() == diagnostic.line())
            .filter(e -> !named || e.name().equals(name))
            .limit(2)
            .toList();
    return matches.size() == 1 ? matches.getFirst() : null;
  }

  /// A checked range starts inside the declaration and may end at its exclusive boundary.
  static boolean containsRange(Element element, Range range) {
    var start = range.start();
    var end = range.end();
    return start.line() >= element.first()
        && (start.line() != element.first() || start.character() >= element.firstCharacter())
        && (start.line() != element.last() || start.character() < element.endCharacter())
        && end.line() <= element.last()
        && (end.line() != element.last() || end.character() <= element.endCharacter());
  }

  private static Range findingRange(Diagnostic diagnostic) {
    return new Range(
        new Position(diagnostic.line(), diagnostic.start()),
        new Position(diagnostic.line(), diagnostic.end()));
  }

  private DesignMessage olderSnapshot(PlanHistory.World world) {
    var action =
        canFetch.getAsBoolean()
            ? new DesignMessage.Action(FETCH_WORLD, "Fetch world…", fetch)
            : null;
    var text =
        switch (world.kind()) {
          case CHANGED -> world.olderSnapshot();
          case NO_SNAPSHOT -> PlanHistory.World.NO_SNAPSHOT_CHOSEN;
          default -> PlanHistory.World.UNREAD_SNAPSHOT;
        };
    return new DesignMessage(DesignMessage.Kind.STATE, text, "", action);
  }

  private void publish(DesignMessage message, DesignAddress address, Object source) {
    publish(message, address, source, true);
  }

  /// @param inView whether the 3D view shows it as well: not a word on the world snapshot, which
  ///   the view draws as it is
  private void publish(
      DesignMessage message, DesignAddress address, Object source, boolean inView) {
    selectMessageAddress(message, address, source);
    var action = message == null ? null : message.action();
    boolean inStrip = inSelectionStrip(address);
    var key =
        message == null
            ? null
            : new Key(
                message.kind(),
                message.text(),
                message.details(),
                address,
                inStrip,
                source,
                action == null ? null : action.id(),
                action == null ? null : action.label(),
                action == null ? null : action.unavailable());
    // The Inspector drops its message when the selection moves, so the same message on another
    // element has to be put back.
    if (Objects.equals(key, shown) && (inspectorPanel == null || inspector.holds(inspectorPanel)))
      return;
    shown = key;
    primary = action;
    secondary = message == null ? null : message.secondary();
    inspectorPanel = message == null ? null : inspectorNotice(message, address, source);
    inspector.choiceRepair(choiceRepair(source, address));
    inspector.showDesignMessage(inspectorPanel, inStrip);
    var notice = viewportNotice(message, address, source);
    viewport.accept(inView ? notice : null);
  }

  private static DesignMessagePanel inspectorNotice(
      DesignMessage message, DesignAddress address, Object source) {
    if (address == null
        || !(source instanceof Diagnostic diagnostic)
        || !FindingCopy.unlistedBlock(diagnostic)) return new DesignMessagePanel(message);
    return new DesignMessagePanel(
        new DesignMessage(
            message.kind(),
            FindingCopy.MISSING_BLOCK,
            message.details(),
            message.action(),
            message.secondary()));
  }

  /// A builder-facing stop reason gets a separate hint naming the affected setting.
  private DesignMessagePanel viewportNotice(
      DesignMessage message, DesignAddress address, Object source) {
    if (message == null) return null;
    var notice = new DesignMessagePanel(message);
    if (source instanceof ExtensionJobs.ReportedStop stop
        && stop.builderReason()
        && !stop.value().reason().isBlank()) {
      notice.addressHint(name(members(address.element()), address));
    }
    if (message.kind() == DesignMessage.Kind.FINDING)
      notice.putClientProperty(View3dPane.FINDING_NOTICE, Boolean.TRUE);
    return notice;
  }

  private void selectMessageAddress(DesignMessage message, DesignAddress address, Object source) {
    if (message == null || address == null || address.part() == null) {
      selectedMessage = null;
      return;
    }
    if (message.kind() == DesignMessage.Kind.EARLIER_STOP) return;
    var target = new AddressedMessage(address, source);
    if (target.equals(selectedMessage)) return;
    selectingAddress = true;
    try {
      if (inspector.selectMessageAddress(address.part())) selectedMessage = target;
    } finally {
      selectingAddress = false;
    }
  }

  String title(Findings.Finding finding) {
    var address = address(finding.diagnostic());
    return titled(name(address == null ? null : members(address.element()), address), finding);
  }

  /// Names the element or setting when the problem needs it for context.
  private static String titled(String name, Findings.Finding finding) {
    if (FindingCopy.unlistedBlock(finding.diagnostic())) {
      var element = finding.diagnostic().namedPart();
      return element == null || element.isBlank()
          ? "Unlisted block"
          : "Unlisted block in " + element;
    }
    var title = FindingCopy.title(finding);
    if (FindingCopy.syntax(finding))
      return FindingCopy.namesCharacter(finding) && !name.isEmpty() ? title + " in " + name : title;
    return prefix(name, title);
  }

  DesignMessage finding(Findings.Finding finding) {
    return finding(finding, address(finding.diagnostic()));
  }

  private DesignMessage finding(Findings.Finding finding, DesignAddress address) {
    var members = address == null ? null : members(address.element());
    String name = name(members, address);
    boolean pending =
        finding.diagnostic() != null && SolveStanding.of(finding.diagnostic()).needed();
    if (finding.diagnostic() != null && finding.diagnostic().outcome())
      return new DesignMessage(
          DesignMessage.Kind.STATE, FindingCopy.title(finding), FindingCopy.details(finding), null);
    var kind =
        pending
            ? DesignMessage.Kind.STATE
            : finding.isError() ? DesignMessage.Kind.FINDING : DesignMessage.Kind.WARNING;
    var action = pending ? null : findingNavigation(finding, address, members);
    var spatial = pending ? null : findingPreview(finding);
    var repair = spatial == null && !pending ? designFileRepair(finding) : null;
    // The way back to the source stays as the quieter link.
    if (repair != null)
      return new DesignMessage(
          kind, titled(name, finding), FindingCopy.details(finding), repair, action);
    if (action == null)
      return new DesignMessage(kind, titled(name, finding), FindingCopy.details(finding), spatial);
    return new DesignMessage(
        kind, titled(name, finding), FindingCopy.details(finding), action, spatial);
  }

  private DesignMessage.Action findingPreview(Findings.Finding finding) {
    if (showFinding == null
        || finding.cells().isEmpty() && !PreviewData.isConflict(finding.diagnostic())) return null;
    return new DesignMessage.Action(
        "scene.show-finding", "Show in view", () -> showFinding.accept(finding));
  }

  /// Syntax findings lead to the text, and a stale choice falls back to the text if still stale.
  private DesignMessage.Action findingNavigation(
      Findings.Finding finding, DesignAddress address, Members members) {
    var diagnostic = finding.diagnostic();
    if (FindingCopy.syntax(finding) || address == null || address.part() == null) {
      return DiagnosticLocation.from(diagnostic).isPresent()
          ? new DesignMessage.Action(
              GO_TO_SOURCE, "Go to source", () -> openFinding.accept(finding))
          : null;
    }
    if (diagnostic == null
        || diagnostic.choiceSource() == null
        || !staleChoiceSource(members, diagnostic))
      return action(address, GO_TO_SETTING, "Go to setting");
    return new DesignMessage.Action(
        GO_TO_SETTING,
        "Go to setting",
        () -> {
          if (currentChoice(diagnostic, address.part().member()))
            runAt.accept(address, GO_TO_SETTING);
          else openFinding.accept(finding);
        });
  }

  /// The repair for a block that `site.ae` cannot hold, or null when the finding is another one or
  /// this window creates no files. The engine's step is to move the block to a design file, and the
  /// repair does that move. A repair that only made an empty file left the block where it was.
  private DesignMessage.Action designFileRepair(Findings.Finding finding) {
    if (newDesignFile == null || !belongsInDesignFile(finding)) return null;
    String suggested = suggestedDesignFile(finding.diagnostic());
    // A name the site already has would only be refused by the dialog, so the block's new home
    // is opened instead.
    var existing =
        NewDesignFile.spelled(suggested) instanceof NewDesignFile.Accepted named
                && designFileListed.test(named.file())
            ? named.file()
            : null;
    var diagnostic = finding.diagnostic();
    var unavailable = moveUnavailable();
    // The label stays short, since the card can be narrow, and the tooltip names the file.
    return existing != null
        ? new DesignMessage.Action(
            MOVE_BLOCK,
            "Move block",
            () -> moveToDesignFile.accept(existing, diagnostic),
            "Move this block to " + suggested,
            unavailable)
        : new DesignMessage.Action(
            MOVE_BLOCK,
            "Move block…",
            () -> newDesignFile.accept(suggested, diagnostic),
            suggested.isEmpty()
                ? "Move this block to a new design file"
                : "Move this block to a new design file, " + suggested,
            unavailable);
  }

  // Diagnostics can arrive before the engine finishes checking the buffer version they name.
  private String moveUnavailable() {
    return lsp.checkingDesign()
        ? "Wait for the design check to finish before moving the block."
        : null;
  }

  /// Whether the finding is a block that `site.ae` does not accept. `site.ae` holds the site block
  /// alone, so any other block there belongs in a design file.
  private static boolean belongsInDesignFile(Findings.Finding finding) {
    var diagnostic = finding.diagnostic();
    return diagnostic != null
        && "AE2002".equals(diagnostic.code())
        && "not_accepted".equals(diagnostic.cause())
        && "site.ae".equals(diagnostic.file());
  }

  private static final java.util.regex.Pattern SUGGESTED_FILE =
      java.util.regex.Pattern.compile("`([^`/]+\\.ae)`");

  /// The file name the engine's step gives as an example, such as `platform.ae`, or an empty name
  /// when the step names none.
  ///
  /// The name is read from the step's words because the finding carries it nowhere else. That is
  /// left as it is: the name is only where the dialog starts, so a step worded another way costs
  /// the suggestion and nothing else.
  private static String suggestedDesignFile(Diagnostic diagnostic) {
    var named = SUGGESTED_FILE.matcher(diagnostic.step());
    while (named.find()) if (!named.group(1).equals("site.ae")) return named.group(1);
    return "";
  }

  private DesignAddress address(Diagnostic diagnostic) {
    var element = declarationFor(lsp.elements(), diagnostic);
    return element == null ? null : address(element, diagnostic);
  }

  private DesignAddress address(Element element, Diagnostic diagnostic) {
    var selected = inspector.currentMembers();
    var target =
        new ElementTarget(element.path(), new Position(element.first(), element.firstCharacter()));
    if (!diagnostic.positioned()
        || selected == null
        || !target.equals(selected.target())
        || !element.name().equals(selected.members().element().name()))
      return new DesignAddress(element.name(), null);
    var members = selected.members();
    var range = findingRange(diagnostic);
    if (diagnostic.choiceSource() != null && staleChoiceSource(members, diagnostic)) {
      var member = staleChoiceMember(members, diagnostic, range.start());
      return new DesignAddress(
          element.name(), member == null ? null : new ShapeId(member.name(), -1, null));
    }
    return DesignAddress.finding(
        members, range, editor.openDesignText(Path.of(element.path())).orElse(""));
  }

  private boolean staleChoiceSource(Members members, Diagnostic diagnostic) {
    return members != null
        && members.retained().stale()
        && !Objects.equals(
            members.retained().versions().get(diagnostic.file()),
            lsp.fileVersions().get(diagnostic.file()));
  }

  private boolean currentChoice(Diagnostic diagnostic, String member) {
    if (editor == null || Path.of(diagnostic.file()).startsWith(Path.of(".ae", "libraries")))
      return false;
    var version = lsp.fileVersions().get(diagnostic.file());
    return version != null
        && editor
            .openDesignText(Path.of(diagnostic.file()))
            .map(text -> diagnostic.currentChoice(text, member, version))
            .orElse(false);
  }

  private Member staleChoiceMember(Members members, Diagnostic diagnostic, Position start) {
    var key = diagnostic.namedPart();
    if (key == null
        || !inspector.currentMembers().target().path().equals(diagnostic.file())
        || !currentChoice(diagnostic, key)) return null;
    Member match = null;
    for (var member : members.members()) {
      if (!member.name().equals(key)) continue;
      var written = member.written().orElse(null);
      if (match != null
          || member.type() != MemberType.CHOICE
          || written == null
          || member.words().isEmpty()
          || !start.equals(written.range().start())) return null;
      match = member;
    }
    return match;
  }

  private MemberForm.ChoiceRepair choiceRepair(Object source, DesignAddress address) {
    if (!(source instanceof Diagnostic diagnostic)
        || diagnostic.choiceSource() == null
        || address == null
        || address.part() == null) return null;
    var members = members(address.element());
    if (!staleChoiceSource(members, diagnostic)) return null;
    var member = address.part().member();
    var finding = Findings.fromDiagnostic(diagnostic);
    var label = name(members, address);
    return new MemberForm.ChoiceRepair(
        member,
        FindingCopy.title(finding),
        word -> {
          if (!address.element().equals(selection.current())
              || !editor.repairChoice(
                  diagnostic,
                  member,
                  word,
                  "Set " + label,
                  outcome -> {
                    if (outcome instanceof WorkspaceEditApplier.Applied)
                      inspector.reportChoiceRepair(label, word);
                    else openFinding.accept(finding);
                  })) openFinding.accept(finding);
        });
  }

  private Members members(String element) {
    var current = inspector.currentMembers();
    return current != null && current.members().element().name().equals(element)
        ? current.members()
        : null;
  }

  static DesignAddress stopAddress(String element, Members members, JobClient.Stop stop) {
    var subject = stop.subject().orElse(null);
    if (subject != null && members != null && element.equals(subject.element())) {
      for (var member : members.members()) {
        if (!member.name().equals(subject.member())) continue;
        int row = subject.row().orElse(-1);
        String field = subject.field().orElse(null);
        var value = member.written().map(Member.Written::value).orElse(null);
        // A collection alone does not identify a row to repair. Its form target is Add, which
        // would suggest adding a new item even when an existing one needs changing.
        if (row < 0
            && (member.type() == MemberType.RECORDS
                || member.type() == MemberType.POSITIONS
                || member.type() == MemberType.ELEMENTS)) break;
        if (row >= 0 && row >= rows(value)) break;
        // A list of whole numbers is one field in the form, so a stop at an entry goes to that
        // field. The engine's reason names the entry.
        if (member.type() == MemberType.INTEGERS)
          return new DesignAddress(element, new ShapeId(subject.member(), -1, null));
        if (field != null && member.fields().stream().noneMatch(f -> f.name().equals(field))) break;
        return new DesignAddress(element, new ShapeId(subject.member(), row, field));
      }
    }
    return new DesignAddress(element, null);
  }

  private static int rows(MemberValue value) {
    return switch (value) {
      case RecordsValue records -> records.rows().size();
      case PositionsValue positions -> positions.points().size();
      case ElementsValue elements -> elements.names().size();
      case MemberValue.IntegersValue integers -> integers.values().size();
      case null, default -> 0;
    };
  }

  private DesignMessage stop(
      Members members, DesignAddress address, ExtensionJobs.ReportedStop stop) {
    boolean addressed = address.part() != null;
    String name = name(members, address);
    var show =
        new DesignMessage.Action(
            SHOW_STOP,
            org.assemblyengine.studio.actions.Actions.get(SHOW_STOP).name(),
            () -> locate(address, stop));
    var repair = addressed ? repair(members, address) : null;
    return repair == null
        ? stopMessage(name, stop, show, null)
        : stopMessage(name, stop, repair, stop.earlierDesign() ? null : show);
  }

  private static DesignMessage stopMessage(
      String name,
      ExtensionJobs.ReportedStop stop,
      DesignMessage.Action action,
      DesignMessage.Action secondary) {
    String text = JobReport.stopSummary(name, stop.value(), stop.builderReason());
    return new DesignMessage(
        stop.earlierDesign() ? DesignMessage.Kind.EARLIER_STOP : DesignMessage.Kind.STOP,
        stop.earlierDesign() ? "Last attempt: " + text : text,
        JobReport.stopDetail(stop.value()),
        action,
        secondary);
  }

  private void locate(DesignAddress address, ExtensionJobs.ReportedStop stop) {
    markedElement = address;
    markedStop = stop.value();
    showStop.accept(stop.value().box(), settingSpan(address));
  }

  /// The box the named setting fills: its own box, or the boxes of its row, so the view can frame
  /// the stop and what to change together. Null when the stop names no box.
  private Span settingSpan(DesignAddress address) {
    var part = address.part();
    var members = members(address.element());
    if (part == null || members == null) return null;
    for (var member : members.members()) {
      if (!member.name().equals(part.member())) continue;
      var value = member.written().map(Member.Written::value).orElse(null);
      var found = new Span[1];
      if (part.row() >= 0 && value instanceof RecordsValue records && part.row() < rows(value)) {
        for (var field : records.rows().get(part.row()).values())
          found[0] = union(found[0], box(field));
      } else found[0] = box(value);
      return found[0];
    }
    return null;
  }

  private static Span box(MemberValue value) {
    return switch (value) {
      case MemberValue.BoxValue box -> box.span();
      case PositionsValue positions when !positions.points().isEmpty() -> {
        Span span = null;
        for (var point : positions.points()) span = union(span, new Span(point, point));
        yield span;
      }
      case null, default -> null;
    };
  }

  private static Span union(Span first, Span second) {
    if (first == null) return second;
    if (second == null) return first;
    return new Span(
        new org.assemblyengine.studio.serve.Point(
            Math.min(first.min().x(), second.min().x()),
            Math.min(first.min().y(), second.min().y()),
            Math.min(first.min().z(), second.min().z())),
        new org.assemblyengine.studio.serve.Point(
            Math.max(first.max().x(), second.max().x()),
            Math.max(first.max().y(), second.max().y()),
            Math.max(first.max().z(), second.max().z())));
  }

  DesignMessage.Action repair(Members members, DesignAddress address) {
    var part = address.part();
    var facts = members.presentation().get(part.member());
    if (facts != null && part.field() != null) facts = facts.fields().get(part.field());
    if (facts != null && facts.coordinate().filter("y"::equals).isPresent()) {
      String field = part.field() == null ? part.member() : part.field();
      return action(
          address,
          "inspector.pickLevel",
          MemberNames.pickLevel(MemberNames.label(field, facts.label())));
    }
    for (var member : members.members()) {
      if (!member.name().equals(part.member())) continue;
      var type = member.type();
      if (part.field() != null) {
        type =
            member.fields().stream()
                .filter(f -> f.name().equals(part.field()))
                .findFirst()
                .map(Member.Field::type)
                .orElse(type);
      } else if (part.row() >= 0 && type == org.assemblyengine.studio.serve.MemberType.RECORDS) {
        for (var field : member.fields()) {
          if (field.type() == org.assemblyengine.studio.serve.MemberType.BOX
              || field.type() == org.assemblyengine.studio.serve.MemberType.POSITIONS) {
            var shape = new ShapeId(part.member(), part.row(), field.name());
            return action(
                new DesignAddress(address.element(), shape), GO_TO_SETTING, "Go to setting");
          }
        }
      }
      return switch (type) {
        case BOX, POSITIONS ->
            part.row() >= 0
                ? action(address, GO_TO_SETTING, "Go to setting")
                : action(address, "inspector.redraw", "Redraw");
        default -> action(address, GO_TO_SETTING, "Go to setting");
      };
    }
    return action(address, GO_TO_SETTING, "Go to setting");
  }

  private DesignMessage.Action action(DesignAddress address, String id, String label) {
    return new DesignMessage.Action(id, label, () -> runAt.accept(address, id));
  }

  private String name(Members members, DesignAddress address) {
    if (address == null) return "";
    if (members == null || address.part() == null) return address.element();
    return MemberNames.address(
        members,
        address.part(),
        name -> lsp.elements().stream().anyMatch(element -> element.name().equals(name)));
  }

  private static String prefix(String name, String title) {
    return name.isEmpty() ? title : name + ": " + title;
  }

  void toggleDetails() {
    var panel = detailsPanel();
    if (panel != null) panel.toggleDetails();
  }

  private DesignMessagePanel detailsPanel() {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    var panel =
        focus == null ? null : SwingUtilities.getAncestorOfClass(DesignMessagePanel.class, focus);
    if (panel instanceof DesignMessagePanel focused && focused.hasDetails()) return focused;
    var recovery = inspector.recoveryDetails();
    if (recovery != null) return recovery;
    return inspectorPanel != null && inspectorPanel.hasDetails() ? inspectorPanel : null;
  }

  String unavailable(String id) {
    if (DesignMessagePanel.DETAILS.equals(id) && detailsPanel() != null) return null;
    if (primary != null && id.equals(primary.id()))
      return MOVE_BLOCK.equals(id) ? moveUnavailable() : primary.unavailable();
    if (secondary != null && id.equals(secondary.id())) return null;
    return "Select a finding or solve stop that offers this action.";
  }

  void runPrimary(String id) {
    if (unavailable(id) != null) return;
    if (primary != null && id.equals(primary.id())) primary.invoke();
    else if (secondary != null && id.equals(secondary.id())) secondary.invoke();
  }
}
