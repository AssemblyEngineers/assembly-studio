package org.assemblyengine.studio.workspace.inspector;

import java.awt.KeyboardFocusManager;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.documents.NewDesignFile;
import org.assemblyengine.studio.documents.StudioDocument.WorldSite;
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
import org.assemblyengine.studio.workspace.command.PlanHistory;
import org.assemblyengine.studio.workspace.editor.BlockMove;
import org.assemblyengine.studio.workspace.editor.DiagnosticLocation;
import org.assemblyengine.studio.workspace.preview.PreviewData;
import org.assemblyengine.studio.workspace.run.JobReport;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.jspecify.annotations.Nullable;

/// Resolves current findings and solver stops to the same design addresses as the form and view.
public final class DesignMessages {
  public static final String GO_TO_SETTING = "finding.go-to-setting";
  public static final String GO_TO_SOURCE = "finding.go-to-source";
  static final String SHOW_STOP = "solve.show-in-view";
  public static final String MOVE_BLOCK = "finding.move-block";
  private static final String FETCH_WORLD = "server.fetch-world";

  /// What a message reads and changes in the editor: the text of an open design file, and a stale
  /// choice set to one of its words.
  public record Editing(Function<Path, Optional<String>> openText, ChoiceRepair repair) {}

  /// Sets the setting `member` that `finding` names to `word`, as one undoable edit called `title`,
  /// and says whether the editor could start it.
  @FunctionalInterface
  public interface ChoiceRepair {
    boolean repair(
        Diagnostic finding,
        String member,
        String word,
        String title,
        Consumer<WorkspaceEditApplier.Outcome> done);
  }

  private final ElementInspector inspector;
  private final Consumer<@Nullable JComponent> viewport;
  private final LanguageServer lsp;
  private final Editing editor;
  private final ElementSelection selection;
  private final BiConsumer<DesignAddress, String> runAt;
  private final Function<String, List<ReportedStop>> stops;
  private final BiConsumer<@Nullable Span, @Nullable Span> showStop;
  private final Consumer<Findings.Finding> openFinding;
  private @Nullable Consumer<Findings.Finding> showFinding;
  private @Nullable Consumer<ReportedStop> stopSource;

  public void onStopSource(Consumer<ReportedStop> source) {
    stopSource = source;
  }

  private @Nullable WorldSite moveSite;
  private @Nullable BiConsumer<String, Diagnostic> newDesignFile;
  private @Nullable Predicate<Path> designFileListed;
  private @Nullable BiConsumer<Path, Diagnostic> moveToDesignFile;
  private @Nullable Key shown;
  private @Nullable AddressedMessage selectedMessage;
  private boolean selectingAddress;
  private DesignMessage.@Nullable Action primary;
  private DesignMessage.@Nullable Action secondary;
  private @Nullable DesignMessagePanel inspectorPanel;
  private @Nullable DesignAddress markedElement;
  private JobClient.@Nullable Stop markedStop;
  private @Nullable Refusal refusal;
  private java.util.function.Supplier<PlanHistory.@Nullable World> snapshotWorld =
      () -> PlanHistory.World.UNKNOWN;
  private java.util.function.BooleanSupplier canFetch = () -> false;
  private Runnable fetch = () -> {};

