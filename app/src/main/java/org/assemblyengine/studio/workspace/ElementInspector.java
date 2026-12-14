package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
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
import org.assemblyengine.studio.api.Contributions.LevelSettings;
import org.assemblyengine.studio.api.Contributions.Picture;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.schematic.SchematicView.Role;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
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

/// The selected element's facts, findings and editable members.
///
/// The pane follows an [ElementSelection], so it shows the element whichever surface chose it.
/// Everything shown is read from the language server when the selection changes or [#refresh] is
/// called, so the panel never holds a fact the server has since changed. With nothing to show it
/// says why instead.
final class ElementInspector extends ToolWindow {
  private static final String OUTDATED_SETTINGS =
      "These settings can't be edited until the design errors are fixed.";
  private static final String RETRY_SETTINGS = "inspector.retry-settings";
  private static final String RETRY_EDIT = "inspector.retry-edit";
  private static final String RECOVER_SETTING = "inspector.recover-setting";
  private static final String OPEN_BLOCKING_FINDING = "inspector.open-blocking-finding";
  private static final String OPEN_SETTINGS_FILE = "inspector.open-settings-file";
  private static final int SHOW_SAVING_MILLIS = 1_000;
  private static final int SLOW_SAVE_MILLIS = 10_000;
  private static final EditFailure EDIT_BUSY =
      new EditFailure("Another edit is still saving.", "", false);

  private final LanguageServer lsp;
  private final SchematicView view;
  private final ElementSelection selection;
  private final Runnable unsubscribe;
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
  private final javax.swing.JButton emptyAction =
      Buttons.secondary("Go to element…", Buttons.Height.COMPACT);
  private final JPanel emptyProblem = new StudioPanel(new BorderLayout());
  private final JPanel emptyPage = new StudioPanel(new BorderLayout());
  private final JLabel stateNote = Ui.small("", "text-secondary");
  private String stateNoteText;
  private final PaneContent emptyContent = PaneContent.fill(emptyPage);
  private String emptyActionId = "go.element";
  private String scrollElement;
  private Path scrollFile;
  private String shown;
  private boolean disposed;
  private final JLabel name = Ui.label("", "text-primary");
  private final JLabel what = Ui.small("", "text-secondary");
  private Diagnostic firstFinding;
  private WorkspaceClient workspace;

  @FunctionalInterface
  interface NamedEdit {
    void apply(WorkspaceEdit edit, String title, Consumer<WorkspaceEditApplier.Outcome> done);
  }

  record MemberChange(String element, String member, MemberValue before, MemberValue after) {}

  private NamedEdit apply;
  private Consumer<String> actions;
  private BooleanSupplier trusted = () -> true;
  private final JPanel memberArea = new StudioPanel(new BorderLayout());
  private Runnable unsubscribeShapes = () -> {};
  private Runnable addressChanged = () -> {};
  private Consumer<String> designEdited = text -> {};
  private Consumer<MemberChange> memberWritten = edit -> {};
  private Consumer<EditSaveProgress> previewSaving = progress -> {};
  private ShapeId currentAddress;
  private Consumer<JComponent> focusRequest = JComponent::requestFocusInWindow;
  private Span siteBounds;
  private ElementShapes shapes;
  private ShapeDrawing drawing;
  private Supplier<String> gripFocusReason;
  private java.util.function.BiFunction<Consumer<String>, Runnable, Registration> pickReference;
  private MemberPresentation.Provider presentations = MemberPresentation::fallback;
  private MemberPresentation.Provider presentationOverride;
  private MemberForm elementForm;
  MemberForm.CellControls cellControls;
  private FormBinding formBinding;

  private record FormBinding(
      MemberSelection selected,
      EditSource source,
      String readOnly,
      List<String> elements,
      MemberPresentation.Provider override) {}

  private String formElement;
  private String formPath;
  private final Prose settingHelp = Prose.small("", "text-secondary");
  private ShapeId pendingShape;
  private final JPanel settingAction = new StudioPanel(new BorderLayout());
  private final JPanel settingsArea = new StudioPanel(new BorderLayout());
  private final JPanel memberEditNotice = new StudioPanel(new BorderLayout());
  private final JLabel setupSaving = Ui.small("", "text-secondary");
  private final JButton cancelSetupSave = Buttons.link("Cancel", Buttons.Height.COMPACT);
  private final JPanel setupSavingRow =
      Ui.row(StudioTheme.px("space-6"), setupSaving, cancelSetupSave);
  private final JPanel siteEditNotice = new StudioPanel(new BorderLayout());
  private final Map<JPanel, Recovery> recoveries = new java.util.HashMap<>();
  private final LevelSettingsBinding levels = new LevelSettingsBinding();
  private WorkspaceClient.Settings currentSettings;
  private EditSource settingsSource;
  private ReadState settingsRequested;
  private long settingsGeneration;
  private final Map<JPanel, Runnable> refreshRecovery = new java.util.HashMap<>();
  private Consumer<Diagnostic> openBlockingFinding;
  private Runnable openSettingsFile;
  private BooleanSupplier hasSettingsFile = () -> false;
  private ShapeId pendingMemberSetting;
  private MemberForm.ChoiceRepair choiceRepair;

  private record Recovery(DesignMessage.Action action, BooleanSupplier available) {}

  private record EditFailure(String message, String details, boolean retryable) {}

  private final Map<String, SiteForm> siteForms = new LinkedHashMap<>();
  private SiteSetting pendingSiteSetting;

  private record SiteSetting(String component, String member) {}

  private record SiteForm(String component, MemberForm form) {}

  private final JTabbedPane tabs = Tabs.create();
  private final JPanel extensionSections = new StudioPanel();
  private final Map<String, JComponent> contributedSections = new LinkedHashMap<>();
  private long generation;
  private long selectionGeneration;
  private EditInProgress activeEdit;
  private SaveClock saveClock = SaveClock.WALL;
  private SaveClock.Alarm saveFeedback = saveClock.alarm(this::updateSaveProgress);

  private static final class EditInProgress {
    final Consumer<EditSaveProgress> show;
    final long started;
    boolean waitingForEngine = true;
    CompletableFuture<WorkspaceClient.PrintResult> reply;
    Runnable cancel;

    EditInProgress(Consumer<EditSaveProgress> show, long started) {
      this.show = show;
      this.started = started;
    }
  }

  private MemberSelection members;
  private EditSource memberSource;
  private Consumer<MemberSelection> membersChanged = value -> {};
  private SolveSource solveSource;

  private record SolveSource(String element, Optional<String> snapshot, long connection) {}

  private record ReadState(
      LanguageServer.State state,
      boolean trusted,
      long connection,
      long revision,
      boolean checking,
      Optional<String> snapshot,
      Map<String, Integer> versions) {}

