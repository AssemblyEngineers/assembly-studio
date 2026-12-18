package org.assemblyengine.studio.workspace.inspector;

import static org.assemblyengine.studio.workspace.inspector.InspectorEdits.diagnostic;
import static org.assemblyengine.studio.workspace.inspector.InspectorEdits.knownReason;
import static org.assemblyengine.studio.workspace.inspector.InspectorEdits.unwrap;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.ScrollPaneConstants;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.api.Contributions.InspectorSection;
import org.assemblyengine.studio.api.Contributions.LevelSettings;
import org.assemblyengine.studio.api.Contributions.Picture;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.schematic.SchematicView.Role;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintRequest;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.LevelValidation;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.EditSaveProgress;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.kit.ReferenceList.Reference;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.editor.DiagnosticLocation;
import org.assemblyengine.studio.workspace.inspector.ElementFormState.Binding;
import org.assemblyengine.studio.workspace.inspector.ElementFormState.Declaration;
import org.assemblyengine.studio.workspace.inspector.ElementFormState.Form;
import org.assemblyengine.studio.workspace.inspector.ElementFormState.FormChange;
import org.assemblyengine.studio.workspace.inspector.ElementFormState.Read;
import org.assemblyengine.studio.workspace.inspector.InspectorEdits.Failure;
import org.assemblyengine.studio.workspace.inspector.InspectorEdits.Request;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.preview.PreviewData;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.site.SaveClock;

/// The selected element's facts, findings and editable members.
///
/// The pane follows an [ElementSelection], so it shows the element whichever surface chose it.
/// Everything shown is read from the language server when the selection changes or [#refresh] is
/// called, so the panel never holds a fact the server has since changed. With nothing to show it
/// says why instead.
///
/// A held Inspector keeps its element while the selection follows the caret, clears or is restored.
/// Only an [ElementSelection.Origin#PICKED] selection replaces a held element, and a held element
/// that leaves the design is reported where it was, never exchanged for another.
public final class ElementInspector extends ToolWindow {
  private static final String OUTDATED_SETTINGS =
      "These settings can’t be edited until the design errors are fixed.";
  private static final String RETRY_SETTINGS = "inspector.retry-settings";
  private static final String RETRY_EDIT = "inspector.retry-edit";
  private static final String RECOVER_SETTING = "inspector.recover-setting";
  static final String OPEN_BLOCKING_FINDING = "inspector.open-blocking-finding";
  static final String OPEN_SETTINGS_FILE = "inspector.open-settings-file";

  private final LanguageServer lsp;
  private final SchematicView view;
  private final ElementSelection selection;
  private final Runnable unsubscribe;
  private final Runnable unsubscribePicks;
  private InspectorHold hold = InspectorHold.FOLLOWING;
  private Runnable heldSubjectChanged = () -> {};
  private Path shownFile;
  private static final String FOLLOW_SELECTION = "view.inspector-follow";
  private final JPanel holdBar = new StudioPanel(new BorderLayout());
  private final JLabel holdNote = Ui.small("", "text-secondary");
  private final Prose holdProblem = Prose.small("", "warning-text");
  private final JButton followSelection = Buttons.link("Follow selection", Buttons.Height.COMPACT);
  private final Runnable unsubscribeTheme;
  private final JPanel content = new StudioPanel(new BorderLayout());
  private final InspectorPage elementPage = new InspectorPage(content);
  private final JScrollPane elementScroll = scrollPage(elementPage);
  private final JPanel elementTab = new StudioPanel(new BorderLayout());
  private final JPanel stateLine = new StudioPanel();
  private final JPanel selectionStrip = new StudioPanel(new BorderLayout());
  private final JPanel addressMessage = new StudioPanel(new BorderLayout());
  private final JPanel findingMessage = new StudioPanel(new BorderLayout());
  private final JPanel repairMessage = new StudioPanel();
  private final JPanel selectedRegion = new StudioPanel(new BorderLayout());
  private final JPanel details = new StudioPanel(new BorderLayout());
  private final JPanel elementFacts = new StudioPanel(new GridBagLayout());
  private final PaneContent detailContent = PaneContent.fill(details);
  private final JLabel emptyTitle = Ui.heading("");
  private final JLabel emptyText = Ui.small("", "text-secondary");
  private final JButton emptyAction = Buttons.secondary("Go to element…", Buttons.Height.COMPACT);
  private final JPanel emptyProblem = new StudioPanel(new BorderLayout());
  private final JPanel emptyPage = new StudioPanel(new BorderLayout());
  private final JLabel stateNote = Ui.small("", "text-secondary");
  private String stateNoteText;
  private final PaneContent emptyContent = PaneContent.fill(emptyPage);
  private String emptyActionId = "go.element";
  private String shown;
  private boolean disposed;
  private final JLabel name = Ui.label("", "text-primary");
  private final JLabel what = Ui.small("", "text-secondary");
  private Diagnostic firstFinding;
  private WorkspaceClient workspace;

  @FunctionalInterface
  public interface NamedEdit {
    /// A refusal can arrive synchronously. Completion is delivered on the event thread.
    void apply(WorkspaceEdit edit, String title, Consumer<WorkspaceEditApplier.Outcome> done);
  }

  public record MemberChange(
      String element, String member, MemberValue before, MemberValue after) {}

  private Consumer<String> actions;
  private BooleanSupplier trusted = () -> true;
  private final JPanel memberArea = new StudioPanel(new BorderLayout());
  private Runnable unsubscribeShapes = () -> {};
  private Runnable addressChanged = () -> {};
  private Consumer<String> designEdited = text -> {};
  private Consumer<MemberChange> memberWritten = edit -> {};
  private Consumer<EditSaveProgress> previewSaving = progress -> {};
  private ShapeId currentAddress;
  private EditSource completingShapeWrite;
  private Consumer<JComponent> focusRequest;
  private Span siteBounds;
  private ElementShapes shapes;
  private ShapeDrawing drawing;
  private Supplier<String> gripFocusReason;
  private BiFunction<Consumer<String>, Runnable, Registration> pickReference;
  private MemberPresentation.Provider presentations = MemberPresentation::fallback;
  private MemberPresentation.Provider presentationOverride;
  private final ElementFormState formState = new ElementFormState();
  private MemberForm elementForm;
  private MemberForm retiredForm;
  private MemberForm.CellControls cellControls;
  private final Prose settingHelp = Prose.small("", "text-secondary");
  private final JPanel settingAction = new StudioPanel(new BorderLayout());

  /// The height the header keeps for Add setting between two forms, or zero while one is shown.
  private int loadingActionHeight;

  private final EditNotice memberEditNotice = new EditNotice();
  private DesignMessage.Action memberLoadRecovery;
  private SiteSettingsPage siteSettings;
  private RecoveryNavigation navigation = RecoveryNavigation.NONE;
  private MemberForm.ChoiceRepair choiceRepair;

  record RecoveryNavigation(
      Consumer<Diagnostic> openFinding,
      Runnable openSettingsFile,
      BooleanSupplier hasSettingsFile) {
    static final RecoveryNavigation NONE = new RecoveryNavigation(null, null, () -> false);
  }

  private final JTabbedPane tabs = Tabs.create();
  private final JPanel extensionSections = new StudioPanel();
  private final Map<String, JComponent> contributedSections = new LinkedHashMap<>();
  private final InspectorEdits edits = new InspectorEdits(this::editable);

  private Consumer<MemberSelection> membersChanged = value -> {};
  private Runnable levelSettingsListener = () -> {};
  private SolveSource solveSource;

  private record SolveSource(String element, Optional<String> snapshot, long connection) {}

  record ReadState(
      LanguageServer.State state,
      boolean trusted,
      long connection,
      long revision,
      long designCheckRevision,
      boolean checking,
      Optional<String> snapshot,
      Map<String, Integer> versions) {
    static ReadState capture(LanguageServer lsp, boolean trusted) {
      return new ReadState(
          lsp.state(),
          trusted,
          lsp.connectionGeneration(),
          lsp.elementsRevision(),
          lsp.designCheckRevision(),
          lsp.checkingDesign(),
          lsp.elementsSnapshot(),
          lsp.fileVersions());
    }

    EditSource siteSource() {
      return new EditSource(SITE_SCOPE, connection, snapshot, versions);
    }

    EditSource elementSource(long session) {
      return new EditSource(session, connection, snapshot, versions);
    }
  }

  private ReadState lastRead;
  private ReadState cachedAt;
  private final LinkedHashMap<WorkspaceClient.ElementTarget, WorkspaceClient.Members>
      cachedMembers = new LinkedHashMap<>();

  private ReadState readState() {
    return ReadState.capture(lsp, trusted.getAsBoolean());
  }

  // A repaint or another members request is not a change to the source of an edit.
  record EditSource(
      long selection, long connection, Optional<String> snapshot, Map<String, Integer> versions) {
    boolean current(LanguageServer lsp) {
      var state = lsp.state();
      return state != LanguageServer.State.STOPPED
          && state != LanguageServer.State.UNAVAILABLE
          && connection == lsp.connectionGeneration()
          && snapshot.equals(lsp.elementsSnapshot())
          && versions.equals(lsp.fileVersions());
    }
  }

  private static final long SITE_SCOPE = -1;

  private boolean editable(EditSource source) {
    return !disposed
        && source.current(lsp)
        && (source.selection() == SITE_SCOPE || formState.owns(source) && currentDeclaration());
  }

  private boolean currentDeclaration() {
    if (!trusted.getAsBoolean()) return false;
    var element = formState.resolve(lsp.elements()).element();
    return element != null
        && formState.refersTo(Declaration.of(element, lsp.connectionGeneration()));
  }