  public DesignMessages(
      ElementInspector inspector,
      Consumer<@Nullable JComponent> viewport,
      LanguageServer lsp,
      Editing editor,
      ElementSelection selection,
      BiConsumer<DesignAddress, String> runAt,
      Function<String, List<ReportedStop>> stops,
      BiConsumer<@Nullable Span, @Nullable Span> showStop,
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
  public void onSnapshotWorld(
      java.util.function.Supplier<PlanHistory.@Nullable World> world,
      java.util.function.BooleanSupplier canFetch,
      Runnable fetch) {
    snapshotWorld = Objects.requireNonNull(world);
    this.canFetch = Objects.requireNonNull(canFetch);
    this.fetch = Objects.requireNonNull(fetch);
  }

  public void onShowFinding(Consumer<Findings.Finding> callback) {
    showFinding = callback;
  }

  /// Lets a finding that tells the builder to move a block to a design file do the move: to a new
  /// file it names, or to the one the engine names when the site already has it.
  ///
  /// @param create asks for a new file, starting from the name the engine suggests or an empty
  ///   name, and moves the finding's block into it
  /// @param listed whether the site lists a design file, by its path relative to the site
  /// @param move moves the finding's block into a listed design file
  public void onNewDesignFile(
      BiConsumer<String, Diagnostic> create,
      Predicate<Path> listed,
      BiConsumer<Path, Diagnostic> move) {
    newDesignFile = create;
    designFileListed = listed;
    moveToDesignFile = move;
  }

  public void onNewDesignFile(
      WorldSite site,
      BiConsumer<String, Diagnostic> create,
      Predicate<Path> listed,
      BiConsumer<Path, Diagnostic> move) {
    moveSite = site;
    onNewDesignFile(create, listed, move);
  }

  private record Key(
      DesignMessage.Kind kind,
      String text,
      String details,
      @Nullable DesignAddress address,
      boolean currentShape,
      @Nullable Object source,
      @Nullable String actionId,
      @Nullable String actionLabel,
      @Nullable String unavailable) {}

  private record AddressedMessage(DesignAddress address, @Nullable Object source) {}

  private record ElementFindings(
      @Nullable Diagnostic error, @Nullable Diagnostic planError, @Nullable Diagnostic warning) {}

  /// Keeps transient feedback ahead of findings for the current selection.
  public void refresh() {
    if (selectingAddress) return;
    clearExpiredFeedback();
    if (refusal != null) {
      publish(
          new DesignMessage(DesignMessage.Kind.WARNING, refusal.text(), "", null), null, refusal);
      inspector.stateNote(null);
      return;
    }
    var attribution = new DeclarationAttribution(lsp.elements());
    if (refreshSelection(attribution)) return;
    var outside = outsideError(attribution);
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
  private boolean refreshSelection(DeclarationAttribution attribution) {
    var element = attribution.selectedDeclaration(selection.current(), selection.file());
    if (element != null) return publishElementFeedback(element, attribution);
    inspector.stateNote(null);
    return publishNameConflict(attribution);
  }

  /// The name conflict itself can explain an ambiguous selection. Its source still identifies the
  /// declaration to open even when the selection cannot identify a settings form.
  private boolean publishNameConflict(DeclarationAttribution attribution) {
    var name = selection.current();
    if (name == null) return false;
    var selectedFile = selection.file();
    var file = selectedFile == null ? null : SitePath.slashed(selectedFile);
    for (var diagnostic : lsp.diagnostics()) {
      if (!"AE2001".equals(diagnostic.code())
          || !SolveStanding.designError(diagnostic)
          || file != null && !file.equals(diagnostic.file())) continue;
      var declaration = attribution.declarationFor(diagnostic);
      if (declaration == null || !name.equals(declaration.name())) continue;
      var message =
          finding(Findings.fromDiagnostic(diagnostic), new DesignAddress(declaration.name(), null));
      publish(message, null, diagnostic);
      return true;
    }
    return false;
  }

  /// In order: an error that refuses a solve, a stop of the current source, an error that stops
  /// only the plan, a stop from an earlier source, a warning, a quiet outcome. A solve starts
  /// beside an error of the plan, and when it stops, this message is where the reason is read.
  private boolean publishElementFeedback(Element element, DeclarationAttribution attribution) {
    var findings = elementFindings(element, attribution);
    var reported = stops.apply(element.name());
    var current = reported.stream().filter(stop -> !stop.earlierDesign()).toList();
    return publishElementFinding(findings.error(), element)
        || publishSelectedStop(element.name(), current)
        || publishElementFinding(findings.planError(), element)
        || publishSelectedStop(element.name(), reported)
        || publishElementFinding(findings.warning(), element)
        || publishSnapshotOutcome(element, attribution);
  }

  private boolean publishElementFinding(@Nullable Diagnostic diagnostic, Element element) {
    if (diagnostic == null) return false;
    inspector.stateNote(null);
    publishFinding(diagnostic, element);
    return true;
  }

  /// A finding in the selection strip takes precedence within each severity.
  private ElementFindings elementFindings(Element element, DeclarationAttribution attribution) {
    Diagnostic warning = null;
    Diagnostic error = null;
    Diagnostic planError = null;
    for (var diagnostic : lsp.diagnostics()) {
      if (SolveStanding.of(diagnostic).needed() || !attribution.attributesTo(element, diagnostic))
        continue;
      if (!diagnostic.error()) {
        if (warning == null || inSelectionStrip(address(element, diagnostic))) warning = diagnostic;
      } else if (SolveStanding.stopsOnlyThePlan(diagnostic)) {
        if (planError == null || inSelectionStrip(address(element, diagnostic)))
          planError = diagnostic;
      } else if (error == null || inSelectionStrip(address(element, diagnostic))) {
        error = diagnostic;
      }
    }
    return new ElementFindings(error, planError, warning);
  }

  /// Uses the first stop in the selection strip, or the first reported stop if none is there.
  private boolean publishSelectedStop(String element, List<ReportedStop> reported) {
    if (reported.isEmpty()) return false;
    var members = members(element);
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
  private boolean publishSnapshotOutcome(Element element, DeclarationAttribution attribution) {
    String note = null;
    for (var outcome : lsp.outcomes()) {
      if (!attribution.attributesTo(element, outcome)) continue;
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
  private @Nullable Diagnostic outsideError(DeclarationAttribution attribution) {
    var current = selection.file();
    Diagnostic any = null;
    for (var diagnostic : lsp.diagnostics()) {
      if (!SolveStanding.designError(diagnostic)
          || DiagnosticLocation.from(diagnostic).isEmpty()
          || attribution.declarationFor(diagnostic) != null) continue;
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
  public void refuse(String text) {
    refusal = new Refusal(text, Map.copyOf(lsp.fileVersions()), selection.current());
    refresh();
  }

  public void clearRefusal() {
    if (refusal == null) return;
    refusal = null;
    refresh();
  }

  private record Refusal(String text, Map<String, Integer> versions, @Nullable String element) {}

  private void publishFinding(Diagnostic diagnostic, Element element) {
    var finding = Findings.fromDiagnostic(diagnostic);
    var address = address(element, diagnostic);
    publish(finding(finding, address), address, diagnostic);
  }

  private boolean inSelectionStrip(@Nullable DesignAddress address) {
    return address != null && inspector.messageInSelectionStrip(address.part());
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

  private void publish(
      @Nullable DesignMessage message, @Nullable DesignAddress address, @Nullable Object source) {
    publish(message, address, source, true);
  }

  /// @param inView whether the 3D view shows it as well: not a word on the world snapshot, which
  ///   the view draws as it is
  private void publish(
      @Nullable DesignMessage message,
      @Nullable DesignAddress address,
      @Nullable Object source,
      boolean inView) {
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

  private DesignMessagePanel inspectorNotice(
      DesignMessage message, @Nullable DesignAddress address, @Nullable Object source) {
    if (address == null
        || !(source instanceof Diagnostic diagnostic)
        || !FindingCopy.unlistedBlock(diagnostic)) return notice(message, source);
    return new DesignMessagePanel(
        new DesignMessage(
            message.kind(),
            FindingCopy.MISSING_BLOCK,
            message.details(),
            message.action(),
            message.secondary()));
  }

  private DesignMessagePanel notice(DesignMessage message, @Nullable Object source) {
    var panel = new DesignMessagePanel(message);
    var jump = stopSource;
    if (jump != null && source instanceof ReportedStop stop && !stop.earlierDesign()) {
      stop.value()
          .place()
          .ifPresent(place ->
              panel.stopSource(stop.value().reason(), place.file(), () -> jump.accept(stop)));
    }
    return panel;
  }

  /// A builder-facing stop reason gets a separate hint naming the affected setting.
  private @Nullable DesignMessagePanel viewportNotice(
      @Nullable DesignMessage message, @Nullable DesignAddress address, @Nullable Object source) {
    if (message == null) return null;
    var notice = notice(message, source);
    if (source instanceof ReportedStop stop
        && address != null
        && stop.builderReason()
        && !stop.value().reason().isBlank()) {
      notice.addressHint(name(members(address.element()), address));
    }
    if (message.kind() == DesignMessage.Kind.FINDING)
      notice.putClientProperty(View3dPane.FINDING_NOTICE, Boolean.TRUE);
    return notice;
  }

  private void selectMessageAddress(
      @Nullable DesignMessage message, @Nullable DesignAddress address, @Nullable Object source) {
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

  public String title(Findings.Finding finding) {
    var address = address(finding.diagnostic());
    return titled(name(address == null ? null : members(address.element()), address), finding);
  }

  /// Names the element or setting when the problem needs it for context.
  private static String titled(String name, Findings.Finding finding) {
    var diagnostic = finding.diagnostic();
    if (diagnostic != null && FindingCopy.unlistedBlock(diagnostic)) {
      var element = diagnostic.namedPart();
      return element == null || element.isBlank()
          ? "Unlisted block"
          : "Unlisted block in " + element;
    }
    var title = FindingCopy.title(finding);
    if (FindingCopy.syntax(finding))
      return FindingCopy.namesCharacter(finding) && !name.isEmpty() ? title + " in " + name : title;
    return prefix(name, title);
  }

  public DesignMessage finding(Findings.Finding finding) {
    return finding(finding, address(finding.diagnostic()));
  }

  private DesignMessage finding(Findings.Finding finding, @Nullable DesignAddress address) {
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

  private DesignMessage.@Nullable Action findingPreview(Findings.Finding finding) {
    if (showFinding == null
        || finding.cells().isEmpty() && !PreviewData.isConflict(finding.diagnostic())) return null;
    return new DesignMessage.Action(
        "scene.show-finding",
        "Show in view",
        () -> Objects.requireNonNull(showFinding).accept(finding));
  }

  /// Syntax findings lead to the text, and a stale choice falls back to the text if still stale.
  private DesignMessage.@Nullable Action findingNavigation(
      Findings.Finding finding, @Nullable DesignAddress address, @Nullable Members members) {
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
    var member = address.part().member();
    return new DesignMessage.Action(
        GO_TO_SETTING,
        "Go to setting",
        () -> {
          if (currentChoice(diagnostic, member)) runAt.accept(address, GO_TO_SETTING);
          else openFinding.accept(finding);
        });
  }

  /// The repair for a block that a header cannot hold, or null when the finding is another one or
  /// this window creates no files. The engine's step is to move the block to a design file, and the
  /// repair does that move. A repair that only made an empty file left the block where it was.
  private DesignMessage.@Nullable Action designFileRepair(Findings.Finding finding) {
    var diagnostic = finding.diagnostic();
    if (newDesignFile == null || diagnostic == null || !belongsInDesignFile(finding)) return null;
    var site = moveSite;
    var world = site == null ? null : site.world().orElse(null);
    var assembly = world == null ? null : Path.of(world.assembly().name());
    String suggested = suggestedDesignFile(diagnostic, assembly != null);
    // A name the site already has would only be refused by the dialog, so the block's new home
    // is opened instead.
    var named = NewDesignFile.spelled(suggested);
    var candidate =
        named instanceof NewDesignFile.Accepted accepted
            ? (assembly == null ? accepted.file() : assembly.resolve(accepted.file()))
            : null;
    var existing =
        candidate != null && Objects.requireNonNull(designFileListed).test(candidate)
            ? candidate
            : null;
    var unavailable = moveUnavailable();
    // The label stays short, since the card can be narrow, and the tooltip names the file.
    return existing != null
        ? new DesignMessage.Action(
            MOVE_BLOCK,
            "Move block",
            () -> Objects.requireNonNull(moveToDesignFile).accept(existing, diagnostic),
            "Move this block to " + SitePath.slashed(existing),
            unavailable)
        : new DesignMessage.Action(
            MOVE_BLOCK,
            "Move block…",
            () -> Objects.requireNonNull(newDesignFile).accept(suggested, diagnostic),
            suggested.isEmpty()
                ? "Move this block to a new design file"
                : "Move this block to a new design file, " + suggested,
            unavailable);
  }

  // Diagnostics can arrive before the engine finishes checking the buffer version they name.
  private @Nullable String moveUnavailable() {
    return lsp.checkingDesign()
        ? "Wait for the design check to finish before moving the block."
        : null;
  }

  /// Match the full path in the active scope. A design can have the same basename as a header.
  private boolean belongsInDesignFile(Findings.Finding finding) {
    var diagnostic = finding.diagnostic();
    if (diagnostic == null
        || !"AE2002".equals(diagnostic.code())
        || !"not_accepted".equals(diagnostic.cause())) return false;
    var site = moveSite;
    var world = site == null ? null : site.world().orElse(null);
    if (world == null) return "site.ae".equals(diagnostic.file());
    var file = Path.of(diagnostic.file());
    return SitePath.slashed(file).equals(diagnostic.file()) && world.allowsHeaderMove(file);
  }

  private static final java.util.regex.Pattern SUGGESTED_FILE =
      java.util.regex.Pattern.compile("`([^`/]+\\.ae)`");

  /// The file name the engine's step gives as an example, such as `platform.ae`, or an empty name
  /// when the step names none.
  ///
  /// The name is read from the step's words because the finding carries it nowhere else. That is
  /// left as it is: the name is only where the dialog starts, so a step worded another way costs
  /// the suggestion and nothing else.
  private String suggestedDesignFile(Diagnostic diagnostic, boolean world) {
    var named = SUGGESTED_FILE.matcher(diagnostic.step());
    while (named.find()) {
      var name = named.group(1);
      if (!name.equals("site.ae") && !name.equals("world.ae") && !name.equals("assembly.ae"))
        return name;
    }
    // World diagnostics can give the instruction without an example. Use the rejected
    // declaration when it is still visible, and let the dialog check the proposed name.
    if (!world) return "";
    var text = editor.openText().apply(Path.of(diagnostic.file())).orElse(null);
    var name = BlockMove.blockName(text, diagnostic.line());
    return name == null ? "" : name + ".ae";
  }

  private @Nullable DesignAddress address(@Nullable Diagnostic diagnostic) {
    var element = DeclarationAttribution.declarationFor(lsp.elements(), diagnostic);
    return element == null || diagnostic == null ? null : address(element, diagnostic);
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
    var range =
        new Range(
            new Position(diagnostic.line(), diagnostic.start()),
            new Position(diagnostic.endLine(), diagnostic.end()));
    if (diagnostic.choiceSource() != null && staleChoiceSource(members, diagnostic)) {
      var member = staleChoiceMember(members, diagnostic, range.start());
      return new DesignAddress(
          element.name(), member == null ? null : new ShapeId(member.name(), -1, null));
    }
    return DesignAddress.finding(
        members, range, editor.openText().apply(Path.of(element.path())).orElse(""));
  }

  private boolean staleChoiceSource(@Nullable Members members, Diagnostic diagnostic) {
    return members != null
        && members.retained().stale()
        && !Objects.equals(
            members.retained().versions().get(diagnostic.file()),
            lsp.fileVersions().get(diagnostic.file()));
  }

  private boolean currentChoice(Diagnostic diagnostic, String member) {
    if (editor == null || SettingsAccess.locked(diagnostic.file())) return false;
    var version = lsp.fileVersions().get(diagnostic.file());
    return version != null
        && editor
            .openText()
            .apply(Path.of(diagnostic.file()))
            .map(text -> diagnostic.currentChoice(text, member, version))
            .orElse(false);
  }

  private @Nullable Member staleChoiceMember(
      Members members, Diagnostic diagnostic, Position start) {
    var key = diagnostic.namedPart();
    var current = inspector.currentMembers();
    if (key == null
        || current == null
        || !current.target().path().equals(diagnostic.file())
        || !currentChoice(diagnostic, key)) return null;
    Member match = null;
    for (var member : members.members()) {
      if (!member.name().equals(key)) continue;
      var written = member.written().orElse(null);
      if (match != null
          || member.type() != MemberType.CHOICE
          || written == null
          || member.words().isEmpty()
          || written.range() == null
          || !start.equals(written.range().start())) return null;
      match = member;
    }
    return match;
  }

  private MemberForm.@Nullable ChoiceRepair choiceRepair(
      @Nullable Object source, @Nullable DesignAddress address) {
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
              || !editor
                  .repair()
                  .repair(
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

  private @Nullable Members members(String element) {
    var current = inspector.currentMembers();
    return current != null && current.members().element().name().equals(element)
        ? current.members()
        : null;
  }

  static DesignAddress stopAddress(String element, @Nullable Members members, JobClient.Stop stop) {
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

  private static int rows(@Nullable MemberValue value) {
    return switch (value) {
      case RecordsValue records -> records.rows().size();
      case PositionsValue positions -> positions.points().size();
      case ElementsValue elements -> elements.names().size();
      case MemberValue.IntegersValue integers -> integers.values().size();
      case null, default -> 0;
    };
  }

  private DesignMessage stop(@Nullable Members members, DesignAddress address, ReportedStop stop) {
    boolean addressed = address.part() != null;
    String name = name(members, address);
    var show =
        new DesignMessage.Action(
            SHOW_STOP,
            org.assemblyengine.studio.actions.Actions.get(SHOW_STOP).name(),
            () -> locate(address, stop));
    var repair = addressed && members != null ? repair(members, address) : null;
    return repair == null
        ? stopMessage(name, stop, show, null)
        : stopMessage(name, stop, repair, stop.earlierDesign() ? null : show);
  }

  private static DesignMessage stopMessage(
      String name,
      ReportedStop stop,
      DesignMessage.Action action,
      DesignMessage.@Nullable Action secondary) {
    String text = JobReport.stopSummary(name, stop.value(), stop.builderReason());
    return new DesignMessage(
        stop.earlierDesign() ? DesignMessage.Kind.EARLIER_STOP : DesignMessage.Kind.STOP,
        stop.earlierDesign() ? "Last attempt: " + text : text,
        JobReport.stopDetail(stop.value()),
        action,
        secondary);
  }

  private void locate(DesignAddress address, ReportedStop stop) {
    markedElement = address;
    markedStop = stop.value();
    showStop.accept(stop.value().box(), settingSpan(address));
  }

  /// The box the named setting fills: its own box, or the boxes of its row, so the view can frame
  /// the stop and what to change together. Null when the stop names no box.
  private @Nullable Span settingSpan(DesignAddress address) {
    var part = address.part();
    var members = members(address.element());
    if (part == null || members == null) return null;
    for (var member : members.members()) {
      if (!member.name().equals(part.member())) continue;
      var value = member.written().map(Member.Written::value).orElse(null);
      var found = new @Nullable Span[1];
      if (part.row() >= 0 && value instanceof RecordsValue records && part.row() < rows(value)) {
        for (var field : records.rows().get(part.row()).values())
          found[0] = union(found[0], box(field));
      } else found[0] = box(value);
      return found[0];
    }
    return null;
  }

  private static @Nullable Span box(@Nullable MemberValue value) {
    return switch (value) {
      case MemberValue.BoxValue box -> box.span();
      case PositionsValue positions when !positions.points().isEmpty() -> {
        @Nullable Span span = null;
        for (var point : positions.points()) span = union(span, new Span(point, point));
        yield span;
      }
      case null, default -> null;
    };
  }

  private static @Nullable Span union(@Nullable Span first, @Nullable Span second) {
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
    var part = Objects.requireNonNull(address.part());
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

  private String name(@Nullable Members members, @Nullable DesignAddress address) {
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

  public void toggleDetails() {
    var panel = detailsPanel();
    if (panel != null) panel.toggleDetails();
  }

  private @Nullable DesignMessagePanel detailsPanel() {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    var panel =
        focus == null ? null : SwingUtilities.getAncestorOfClass(DesignMessagePanel.class, focus);
    if (panel instanceof DesignMessagePanel focused && focused.hasDetails()) return focused;
    var recovery = inspector.recoveryDetails();
    if (recovery != null) return recovery;
    return inspectorPanel != null && inspectorPanel.hasDetails() ? inspectorPanel : null;
  }

  public @Nullable String unavailable(String id) {
    if (DesignMessagePanel.DETAILS.equals(id) && detailsPanel() != null) return null;
    if (primary != null && id.equals(primary.id()))
      return MOVE_BLOCK.equals(id) ? moveUnavailable() : primary.unavailable();
    if (secondary != null && id.equals(secondary.id())) return null;
    return "Select a finding or solve stop that offers this action.";
  }

  public void runPrimary(String id) {
    if (unavailable(id) != null) return;
    if (primary != null && id.equals(primary.id())) primary.invoke();
    else if (secondary != null && id.equals(secondary.id())) secondary.invoke();
  }

  /// Binds the actions a design message offers and its details toggle.
  public void bind(CommandBindings commands) {
    commands.delegate(
        this::runPrimary,
        this::unavailable,
        MOVE_BLOCK,
        "finding.go-to-setting",
        "finding.go-to-source",
        "solve.show-in-view");
    commands.bind(
        "design.message-details", this::toggleDetails, () -> unavailable("design.message-details"));
  }
}
