package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;

import java.awt.BorderLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import javax.swing.Box;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.artifacts.BlockCatalog;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.BlockSwatches;

final class CellEditor implements MemberForm.CellControls {
  private static final String CHOOSE = "studio.choose-block";
  private final WorkspaceView owner;
  private final QuickPicker.Recents recent = new QuickPicker.Recents(12);
  private JTextField current;
  private JDialog dialog;
  private boolean disposed;
  private CompletableFuture<List<String>> pending;
  private Path source;
  private final Map<String, Icon> swatches = new HashMap<>();
  private Path archive;
  private int request;

  private record Subject(
      org.assemblyengine.studio.serve.WorkspaceClient.ElementTarget target, String name) {}

  private record Version(
      Integer file, String snapshot, Path registry, long edits, String written) {}

  private record Draft(Version version, String text) {}

  private record BrowseRequest(int ticket, JTextField field, Path file, String text) {}

  private final Map<Subject, Draft> drafts = new HashMap<>();

  CellEditor(WorkspaceView owner) {
    this.owner = owner;
    owner
        .siteActions()
        .register(
            SiteAction.of(CHOOSE, "Choose block…", this::browse)
                .inMenu("Edit")
                .availableWhen(
                    () -> !valid(current) ? "Inspect an editable cells element first." : null));
  }

  private boolean valid(JTextField field) {
    return !disposed
        && field != null
        && field == current
        && field.isShowing()
        && field.isEditable()
        && field.isEnabled();
  }

  @Override
  public JComponent block(JTextField field) {
    current = field;
    var group = StudioKit.surface(new BorderLayout(0, px("space-6")), "surface-panel");
    int pad = px("space-8");
    group.setBorder(Ui.pad(pad, 0, pad, 0));
    var title = Ui.title("Block");
    title.setLabelFor(field);
    var browse = StudioKit.command(owner, CHOOSE, "Choose block…", "block-pack");
    group.add(Ui.row(0, title, Box.createHorizontalGlue(), browse), BorderLayout.NORTH);
    group.add(field);
    rememberDraft(group, field);
    return group;
  }

  /// A finding can replace the form before its text field loses focus. A draft belongs to the
  /// declaration and version that supplied the value, never to the replacement field.
  private void rememberDraft(JPanel group, JTextField field) {
    var selection = owner.elementInspector().currentMembers();
    if (selection == null || selection.readOnly() || !field.isEditable()) return;
    var reply = selection.members();
    var subject = new Subject(selection.target(), reply.element().name());
    var file = reply.retained().versions().get(selection.target().path());
    var version =
        new Version(
            file,
            file == null ? reply.retained().snapshot() : null,
            owner.blockListFile(),
            owner.editorPanel().designEditGeneration(),
            field.getText());
    var previous = drafts.get(subject);
    var note = StudioKit.copy("Unsaved block. Press Enter to apply or Escape to discard.");
    note.setVisible(false);
    group.add(note, BorderLayout.SOUTH);
    if (previous != null) {
      if (version.equals(previous.version())) {
        field.setText(previous.text());
        note.setVisible(true);
      } else {
        drafts.remove(subject);
        owner.status("The design changed. Studio left the earlier block draft out.");
      }
    }
    field
        .getDocument()
        .addDocumentListener(
            new javax.swing.event.DocumentListener() {
              private void update() {
                if (disposed || field != current) return;
                if (version.written().equals(field.getText())) {
                  drafts.remove(subject);
                  note.setVisible(false);
                } else drafts.put(subject, new Draft(version, field.getText()));
              }

              public void insertUpdate(javax.swing.event.DocumentEvent e) {
                update();
              }

              public void removeUpdate(javax.swing.event.DocumentEvent e) {
                update();
              }

              public void changedUpdate(javax.swing.event.DocumentEvent e) {
                update();
              }
            });
    field.addActionListener(e -> {
      if (current == field) {
        drafts.remove(subject);
        note.setVisible(false);
      }
    });
  }

  @Override
  public JComponent adoption(JButton toggle, boolean adopted) {
    toggle.setText(adopted ? "Remove adoption" : "Adopt matching blocks");
    toggle.getAccessibleContext().setAccessibleName(toggle.getText());
    toggle.setToolTipText(
        adopted
            ? "Remove the adoption setting from this element."
            : "Set adoption to in place for this element.");
    var note =
        StudioKit.copy(
            adopted
                ? "The design takes ownership of matching blocks without replacing them."
                : "Keep matching blocks in place and let this design take ownership of them.");
    return Ui.stack(px("space-4"), Ui.title("Existing blocks"), note, Ui.row(0, toggle));
  }

