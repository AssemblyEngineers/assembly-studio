package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;

import java.awt.BorderLayout;
import java.awt.Component;
import java.beans.PropertyChangeListener;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.Box;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.ListDataEvent;
import javax.swing.event.ListDataListener;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.artifacts.BlockCatalog;
import org.assemblyengine.studio.artifacts.BlockProperties;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.forms.ValueControl;
import org.assemblyengine.studio.lifecycle.BackgroundRead;
import org.assemblyengine.studio.serve.WorkspaceClient.ElementTarget;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.InspectorGroup;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.ui.QuickPicker.Choice;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.BlockSwatches;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.jspecify.annotations.Nullable;

final class CellEditor implements MemberForm.CellControls {
  private static final String CHOOSE = "studio.choose-block";
  private static final String CHOOSE_LABEL = "Choose block…";
  private static final String BROWSE_LABEL = "Browse blocks…";
  private static final String CHANGE_LIST = "engine.change-block-list";
  private static final String CONNECTION = "engine.connection";
  private static final String READ_ONLY = "This block setting is read-only.";
  private static final String DEMO_READ_ONLY = "This demo block setting is read-only.";
  private static final Duration READ_LIMIT = Duration.ofSeconds(10);
  private final WorkspaceView owner;
  private final QuickPicker.Recents recent = new QuickPicker.Recents(12);
  private final @Nullable Path demoCatalogDirectory;
  private final String browseLabel;
  private @Nullable BlockField current;
  private Notice notice = Notice.READY;
  private @Nullable JDialog dialog;
  private boolean disposed;
  private @Nullable CatalogRead loading;
  private @Nullable KnownProperties known;
  private @Nullable BackgroundRead<String> verifying;
  private BiFunction<QuickPicker<String>, JButton, JDialog> showPicker = QuickPicker::show;
  private final Map<String, Icon> swatches = new HashMap<>();
  private @Nullable Path archive;
  private @Nullable BrowseRequest activeBrowse;

  private record Subject(ElementTarget target, String name) {}

  private record Version(
      @Nullable Integer file,
      @Nullable String snapshot,
      @Nullable Path registry,
      long edits,
      String written) {}

  private record Draft(Version version, String text) {}

  private record BlockField(
      JTextField input,
      JButton browse,
      JPanel feedback,
      Supplier<String> written,
      Prose draftNote) {
    boolean editable() {
      return input.isEnabled() && input.isEditable();
    }
  }

  private record Catalog(Path file, Map<String, BlockProperties> properties) {
    List<String> blocks() {
      return List.copyOf(properties.keySet());
    }
  }

  /// The properties of the blocks in one source. A block list is named by its content, so they hold
  /// for as long as the source is the same. A source that could not be read has none.
  private record KnownProperties(Path source, Map<String, BlockProperties> blocks) {}

  private record CatalogRead(Path source, BackgroundRead<Catalog> read) {}

  private enum Notice {
    READY(null),
    READING("Reading the block list…"),
    CHECKING("Checking the block list…"),
    MISSING("No block list is selected."),
    INVALID("Studio couldn’t verify the block list."),
    CHANGED("The setting or block list changed. Open the block list again.");

    private final @Nullable String message;

    Notice(@Nullable String message) {
      this.message = message;
    }

    boolean needsList() {
      return this == MISSING || this == INVALID;
    }
  }

  private record BrowseRequest(
      BlockField field,
      Path source,
      String text,
      ElementInspector.MemberSelection selection,
      long edits) {}

  private final Map<Subject, Draft> drafts = new HashMap<>();

  CellEditor(WorkspaceView owner) {
    this.owner = owner;
    demoCatalogDirectory =
        owner.demo() ? demoCatalogDirectory(owner.editorPanel().formatSite()) : null;
    browseLabel = owner.demo() ? BROWSE_LABEL : CHOOSE_LABEL;
    owner
        .siteActions()
        .register(
            SiteAction.of(CHOOSE, browseLabel, this::browse)
                .inMenu("Edit")
                .availableWhen(() -> browsable(current) ? null : "Inspect a cells element first."));
  }

  private static @Nullable Path demoCatalogDirectory(Path site) {
    // This recording belongs to the demo, outside the site's store of current Engine inputs.
    var parent = site.getParent();
    var recordings = parent == null ? null : parent.getParent();
    return recordings == null
        ? null
        : recordings.resolve("block-lists").resolve(site.getFileName());
  }