  private ReadState lastRead;
  private ReadState cachedAt;
  private final LinkedHashMap<WorkspaceClient.ElementTarget, WorkspaceClient.Members>
      cachedMembers = new LinkedHashMap<>();

  private ReadState readState() {
    return new ReadState(
        lsp.state(),
        trusted.getAsBoolean(),
        lsp.connectionGeneration(),
        lsp.designCheckRevision(),
        lsp.checkingDesign(),
        lsp.elementsSnapshot(),
        lsp.fileVersions());
  }

  // A repaint or another members request is not a change to the source of an edit.
  private record EditSource(
      long selection, long connection, Optional<String> snapshot, Map<String, Integer> versions) {}

  private static final long SITE_SCOPE = -1;

  private EditSource editSource() {
    return new EditSource(
        selectionGeneration,
        lsp.connectionGeneration(),
        lsp.elementsSnapshot(),
        lsp.fileVersions());
  }

  private boolean editable(EditSource source) {
    return !disposed
        && lsp.state() != LanguageServer.State.STOPPED
        && lsp.state() != LanguageServer.State.UNAVAILABLE
        && (source.selection() == SITE_SCOPE || source.selection() == selectionGeneration)
        && source.connection() == lsp.connectionGeneration()
        && source.snapshot().equals(lsp.elementsSnapshot())
        && source.versions().equals(lsp.fileVersions());
  }

  record MemberSelection(
      WorkspaceClient.ElementTarget target, WorkspaceClient.Members members, boolean readOnly) {}