  static String name(String id) {
    var words = id.substring(id.indexOf(':') + 1).replace('_', ' ');
    return Character.toUpperCase(words.charAt(0)) + words.substring(1);
  }

  private void browse() {
    if (dialog != null && dialog.isDisplayable()) {
      dialog.toFront();
      return;
    }
    var field = current;
    var file = owner.blockListFile();
    if (file == null) {
      owner.status("No block list is selected. Choose world inputs or type the block ID.");
      field.requestFocusInWindow();
      return;
    }
    var before = field.getText();
    var target = new BrowseRequest(++request, field, file, before);
    catalog(file)
        .whenCompleteAsync(
            (blocks, error) -> catalogReady(target, blocks, error), SwingUtilities::invokeLater);
  }

  private CompletableFuture<List<String>> catalog(Path file) {
    if (!file.equals(source) || pending == null || pending.isCompletedExceptionally()) {
      source = file;
      pending =
          CompletableFuture.supplyAsync(() -> {
            try {
              return BlockCatalog.load(file);
            } catch (IOException failure) {
              throw new CompletionException(failure);
            }
          });
    }
    return pending;
  }

  private boolean sameTarget(BrowseRequest target) {
    return valid(target.field()) && target.file().equals(owner.blockListFile());
  }

  private void catalogReady(BrowseRequest target, List<String> blocks, Throwable error) {
    // The catalog can finish after the builder changes the selection, file or typed ID.
    if (target.ticket() != request
        || !sameTarget(target)
        || !target.text().equals(target.field().getText())) return;
    if (error != null) {
      owner.status(
          "Studio could not verify the block list. Check world inputs or type a block ID.");
      return;
    }
    var scene = owner.localScene();
    var assets = scene == null ? null : scene.selectedArchive().orElse(null);
    if (!Objects.equals(archive, assets)) {
      swatches.clear();
      archive = assets;
    }
    var picker = picker(blocks, target.field(), () -> sameTarget(target), swatches);
    dialog = picker.show(target.field());
    if (assets != null) loadTextures(assets, picker, target.ticket());
  }

  QuickPicker<String> picker(
      List<String> blocks,
      JTextField field,
      java.util.function.BooleanSupplier sameTarget,
      Map<String, Icon> icons) {
    String before = field.getText();
    var fallback = Icons.get("block-pack");
    var picker =
        new QuickPicker<String>(
            "blocks",
            "Find a block by name or ID",
            () -> blocks,
            CellEditor::name,
            id -> id,
            id -> id,
            id -> new ListRows.Cell(name(id), id, icons.getOrDefault(id, fallback), false, id),
            recent,
            empty -> "No blocks match this search.",
            id -> {
              if (!sameTarget.getAsBoolean() || !before.equals(field.getText())) {
                owner.status("The selection or block list changed. Choose a block again.");
                return true;
              }
              if (!id.equals(before)) {
                field.setText(id);
                field.postActionEvent();
              }
              return true;
            });
    picker.displayLimit(120);
    picker.groupRecentMatches();
    return picker;
  }

  private void loadTextures(Path file, QuickPicker<String> picker, int ticket) {
    int size = px("icon-md");
    var attempted = new HashSet<String>();
    Runnable update =
        () -> {
          if (disposed || ticket != request || !picker.isShowing()) return;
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
                    if (ticket != request || disposed) return;
                    swatches.putAll(found);
                    picker.results().repaint();
                  },
                  SwingUtilities::invokeLater);
        };
    var delay = new javax.swing.Timer(100, event -> update.run());
    delay.setRepeats(false);
    picker
        .results()
        .getModel()
        .addListDataListener(
            new javax.swing.event.ListDataListener() {
              public void intervalAdded(javax.swing.event.ListDataEvent event) {
                delay.restart();
              }

              public void intervalRemoved(javax.swing.event.ListDataEvent event) {
                delay.restart();
              }

              public void contentsChanged(javax.swing.event.ListDataEvent event) {
                delay.restart();
              }
            });
    update.run();
  }

  void dispose() {
    disposed = true;
    request++;
    if (dialog != null) dialog.dispose();
    current = null;
    drafts.clear();
    swatches.clear();
  }
}