  private boolean browsable(@Nullable BlockField field) {
    if (disposed || field == null || field != current) return false;
    var inspector = owner.elementInspector();
    if (inspector.currentMembers() == null || !owner.dockHost().isOpen("inspector")) return false;
    // An open Inspector can show site settings while the element form still exists.
    for (Component child = field.input();
        child != null && child.isVisible();
        child = child.getParent()) {
      if (child == inspector) return true;
    }
    return false;
  }

  @Override
  public JComponent block(JTextField field) {
    var written = field.getText();
    return block(field, () -> written);
  }

  @Override
  public JComponent block(JTextField field, Supplier<String> written) {
    invalidateBrowse();
    var title = Ui.title("Block");
    title.setLabelFor(field);
    var browse = StudioKit.command(owner, CHOOSE, browseLabel, "block-pack");
    var feedback = new StudioPanel(new BorderLayout());
    feedback.setOpaque(false);
    feedback.setVisible(false);
    var draftNote = StudioKit.copy("Unsaved block. Press Enter to apply or Escape to discard.");
    draftNote.setName("blockDraft");
    draftNote.setVisible(false);
    var block = new BlockField(field, browse, feedback, written, draftNote);
    current = block;
    var group =
        new InspectorGroup(
            Ui.row(0, title, Box.createHorizontalGlue(), browse),
            Ui.stack(px("space-6"), field, feedback, draftNote));
    ValueControl.requireExplicitCommit(field);
    bindDraft(block);
    showNotice(block, Notice.READY);
    PropertyChangeListener update =
        event -> {
          if (current == block) renderNotice(block);
        };
    field.addPropertyChangeListener("editable", update);
    field.addPropertyChangeListener("enabled", update);
    // Reading the list with the block has it ready by the time its properties are shown or added.
    properties(written.get(), () -> {});
    return group;
  }