  ElementInspector(
      LanguageServer lsp,
      SchematicView view,
      ElementSelection selection,
      WorkspaceClient workspace,
      BiConsumer<WorkspaceEdit, Consumer<WorkspaceEditApplier.Outcome>> apply,
      Consumer<String> actions) {
    this(lsp, view, selection);
    this.workspace = workspace;
    this.apply = (edit, title, done) -> apply.accept(edit, done);
    this.actions = actions;
    siteEditNotice.setOpaque(false);
    FocusReturn.install(siteEditNotice);
    siteEditNotice.setBorder(Ui.pad(0, PaneContent.inset(), 0, PaneContent.inset()));
    setupSavingRow.setBorder(Ui.pad(0, PaneContent.inset(), 0, PaneContent.inset()));
    setupSavingRow.setVisible(false);
    cancelSetupSave.setActionCommand("design.cancel-save");
    cancelSetupSave.putClientProperty("studio.actionId", "design.cancel-save");
    cancelSetupSave.addActionListener(event -> cancelSave());
    details.add(memberArea, BorderLayout.CENTER);
    body().remove(elementTab);
    tabs.setName("inspectorTabs");
    tabs.addTab("Element", elementTab);
    var siteTab = new StudioPanel(new BorderLayout());
    siteTab.setOpaque(false);
    siteTab.add(siteEditNotice, BorderLayout.NORTH);
    var settingsPage = new InspectorPage(PaneContent.fill(settingsArea));
    siteTab.add(scrollPage(settingsPage), BorderLayout.CENTER);
    tabs.addTab("Site settings", siteTab);
    body().add(tabs, BorderLayout.CENTER);
    body().add(setupSavingRow, BorderLayout.NORTH);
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
      settingHelp.setText(" ");
      settingHelp.setVisible(tabs.getSelectedIndex() == 0 && shown != null);
    });
    body().add(helpStrip, BorderLayout.SOUTH);
    refresh();
  }

  void trustState(BooleanSupplier trusted) {
    this.trusted = trusted;
    refresh();
  }

  void onNamedEdit(NamedEdit edit) {
    apply = edit;
  }

  void onPickReference(
      java.util.function.BiFunction<Consumer<String>, Runnable, Registration> picker) {
    pickReference = picker;
    if (elementForm != null) elementForm.onPickReference(picker);
    siteForms.values().forEach(site -> site.form().onPickReference(picker));
  }

  void onPreviewSaving(Consumer<EditSaveProgress> show) {
    previewSaving = show;
  }

  String cancelSaveUnavailable() {
    return canCancelSave(activeEdit) ? null : "No edit is waiting for the engine.";
  }

  void cancelSave() {
    var edit = activeEdit;
    if (canCancelSave(edit)) edit.cancel.run();
  }

  private static boolean canCancelSave(EditInProgress edit) {
    return edit != null && edit.waitingForEngine;
  }

  void onRecoveryNavigation(
      Consumer<Diagnostic> openFinding,
      Runnable openSettingsFile,
      BooleanSupplier hasSettingsFile) {
    this.openBlockingFinding = openFinding;
    this.openSettingsFile = openSettingsFile;
    this.hasSettingsFile = hasSettingsFile;
  }

  void runRecovery(String id) {
    var action = recovery(id);
    if (action != null) action.run().run();
  }

  String recoveryUnavailable(String id) {
    return recovery(id) == null ? "No Inspector message offers this action." : null;
  }

  DesignMessagePanel recoveryDetails() {
    if (disposed) return null;
    boolean site = tabs.getSelectedIndex() == 1;
    var notice = detailsOf(site ? siteEditNotice : memberEditNotice);
    return notice == null ? detailsOf(site ? settingsArea : memberArea) : notice;
  }

  private static DesignMessagePanel detailsOf(JPanel area) {
    return area.getComponentCount() > 0
            && area.getComponent(0) instanceof DesignMessagePanel panel
            && panel.hasDetails()
        ? panel
        : null;
  }

  private DesignMessage.Action recovery(String id) {
    boolean site = tabs.getSelectedIndex() == 1;
    var notice = recoveries.get(site ? siteEditNotice : memberEditNotice);
    if (canRecover(notice, id)) return notice.action();
    var load = recoveries.get(site ? settingsArea : memberArea);
    if (canRecover(load, id)) return load.action();
    if (id.equals(OPEN_BLOCKING_FINDING) || id.equals(OPEN_SETTINGS_FILE)) {
      var form = activeForm();
      if (form != null && form.canRunAction(id))
        return new DesignMessage.Action(id, "", () -> form.runAction(id));
    }
    return null;
  }

  private static boolean canRecover(Recovery recovery, String id) {
    return recovery != null
        && recovery.action().id().equals(id)
        && recovery.available().getAsBoolean();
  }

  void onMembers(Consumer<MemberSelection> listener) {
    membersChanged = listener;
    listener.accept(members);
  }

  void commit(String member, MemberValue value, Consumer<String> done) {
    commit(member, value, () -> true, done);
  }

  void commit(String member, MemberValue value, BooleanSupplier unchanged, Consumer<String> done) {
    String act = gripAct(member, value);
    var selected = members;
    String label = selected == null ? null : memberEditName(selected.members(), member);
    commit(
        memberEditAddress(member),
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

  private String gripAct(String member, MemberValue value) {
    var shape = shapes == null ? null : shapes.currentShape().orElse(null);
    if (shape == null
        || !shape.id().member().equals(member)
        || !(shape.value() instanceof MemberValue.BoxValue before)) return "Move";
    var id = shape.id();
    if (id.row() >= 0
        && value instanceof MemberValue.RecordsValue rows
        && id.row() < rows.rows().size()) value = rows.rows().get(id.row()).get(id.field());
    if (!(value instanceof MemberValue.BoxValue after)) return "Move";
    var a = before.span();
    var b = after.span();
    return a.max().x() - a.min().x() == b.max().x() - b.min().x()
            && a.max().y() - a.min().y() == b.max().y() - b.min().y()
            && a.max().z() - a.min().z() == b.max().z() - b.min().z()
        ? "Move"
        : "Resize";
  }

  void commit(
      ShapeId address,
      MemberValue value,
      String act,
      BooleanSupplier unchanged,
      Consumer<String> done) {
    var selected = members;
    if (selected == null) {
      done.accept("No element selected");
      return;
    }
    var member = address.member();
    var label = memberEditName(selected.members(), address);
    print(
        () ->
            printMember(
                WorkspaceClient.PrintRequest.set(selected.target(), member, value)
                    .at(selected.members().retained().snapshot()),
                selected.members().members()),
        editSource(),
        locked(selected.target().path())
            ? lockedReason(selected.target().path())
            : outdated(selected.members().retained())
                ? readOnlyReason(selected.members().retained())
                : null,
        act + " " + label,
        label,
        unchanged,
        previewSaving,
        failure -> {
          if (failure == null) memberWritten(selected.members(), member, value);
          done.accept(failure == null ? null : failure.message());
        });
  }

  MemberPresentation presentation(Member member) {
    return presentations.member(member);
  }

  void presentationProvider(MemberPresentation.Provider provider) {
    presentationOverride = provider;
  }

  void configureShapes(ElementShapes shapes, ShapeDrawing drawing) {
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

  void configureGripFocus(Supplier<String> reason) {
    gripFocusReason = reason;
    if (elementForm != null) elementForm.onGripFocus(reason);
  }

  void setSiteBounds(Span bounds) {
    siteBounds = bounds;
    if (elementForm != null) elementForm.setSiteBounds(bounds);
  }

  Optional<LevelSettings> levelSettings(String component, String element) {
    if (members == null
        || currentSettings == null
        || lsp.checkingDesign()
        || !editable(memberSource)
        || !editable(settingsSource)) return Optional.empty();
    var source = members.members().retained();
    if (!source.versions().equals(lsp.fileVersions())
        || lsp.elementsSnapshot().filter(source.snapshot()::equals).isEmpty()) {
      return Optional.empty();
    }
    return levels.resolve(component, element, members.members(), currentSettings);
  }

  MemberSelection currentMembers() {
    return members;
  }

  ShapeId currentAddress() {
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

  void onAddressChanged(Runnable listener) {
    addressChanged = listener;
  }

  void onDesignEdit(Consumer<String> listener) {
    designEdited = listener;
  }

  void onMemberWritten(Consumer<MemberChange> listener) {
    memberWritten = listener;
  }

  private void memberWritten(WorkspaceClient.Members input, String name, MemberValue next) {
    var prior =
        input.members().stream()
            .filter(member -> member.name().equals(name))
            .findFirst()
            .flatMap(Member::written)
            .map(Member.Written::value)
            .orElse(null);
    if (!Objects.equals(prior, next))
      memberWritten.accept(new MemberChange(input.element().name(), name, prior, next));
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

  boolean revealAddress(ShapeId address) {
    showElementTab();
    return elementForm != null && elementForm.revealAddress(address);
  }

  boolean runAddressAction(ShapeId address, String id) {
    showElementTab();
    return elementForm != null && elementForm.runAddressAction(address, id);
  }

  void refreshDrawingAvailability() {
    if (elementForm != null) elementForm.refreshDrawingAvailability();
  }

  void revealShape(ShapeId id) {
    pendingShape = id;
    revealPendingShape();
  }

  private void revealPendingShape() {
    if (pendingShape == null || elementForm == null || !elementForm.revealShape(pendingShape))
      return;
    pendingShape = null;
    showElementTab();
  }

  boolean canRunFormAction(String id) {
    var form = activeForm();
    return form != null && form.canRunAction(id);
  }

  String formActionName(String id) {
    var form = activeForm();
    return form == null ? null : form.actionName(id);
  }

  void runFormAction(String id) {
    var form = activeForm();
    if (form != null) form.runAction(id);
  }

  private MemberForm activeForm() {
    var area = tabs.getSelectedIndex() == 1 ? settingsArea : memberArea;
    return findForm(area);
  }

  private static MemberForm findForm(java.awt.Container parent) {
    var focus = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    MemberForm latest = null;
    for (var child : parent.getComponents()) {
      if (child instanceof MemberForm form) {
        if (focus != null && SwingUtilities.isDescendingFrom(focus, form)) return form;
        if (latest == null || form.lastInteraction() > latest.lastInteraction()) latest = form;
      } else if (child instanceof java.awt.Container container) {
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
          if (name != null) showElementTab();
          show(name);
        });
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
    memberEditNotice.setOpaque(false);
    FocusReturn.install(memberEditNotice);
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
    elementTab.add(elementFacts, BorderLayout.NORTH);
    name.setName("inspectorElementName");
    name.setFont(StudioTheme.font("code").deriveFont(Font.BOLD));
    what.setName("inspectorElementSource");
  }

  private void revealSiteSetting() {
    if (pendingSiteSetting == null || tabs.getSelectedIndex() != 1) return;
    for (var siteForm : siteForms.values()) {
      if (pendingSiteSetting.component().equals(siteForm.component())
          && siteForm.form().showSetting(pendingSiteSetting.member())) {
        pendingSiteSetting = null;
        return;
      }
    }
  }

  void showElementTab() {
    if (tabs.getTabCount() != 0) tabs.setSelectedIndex(0);
  }

  /// Whether a diagnostic is the conflict finding that names an element.
  ///
  /// The server gives the element only inside the message, so this matches on the text `element
  /// <name> `, with the trailing space keeping `deck` from matching `deck_2`.
  static boolean isConflictOn(Diagnostic diagnostic, String element) {
    return diagnostic.code().equals(SchematicView.CONFLICT_CODE)
        && diagnostic.message().contains("element " + element + " ");
  }

  /// Reads the selected element's facts again, for a server or a slice that has changed.
  void refresh() {
    show(selection.current(), readState(), true);
  }

  void refreshFromLanguage() {
    if (disposed) return;
    var read = readState();
    if (!read.equals(lastRead)) {
      show(selection.current(), read, false);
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
  void dispose() {
    disposed = true;
    if (activeEdit != null) endSaveProgress();
    if (elementForm != null) elementForm.dispose();
    clearSiteForms();
    unsubscribeShapes.run();
    unsubscribeTheme.run();
    unsubscribe.run();
  }

  Registration extensionSection(String id, String componentId, String title, JComponent section) {
    return extensionSection(id, componentId, title, section, false);
  }

  Registration extensionSection(
      String id, String componentId, String title, JComponent section, boolean state) {
    return extensionSection(id, componentId, title, section, state, false);
  }

  Registration extensionSection(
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
    target.add(wrapper);
    target.setVisible(target != repairMessage || findingMessage.getComponentCount() == 0);
    target.revalidate();
    return () -> {
      var removed = contributedSections.remove(id);
      if (removed == null) return;
      target.remove(removed);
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
    boolean selectionChanged = resetElementSelection(element);
    generation++;
    firstFinding = null;
    if (members != null && !editable(memberSource)) clearMembers();
    var snapshot = workspace == null ? Optional.<String>empty() : read.snapshot();
    var source = new SolveSource(element, snapshot, read.connection());
    if (snapshot.isEmpty() || !source.equals(solveSource)) clearSolved();
    if (force || !read.checking()) loadSettings(read, force);
    refreshEditRecovery(memberEditNotice);
    refreshEditRecovery(siteEditNotice);
    var selected = elementForDisplay(element, read);
    if (selected == null) return;
    showElementFacts(selected);
    if (force || !read.checking()) {
      loadMembers(selected, source, selectionChanged);
    } else if (selectionChanged) {
      replace(memberArea, Ui.small("Loading settings…", "text-secondary"));
    }
  }

  /// Scroll and form state belong to the selected element in its source file.
  private boolean resetElementSelection(String element) {
    var selectedFile = selection.file();
    if (Objects.equals(element, scrollElement) && Objects.equals(selectedFile, scrollFile))
      return false;
    clearRecovery(memberEditNotice);
    pendingMemberSetting = null;
    clearMemberForm();
    showDesignMessage(null, false);
    pendingShape = null;
    selectionGeneration++;
    scrollElement = element;
    scrollFile = selectedFile;
    elementScroll.getViewport().setViewPosition(new Point());
    return true;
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
    var found = lsp.elements().stream().filter(el -> el.name().equals(element)).findFirst();
    if (found.isEmpty() && lsp.state() == LanguageServer.State.RELOADING) {
      // A starting engine has listed nothing yet; the element is not missing from the design.
      showEmpty(
          "Element details loading",
          "The engine is starting. " + element + " shows when it is ready.");
      return null;
    }
    if (found.isEmpty()) {
      showEmpty("Element not found", "The engine does not list " + element + ".");
      return null;
    }
    return found.orElseThrow();
  }

  /// Publishes the address after its visible facts and placement belong to the same element.
  private void showElementFacts(Element el) {
    showContent(detailContent);
    shown = el.name();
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

  /// The name of the element whose facts are showing, or null while the empty state is.
  String shownElement() {
    return shown;
  }

  private void showEmpty(String title, String text) {
    shown = null;
    clearMemberForm();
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
    if (members == null) return;
    members = null;
    levels.clear();
    memberSource = null;
    membersChanged.accept(null);
    addressChanged.run();
  }

  private void clearMemberForm() {
    clearRecovery(memberArea);
    clearMembers();
    // A recompile may briefly leave the selected element without members. Retire its controls,
    // but keep their disclosure state until we know which declaration replaces them.
    if (elementForm != null) elementForm.dispose();
    formBinding = null;
    mountSelectionStrip(Ui.small("Select a shape in the view or in the list", "text-secondary"));
    replace(settingAction, null);
    settingHelp.setText(" ");
    settingHelp.setToolTipText(null);
  }

  /// A member reply can only replace controls for the selection, buffer and snapshot it read.
  private record MemberRead(
      long ticket,
      Element element,
      SolveSource source,
      EditSource editSource,
      WorkspaceClient.ElementTarget target) {}

  private void loadMembers(Element element, SolveSource source, boolean selectionChanged) {
    if (workspace == null) return;
    var ticket = generation;
    var snapshot = source.snapshot();
    // Keep the old extent while a refresh is in flight so the viewport is not clamped.
    var editSource = editSource();
    if (recoveries.remove(memberArea) != null)
      replace(memberArea, Ui.small("Loading settings…", "text-secondary"));
    if (selectionChanged || memberArea.getComponentCount() == 0)
      replace(memberArea, Ui.small("Loading settings…", "text-secondary"));
    var target =
        new WorkspaceClient.ElementTarget(
            element.path(), new WorkspaceEdit.Position(element.first(), element.firstCharacter()));
    var cached = cachedMembers.get(target);
    var request =
        cached == null
            ? workspace.members(target.path(), target.start(), snapshot.orElse(null))
            : CompletableFuture.completedFuture(cached);
    var read = new MemberRead(ticket, element, source, editSource, target);
    request.whenComplete(
        (reply, failure) -> SwingUtilities.invokeLater(() -> deliverMembers(read, reply, failure)));
  }

  /// Checks freshness on the event thread before caching a reply or replacing a live form.
  private void deliverMembers(MemberRead read, WorkspaceClient.Members reply, Throwable failure) {
    var snapshot = read.source().snapshot();
    if (!current(read.ticket(), read.source().connection())
        || !snapshot.equals(lsp.elementsSnapshot())
        || !read.editSource().versions().equals(lsp.fileVersions())) return;
    if (failure != null) {
      clearSolved();
      clearMemberForm();
      showLoadFailure(
          memberArea,
          failure,
          "Studio couldn't load the settings for " + read.element().name() + ".",
          () -> retryMembers(read.element(), read.source()));
      return;
    }
    if (reply.retained().stale() && lsp.checkingDesign()) {
      clearSolved();
      clearMemberForm();
      replace(memberArea, null);
      return;
    }
    if (snapshot.isPresent() && !reply.retained().stale()) {
      cachedMembers.put(read.target(), reply);
      if (cachedMembers.size() > 32) cachedMembers.pollFirstEntry();
    }
    installMembers(read, reply);
  }

  /// Identical settings can keep a draft or its form while the solve state is refreshed.
  private void installMembers(MemberRead read, WorkspaceClient.Members reply) {
    recoveries.remove(memberArea);
    var target = read.target();
    var element = read.element();
    var editSource = read.editSource();
    var source = read.source();
    boolean locked = locked(target.path());
    boolean outdated = outdated(reply.retained());
    presentations =
        presentationOverride == null ? MemberPresentation.from(reply) : presentationOverride;
    var next = new MemberSelection(target, reply, locked || outdated);
    boolean changed = !next.equals(members);
    if (keepMemberDraft(editSource, next, changed)) {
      members = next;
      if (changed) membersChanged.accept(next);
      solveSource = source;
      selection.solved(reply.solved());
      return;
    }
    var precedingShapes = shapes != null && sameFormElement(element) ? shapes.shapes() : null;
    members = next;
    memberSource = editSource;
    if (changed) membersChanged.accept(members);
    var reason =
        locked ? lockedReason(target.path()) : outdated ? readOnlyReason(reply.retained()) : null;
    var elementNames = lsp.elements().stream().map(Element::name).toList();
    var binding = new FormBinding(next, editSource, reason, elementNames, presentationOverride);
    if (!canKeepForm(element, binding)) {
      replaceElementForm(element, reply, binding, outdated && !locked);
    } else {
      formBinding = binding;
    }
    finishMembers(source, changed, precedingShapes);
  }

  /// A refresh can preserve a draft only while it still edits the same settings and source text.
  private boolean keepMemberDraft(EditSource source, MemberSelection next, boolean changed) {
    return (activeEdit != null || refreshRecovery.containsKey(memberEditNotice))
        && pendingMemberSetting == null
        && source.equals(memberSource)
        && (!changed || sameMemberSettings(members, next));
  }

  private boolean sameFormElement(Element element) {
    return element.name().equals(formElement) && element.path().equals(formPath);
  }

  /// Gives the successor form its predecessor's state before disposing the old controls.
  private void replaceElementForm(
      Element element, WorkspaceClient.Members reply, FormBinding binding, boolean repairable) {
    var previous = sameFormElement(element) ? elementForm : null;
    var form =
        MemberForm.elementSettings(
            reply.members(),
            binding.elements(),
            binding.readOnly(),
            this::setMember,
            actions,
            presentations,
            shapes,
            drawing,
            focusRequest,
            fresh -> configureForm(fresh, reply, repairable, element.kind()),
            previous);
    if (elementForm != null) elementForm.dispose();
    elementForm = form;
    formBinding = binding;
    formElement = element.name();
    formPath = element.path();
    formKind = element.kind();
    replace(memberArea, formContent(form));
  }

  /// Finds the extension pictures for the setting `member` of a `kind` element.
  @FunctionalInterface
  interface SettingPictureSource {
    Optional<Function<String, Optional<Picture>>> find(String kind, String member);
  }

  private SettingPictureSource pictures = (kind, member) -> Optional.empty();
  private String formKind;

  /// Reads extension pictures for element settings in the forms built from now on.
  void elementPictures(SettingPictureSource source) {
    pictures = Objects.requireNonNull(source);
    if (elementForm != null) elementForm.pictures(settingPictures(formKind));
  }

  private MemberForm.SettingPictures settingPictures(String kind) {
    var source = pictures;
    return kind == null ? MemberForm.SettingPictures.NONE : member -> source.find(kind, member);
  }

  private void configureForm(
      MemberForm form, WorkspaceClient.Members reply, boolean repairable, String kind) {
    form.referenceDetails(referenceDetails());
    form.pictures(settingPictures(kind));
    if (repairable) form.onReadOnlyAction(blockingFindingAction(reply.retained()));
    form.onInputChanged(() -> refreshEditRecovery(memberEditNotice));
    form.onUncheckedLevel(() ->
        SwingUtilities.invokeLater(() ->
            designEdited.accept(
                org.assemblyengine.studio.shapes.LevelValidation.UNCHECKED
                    + " "
                    + Actions.designUndoHint())));
    if ("cells".equals(kind)) form.cellControls(cellControls);
    form.onHeaderAction(button -> replace(settingAction, button));
    form.onShapeFocus(this::showElementTab);
    if (gripFocusReason != null) form.onGripFocus(gripFocusReason);
    if (repairable) form.choiceRepair(choiceRepair);
    form.setSiteBounds(siteBounds);
    form.onSelectionStrip(this::mountSelectionStrip);
    if (pickReference != null) form.onPickReference(pickReference);
    form.onHelp(text -> {
      settingHelp.setText(text);
      settingHelp.setToolTipText(text.isEmpty() ? null : Html.literal(text));
    });
  }

  private Map<String, org.assemblyengine.studio.ui.kit.ReferenceList.Reference> referenceDetails() {
    var details =
        new LinkedHashMap<String, org.assemblyengine.studio.ui.kit.ReferenceList.Reference>();
    for (var element : lsp.elements()) {
      details.put(
          element.name(),
          new org.assemblyengine.studio.ui.kit.ReferenceList.Reference(
              element.name(),
              element.kind(),
              element.kind() + " in " + displayPath(element.path()),
              false));
    }
    return Map.copyOf(details);
  }

  private boolean canKeepForm(Element element, FormBinding next) {
    if (formBinding == null
        || pendingMemberSetting != null
        || formBinding.readOnly() != null
        || next.readOnly() != null
        || !element.name().equals(formElement)
        || !element.path().equals(formPath)
        || !formBinding.elements().equals(next.elements())
        || formBinding.override() != next.override()) return false;
    var previous = formBinding.selected().members();
    var reply = next.selected().members();
    return previous.element().equals(reply.element())
        && previous.presentation().equals(reply.presentation())
        && previous.groups().equals(reply.groups())
        && elementForm.displays(reply.members());
  }

  private void finishMembers(SolveSource source, boolean changed, List<Shape> precedingShapes) {
    if (precedingShapes != null) revealSingleAddedShape(precedingShapes);
    revealPendingShape();
    if (pendingMemberSetting != null && elementForm.revealAddress(pendingMemberSetting))
      pendingMemberSetting = null;
    solveSource = source;
    selection.solved(members.members().solved());
    if (changed) addressChanged.run();
  }

  private void setMember(
      String member,
      Optional<MemberValue> value,
      BooleanSupplier inputCurrent,
      Consumer<MemberForm.Submission> done) {
    var binding = formBinding;
    var reply = binding.selected().members();
    var label = memberEditName(reply, member);
    var address = memberEditAddress(member);
    boolean useSiteValue =
        value.isEmpty()
            && reply.members().stream()
                .filter(m -> m.name().equals(member))
                .anyMatch(m -> presentation(m).inherits().isPresent());
    var inputForm = elementForm;
    editSetting(
        memberEditNotice,
        () ->
            printMember(
                new WorkspaceClient.PrintRequest(
                    binding.selected().target(),
                    member,
                    value,
                    Optional.of(reply.retained().snapshot())),
                reply.members()),
        binding.source(),
        binding.readOnly(),
        useSiteValue ? "Use site value for " + label : "Set " + label,
        label,
        useSiteValue ? label + " uses the site value again." : label + " updated.",
        inputCurrent,
        progress -> inputForm.saveProgress(member, progress),
        () -> recoverMemberSetting(address),
        result -> {
          if (result == MemberForm.Submission.APPLIED)
            memberWritten(reply, member, value.orElse(null));
          done.accept(result);
        });
  }

  private static boolean sameMemberSettings(MemberSelection before, MemberSelection after) {
    if (before == null
        || before.readOnly() != after.readOnly()
        || !before.target().equals(after.target())) return false;
    var old = before.members();
    var now = after.members();
    return old.retained().snapshot().equals(now.retained().snapshot())
        && old.members().equals(now.members())
        && old.presentation().equals(now.presentation())
        && old.groups().equals(now.groups());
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
    pendingMemberSetting = address;
    refresh();
  }

  private void retryMembers(Element element, SolveSource source) {
    cachedMembers.clear();
    recoveries.remove(memberArea);
    replace(memberArea, Ui.small("Loading settings…", "text-secondary"));
    loadMembers(element, source, false);
  }

  private void revealSingleAddedShape(List<Shape> preceding) {
    if (pendingShape != null) return;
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
    selection.solved(Map.of());
  }

  private void loadSettings(ReadState read, boolean force) {
    if (workspace == null || !force && read.equals(settingsRequested)) return;
    settingsRequested = read;
    long ticket = ++settingsGeneration;
    var snapshot = read.snapshot();
    var editSource = new EditSource(SITE_SCOPE, read.connection(), snapshot, read.versions());
    if (recoveries.remove(settingsArea) != null || settingsArea.getComponentCount() == 0)
      replace(settingsArea, Ui.small("Loading settings…", "text-secondary"));
    workspace
        .settings(snapshot.orElse(null))
        .whenComplete((reply, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (disposed || settingsGeneration != ticket || !editable(editSource)) return;
              if (failure != null) {
                clearSiteForms();
                showLoadFailure(
                    settingsArea,
                    failure,
                    "Studio couldn't load site settings.",
                    () -> {
                      recoveries.remove(settingsArea);
                      replace(settingsArea, Ui.small("Loading settings…", "text-secondary"));
                      loadSettings(readState(), true);
                    });
                return;
              }
              if (reply.retained().stale() && lsp.checkingDesign()) {
                clearSiteForms();
                replace(settingsArea, null);
                return;
              }
              recoveries.remove(settingsArea);
              if (reply.equals(currentSettings)
                  && editSource.equals(settingsSource)
                  && pendingSiteSetting == null) return;
              currentSettings = reply;
              settingsSource = editSource;
              showSiteForms(reply, editSource);
            }));
  }

  private void clearSiteForms() {
    siteForms.values().forEach(siteForm -> siteForm.form().dispose());
    siteForms.clear();
    currentSettings = null;
    levels.clear();
    settingsSource = null;
  }

  private void showSiteForms(WorkspaceClient.Settings reply, EditSource editSource) {
    var components = new LinkedHashMap<String, List<JComponent>>();
    var previous = new LinkedHashMap<>(siteForms);
    siteForms.clear();
    var elementNames = lsp.elements().stream().map(Element::name).toList();
    var referenceDetails = referenceDetails();
    for (var group : reply.groups()) {
      if (group.members().isEmpty()) continue;
      var id = group.component();
      var section = components.computeIfAbsent(id, ignored -> new ArrayList<>());
      int qualifier = id.lastIndexOf('.');
      var componentName = id.substring(qualifier + 1);
      if (section.isEmpty()) {
        var heading = Ui.title(Html.literal(MemberNames.label(componentName)));
        heading.setToolTipText(Html.literal(id));
        section.add(heading);
      }
      if (!componentName.equals(group.group()))
        section.add(Ui.small(Html.literal(MemberNames.label(group.group())), "text-secondary"));
      var form = siteGroupForm(group, reply.retained(), editSource, elementNames);
      form.onInputChanged(() -> refreshEditRecovery(siteEditNotice));
      form.referenceDetails(referenceDetails);
      if (pickReference != null) form.onPickReference(pickReference);
      form.onHelp(text -> {});
      var before = previous.get(group.group());
      if (before != null) form.restoreFrom(before.form());
      siteForms.put(group.group(), new SiteForm(id, form));
      section.add(form);
    }
    previous.values().forEach(siteForm -> siteForm.form().dispose());
    var sections = new ArrayList<JComponent>();
    for (var section : components.values())
      sections.add(Ui.column(StudioTheme.px("space-4"), section.toArray(JComponent[]::new)));
    if (sections.isEmpty())
      sections.add(Ui.small("No extensions provide site settings.", "text-secondary"));
    replace(
        settingsArea, Ui.column(StudioTheme.px("space-12"), sections.toArray(JComponent[]::new)));
    revealSiteSetting();
  }

  /// Sets up edit callbacks before a group form is mounted or receives its predecessor's draft.
  private MemberForm siteGroupForm(
      WorkspaceClient.SettingsGroup group,
      Retained retained,
      EditSource editSource,
      List<String> elementNames) {
    var id = group.component();
    var lockedBlock = group.block().filter(block -> locked(block.path()));
    boolean outdated = outdated(retained);
    boolean needsFile = group.block().isEmpty() && !group.supportsCreation();
    String reason = siteGroupReadOnlyReason(lockedBlock, retained, outdated, needsFile);
    var required =
        group.block().isPresent()
            ? List.<Member>of()
            : group.members().stream().filter(Member::required).toList();
    var target = new WorkspaceClient.GroupTarget(group.group());
    var snapshot = retained.snapshot();
    var form =
        MemberForm.siteSettings(
            group.members(),
            elementNames,
            reason,
            (member, value, inputCurrent, done) -> {
              var label =
                  MemberNames.label(
                      member,
                      Optional.ofNullable(group.presentation().get(member))
                          .flatMap(WorkspaceClient.MemberFacts::label));
              var inputForm = siteForms.get(group.group()).form();
              editSetting(
                  siteEditNotice,
                  () ->
                      printMember(
                          new WorkspaceClient.PrintRequest(
                              target, member, value, Optional.of(snapshot)),
                          group.members()),
                  editSource,
                  reason,
                  "Set " + label,
                  label,
                  label + " updated.",
                  inputCurrent,
                  progress -> inputForm.saveProgress(member, progress),
                  () -> recoverSiteSetting(id, member),
                  done);
            },
            actions,
            MemberPresentation.from(group),
            group.effective(),
            required,
            (values, inputCurrent, done) ->
                editSetting(
                    siteEditNotice,
                    () -> workspace.printInitialSettings(target, values, snapshot),
                    editSource,
                    reason,
                    "Set site settings",
                    "Site settings",
                    "Site settings updated.",
                    inputCurrent,
                    progress -> {
                      setupSaving.setText(progress.message());
                      cancelSetupSave.setVisible(progress.showCancel());
                      setupSavingRow.setVisible(progress.message() != null);
                    },
                    () -> recoverSiteSetting(id, required.getFirst().name()),
                    done));
    if (lockedBlock.isEmpty() && outdated) {
      form.onReadOnlyAction(blockingFindingAction(retained));
    } else if (lockedBlock.isEmpty()
        && needsFile
        && openSettingsFile != null
        && hasSettingsFile.getAsBoolean()) {
      form.onReadOnlyAction(
          recoveryButton(OPEN_SETTINGS_FILE, "Open settings.ae", openSettingsFile));
    }
    return form;
  }

  /// A locked source takes precedence over a stale check or a missing settings file.
  private String siteGroupReadOnlyReason(
      Optional<WorkspaceClient.SettingsBlock> lockedBlock,
      Retained retained,
      boolean outdated,
      boolean needsFile) {
    if (lockedBlock.isPresent()) return lockedReason(lockedBlock.orElseThrow().path());
    if (outdated) return readOnlyReason(retained);
    if (!needsFile) return null;
    return hasSettingsFile.getAsBoolean()
        ? "Add these site settings in settings.ae. This engine can't add them from the Inspector."
        : "Create settings.ae before adding these site settings. This engine can't add them from the Inspector.";
  }

  private void recoverSiteSetting(String component, String member) {
    pendingSiteSetting = new SiteSetting(component, member);
    tabs.setSelectedIndex(1);
    refresh();
  }

  private void showLoadFailure(JPanel area, Throwable failure, String headline, Runnable retry) {
    var cause = unwrap(failure);
    if (cause instanceof ServeError.ContentModified) {
      // Superseded replies are replaced by the request for the next element snapshot.
      replace(area, null);
      return;
    }
    if (cause instanceof org.assemblyengine.studio.demo.RecordedServe.MissingRecording missing) {
      recoveries.remove(area);
      replace(
          area,
          problem(
              "The demo does not include these settings.",
              missing.getMessage() + "\n" + missing.details(),
              null));
      return;
    }
    var action = new DesignMessage.Action(RETRY_SETTINGS, "Retry", retry);
    recoveries.put(area, new Recovery(action, () -> !disposed));
    replace(area, problem(headline + knownReason(cause), diagnostic(cause), action));
  }

  private static DesignMessagePanel problem(
      String message, String details, DesignMessage.Action action) {
    return new DesignMessagePanel(
        new DesignMessage(DesignMessage.Kind.PROBLEM, message, details, action));
  }

  private String readOnlyReason(Retained retained) {
    return blockingFinding(retained) != null
        ? OUTDATED_SETTINGS
        : "These settings are from an earlier version of the design and can't be edited yet.";
  }

  private javax.swing.JButton blockingFindingAction(Retained retained) {
    if (openBlockingFinding == null) return null;
    var blocking = blockingFinding(retained);
    return blocking == null
        ? null
        : recoveryButton(
            OPEN_BLOCKING_FINDING, "Open finding", () -> openBlockingFinding.accept(blocking));
  }

  private Diagnostic blockingFinding(Retained retained) {
    var versions = lsp.fileVersions();
    return lsp.diagnostics().stream()
        .filter(Diagnostic::error)
        .filter(finding -> !org.assemblyengine.studio.lsp.SolveStanding.of(finding).needed())
        .filter(finding ->
            !Objects.equals(retained.versions().get(finding.file()), versions.get(finding.file())))
        .filter(finding -> DiagnosticLocation.from(finding).isPresent())
        .findFirst()
        .orElse(null);
  }

  private static javax.swing.JButton recoveryButton(String id, String label, Runnable run) {
    var button = Buttons.secondary(label, Buttons.Height.COMPACT);
    button.setActionCommand(id);
    button.addActionListener(event -> run.run());
    return button;
  }

  private void clearRecovery(JPanel area) {
    refreshRecovery.remove(area);
    if (recoveries.remove(area) != null) replace(area, null);
  }

  private void refreshEditRecovery(JPanel area) {
    var refresh = refreshRecovery.get(area);
    if (refresh != null) refresh.run();
  }

  private CompletableFuture<WorkspaceClient.PrintResult> printMember(
      WorkspaceClient.PrintRequest request, List<Member> declarations) {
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
      JPanel notice,
      Supplier<CompletableFuture<WorkspaceClient.PrintResult>> request,
      EditSource source,
      String readOnly,
      String historyName,
      String label,
      String success,
      BooleanSupplier inputCurrent,
      Consumer<EditSaveProgress> progress,
      Runnable goToSetting,
      Consumer<MemberForm.Submission> done) {
    org.assemblyengine.studio.diagnostics.StudioDiagnostics.interaction(
        org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction.INSPECTOR_EDIT);
    if (activeEdit == null) clearRecovery(notice);
    print(
        request,
        source,
        readOnly,
        historyName,
        label,
        inputCurrent,
        progress,
        failure -> {
          if (failure == null) {
            clearRecovery(notice);
            done.accept(MemberForm.Submission.APPLIED);
            designEdited.accept(success + " " + Actions.designUndoHint());
            return;
          }
          done.accept(MemberForm.Submission.NOT_APPLIED);
          if (disposed
              || failure == EDIT_BUSY
              || notice == memberEditNotice && source.selection() != selectionGeneration) return;
          Runnable go =
              () -> {
                clearRecovery(notice);
                goToSetting.run();
              };
          BooleanSupplier matching = () -> editable(source) && inputCurrent.getAsBoolean();
          Runnable retry =
              () -> {
                if (activeEdit == null && matching.getAsBoolean())
                  editSetting(
                      notice,
                      request,
                      source,
                      readOnly,
                      historyName,
                      label,
                      success,
                      inputCurrent,
                      progress,
                      goToSetting,
                      done);
              };
          refreshRecovery.put(
              notice,
              () -> {
                String id =
                    failure.retryable() && matching.getAsBoolean() ? RETRY_EDIT : RECOVER_SETTING;
                if (canRecover(recoveries.get(notice), id)) return;
                var action =
                    id.equals(RETRY_EDIT)
                        ? new DesignMessage.Action(RETRY_EDIT, "Retry", retry)
                        : new DesignMessage.Action(RECOVER_SETTING, "Go to setting", go);
                recoveries.put(notice, new Recovery(action, () -> !disposed));
                replace(notice, problem(failure.message(), failure.details(), action));
              });
          refreshEditRecovery(notice);
        });
  }

  private void print(
      Supplier<CompletableFuture<WorkspaceClient.PrintResult>> request,
      EditSource source,
      String readOnly,
      String historyName,
      String label,
      BooleanSupplier unchanged,
      Consumer<EditSaveProgress> progress,
      Consumer<EditFailure> done) {
    if (readOnly != null) {
      done.accept(new EditFailure(readOnly, "", false));
      return;
    }
    if (activeEdit != null) {
      done.accept(EDIT_BUSY);
      return;
    }
    if (!editable(source)) {
      done.accept(changedDesign(label));
      return;
    }
    if (!unchanged.getAsBoolean()) {
      done.accept(changedInput(label));
      return;
    }
    var edit = new EditInProgress(progress, saveClock.nanoTime());
    activeEdit = edit;
    edit.cancel =
        () ->
            finishPrint(
                edit,
                done,
                new EditFailure(label + " wasn’t saved. You cancelled the edit.", "", true));
    saveFeedback.restart(SHOW_SAVING_MILLIS);
    progress.accept(EditSaveProgress.PREPARING);
    CompletableFuture<WorkspaceClient.PrintResult> reply;
    try {
      reply = request.get();
    } catch (RuntimeException failure) {
      finishPrint(edit, done, printFailure(label, failure));
      return;
    }
    edit.reply = reply;
    reply.whenComplete((result, failure) ->
        SwingUtilities.invokeLater(() -> {
          // The transport retires the request ID before asking the engine to cancel.
          // A callback queued for a closed Inspector must not apply anything either.
          if (activeEdit != edit) return;
          if (!editable(source)) finishPrint(edit, done, changedDesign(label));
          else if (!unchanged.getAsBoolean()) finishPrint(edit, done, changedInput(label));
          else if (failure != null) finishPrint(edit, done, printFailure(label, failure));
          else {
            edit.waitingForEngine = false;
            if (saveAge(edit) >= SHOW_SAVING_MILLIS) updateSaveProgress();
            else edit.show.accept(EditSaveProgress.DONE);
            apply.apply(
                result.edit(),
                historyName,
                outcome ->
                    finishPrint(
                        edit,
                        done,
                        outcome instanceof WorkspaceEditApplier.Refused refused
                            ? new EditFailure(
                                refused.message(), Objects.toString(refused.details(), ""), false)
                            : null));
          }
        }));
  }

  private static EditFailure printFailure(String label, Throwable failure) {
    var cause = unwrap(failure);
    return cause instanceof ServeError.ContentModified
        ? changedDesign(label)
        : new EditFailure(
            label + " wasn’t saved." + knownReason(cause), diagnostic(cause), retryable(cause));
  }

  private long saveAge(EditInProgress edit) {
    return TimeUnit.NANOSECONDS.toMillis(saveClock.nanoTime() - edit.started);
  }

  /// Times save feedback on `clock`, for a test that reaches the slow-save offer without waiting.
  void useSaveClock(SaveClock clock) {
    saveFeedback.stop();
    saveClock = clock;
    saveFeedback = clock.alarm(this::updateSaveProgress);
  }

  private void updateSaveProgress() {
    var edit = activeEdit;
    if (edit == null) return;
    long age = saveAge(edit);
    edit.show.accept(
        age < SLOW_SAVE_MILLIS
            ? edit.waitingForEngine ? EditSaveProgress.WAITING : EditSaveProgress.WRITING
            : edit.waitingForEngine ? EditSaveProgress.SLOW_ENGINE : EditSaveProgress.SLOW_WRITER);
    if (age < SLOW_SAVE_MILLIS) {
      saveFeedback.restart((int) (SLOW_SAVE_MILLIS - age));
    }
  }

  private void endSaveProgress() {
    var edit = activeEdit;
    activeEdit = null;
    saveFeedback.stop();
    if (edit.waitingForEngine && edit.reply != null) edit.reply.cancel(false);
    edit.show.accept(EditSaveProgress.DONE);
  }

  private void finishPrint(EditInProgress edit, Consumer<EditFailure> done, EditFailure failure) {
    if (activeEdit != edit) return;
    endSaveProgress();
    done.accept(failure);
  }

  private static EditFailure changedDesign(String label) {
    return new EditFailure(label + " wasn't updated because the design changed.", "", false);
  }

  private static EditFailure changedInput(String label) {
    return new EditFailure(
        label + " wasn't updated because the value changed during the edit.", "", false);
  }

  private boolean current(long ticket, long connection) {
    return !disposed && generation == ticket && lsp.connectionGeneration() == connection;
  }

  /// Whether a reply comes from text other than what the editor last sent. The engine marks every
  /// reply stale while the design has findings, even when its binding is of the current text, and
  /// settings bound from the current text stay editable so a finding can be fixed from here.
  private boolean outdated(Retained retained) {
    return retained.stale() && !retained.versions().equals(lsp.fileVersions());
  }

  private static boolean locked(String path) {
    return path.replace('\\', '/').startsWith(".ae/libraries/");
  }

  private static String lockedReason(String path) {
    return displayPath(path) + " is in a locked library and can't be edited here.";
  }

  private static Throwable unwrap(Throwable failure) {
    while (failure instanceof CompletionException && failure.getCause() != null)
      failure = failure.getCause();
    return failure;
  }

  private static String diagnostic(Throwable cause) {
    if (!(cause instanceof ServeError error)) return cause.toString();
    return "{\"code\":"
        + error.code()
        + ",\n\"message\":"
        + org.assemblyengine.studio.json.Json.encode(error.getMessage())
        + ",\n\"data\":"
        + org.assemblyengine.studio.json.Json.encode(error.data())
        + "}";
  }

  private static String knownReason(Throwable cause) {
    return switch (cause) {
      case TimeoutException ignored -> " The engine didn’t answer in time.";
      case ServeError.CompileStopped ignored -> " The design check stopped.";
      case ServeError.WorkerStopped ignored -> " The engine stopped while Studio was waiting.";
      case ServeError.LockedLibrary ignored -> " The design file is in a locked library.";
      case ServeError.ResponseTooLarge ignored ->
          " The engine sent more data than Studio could load.";
      case ServeError.Rejected error ->
          switch (error.getMessage()) {
            case "Invalid value" -> " The engine couldn't use that value.";
            case "Required member" -> " This setting needs a value.";
            default -> "";
          };
      default -> "";
    };
  }

  private static boolean retryable(Throwable cause) {
    return switch (cause) {
      case ServeError.CompileStopped stopped -> !stopped.needsChange();
      case ServeError.LockedLibrary ignored -> false;
      case ServeError.ResponseTooLarge ignored -> false;
      case ServeError.Rejected ignored -> false;
      case ServeError.Unknown ignored -> false;
      default -> true;
    };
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

  private static void replace(JPanel area, java.awt.Component component) {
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
      if (org.assemblyengine.studio.lsp.SolveStanding.of(diagnostic).needed()) continue;
      if ((diagnostic.file().equals(element.path())
              && diagnostic.line() >= element.first()
              && diagnostic.line() <= element.last())
          || isConflictOn(diagnostic, element.name())) {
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

  Diagnostic firstFinding() {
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
            return new Dimension(
                StudioTheme.px("space-8"),
                Math.max(height, settingAction.getPreferredSize().height));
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