  public record MemberSelection(
      WorkspaceClient.ElementTarget target,
      WorkspaceClient.Members members,
      boolean readOnly,
      MemberPrints prints) {
    MemberSelection(
        WorkspaceClient.ElementTarget target, WorkspaceClient.Members members, boolean readOnly) {
      this(target, members, readOnly, MemberPrints.ALL);
    }

    String printUnavailable(String member, boolean remove) {
      return prints.unavailable(member, remove);
    }

    public Set<String> uneditableMembers() {
      return prints.cannotSet();
    }
  }

  private static final String DEMO_CELLS_READ_ONLY =
      "Read-only demo settings. Open a local site to edit.";
  private static final String DEMO_VALUE_UNAVAILABLE =
      "The demo has no recorded edit for this value. Open a local site to edit it.";

  private record MemberPrints(Set<String> cannotSet, Set<String> cannotRemove) {
    static final MemberPrints ALL = new MemberPrints(Set.of(), Set.of());

    String unavailable(String member, boolean remove) {
      return (remove ? cannotRemove : cannotSet).contains(member) ? DEMO_CELLS_READ_ONLY : null;
    }

    boolean readOnly(List<Member> members) {
      return !members.isEmpty()
          && members.stream()
              .allMatch(member ->
                  cannotSet.contains(member.name())
                      && (member.required()
                          || member.written().isEmpty()
                          || cannotRemove.contains(member.name())));
    }
  }

  ElementInspector(
      LanguageServer lsp,
      SchematicView view,
      ElementSelection selection,
      WorkspaceClient workspace,
      BiConsumer<WorkspaceEdit, Consumer<WorkspaceEditApplier.Outcome>> apply,
      Consumer<String> actions) {
    this(lsp, view, selection, workspace, apply, actions, true);
  }

  public ElementInspector(
      LanguageServer lsp,
      SchematicView view,
      ElementSelection selection,
      WorkspaceClient workspace,
      BiConsumer<WorkspaceEdit, Consumer<WorkspaceEditApplier.Outcome>> apply,
      Consumer<String> actions,
      boolean hasSiteSettings) {
    this(lsp, view, selection);
    this.workspace = workspace;
    edits.writeWith((edit, title, done) -> apply.accept(edit, done));
    this.actions = actions;
    details.add(memberArea, BorderLayout.CENTER);
    body().remove(elementTab);
    tabs.setName("inspectorTabs");
    tabs.addTab("Element", elementTab);
    body().add(tabs, BorderLayout.CENTER);
    if (hasSiteSettings) mountSiteSettings();
    settingHelp.setName("inspectorSettingHelp");
    // A setting's help wraps under the scroll area instead of being cut at the dock's edge, and
    // the strip keeps room for the form's longest help, so hovering a row never moves the form.
    settingHelp.setLineWrap(true);
    var measure = Prose.small("", "text-secondary");
    var helpStrip =
        new StudioPanel(new BorderLayout()) {
          private int measuredWidth;
          private List<String> measuredTexts = List.of();
          private int tallest;

          @Override
          public Dimension getPreferredSize() {
            var size = super.getPreferredSize();
            var insets = getInsets();
            int width = getWidth() - insets.left - insets.right;
            if (!settingHelp.isVisible() || elementForm == null || width <= 0) return size;
            var texts = elementForm.helpTexts();
            if (width != measuredWidth || !texts.equals(measuredTexts)) {
              measure.setFont(settingHelp.getFont());
              measure.setWidthHint(width);
              tallest = 0;
              for (var text : texts) {
                measure.setText(text);
                tallest = Math.max(tallest, measure.getPreferredSize().height);
              }
              measuredWidth = width;
              measuredTexts = texts;
            }
            size.height = Math.max(size.height, tallest + insets.top + insets.bottom);
            return size;
          }
        };
    helpStrip.setOpaque(false);
    helpStrip.setBorder(
        Ui.pad(0, PaneContent.inset(), StudioTheme.px("space-2"), PaneContent.inset()));
    helpStrip.add(settingHelp);
    settingHelp.setVisible(false);
    tabs.addChangeListener(e -> {
      if (siteTabSelected()) {
        var previous = predecessorForm();
        if (previous != null) previous.cancelInheritedSettingFocus();
      }
      settingHelp.setText(" ");
      settingHelp.setVisible(tabs.getSelectedIndex() == 0 && shown != null);
    });
    body().add(helpStrip, BorderLayout.SOUTH);
    refresh();
  }

  private void mountSiteSettings() {
    siteSettings =
        new SiteSettingsPage(
            lsp, workspace, actions, this::editSiteSetting, this::levelSettingsChanged);
    var settingsPage = new InspectorPage(PaneContent.fill(siteSettings.content()));
    siteSettings.add(scrollPage(settingsPage), BorderLayout.CENTER);
    tabs.addTab("Site settings", siteSettings);
    body().add(siteSettings.setupProgress(this::cancelSave), BorderLayout.NORTH);
    // The model changes before Swing transfers focus into the newly selected tab.
    tabs.getModel().addChangeListener(e -> siteSettings.selected(siteTabSelected()));
  }

  /// Gives the forms of cells elements the desk's cell controls. Forms built before this call keep
  /// the controls they were built with.
  public void useCellControls(MemberForm.CellControls controls) {
    cellControls = controls;
  }

  /// The cell controls the desk gave, or null before it did.
  public MemberForm.CellControls cellControls() {
    return cellControls;
  }

  public void trustState(BooleanSupplier trusted) {
    this.trusted = trusted;
    refresh();
  }

  public void onNamedEdit(NamedEdit edit) {
    edits.writeWith(edit);
  }

  public void onPickReference(BiFunction<Consumer<String>, Runnable, Registration> picker) {
    pickReference = picker;
    if (elementForm != null) elementForm.onPickReference(picker);
    if (siteSettings != null) siteSettings.onPickReference(picker);
  }

  public void onPreviewSaving(Consumer<EditSaveProgress> show) {
    previewSaving = show;
  }

  public String cancelSaveUnavailable() {
    return edits.canCancel() ? null : "No edit is waiting for the engine.";
  }

  public void cancelSave() {
    edits.cancel();
  }

  public void onRecoveryNavigation(
      Consumer<Diagnostic> openFinding,
      Runnable openSettingsFile,
      BooleanSupplier hasSettingsFile) {
    navigation = new RecoveryNavigation(openFinding, openSettingsFile, hasSettingsFile);
    if (siteSettings != null) siteSettings.onRecoveryNavigation(navigation);
  }

  public void runRecovery(String id) {
    var action = recovery(id);
    if (action != null) action.run().run();
  }

  public String recoveryUnavailable(String id) {
    return recovery(id) == null ? "No Inspector message offers this action." : null;
  }

  DesignMessagePanel recoveryDetails() {
    if (disposed) return null;
    if (siteTabSelected()) return siteSettings.recoveryDetails();
    var notice = detailsOf(memberEditNotice);
    return notice == null ? detailsOf(memberArea) : notice;
  }

  static DesignMessagePanel detailsOf(JPanel area) {
    return area.getComponentCount() > 0
            && area.getComponent(0) instanceof DesignMessagePanel panel
            && panel.hasDetails()
        ? panel
        : null;
  }

  private DesignMessage.Action recovery(String id) {
    if (disposed) return null;
    var recovery = siteTabSelected() ? siteSettings.recovery(id) : memberRecovery(id);
    if (recovery != null) return recovery;
    if (id.equals(OPEN_BLOCKING_FINDING) || id.equals(OPEN_SETTINGS_FILE)) {
      var form = activeForm();
      if (form != null && form.canRunAction(id))
        return new DesignMessage.Action(id, "", () -> form.runAction(id));
    }
    return null;
  }

  private DesignMessage.Action memberRecovery(String id) {
    var notice = memberEditNotice.action(id);
    return notice == null ? matchingAction(memberLoadRecovery, id) : notice;
  }

  static DesignMessage.Action matchingAction(DesignMessage.Action action, String id) {
    return action != null && action.id().equals(id) ? action : null;
  }

  public void onMembers(Consumer<MemberSelection> listener) {
    membersChanged = listener;
    listener.accept(currentMembers());
  }

  public void commit(
      ShapeId address, MemberValue value, BooleanSupplier unchanged, Consumer<String> done) {
    var selected = currentMembers();
    if (selected == null) {
      done.accept("No element selected");
      return;
    }
    var reply = selected.members();
    String act = gripAct(address, writtenMemberValue(reply, address.member()), value);
    String label = memberEditName(reply, address);
    commit(
        address,
        value,
        act,
        unchanged,
        failure -> {
          if (failure == null)
            designEdited.accept(
                label
                    + (act.equals("Resize") ? " resized. " : " moved. ")
                    + Actions.designUndoHint());
          done.accept(failure);
        });
  }

  private static String gripAct(ShapeId address, MemberValue prior, MemberValue value) {
    if (!(gripValue(address, prior) instanceof MemberValue.BoxValue before)
        || !(gripValue(address, value) instanceof MemberValue.BoxValue after)) return "Move";
    var a = before.span();
    var b = after.span();
    return a.max().x() - a.min().x() == b.max().x() - b.min().x()
            && a.max().y() - a.min().y() == b.max().y() - b.min().y()
            && a.max().z() - a.min().z() == b.max().z() - b.min().z()
        ? "Move"
        : "Resize";
  }

  private static MemberValue gripValue(ShapeId address, MemberValue member) {
    if (address.field() == null) return member;
    if (!(member instanceof MemberValue.RecordsValue rows)
        || address.row() < 0
        || address.row() >= rows.rows().size()) return null;
    return rows.rows().get(address.row()).get(address.field());
  }