  /// A finding can replace the form before its text field loses focus. A draft belongs to the
  /// declaration and version that supplied the value, never to the replacement field.
  private void bindDraft(BlockField block) {
    var selection = owner.elementInspector().formMembers();
    if (selection == null || !block.editable()) return;
    var subject = subject(selection);
    var previous = drafts.get(subject);
    if (previous != null) {
      if (version(selection, block.written().get()).equals(previous.version())) {
        block.input().setText(previous.text());
        block.draftNote().setVisible(true);
      } else {
        drafts.remove(subject);
        owner.status("The design changed. Studio left the earlier block draft out.");
      }
    }
    block
        .input()
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              private void update() {
                updateDraft(block, subject);
              }

              public void insertUpdate(DocumentEvent e) {
                update();
              }

              public void removeUpdate(DocumentEvent e) {
                update();
              }

              public void changedUpdate(DocumentEvent e) {
                update();
              }
            });
  }

  private static Subject subject(ElementInspector.MemberSelection selected) {
    return new Subject(selected.target(), selected.members().element().name());
  }

  private Version version(ElementInspector.MemberSelection selected, String written) {
    var retained = selected.members().retained();
    var file = retained.versions().get(selected.target().path());
    return new Version(
        file,
        file == null ? retained.snapshot() : null,
        owner.blockListFile(),
        owner.editorPanel().designEditGeneration(),
        written);
  }

  private void updateDraft(BlockField block, Subject subject) {
    if (disposed || block != current || !block.editable()) return;
    var selection = owner.elementInspector().formMembers();
    if (selection == null || !subject(selection).equals(subject)) return;
    var text = block.input().getText();
    var written = block.written().get();
    if (written.equals(text)) drafts.remove(subject);
    else drafts.put(subject, new Draft(version(selection, written), text));
    block.draftNote().setVisible(!written.equals(text));
  }

  @Override
  public Optional<BlockProperties> properties(String block, Runnable ready) {
    var source = catalogSource();
    if (disposed || source == null) return Optional.empty();
    if (known != null && known.source().equals(source))
      return Optional.ofNullable(known.blocks().get(block));
    readCatalog(source)
        .whenCompleteAsync(
            (catalog, error) -> propertiesRead(source, catalog, ready),
            SwingUtilities::invokeLater);
    return Optional.empty();
  }

  private void propertiesRead(Path source, @Nullable Catalog catalog, Runnable ready) {
    if (disposed || !source.equals(catalogSource())) return;
    known = new KnownProperties(source, catalog == null ? Map.of() : catalog.properties());
    if (catalog != null) ready.run();
  }

  @Override
  public void blockSaved(JTextField field) {
    var selected = owner.elementInspector().formMembers();
    if (current != null && current.input() == field && selected != null)
      updateDraft(current, subject(selected));
  }

  @Override
  public JComponent adoption(JButton toggle, boolean adopted) {
    toggle.setText(adopted ? "Remove adoption" : "Adopt matching blocks");
    toggle.getAccessibleContext().setAccessibleName(toggle.getText());
    toggle.setToolTipText(
        adopted
            ? "Remove the adoption setting from this element."
            : "Set adoption to in place for this element.");
    return section(Ui.stack(px("space-4"), adoptionNote(adopted, true), Ui.row(0, toggle)));
  }

  @Override
  public JComponent adoptionStatus(boolean adopted) {
    return section(adoptionNote(adopted, false));
  }

  /// Existing blocks is a group of its own, as Block is, so it takes the same space above it.
  private static JComponent section(JComponent body) {
    var holder = Ui.column(0, new InspectorGroup(Ui.title("Existing blocks"), body));
    holder.setBorder(Ui.pad(px("space-8"), 0, 0, 0));
    return holder;
  }

  private static Prose adoptionNote(boolean adopted, boolean canAdopt) {
    var description =
        adopted
            ? "This element takes ownership of matching blocks without replacing them."
            : canAdopt
                ? "Keeps matching blocks where they are and lets this element take ownership of them."
                : "Adoption is not set for this element.";
    return StudioKit.copy(description);
  }

  static String name(String id) {
    var words = id.substring(id.indexOf(':') + 1).replace('_', ' ');
    return Character.toUpperCase(words.charAt(0)) + words.substring(1);
  }

  private void browse() {
    var field = current;
    if (field == null || !browsable(field)) return;
    if (dialog != null && dialog.isDisplayable()) {
      dialog.toFront();
      return;
    }
    var source = catalogSource();
    if (source == null) {
      invalidateBrowse();
      showNotice(field, Notice.MISSING);
      return;
    }
    var target =
        new BrowseRequest(
            field,
            source,
            field.input().getText(),
            // A field is browsable only while the Inspector has members.
            Objects.requireNonNull(owner.elementInspector().currentMembers()),
            owner.editorPanel().designEditGeneration());
    if (target.equals(activeBrowse) && (loading != null || verifying != null)) return;
    invalidateBrowse();
    activeBrowse = target;
    showNotice(field, Notice.READING);
    readCatalog(source)
        .whenCompleteAsync(
            (blocks, error) -> catalogReady(target, blocks, error), SwingUtilities::invokeLater);
  }

  private @Nullable Path catalogSource() {
    return owner.demo() ? demoCatalogDirectory : owner.blockListFile();
  }

  private Catalog load(Path source) throws IOException {
    var file = owner.demo() ? demoCatalogFile(source) : source;
    return new Catalog(file, BlockCatalog.properties(file));
  }

  private static Path demoCatalogFile(Path source) throws IOException {
    // A demo ships one block list. Ambiguity is an error, since a plan or a newer file is
    // not evidence of which blocks the demo is meant to show.
    try (var files = Files.list(source)) {
      var catalogs =
          files.filter(file -> file.getFileName().toString().endsWith(".json")).limit(2).toList();
      if (catalogs.size() != 1) throw new IOException("Expected one demo block list.");
      return catalogs.getFirst();
    }
  }

  /// A form rebuild retires its request but can share the read for the same source. Keep completed
  /// data out of this slot so opening the picker later always checks the file again.
  private CompletableFuture<Catalog> readCatalog(Path source) {
    if (loading != null) {
      if (source.equals(loading.source())) return loading.read().result();
      loading.read().cancel();
    }
    var next =
        new CatalogRead(
            source, new BackgroundRead<>(BackgroundRead.readers(), READ_LIMIT, () -> load(source)));
    loading = next;
    var result = next.read().result();
    result.whenCompleteAsync(
        (blocks, error) -> {
          if (loading == next) loading = null;
        },
        SwingUtilities::invokeLater);
    return result;
  }

  /// The same controls can survive a refresh. Confirm the setting, its text and the inputs as well
  /// as the control before opening a picker or applying its selection.
  private boolean sameTarget(BrowseRequest target) {
    return target.source().equals(catalogSource())
        && target.text().equals(target.field().input().getText())
        && target.edits() == owner.editorPanel().designEditGeneration()
        && Objects.equals(target.selection(), owner.elementInspector().currentMembers());
  }

  private void catalogReady(
      BrowseRequest target, @Nullable Catalog catalog, @Nullable Throwable error) {
    if (!checkTarget(target)) return;
    if (error != null) {
      showNotice(target.field(), Notice.INVALID);
      return;
    }
    showNotice(target.field(), Notice.READY);
    // A read that did not fail has the catalog that load returned.
    Objects.requireNonNull(catalog);
    known = new KnownProperties(target.source(), catalog.properties());
    var scene = owner.localScene();
    var assets = scene == null ? null : scene.selectedArchive().orElse(null);
    if (!Objects.equals(archive, assets)) {
      swatches.clear();
      archive = assets;
    }
    var picker = createPicker(catalog, target);
    dialog = showPicker.apply(picker, target.field().browse());
    if (assets != null) loadTextures(assets, picker, target);
  }

  private Choice choose(BrowseRequest target, Catalog catalog, String id) {
    if (!checkTarget(target)) return Choice.CLOSE;
    var field = target.field();
    if (!field.editable()) {
      showNotice(field, Notice.READY);
      return Choice.CLOSE;
    }
    if (verifying != null) return Choice.CLOSE;
    boolean changesWritten = !id.equals(field.written().get());
    if (!changesWritten && id.equals(target.text())) return Choice.CLOSE;
    showNotice(field, Notice.CHECKING);
    verifying =
        new BackgroundRead<>(
            BackgroundRead.readers(),
            READ_LIMIT,
            () -> {
              BlockCatalog.verifyUnchanged(catalog.file());
              return id;
            });
    verifying
        .result()
        .whenCompleteAsync(
            (verified, error) -> applyChoice(target, verified, error), SwingUtilities::invokeLater);
    // A floating pane's button does not have the workspace's design Undo context.
    return changesWritten && owner.designUndoAt(field.browse())
        ? Choice.CLOSE_TO_ANCHOR
        : Choice.CLOSE;
  }

  private void applyChoice(BrowseRequest target, @Nullable String id, @Nullable Throwable error) {
    if (activeBrowse != target) return;
    verifying = null;
    if (!checkTarget(target)) return;
    var field = target.field();
    if (error != null) {
      showNotice(field, Notice.INVALID);
      return;
    }
    showNotice(field, Notice.READY);
    // A verification that did not fail returns the chosen ID.
    Objects.requireNonNull(id);
    if (!field.editable()) return;
    // Replacing only the draft uses the document's text history and needs no design submission.
    boolean changesWritten = !id.equals(field.written().get());
    if (!id.equals(field.input().getText())) field.input().setText(id);
    if (changesWritten) field.input().postActionEvent();
  }

  private boolean checkTarget(BrowseRequest target) {
    if (target != activeBrowse) return false;
    if (!browsable(target.field())) {
      showNotice(target.field(), Notice.READY);
      return false;
    }
    if (sameTarget(target)) return true;
    showNotice(target.field(), Notice.CHANGED);
    return false;
  }

  private void showNotice(BlockField field, Notice next) {
    if (field != current) return;
    notice = next;
    renderNotice(field);
  }

  private String readOnlyMessage(BlockField field) {
    if (owner.demo()) return DEMO_READ_ONLY;
    return field.input().isEnabled() ? READ_ONLY : "This block setting can’t be edited right now.";
  }

  private @Nullable String noticeText(BlockField field, boolean canEdit) {
    if (notice == Notice.READY) {
      if (!canEdit && paneExplains(field)) return null;
      if (!canEdit) return readOnlyMessage(field);
      return owner.demo() ? "Only recorded block changes are available in this demo." : null;
    }
    if (!notice.needsList()) return notice.message;
    var problem = owner.demo() ? "Studio couldn’t read the demo block list." : notice.message;
    var hint = canEdit ? "You can also type a block ID." : readOnlyMessage(field);
    return problem + " " + hint;
  }

  /// The pane states once that the whole form is read-only, so the block does not repeat it under
  /// its field. Hovering the field, or a screen reader landing on it, still gives the reason.
  private boolean paneExplains(BlockField field) {
    var input = field.input();
    if (input.getClientProperty(MemberForm.PANE_READ_ONLY) == null) return false;
    var reason = readOnlyMessage(field);
    var context = input.getAccessibleContext();
    context.setAccessibleDescription(withReason(context.getAccessibleDescription(), reason));
    var tip = input.getToolTipText();
    // A tooltip written as HTML keeps the reason inside its body.
    if (tip != null && tip.endsWith("</html>") && !tip.contains(reason))
      input.setToolTipText(
          tip.substring(0, tip.length() - "</html>".length()) + "<br>" + reason + "</html>");
    else input.setToolTipText(withReason(tip, reason));
    return true;
  }

  private static String withReason(String text, String reason) {
    if (text == null || text.isBlank()) return reason;
    return text.contains(reason) ? text : text + " " + reason;
  }

  private void renderNotice(BlockField field) {
    boolean canEdit = field.editable();
    var label = canEdit ? CHOOSE_LABEL : BROWSE_LABEL;
    if (!label.equals(field.browse().getText())) {
      field.browse().setText(label);
      field.browse().getAccessibleContext().setAccessibleName(label);
    }
    var message = noticeText(field, canEdit);
    var panel = field.feedback();
    panel.removeAll();
    panel.setVisible(message != null);
    if (message != null) {
      var note = StudioKit.copy(message);
      note.setName("blockListMessage");
      panel.add(note);
    }
    if (notice.needsList() && !owner.demo()) {
      var id = owner.unavailableReason(CHANGE_LIST) == null ? CHANGE_LIST : CONNECTION;
      var action = StudioKit.command(owner, id, Actions.get(id).name(), "block-pack");
      panel.add(Ui.row(0, action), BorderLayout.SOUTH);
    }
    panel.revalidate();
    panel.repaint();
  }

  /// Lets a surface test paint and navigate the actual popup contents without opening a window.
  void pickerDisplayForTest(BiFunction<QuickPicker<String>, JButton, JDialog> display) {
    showPicker = display;
  }

  private QuickPicker<String> createPicker(Catalog catalog, BrowseRequest target) {
    boolean readOnly = !target.field().editable();
    Predicate<String> selectable =
        id ->
            !readOnly
                && (!owner.demo()
                    || owner.elementInspector().canChooseBlock(target.selection(), id));
    var fallback = Icons.get("block-pack");
    var picker =
        new QuickPicker<>(
            id -> selectable.test(id) ? choose(target, catalog, id) : Choice.KEEP_OPEN,
            "blocks",
            owner.demo() ? "Find a demo block by name or ID" : "Find a block by name or ID",
            catalog::blocks,
            CellEditor::name,
            id -> id,
            id -> id,
            id -> {
              String reason = null;
              var tooltip = id;
              if (readOnly) {
                reason = readOnlyMessage(target.field());
                tooltip = id + ". " + reason;
              } else if (!selectable.test(id)) {
                reason = "No recorded change for this block.";
                tooltip = reason;
              }
              return new ListRows.Cell(
                  name(id), id, swatches.getOrDefault(id, fallback), reason, tooltip, null);
            },
            recent,
            empty -> "No blocks match this search.");
    picker.displayLimit(120);
    picker.groupRecentMatches();
    if (readOnly) picker.results().setSelectedValue(target.text(), true);
    return picker;
  }

  private void loadTextures(Path file, QuickPicker<String> picker, BrowseRequest target) {
    int size = px("icon-md");
    var attempted = new HashSet<String>();
    Runnable update =
        () -> {
          if (target != activeBrowse || (dialog != null && !dialog.isDisplayable())) return;
          var missing =
              picker.rows().stream()
                  .filter(id -> !swatches.containsKey(id) && attempted.add(id))
                  .toList();
          if (missing.isEmpty()) return;
          CompletableFuture.supplyAsync(
                  () -> {
                    var found = new HashMap<String, Icon>();
                    try (var reader = new BlockSwatches(file)) {
                      for (var id : missing) {
                        var image = reader.image(id, size);
                        if (image != null) found.put(id, new ImageIcon(image));
                      }
                    } catch (IOException ignored) {
                      return found;
                    }
                    return found;
                  })
              .thenAcceptAsync(
                  found -> {
                    if (target != activeBrowse) return;
                    swatches.putAll(found);
                    picker.results().repaint();
                  },
                  SwingUtilities::invokeLater);
        };
    var delay = new Timer(100, event -> update.run());
    delay.setRepeats(false);
    picker
        .results()
        .getModel()
        .addListDataListener(
            new ListDataListener() {
              public void intervalAdded(ListDataEvent event) {
                delay.restart();
              }

              public void intervalRemoved(ListDataEvent event) {
                delay.restart();
              }

              public void contentsChanged(ListDataEvent event) {
                delay.restart();
              }
            });
    update.run();
  }

  private void invalidateBrowse() {
    activeBrowse = null;
    if (verifying != null) verifying.cancel();
    verifying = null;
    if (dialog != null) dialog.dispose();
    dialog = null;
  }

  void dispose() {
    disposed = true;
    invalidateBrowse();
    if (loading != null) loading.read().cancel();
    loading = null;
    known = null;
    current = null;
    drafts.clear();
    swatches.clear();
  }
}