  public void commit(
      ShapeId address,
      MemberValue value,
      String act,
      BooleanSupplier unchanged,
      Consumer<String> done) {
    var publication = formState.publication();
    if (publication == null) {
      done.accept("No element selected");
      return;
    }
    var selected = publication.members();
    var member = address.member();
    var label = memberEditName(selected.members(), address);
    var request = memberRequest(selected, member, Optional.of(value));
    edits.start(
        new Request(
            publication.source(),
            () -> formState.ownsInput(publication) && unchanged.getAsBoolean(),
            editUnavailable(selected, request),
            label,
            act + " " + label,
            null,
            () -> printMember(workspace, request, selected.members().members())),
        previewSaving,
        failure -> {
          if (failure == null) memberWritten(selected.members(), member, value);
          finishShapeWrite(publication.source(), done, failure);
        });
  }

  private void finishShapeWrite(EditSource source, Consumer<String> done, Failure failure) {
    // The drawing can reveal a bare address synchronously from its completion callback. Scope
    // that address to the declaration that owned the edit, even if the write outlives selection.
    var previous = completingShapeWrite;
    completingShapeWrite = source;
    try {
      done.accept(failure == null ? null : failure.message());
    } finally {
      completingShapeWrite = previous;
    }
  }

  public MemberPresentation presentation(Member member) {
    return presentations.member(member);
  }

  void presentationProvider(MemberPresentation.Provider provider) {
    presentationOverride = provider;
  }

  public void configureShapes(ElementShapes shapes, ShapeDrawing drawing) {
    unsubscribeShapes.run();
    this.shapes = shapes;
    this.drawing = drawing;
    currentAddress = shapes.current().orElse(null);
    unsubscribeShapes =
        shapes.listen((model, source) -> {
          var address = model.current().orElse(null);
          if (Objects.equals(address, currentAddress)) return;
          currentAddress = address;
          addressChanged.run();
        });
    refresh();
  }

  /// Replaces how the form takes keyboard focus, for tests that run with no window.
  void focusRequest(Consumer<JComponent> request) {
    focusRequest = request;
  }

  public void configureGripFocus(Supplier<String> reason) {
    gripFocusReason = reason;
    if (elementForm != null) elementForm.onGripFocus(reason);
  }

  public void setSiteBounds(Span bounds) {
    siteBounds = bounds;
    if (elementForm != null) elementForm.setSiteBounds(bounds);
  }

  public Optional<LevelSettings> levelSettings(String component, String element) {
    var publication = formState.publication();
    if (siteSettings == null
        || publication == null
        || lsp.checkingDesign()
        || !editable(publication.source())) return Optional.empty();
    var members = publication.members();
    var source = members.members().retained();
    if (!source.versions().equals(lsp.fileVersions())
        || lsp.elementsSnapshot().filter(source.snapshot()::equals).isEmpty()) {
      return Optional.empty();
    }
    return siteSettings.levelSettings(component, element, members.members());
  }

  public MemberSelection currentMembers() {
    var publication = formState.publication();
    return publication == null ? null : publication.members();
  }

  /// The controls can rebuild while a check has temporarily withdrawn the latest selection.
  public MemberSelection formMembers() {
    var form = formState.form();
    return form == null ? null : form.binding().selected();
  }

  public String shapePrintUnavailable() {
    var address = currentAddress();
    var members = currentMembers();
    return members == null || address == null
        ? null
        : members.printUnavailable(address.member(), false);
  }

  public boolean canChooseBlock(MemberSelection selected, String id) {
    return workspace.canPrint(
        memberRequest(selected, "block", Optional.of(new MemberValue.TextValue(id))));
  }

  public ShapeId currentAddress() {
    return currentAddress;
  }

  boolean selectMessageAddress(ShapeId address) {
    if (shapes == null || !shapes.contains(address)) return false;
    shapes.select(address, this);
    return true;
  }

  boolean messageInSelectionStrip(ShapeId part) {
    if (shapes == null || part == null) return false;
    if (part.equals(currentAddress) && shapes.currentLevel().isPresent()) return true;
    var shape = shapes.currentShape().orElse(null);
    return shape != null
        && shape.id().member().equals(part.member())
        && (shape.id().row() == part.row()
            || shape.id().row() < 0 && shape.kind() == ElementShapes.ShapeKind.POINTS);
  }

  public void onAddressChanged(Runnable listener) {
    addressChanged = listener;
  }

  public void onDesignEdit(Consumer<String> listener) {
    designEdited = listener;
  }

  public void onMemberWritten(Consumer<MemberChange> listener) {
    memberWritten = listener;
  }

  private void memberWritten(WorkspaceClient.Members input, String name, MemberValue next) {
    var prior = writtenMemberValue(input, name);
    if (!Objects.equals(prior, next))
      memberWritten.accept(new MemberChange(input.element().name(), name, prior, next));
  }

  private static MemberValue writtenMemberValue(WorkspaceClient.Members input, String name) {
    return input.members().stream()
        .filter(member -> member.name().equals(name))
        .findFirst()
        .flatMap(Member::written)
        .map(Member.Written::value)
        .orElse(null);
  }

  void showDesignMessage(JComponent message, boolean inStrip) {
    if (message == null
        && addressMessage.getComponentCount() == 0
        && findingMessage.getComponentCount() == 0
        && emptyProblem.getComponentCount() == 0) return;
    // With no element selected the empty state is what shows, so a problem that belongs to no
    // element goes above it.
    boolean empty = shown == null;
    var target = empty ? emptyProblem : inStrip ? addressMessage : findingMessage;
    if (message != null && message.getParent() == target) return;
    for (var other : new JPanel[] {addressMessage, findingMessage, emptyProblem})
      if (other != target) {
        replace(other, null);
        other.setVisible(false);
      }
    replace(target, message);
    target.setVisible(message != null);
    repairMessage.setVisible(
        findingMessage.getComponentCount() == 0 && repairMessage.getComponentCount() != 0);
    updateSelectedRegion();
  }

  /// Whether the message is still mounted, as it is not after the selection moved.
  boolean holds(JComponent message) {
    var parent = message.getParent();
    return parent == addressMessage || parent == findingMessage || parent == emptyProblem;
  }

  /// A quiet sentence under the state line for an outcome that needs no change; null clears it.
  void stateNote(String text) {
    if (Objects.equals(text, stateNoteText)) return;
    stateNoteText = text;
    stateNote.setText(text == null ? "" : Html.literal(text));
    stateNote.getAccessibleContext().setAccessibleName(text == null ? "" : text);
    stateNote.setVisible(text != null);
    stateNote.revalidate();
  }

  private void mountSelectionStrip(JComponent strip) {
    selectionStrip.setVisible(strip != null);
    replace(selectionStrip, strip);
    updateSelectedRegion();
  }

  private void updateSelectedRegion() {
    boolean showStrip = selectionStrip.isVisible();
    boolean showMessage = addressMessage.isVisible();
    selectedRegion.setVisible(showStrip || showMessage);
    if (!showStrip && !showMessage) {
      selectedRegion.setBorder(BorderFactory.createEmptyBorder());
      return;
    }
    String accent =
        showStrip && selectionStrip.getComponentCount() > 0
            ? (String)
                ((JComponent) selectionStrip.getComponent(0)).getClientProperty("selectionAccent")
            : null;
    int pad = StudioTheme.px("space-8");
    var padding = Ui.pad(pad, pad, pad, pad);
    selectedRegion.setBorder(
        accent == null
            ? padding
            : BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(
                    0, StudioTheme.px("stroke-focus"), 0, 0, StudioTheme.color(accent)),
                padding));
  }

  void choiceRepair(MemberForm.ChoiceRepair repair) {
    choiceRepair = repair;
    if (elementForm != null) elementForm.choiceRepair(repair);
  }

  void reportChoiceRepair(String setting, String word) {
    designEdited.accept(
        setting + " set to " + MemberNames.label(word) + ". " + Actions.designUndoHint());
  }

  public boolean revealAddress(ShapeId address) {
    showElementTab();
    return elementForm != null && elementForm.revealAddress(address);
  }

  boolean runAddressAction(ShapeId address, String id) {
    showElementTab();
    return elementForm != null && elementForm.runAddressAction(address, id);
  }

  public void refreshDrawingAvailability() {
    if (elementForm != null) elementForm.refreshDrawingAvailability();
  }

  public void onLevelSettingsChanged(Runnable listener) {
    levelSettingsListener = listener;
  }

  private void levelSettingsChanged() {
    refreshDrawingAvailability();
    levelSettingsListener.run();
  }

  public void revealShape(ShapeId id) {
    if (completingShapeWrite != null && !formState.owns(completingShapeWrite)) return;
    formState.pendingShape(id);
    revealPendingShape();
  }

  private void revealPendingShape() {
    var pendingShape = formState.pendingShape();
    if (pendingShape == null
        || elementForm == null
        || !currentDeclaration()
        || !elementForm.revealShape(pendingShape)) return;
    formState.pendingShape(null);
    showElementTab();
  }

  boolean canRunFormAction(String id) {
    var form = activeForm();
    return form != null && form.canRunAction(id);
  }

  public String formActionUnavailable(String id) {
    if (canRunFormAction(id)) return null;
    var members = currentMembers();
    if (!siteTabSelected() && members != null) {
      var reason =
          switch (id) {
            case "inspector.addSetting" -> members.printUnavailable("adopt", false);
            case "inspector.removeSetting" -> members.printUnavailable("adopt", true);
            default -> null;
          };
      if (reason != null) return reason;
    }
    return "Select a matching setting in the Inspector first.";
  }

  public String formActionName(String id) {
    var form = activeForm();
    return form == null ? null : form.actionName(id);
  }

  public void runFormAction(String id) {
    var form = activeForm();
    if (form != null) form.runAction(id);
  }

  private MemberForm activeForm() {
    return siteTabSelected() ? siteSettings.activeForm() : elementForm;
  }

  private boolean siteTabSelected() {
    return siteSettings != null && tabs.getSelectedComponent() == siteSettings;
  }

  static MemberForm findForm(Container parent) {
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    MemberForm latest = null;
    for (var child : parent.getComponents()) {
      if (child instanceof MemberForm form) {
        if (focus != null && SwingUtilities.isDescendingFrom(focus, form)) return form;
        if (latest == null || form.lastInteraction() > latest.lastInteraction()) latest = form;
      } else if (child instanceof Container container) {
        var found = findForm(container);
        if (found != null && (latest == null || found.lastInteraction() > latest.lastInteraction()))
          latest = found;
      }
    }
    return latest;
  }

  /// @param view the schematic whose current slice the run count refers to
  /// @param selection the selection to follow; the inspector stops following it on [#dispose]
  ElementInspector(LanguageServer lsp, SchematicView view, ElementSelection selection) {
    super("inspector", "Inspector", "inspect");
    this.lsp = lsp;
    this.view = view;
    this.selection = selection;
    buildElementHeader();

    emptyProblem.setOpaque(false);
    emptyProblem.setVisible(false);
    emptyProblem.setName("inspectorEmptyMessage");
    emptyPage.setOpaque(false);
    emptyPage.add(emptyProblem, BorderLayout.NORTH);
    emptyPage.add(
        new EmptyState("inspect", emptyTitle, emptyText, emptyAction), BorderLayout.CENTER);
    emptyAction.addActionListener(event -> actions.accept(emptyActionId));
    emptyAction.setVisible(false);
    content.setOpaque(false);
    body().add(elementTab, BorderLayout.CENTER);
    extensionSections.setOpaque(false);
    extensionSections.setLayout(new BoxLayout(extensionSections, BoxLayout.Y_AXIS));
    extensionSections.setVisible(false);

    // Registered last, so a change that arrives while this is built finds every field set.
    unsubscribe =
        selection.onChange(name -> {
          if (hold instanceof InspectorHold.Holding) {
            showHold();
            return;
          }
          if (name != null) showElementTab();
          show(name);
          if (hold instanceof InspectorHold.Waiting && name != null) {
            hold = new InspectorHold.Holding(new ElementSelection.Pick(name, selection.file()));
            showHold();
          }
        });
    unsubscribePicks = selection.onPick(this::picked);
    unsubscribeTheme =
        StudioTheme.onSwitch(() -> {
          StudioTheme.refreshTree(this);
          // Only one card is mounted, so the other is not reached by a window UI update.
          if (detailContent.getParent() == null) StudioTheme.refreshTree(detailContent);
          if (emptyContent.getParent() == null) StudioTheme.refreshTree(emptyContent);
        });
    // The totals include the visible cells in the current section.
    view.onViewChange(() -> {
      if (!disposed && shown != null)
        lsp.elements().stream()
            .filter(el -> shown.equals(el.name()))
            .findFirst()
            .ifPresent(this::showPlacement);
    });
    show(selection.current());
  }

  /// A deliberate pick replaces what a pinned pane holds. A following pane already shows it.
  private void picked(ElementSelection.Pick pick) {
    if (hold instanceof InspectorHold.Following) return;
    var before = held();
    if (pick.equals(before)) return;
    hold = new InspectorHold.Holding(pick);
    showElementTab();
    show(pick.element());
    showHold();
    if (before != null && !before.element().equals(pick.element())) heldSubjectChanged.run();
  }

  /// Whether the pane shows the selection, rather than holding an element of its own.
  public boolean following() {
    return hold instanceof InspectorHold.Following;
  }

  InspectorHold holdState() {
    return hold;
  }

  /// The element a held pane keeps, or empty while it follows or waits for one.
  Optional<String> heldElement() {
    return Optional.ofNullable(held()).map(ElementSelection.Pick::element);
  }

  private ElementSelection.Pick held() {
    return hold instanceof InspectorHold.Holding holding ? holding.element() : null;
  }

  /// Keeps the element shown now through caret moves, a cleared selection and background reads,
  /// until a pick replaces it or [#follow] returns to the selection. With nothing shown, the pane
  /// holds the first element it shows.
  public void hold() {
    if (disposed || !following()) return;
    hold =
        shown == null
            ? InspectorHold.WAITING
            : new InspectorHold.Holding(new ElementSelection.Pick(shown, shownFile));
    showHold();
  }

  /// Shows the current selection at once and follows it from now on.
  public void follow() {
    if (following()) return;
    var before = held();
    hold = InspectorHold.FOLLOWING;
    showHold();
    if (selection.current() != null) showElementTab();
    show(selection.current());
    if (before != null && !before.element().equals(selection.current())) heldSubjectChanged.run();
  }

  /// Runs when a pick replaces the held element or the pane returns to the selection. A selection
  /// change while following reaches the host through the selection itself.
  public void onHeldSubjectChanged(Runnable listener) {
    heldSubjectChanged = listener;
  }

  private String subject() {
    var held = held();
    return held == null ? selection.current() : held.element();
  }

  private Path subjectFile() {
    var held = held();
    return held == null ? selection.file() : held.file();
  }

  /// States what is held, and which element is selected when that differs, on a single line so a
  /// selection change does not move the settings below. A held element that left the design says so
  /// in words, because its form and any unsaved draft stay in place.
  private void showHold() {
    holdBar.setVisible(!following());
    if (!(hold instanceof InspectorHold.Holding holding)) {
      holdProblem.setVisible(false);
      if (hold instanceof InspectorHold.Waiting)
        say("Pinned. The Inspector keeps the next element it shows.");
      return;
    }
    var element = holding.element().element();
    var selected = selection.current();
    String note =
        selected == null
            ? "Held: " + element + ". Nothing is selected."
            : selected.equals(element)
                ? "Held: " + element + "."
                : "Held: " + element + ". Selected: " + selected + ".";
    say(note);
    holdProblem.setVisible(holding.missing());
    if (holding.missing()) {
      holdProblem.setText(
          "Studio can’t find "
              + element
              + " in the design. It may have been renamed or removed."
              + " Follow the selection to show another element.");
    }
  }

  private void say(String note) {
    holdNote.setText(Html.literal(note));
    holdNote.setToolTipText(Html.literal(note));
    holdNote.getAccessibleContext().setAccessibleName(note);
    holdBar.revalidate();
    holdBar.repaint();
  }

  /// Keeps the selected address and its messages fixed while the settings scroll underneath.
  private void buildElementHeader() {
    details.setOpaque(false);
    elementTab.setOpaque(false);
    elementTab.add(elementScroll, BorderLayout.CENTER);
    detailContent.setBorder(
        Ui.pad(
            StudioTheme.px("space-2"),
            PaneContent.inset(),
            PaneContent.inset(),
            PaneContent.inset()));
    stateLine.setOpaque(false);
    stateLine.setName("inspectorStateLine");
    stateLine.setLayout(new BoxLayout(stateLine, BoxLayout.X_AXIS));
    selectionStrip.setOpaque(false);
    selectionStrip.setName("inspectorSelectionStrip");
    addressMessage.setOpaque(false);
    addressMessage.setVisible(false);
    addressMessage.setName("inspectorMessage");
    findingMessage.setOpaque(false);
    findingMessage.setVisible(false);
    findingMessage.setName("inspectorElementMessage");
    repairMessage.setOpaque(false);
    repairMessage.setVisible(false);
    repairMessage.setLayout(new BoxLayout(repairMessage, BoxLayout.Y_AXIS));
    selectedRegion.setName("inspectorSelectedRegion");
    selectedRegion.add(selectionStrip, BorderLayout.NORTH);
    selectedRegion.add(addressMessage, BorderLayout.CENTER);
    selectedRegion.setOpaque(true);
    selectedRegion.setVisible(false);
    StudioTheme.bg(selectedRegion, "surface-panel");
    elementFacts.setOpaque(false);
    elementFacts.setName("inspectorFixedRegion");
    int inset = PaneContent.inset();
    elementFacts.setBorder(Ui.pad(inset, inset, StudioTheme.px("space-4"), inset));
    var line = new GridBagConstraints();
    line.gridwidth = GridBagConstraints.REMAINDER;
    line.fill = GridBagConstraints.HORIZONTAL;
    line.weightx = 1;
    elementFacts.add(headerFacts(), line);
    line.insets = new Insets(StudioTheme.px("space-2"), 0, 0, 0);
    elementFacts.add(stateLine, line);
    stateNote.setName("inspectorStateNote");
    stateNote.setVisible(false);
    elementFacts.add(stateNote, line);
    elementFacts.add(selectedRegion, line);
    elementFacts.add(findingMessage, line);
    elementFacts.add(repairMessage, line);
    elementFacts.add(memberEditNotice, line);
    holdBar.setOpaque(false);
    holdBar.setName("inspectorHold");
    holdBar.getAccessibleContext().setAccessibleName("Held element");
    holdNote.setName("inspectorHoldNote");
    holdProblem.setName("inspectorHoldProblem");
    holdProblem.setVisible(false);
    holdBar.setBorder(Ui.pad(StudioTheme.px("space-4"), inset, 0, inset));
    // The note and the problem both tell the builder to follow the selection, so the command that
    // does it sits on the note's line, where Tab reaches it before the settings.
    followSelection.setName("inspectorFollowSelection");
    followSelection.putClientProperty("studio.actionId", FOLLOW_SELECTION);
    followSelection
        .getAccessibleContext()
        .setAccessibleDescription("Show the selected element and follow the selection again.");
    followSelection.addActionListener(event -> {
      if (actions != null) actions.accept(FOLLOW_SELECTION);
    });
    var holdLine = new StudioPanel(new BorderLayout(StudioTheme.px("space-6"), 0));
    holdLine.setOpaque(false);
    holdLine.add(holdNote, BorderLayout.CENTER);
    holdLine.add(followSelection, BorderLayout.LINE_END);
    holdBar.add(holdLine, BorderLayout.NORTH);
    holdBar.add(holdProblem, BorderLayout.CENTER);
    holdBar.setVisible(false);
    var fixed = new StudioPanel(new BorderLayout());
    fixed.setOpaque(false);
    fixed.add(holdBar, BorderLayout.NORTH);
    fixed.add(elementFacts, BorderLayout.CENTER);
    elementTab.add(fixed, BorderLayout.NORTH);
    name.setName("inspectorElementName");
    name.setFont(StudioTheme.font("code").deriveFont(Font.BOLD));
    what.setName("inspectorElementSource");
  }

  public void showElementTab() {
    if (tabs.getTabCount() != 0) tabs.setSelectedIndex(0);
  }

  /// Reads the selected element's facts again, for a server or a slice that has changed.
  public void refresh() {
    show(subject(), readState(), true);
  }

  public void refreshFromLanguage() {
    if (disposed) return;
    var read = readState();
    if (!read.equals(lastRead)) {
      show(subject(), read, false);
    } else if (shown != null) {
      firstFinding = null;
      for (var element : lsp.elements())
        if (shown.equals(element.name())) {
          showPlacement(element);
          break;
        }
    }
  }

  /// Stops following the selection. Late server and view changes then leave the pane alone.
  public void dispose() {
    if (disposed) return;
    disposed = true;
    formState.invalidateRead();
    edits.close();
    if (elementForm != null) elementForm.dispose();
    if (siteSettings != null) siteSettings.dispose();
    unsubscribeShapes.run();
    unsubscribeTheme.run();
    unsubscribe.run();
    unsubscribePicks.run();
  }

  Registration extensionSection(String id, String componentId, String title, JComponent section) {
    return extensionSection(id, componentId, title, section, false);
  }

  public Registration extensionSection(
      String id, String componentId, String title, JComponent section, boolean state) {
    return extensionSection(id, componentId, title, section, state, false);
  }

  public Registration extensionSection(
      String id,
      String componentId,
      String title,
      JComponent section,
      boolean state,
      boolean message) {
    if (contributedSections.containsKey(id))
      throw new IllegalArgumentException("Duplicate inspector section " + id);
    var target = state ? stateLine : message ? repairMessage : extensionSections;
    String extensionName =
        MemberNames.label(componentId.substring(componentId.lastIndexOf('.') + 1));
    String attribution = "From the " + extensionName + " extension";
    var wrapper =
        new StudioPanel(new BorderLayout()) {
          @Override
          public boolean isVisible() {
            return super.isVisible() && section.isVisible();
          }
        };
    wrapper.setOpaque(false);
    if (state || message) {
      wrapper.add(section);
    } else {
      var header = Ui.title(Html.literal(title));
      header.setName("extension-inspector-heading-" + id);
      header.setToolTipText(Html.literal(attribution));
      header.getAccessibleContext().setAccessibleDescription(attribution);
      wrapper.add(Ui.column(StudioTheme.px("space-4"), header, section));
    }
    wrapper.setName("extension-inspector-" + id);
    if (!state && !message)
      wrapper.setBorder(
          BorderFactory.createCompoundBorder(
              Ui.line(StudioTheme.px("stroke-hairline"), 0, 0, 0),
              Ui.pad(StudioTheme.px("space-6"), 0, StudioTheme.px("space-4"), 0)));
    wrapper.getAccessibleContext().setAccessibleName(title);
    wrapper.getAccessibleContext().setAccessibleDescription(attribution);
    contributedSections.put(id, wrapper);
    // A section loses this ancestor on removal, while moving the host between cards keeps it.
    target.putClientProperty(InspectorSection.class, Boolean.TRUE);
    target.add(wrapper);
    target.setVisible(target != repairMessage || findingMessage.getComponentCount() == 0);
    target.revalidate();
    return () -> {
      if (!contributedSections.remove(id, wrapper)) return;
      target.remove(wrapper);
      target.setVisible(target.getComponentCount() != 0);
      target.revalidate();
      target.repaint();
    };
  }

  /// Shows an element's facts, or says why there is nothing to show.
  void show(String element) {
    show(element, readState(), false);
  }

  private void show(String element, ReadState read, boolean force) {
    if (disposed) return;
    lastRead = read;
    if (force || !read.equals(cachedAt)) {
      cachedAt = read;
      cachedMembers.clear();
    }
    formState.invalidateRead();
    boolean selectionChanged = formState.select(element, subjectFile());
    if (selectionChanged) {
      resetDeclaration();
      elementScroll.getViewport().setViewPosition(new Point());
    }
    firstFinding = null;
    var publication = formState.publication();
    if (publication != null && !editable(publication.source())) clearMembers();
    var snapshot = workspace == null ? Optional.<String>empty() : read.snapshot();
    var source = new SolveSource(element, snapshot, read.connection());
    if (snapshot.isEmpty() || !source.equals(solveSource)) clearSolved();
    if (siteSettings != null) siteSettings.refresh(read, force);
    memberEditNotice.refresh();
    var selected = elementForDisplay(element, read);
    if (selected != null) showDeclaration(selected, read, force, selectionChanged);
  }

  private void showDeclaration(
      Element selected, ReadState read, boolean force, boolean selectionChanged) {
    boolean declarationChanged = formState.follow(Declaration.of(selected, read.connection()));
    if (declarationChanged) {
      resetDeclaration();
      clearSolved();
    }
    showElementFacts(selected);
    if (force || !read.checking()) {
      loadMembers(read.elementSource(formState.session()), selectionChanged || declarationChanged);
    } else if (selectionChanged || declarationChanged) {
      replace(memberArea, Ui.small("Loading settings…", "text-secondary"));
    }
  }

  private void resetDeclaration() {
    memberEditNotice.clear();
    clearMemberForm(false);
    showDesignMessage(null, false);
  }

  /// Reports why details cannot be shown before treating an absent element as missing.
  private Element elementForDisplay(String element, ReadState read) {
    var engine = LocalScene.Gate.engine(lsp, read.trusted());
    if (engine != null) {
      showEmpty(
          engine.title(),
          engine.kind() == LocalScene.Kind.UNTRUSTED
              ? engine.text()
              : EngineReadiness.stopped(lsp)
                  ? "Start the engine to see element details."
                  : "Choose an engine to see element details.");
      return null;
    }
    if (lsp.state() == LanguageServer.State.RELOADING && lsp.elements().isEmpty()) {
      showEmpty(
          "Element details loading",
          element == null
              ? "The engine is starting. Element details show when it is ready."
              : "The engine is starting. " + element + " shows when it is ready.");
      return null;
    }
    if (element == null) {
      showEmpty(
          "No element selected", "Select an element to see its settings, cells and findings.");
      addressChanged.run();
      return null;
    }
    var resolution = formState.resolve(lsp.elements());
    if (resolution.ambiguous()) {
      showEmpty(
          "Element name is ambiguous",
          "The engine lists more than one element named " + element + ".");
      return null;
    }
    var found = resolution.element();
    if (found == null && lsp.state() == LanguageServer.State.RELOADING) {
      // A starting engine has listed nothing yet; the element is not missing from the design.
      showEmpty(
          "Element details loading",
          "The engine is starting. " + element + " shows when it is ready.");
      return null;
    }
    if (keepsMissingHeldElement(element, found)) return null;
    if (found == null) {
      showEmpty("Element not found", "The engine does not list " + element + ".");
      return null;
    }
    return found;
  }

  /// Says whether a held element has left the design. Its form stays on show, with any draft in it,
  /// until the builder follows the selection or picks another element.
  private boolean keepsMissingHeldElement(String element, Element found) {
    if (!(hold instanceof InspectorHold.Holding holding)) return false;
    boolean missing = found == null;
    if (missing != holding.missing()) {
      hold = new InspectorHold.Holding(holding.element(), missing);
      showHold();
    }
    return missing && element.equals(shown);
  }

  /// Publishes the address after its visible facts and placement belong to the same element.
  private void showElementFacts(Element el) {
    showContent(detailContent);
    shown = el.name();
    shownFile = sourcePath(el);
    settingHelp.setVisible(workspace != null && tabs.getSelectedIndex() == 0);

    name.setText(Html.literal(el.name()));
    name.getAccessibleContext().setAccessibleName(el.name());
    String sourceText = el.kind() + " · " + fileAndLine(el);
    what.setText(Html.literal(sourceText));
    what.setToolTipText(Html.literal(whatText(el)));
    what.getAccessibleContext().setAccessibleName(whatText(el));
    showPlacement(el);
    addressChanged.run();
  }

  /// The element's file for a later hold, or null when the engine names one no path can hold.
  private static Path sourcePath(Element element) {
    try {
      return Path.of(element.path());
    } catch (InvalidPathException unusable) {
      return null;
    }
  }

  /// The name of the element whose facts are showing, or null while the empty state is.
  String shownElement() {
    return shown;
  }

  private void showEmpty(String title, String text) {
    shown = null;
    shownFile = null;
    clearMemberForm(true);
    settingHelp.setVisible(false);
    clearSolved();
    emptyTitle.setText(title);
    emptyText.setText("<html><div align='center'>" + Html.escape(text) + "</div></html>");
    emptyText.getAccessibleContext().setAccessibleName(text);
    var engine = LocalScene.Gate.engine(lsp, trusted.getAsBoolean());
    emptyActionId =
        engine != null && engine.kind() == LocalScene.Kind.UNTRUSTED
            ? "language.trust"
            : EngineReadiness.stopped(lsp)
                ? "language.restart"
                : lsp.state() == LanguageServer.State.UNAVAILABLE
                    ? "language.choose-engine"
                    : "go.element";
    emptyAction.setActionCommand(emptyActionId);
    emptyAction.putClientProperty("studio.actionId", emptyActionId);
    emptyAction.setText(Actions.get(emptyActionId).name());
    emptyAction.setVisible(actions != null && (engine != null || !lsp.elements().isEmpty()));
    showContent(emptyContent);
  }

  private void showContent(JComponent card) {
    if (card.getParent() != content) replace(content, card);
    boolean hasElement = card == detailContent;
    elementFacts.setVisible(hasElement);
    var parent = hasElement ? details : elementPage;
    if (extensionSections.getParent() != parent) {
      int inset = hasElement ? 0 : PaneContent.inset();
      extensionSections.setBorder(Ui.pad(0, inset, 0, inset));
      parent.add(extensionSections, hasElement ? BorderLayout.NORTH : BorderLayout.SOUTH);
    }
  }

  private void clearMembers() {
    if (!formState.withdraw()) return;
    if (siteSettings != null) siteSettings.clearLevelSettings();
    membersChanged.accept(null);
    addressChanged.run();
  }

  private void clearMemberForm(boolean retain) {
    if (memberLoadRecovery != null) {
      memberLoadRecovery = null;
      replace(memberArea, null);
    }
    // A recompile may briefly leave the selected element without members. Retire its controls,
    // but keep their disclosure state until we know which declaration replaces them.
    formState.retireForm();
    var previous = elementForm;
    elementForm = null;
    if (!retain) retiredForm = null;
    else if (previous != null) retiredForm = previous;
    if (previous != null) previous.dispose();
    clearMembers();
    // The strip belongs to a loaded form. A placeholder here would push the settings down and back
    // while the next form loads, so a recompile keeps the strip and a new subject clears it.
    if (!retain) mountSelectionStrip(null);
    loadingActionHeight = Math.max(loadingActionHeight, settingAction.getPreferredSize().height);
    replace(settingAction, null);
    settingHelp.setText(" ");
    settingHelp.setToolTipText(null);
  }

  private void loadMembers(EditSource source, boolean selectionChanged) {
    if (workspace == null) return;
    // Keep the old extent while a refresh is in flight so the viewport is not clamped.
    if (memberLoadRecovery != null) {
      memberLoadRecovery = null;
      replace(memberArea, Ui.small("Loading settings…", "text-secondary"));
    }
    if (selectionChanged || memberArea.getComponentCount() == 0)
      replace(memberArea, Ui.small("Loading settings…", "text-secondary"));
    var read = formState.beginRead(source);
    var target = read.declaration().target();
    var cached = cachedMembers.get(target);
    var request =
        cached == null
            ? workspace.members(
                target.path(), target.start(), read.source().snapshot().orElse(null))
            : CompletableFuture.completedFuture(cached);
    request.whenComplete(
        (reply, failure) -> SwingUtilities.invokeLater(() -> deliverMembers(read, reply, failure)));
  }

  /// Checks freshness on the event thread before caching a reply or replacing a live form.
  private void deliverMembers(Read read, WorkspaceClient.Members reply, Throwable failure) {
    if (!current(read)) return;
    if (failure != null) {
      memberReadFailed(
          read,
          loadProblem(
              failure,
              "Studio couldn’t load the settings for " + read.declaration().element().name() + ".",
              () -> retryMembers(read)));
      return;
    }
    if (!read.matches(reply)) {
      memberReadFailed(
          read,
          new DesignMessage(
              DesignMessage.Kind.PROBLEM,
              "The engine returned settings for a different element or design.",
              "",
              new DesignMessage.Action(RETRY_SETTINGS, "Retry", () -> retryMembers(read))));
      return;
    }
    if (reply.retained().stale() && lsp.checkingDesign()) {
      memberReadFailed(read, null);
      return;
    }
    installMembers(read, reply);
  }

  private void memberReadFailed(Read read, DesignMessage problem) {
    clearSolved();
    if (!current(read)) return;
    clearMemberForm(true);
    if (!current(read)) return;
    memberLoadRecovery = problem == null ? null : problem.action();
    replace(memberArea, problem == null ? null : new DesignMessagePanel(problem));
  }

  private void cacheMembers(Read read, WorkspaceClient.Members reply) {
    if (read.source().snapshot().isEmpty() || reply.retained().stale()) return;
    cachedMembers.put(read.declaration().target(), reply);
    if (cachedMembers.size() > 32) cachedMembers.pollFirstEntry();
  }

  private void installMembers(Read read, WorkspaceClient.Members reply) {
    var target = read.declaration().target();
    boolean locked = locked(target.path());
    boolean outdated = outdated(lsp, reply.retained());
    var next = new MemberSelection(target, reply, locked || outdated, memberPrints(target, reply));
    var binding =
        new Binding(
            next,
            read.source(),
            formReadOnly(next),
            lsp.elements().stream().map(Element::name).toList(),
            presentationOverride);
    boolean displays = elementForm != null && elementForm.displays(reply.members());
    if (formState.repeatsAcceptedInput(read, binding, displays)) return;
    cacheMembers(read, reply);
    memberLoadRecovery = null;
    presentations =
        presentationOverride == null ? MemberPresentation.from(reply) : presentationOverride;
    var precedingShapes =
        shapes != null && (elementForm != null || retiredForm != null) ? shapes.shapes() : null;
    boolean changed = !next.equals(currentMembers());
    formState.publish(read, next);
    // The host updates geometry before the controls restore their address against it.
    if (changed) membersChanged.accept(next);
    if (!current(read)) return;
    var change = formState.install(binding, displays);
    if (change != FormChange.KEEP) {
      var previous = change == FormChange.RESTORE ? predecessorForm() : null;
      replaceElementForm(formState.form(), outdated && !locked, previous);
    }
    finishMembers(read, next, changed, precedingShapes);
  }

  private MemberPrints memberPrints(
      WorkspaceClient.ElementTarget target, WorkspaceClient.Members reply) {
    var cannotSet = new HashSet<String>();
    var cannotRemove = new HashSet<String>();
    var snapshot = reply.retained().snapshot();
    for (var member : reply.members()) {
      var name = member.name();
      if (!canPrintSet(target, snapshot, member)) cannotSet.add(name);
      if (!member.required() && !workspace.canPrint(PrintRequest.remove(target, name).at(snapshot)))
        cannotRemove.add(name);
    }
    return new MemberPrints(Set.copyOf(cannotSet), Set.copyOf(cannotRemove));
  }

  private boolean canPrintSet(
      WorkspaceClient.ElementTarget target, String snapshot, Member member) {
    if (member.type() == MemberType.CHOICE)
      return member.words().stream()
          .anyMatch(word ->
              workspace.canPrint(
                  PrintRequest.set(target, member.name(), new MemberValue.TextValue(word))
                      .at(snapshot)));
    return workspace.canPrintSet(target, member.name(), snapshot);
  }

  private String retainedReadOnly(MemberSelection selected) {
    var path = selected.target().path();
    if (locked(path)) return lockedReason(path);
    var retained = selected.members().retained();
    return outdated(lsp, retained) ? readOnlyReason(blockingFinding(lsp, retained)) : null;
  }

  private String formReadOnly(MemberSelection selected) {
    var reason = retainedReadOnly(selected);
    if (reason != null) return reason;
    return selected.prints().readOnly(selected.members().members()) ? DEMO_CELLS_READ_ONLY : null;
  }

  private static PrintRequest memberRequest(
      MemberSelection selected, String member, Optional<MemberValue> value) {
    return new PrintRequest(
        selected.target(), member, value, Optional.of(selected.members().retained().snapshot()));
  }

  private String editUnavailable(MemberSelection selected, PrintRequest request) {
    var reason = retainedReadOnly(selected);
    if (reason != null) return reason;
    var unavailable = selected.printUnavailable(request.member(), request.value().isEmpty());
    return unavailable == null ? recordedValueUnavailable(selected, request) : unavailable;
  }

  private String recordedValueUnavailable(MemberSelection selected, PrintRequest request) {
    return !workspace.canPrint(request) ? DEMO_VALUE_UNAVAILABLE : null;
  }

  private MemberForm predecessorForm() {
    return elementForm == null ? retiredForm : elementForm;
  }

  /// Gives the successor form its predecessor's state before disposing the old controls.
  private void replaceElementForm(Form owner, boolean repairable, MemberForm previous) {
    var binding = owner.binding();
    var references =
        new MemberForm.References(
            binding.elements(),
            referenceDetails(lsp.elements()),
            settingPictures(owner.kind()),
            pickReference);
    var form =
        MemberForm.elementSettings(
            binding.selected().members().members(),
            references,
            binding.readOnly(),
            (member, value, inputCurrent, done) ->
                setMember(owner, member, value, inputCurrent, done),
            actions,
            presentations,
            shapes,
            drawing,
            focusRequest,
            elementControls(binding.selected(), repairable),
            previous);
    observeForm(form);
    if (elementForm != null) elementForm.dispose();
    elementForm = form;
    retiredForm = null;
    loadingActionHeight = 0;
    replace(memberArea, formContent(form));
  }

  /// Finds the extension pictures for the setting `member` of a `kind` element.
  @FunctionalInterface
  public interface SettingPictureSource {
    Optional<Function<String, Optional<Picture>>> find(String kind, String member);
  }

  private SettingPictureSource pictures = (kind, member) -> Optional.empty();

  /// Reads extension pictures for element settings in the forms built from now on.
  public void elementPictures(SettingPictureSource source) {
    pictures = Objects.requireNonNull(source);
    var form = formState.form();
    if (elementForm != null && form != null) elementForm.pictures(settingPictures(form.kind()));
  }

  private MemberForm.SettingPictures settingPictures(String kind) {
    var source = pictures;
    return kind == null ? MemberForm.SettingPictures.NONE : member -> source.find(kind, member);
  }

  private MemberForm.ElementControls elementControls(MemberSelection selected, boolean repairable) {
    var reply = selected.members();
    return new MemberForm.ElementControls(
        "cells".equals(reply.element().kind()) ? cellControls : null,
        repairable ? blockingFindingAction(reply.retained()) : null,
        repairable ? choiceRepair : null,
        siteBounds,
        gripFocusReason,
        button -> replace(settingAction, button),
        this::mountSelectionStrip,
        selected::printUnavailable);
  }

  private void observeForm(MemberForm form) {
    form.onInputChanged(memberEditNotice::refresh);
    form.onUncheckedLevel(() ->
        SwingUtilities.invokeLater(
            () -> designEdited.accept(LevelValidation.UNCHECKED + " " + Actions.designUndoHint())));
    form.onShapeFocus(this::showElementTab);
    form.onHelp(text -> {
      settingHelp.setText(text);
      settingHelp.setToolTipText(text.isEmpty() ? null : Html.literal(text));
    });
  }

  private JButton blockingFindingAction(Retained retained) {
    var blocking = blockingFinding(lsp, retained);
    return blocking == null || navigation.openFinding() == null
        ? null
        : recoveryButton(
            OPEN_BLOCKING_FINDING, "Open finding", () -> navigation.openFinding().accept(blocking));
  }

  static Map<String, Reference> referenceDetails(List<Element> elements) {
    var details = new LinkedHashMap<String, Reference>();
    for (var element : elements) {
      details.put(
          element.name(),
          new Reference(
              element.name(),
              element.kind(),
              element.kind() + " in " + displayPath(element.path()),
              false));
    }
    return Map.copyOf(details);
  }

  private void finishMembers(
      Read read, MemberSelection selected, boolean changed, List<Shape> precedingShapes) {
    if (precedingShapes != null) revealSingleAddedShape(precedingShapes);
    revealPendingShape();
    var pendingSetting = formState.pendingSetting();
    if (pendingSetting != null && elementForm.revealAddress(pendingSetting))
      formState.pendingSetting(null);
    solveSource =
        new SolveSource(
            read.declaration().element().name(),
            read.source().snapshot(),
            read.source().connection());
    // The selection's solve facts describe the selected element, which a held pane may not show.
    if (selectedIsShown()) selection.solved(selected.members().solved());
    if (changed) addressChanged.run();
  }

  private void setMember(
      Form owner,
      String member,
      Optional<MemberValue> value,
      BooleanSupplier inputCurrent,
      Consumer<MemberForm.Submission> done) {
    if (!formState.owns(owner)) {
      done.accept(MemberForm.Submission.NOT_APPLIED);
      return;
    }
    var binding = owner.binding();
    var selected = binding.selected();
    var reply = selected.members();
    var label = memberEditName(reply, member);
    var address = memberEditAddress(member);
    var request = memberRequest(selected, member, value);
    var unavailable = recordedValueUnavailable(selected, request);
    if (unavailable != null) {
      memberEditNotice.clear();
      done.accept(new MemberForm.Submission(false, unavailable));
      return;
    }
    boolean useSiteValue =
        value.isEmpty()
            && reply.members().stream()
                .filter(m -> m.name().equals(member))
                .anyMatch(m -> presentation(m).inherits().isPresent());
    var inputForm = elementForm;
    if (!edits.busy()) formState.retainDraft(owner);
    editSetting(
        memberEditNotice,
        new Request(
            binding.source(),
            () -> formState.ownsInput(owner, binding) && inputCurrent.getAsBoolean(),
            binding.readOnly() == null
                ? selected.printUnavailable(member, value.isEmpty())
                : binding.readOnly(),
            label,
            useSiteValue ? "Use site value for " + label : "Set " + label,
            useSiteValue ? label + " uses the site value again." : label + " updated.",
            () -> printMember(workspace, request, reply.members())),
        progress -> inputForm.saveProgress(member, progress),
        () -> recoverMemberSetting(address),
        result -> {
          if (result == MemberForm.Submission.APPLIED) {
            formState.accepted(owner, binding);
            memberWritten(reply, member, value.orElse(null));
          }
          done.accept(result);
        });
  }

  private String memberEditName(WorkspaceClient.Members reply, String member) {
    return memberEditName(reply, memberEditAddress(member));
  }

  private String memberEditName(WorkspaceClient.Members reply, ShapeId target) {
    return MemberNames.address(
        reply,
        target,
        name -> lsp.elements().stream().anyMatch(element -> element.name().equals(name)));
  }

  private ShapeId memberEditAddress(String member) {
    return currentAddress != null && member.equals(currentAddress.member())
        ? currentAddress
        : new ShapeId(member, -1, null);
  }

  private void recoverMemberSetting(ShapeId address) {
    showElementTab();
    formState.pendingSetting(address);
    refresh();
  }

  private void retryMembers(Read read) {
    if (!current(read)) return;
    cachedMembers.clear();
    memberLoadRecovery = null;
    replace(memberArea, Ui.small("Loading settings…", "text-secondary"));
    loadMembers(read.source(), false);
  }

  private void revealSingleAddedShape(List<Shape> preceding) {
    if (formState.pendingShape() != null) return;
    var current = shapes.shapes();
    if (current.size() != preceding.size() + 1) return;
    ShapeId added = null;
    int index = 0;
    for (var shape : current) {
      if (index < preceding.size() && shape.id().equals(preceding.get(index).id())) index++;
      else if (added == null) added = shape.id();
      else return;
    }
    // History can restore a row without involving a drawing. Reveal it without moving focus.
    shapes.select(added, this);
  }

  private void clearSolved() {
    solveSource = null;
    if (selectedIsShown()) selection.solved(Map.of());
  }

  private boolean selectedIsShown() {
    var held = held();
    return held == null || held.element().equals(selection.current());
  }

  private void editSiteSetting(SiteSettingsPage.Edit edit) {
    editSetting(
        siteSettings.notice(),
        new Request(
            edit.source(),
            edit.inputCurrent(),
            edit.readOnly(),
            edit.label(),
            edit.historyName(),
            edit.success(),
            edit.print()),
        edit.progress(),
        () -> {
          siteSettings.revealAfterRefresh(edit.address());
          tabs.setSelectedComponent(siteSettings);
          refresh();
        },
        edit.done());
  }

  static DesignMessage loadProblem(Throwable failure, String headline, Runnable retry) {
    var cause = unwrap(failure);
    // A request for the next snapshot will replace a superseded reply.
    if (cause instanceof ServeError.ContentModified) return null;
    if (cause instanceof RecordedServe.MissingRecording missing) {
      return new DesignMessage(
          DesignMessage.Kind.PROBLEM,
          "The demo does not include these settings.",
          missing.getMessage() + "\n" + missing.details(),
          null);
    }
    return new DesignMessage(
        DesignMessage.Kind.PROBLEM,
        headline + knownReason(cause),
        diagnostic(cause),
        new DesignMessage.Action(RETRY_SETTINGS, "Retry", retry));
  }

  private static DesignMessagePanel problem(
      String message, String details, DesignMessage.Action action) {
    return new DesignMessagePanel(
        new DesignMessage(DesignMessage.Kind.PROBLEM, message, details, action));
  }

  static String readOnlyReason(Diagnostic blocking) {
    return blocking != null
        ? OUTDATED_SETTINGS
        : "These settings are from an earlier version of the design and can’t be edited yet.";
  }

  static Diagnostic blockingFinding(LanguageServer lsp, Retained retained) {
    var versions = lsp.fileVersions();
    return lsp.diagnostics().stream()
        .filter(Diagnostic::error)
        .filter(finding -> !SolveStanding.of(finding).needed())
        .filter(finding ->
            !Objects.equals(retained.versions().get(finding.file()), versions.get(finding.file())))
        .filter(finding -> DiagnosticLocation.from(finding).isPresent())
        .findFirst()
        .orElse(null);
  }

  static JButton recoveryButton(String id, String label, Runnable run) {
    var button = Buttons.secondary(label, Buttons.Height.COMPACT);
    button.setActionCommand(id);
    button.addActionListener(event -> run.run());
    return button;
  }

  static final class EditNotice extends StudioPanel {
    private Request request;
    private DesignMessage.Action action;
    private Runnable update;

    EditNotice() {
      super(new BorderLayout());
      setOpaque(false);
      FocusReturn.install(this);
    }

    DesignMessage.Action action(String id) {
      return matchingAction(action, id);
    }

    void begin(Request request) {
      this.request = request;
      hideRecovery();
    }

    boolean owns(Request request) {
      return this.request == request;
    }

    void clear() {
      request = null;
      hideRecovery();
    }

    private void hideRecovery() {
      update = null;
      if (action == null) return;
      action = null;
      replace(this, null);
    }

    void refresh() {
      if (update != null) update.run();
    }

    void recover(Failure failure, BooleanSupplier matching, Runnable retry, Runnable go) {
      update =
          () -> {
            String id = matching.getAsBoolean() ? RETRY_EDIT : RECOVER_SETTING;
            if (action(id) != null) return;
            action =
                id.equals(RETRY_EDIT)
                    ? new DesignMessage.Action(RETRY_EDIT, "Retry", retry)
                    : new DesignMessage.Action(RECOVER_SETTING, "Go to setting", go);
            replace(this, problem(failure.message(), failure.details(), action));
          };
      refresh();
    }
  }

  static CompletableFuture<WorkspaceClient.PrintResult> printMember(
      WorkspaceClient workspace, WorkspaceClient.PrintRequest request, List<Member> declarations) {
    var written =
        declarations.stream()
            .filter(member -> member.name().equals(request.member()))
            .findFirst()
            .flatMap(Member::written)
            .orElse(null);
    var result = workspace.print(request);
    if (written == null || request.value().isEmpty()) return result;
    var rewritten =
        result.thenApply(print -> {
          // Older engines return a canonical block. The member reply already identifies the
          // value, so the transaction never has to touch siblings to apply a replacement.
          if (print.text().isEmpty()
              || print.edit().changes().size() != 1
              || !(print.edit().changes().getFirst() instanceof WorkspaceEdit.FileEdit file)
              || file.edits().size() != 1) return print;
          var replacement = file.edits().getFirst();
          if (replacement.newText().equals(print.text().orElseThrow())) return print;
          var block = replacement.range();
          var value = written.range();
          if (before(value.start(), block.start()) || before(block.end(), value.end()))
            return print;
          return new WorkspaceClient.PrintResult(
              print.retained(),
              print.text(),
              new WorkspaceEdit(
                  List.of(
                      new WorkspaceEdit.FileEdit(
                          file.uri(),
                          file.version(),
                          List.of(
                              new WorkspaceEdit.TextEdit(value, print.text().orElseThrow()))))));
        });
    rewritten.whenComplete((print, failure) -> {
      if (rewritten.isCancelled()) result.cancel(false);
    });
    return rewritten;
  }

  private static boolean before(WorkspaceEdit.Position a, WorkspaceEdit.Position b) {
    return a.line() < b.line() || a.line() == b.line() && a.character() < b.character();
  }

  private void editSetting(
      EditNotice notice,
      Request request,
      Consumer<EditSaveProgress> progress,
      Runnable goToSetting,
      Consumer<MemberForm.Submission> done) {
    beginSettingEdit(notice, request);
    edits.start(
        request,
        progress,
        failure -> {
          if (failure == null) {
            if (ownsNotice(notice, request)) notice.clear();
            done.accept(MemberForm.Submission.APPLIED);
            if (!disposed) designEdited.accept(request.success() + " " + Actions.designUndoHint());
            return;
          }
          done.accept(MemberForm.Submission.NOT_APPLIED);
          if (failure == InspectorEdits.BUSY || !ownsNotice(notice, request)) return;
          var retry = failure.retry();
          notice.recover(
              failure,
              () -> retry != null && retry.current(),
              () -> {
                if (retry != null && ownsNotice(notice, request))
                  retry.run(() -> beginSettingEdit(notice, request));
              },
              () -> {
                if (!ownsNotice(notice, request)) return;
                notice.clear();
                goToSetting.run();
              });
        });
  }

  private void beginSettingEdit(EditNotice notice, Request request) {
    StudioDiagnostics.interaction(StudioDiagnostics.Interaction.INSPECTOR_EDIT);
    if (!edits.busy()) notice.begin(request);
  }

  private boolean ownsNotice(EditNotice notice, Request request) {
    return !disposed
        && notice.owns(request)
        && (notice != memberEditNotice || formState.owns(request.source()) && currentDeclaration());
  }

  /// Times save feedback on `clock`, for a test that reaches the slow-save offer without waiting.
  void useSaveClock(SaveClock clock) {
    edits.useClock(clock);
  }

  private boolean current(Read read) {
    return formState.owns(read) && editable(read.source());
  }

  /// Whether a reply comes from text other than what the editor last sent. The engine marks every
  /// reply stale while the design has findings, even when its binding is of the current text, and
  /// settings bound from the current text stay editable so a finding can be fixed from here.
  static boolean outdated(LanguageServer lsp, Retained retained) {
    return retained.stale() && !retained.versions().equals(lsp.fileVersions());
  }

  static boolean locked(String path) {
    return path.replace('\\', '/').startsWith(".ae/libraries/");
  }

  static String lockedReason(String path) {
    return displayPath(path) + " is in a locked library and can’t be edited here.";
  }

  private static JComponent formContent(JComponent form) {
    var content = new StudioPanel(new BorderLayout());
    content.setOpaque(false);
    content.setBorder(Ui.pad(StudioTheme.px("space-4"), 0, 0, 0));
    content.add(form, BorderLayout.CENTER);
    return content;
  }

  private static JScrollPane scrollPage(InspectorPage page) {
    var scroll =
        new JScrollPane(
            page,
            ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.setBorder(BorderFactory.createEmptyBorder());
    scroll.setOpaque(false);
    scroll.getViewport().setOpaque(false);
    return scroll;
  }

  private static final class InspectorPage extends StudioPanel implements Scrollable {
    InspectorPage(JComponent core) {
      super(new BorderLayout());
      setOpaque(false);
      add(core, BorderLayout.CENTER);
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
      return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
      return StudioTheme.px("row-height");
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
      return orientation == SwingConstants.VERTICAL ? visible.height : visible.width;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
      return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
      // Leave the empty state's height intact when there are extension sections below it.
      var sections = ((BorderLayout) getLayout()).getLayoutComponent(BorderLayout.SOUTH);
      return (sections == null || !sections.isVisible())
          && getParent() != null
          && getPreferredSize().height <= getParent().getHeight();
    }
  }

  static void replace(JPanel area, Component component) {
    area.removeAll();
    if (component != null) area.add(component, BorderLayout.CENTER);
    area.revalidate();
    area.repaint();
  }

  private String whatText(Element el) {
    var component =
        lsp.components().stream()
            .filter(c -> c.id().equals(el.component()))
            .map(c -> c.id() + " " + c.version())
            .findFirst()
            .orElse(el.component());
    return el.kind() + " · " + component + " · " + fileAndLine(el);
  }

  private static String fileAndLine(Element el) {
    return displayPath(el.path()) + ":" + (el.first() + 1);
  }

  private static String boxText(Box b) {
    if (b == null) return "";

    return "X " + b.minX() + ".." + b.maxX() + "  Y " + b.minY() + ".." + b.maxY() + "  Z "
        + b.minZ() + ".." + b.maxZ();
  }

  private String countsText(Element element, ElementCells cells) {
    long writes = 0, clears = 0, adopts = 0;
    for (var run : cells.runs()) {
      switch (run.role()) {
        case "write" -> writes += run.length();
        case "clear" -> clears += run.length();
        case "adopt" -> adopts += run.length();
        default -> {}
      }
    }
    if (writes == 0 && clears == 0 && adopts == 0) return "";
    long inSection = 0;
    for (var mark : view.visible()) {
      if (mark.element().equals(element.name()) && mark.role() != Role.CONFLICT)
        inSection += mark.run().length();
    }
    var totals =
        new StringBuilder("Writes ")
            .append(writes)
            .append(writes == 1 ? " cell, clears " : " cells, clears ")
            .append(clears)
            .append(clears == 1 ? " cell, adopts " : " cells, adopts ")
            .append(adopts)
            .append(adopts == 1 ? " cell." : " cells.");
    if (inSection > 0)
      totals
          .append(' ')
          .append(inSection)
          .append(inSection == 1 ? " visible cell" : " visible cells")
          .append(" in this section.");
    return totals.toString();
  }

  private void showPlacement(Element element) {
    boolean blocked = false;
    for (var diagnostic : lsp.diagnostics()) {
      if (SolveStanding.of(diagnostic).needed()) continue;
      if ((diagnostic.file().equals(element.path())
              && diagnostic.line() >= element.first()
              && diagnostic.line() <= element.last())
          || PreviewData.isConflictOn(diagnostic, element.name())) {
        if (firstFinding == null || (!firstFinding.error() && diagnostic.error())) {
          firstFinding = diagnostic;
        }
        blocked |= diagnostic.error();
      }
    }
    String extent = !blocked && element.box() != null ? boxText(element.box()) : "";
    var totals =
        blocked
            ? ""
            : lsp.elementCells(element.name()).map(cells -> countsText(element, cells)).orElse("");
    var tooltip = new ArrayList<String>(4);
    tooltip.add(element.name());
    tooltip.add(whatText(element));
    if (!extent.isEmpty()) tooltip.add(extent);
    if (!totals.isEmpty()) tooltip.add(totals);
    name.setToolTipText(
        "<html>" + String.join("<br>", tooltip.stream().map(Html::escape).toList()) + "</html>");
    name.getAccessibleContext()
        .setAccessibleDescription(String.join(". ", tooltip.subList(1, tooltip.size())));
  }

  public Diagnostic firstFinding() {
    return firstFinding;
  }

  private static String displayPath(String path) {
    try {
      var fileName = Path.of(path).getFileName();
      return fileName == null || fileName.toString().isEmpty() ? path : fileName.toString();
    } catch (InvalidPathException e) {
      return path;
    }
  }

  private JComponent headerFacts() {
    settingAction.setOpaque(false);
    var facts =
        new StudioPanel(null) {
          @Override
          public Dimension getPreferredSize() {
            int height = Math.max(name.getPreferredSize().height, what.getPreferredSize().height);
            // The button leaves while the next element loads. Holding its height until then keeps
            // the settings below from moving up and back.
            int action = Math.max(settingAction.getPreferredSize().height, loadingActionHeight);
            return new Dimension(StudioTheme.px("space-8"), Math.max(height, action));
          }

          @Override
          public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
          }

          @Override
          public void doLayout() {
            var action = settingAction.getPreferredSize();
            int gap = StudioTheme.px("space-8");
            int width = getWidth();
            int height = getHeight();
            int titleWidth = Math.min(width, name.getPreferredSize().width);
            int actionWidth = Math.min(action.width, Math.max(0, width - titleWidth - gap));
            name.setBounds(0, 0, titleWidth, height);
            settingAction.setBounds(
                width - actionWidth, (height - action.height) / 2, actionWidth, action.height);
            int x = titleWidth + gap;
            int end = width - (actionWidth > 0 ? actionWidth + gap : 0);
            what.setBounds(x, 0, Math.max(0, end - x), height);
          }
        };
    facts.setOpaque(false);
    facts.add(name);
    facts.add(what);
    facts.add(settingAction);
    return facts;
  }
}
