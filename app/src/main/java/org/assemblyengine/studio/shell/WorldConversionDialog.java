package org.assemblyengine.studio.shell;

import java.awt.Component;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.artifacts.ConversionPreview;
import org.assemblyengine.studio.artifacts.ConversionPreview.Finding;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.WorldConversion;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.kit.TextField;
import org.jspecify.annotations.Nullable;

/// Only the explicit button in a review without refusals grants permission to run its command.
public enum WorldConversionDialog {
  CONVERT(
      "file.convert-world",
      "Convert site",
      "Convert files",
      "Planning, applying and rolling back with the new Engine require conversion. "
          + "Version 0.5.2 is the last client for the original files. Finish outstanding work there. "
          + "Close all other editors and older clients. Keep a separate copy. "
          + "Undo ends at the first change, including a design edit. Studio keeps the old site’s "
          + "checkpoints and window settings for use after undo."),
  UNDO(
      "file.undo-conversion",
      "Undo conversion",
      "Restore original files",
      "Restore the original site files for 0.5.2. This leaves blocks, server records and "
          + "server policy unchanged. Undo ends at the first change, including a design edit. "
          + "Close all other editors and clients first."),
  RECOVER(
      "file.recover-world",
      "Recover conversion",
      "Recover files",
      "Let the Engine finish or put back the interrupted conversion or undo. "
          + "Close all other editors and clients first.");

  private final String id;
  private final String title;
  private final String button;
  private final String effect;

  WorldConversionDialog(String id, String title, String button, String effect) {
    this.id = id;
    this.title = title;
    this.button = button;
    this.effect = effect;
  }

  public WorldConversion.Review prepare(WorldConversion conversion, @Nullable String assembly)
      throws IOException {
    return switch (this) {
      case CONVERT -> conversion.convert(Objects.requireNonNull(assembly));
      case UNDO -> conversion.undo();
      case RECOVER -> conversion.recover();
    };
  }

  public SiteAction action(Runnable handler) {
    return SiteAction.of(id, title + "…", handler).inMenu("File");
  }

  public String title() {
    return title;
  }

  String intro(Path root) {
    return root + "\n" + effect;
  }

  public @Nullable String chooseAssembly(Component owner, Path root) {
    var field = new TextField("Assembly name", "");
    var error = Prose.small("", "danger-text");
    var dialog =
        new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY)
            .heading("Choose an assembly name")
            .intro(intro(root))
            .body(FormLayout.form().field("Assembly name", field))
            .buttonNote(error)
            .closeLabel("Cancel")
            .initialFocus(field.input());
    var accepted = new AtomicBoolean();
    dialog
        .primary("Preview conversion")
        .addActionListener(event -> {
          try {
            WorldFormat.checkAssemblyName(field.value());
            accepted.set(true);
            dialog.dismiss();
          } catch (IllegalArgumentException invalid) {
            error.setText(invalid.getMessage());
            dialog.fit();
          }
        });
    dialog.showModal(owner, title);
    return accepted.get() ? field.value() : null;
  }

  public boolean confirm(@Nullable Component owner, WorldConversion.Review review) {
    var accepted = new AtomicBoolean();
    var command = new CommandBlock("worldConversionCommand").pinned().whole().open();
    command.show(review.invocation().preview());
    var details = new JTextArea(details(review), 1, 1);
    details.setFont(StudioTheme.font("code-small"));
    details.setEditable(false);
    details.setLineWrap(true);
    details.setCaretPosition(0);
    details.getAccessibleContext().setAccessibleName("Conversion details");
    var dialog =
        new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.WORLD_OR_SERVER)
            .heading(review.refusals().isEmpty() ? title + "?" : title + " unavailable")
            .intro(intro(review.invocation().directory()))
            .fill(new JScrollPane(details), 10)
            .command(command)
            .closeLabel("Cancel")
            .cancelByDefault();
    if (review.refusals().isEmpty()) {
      var confirm = dialog.primary(button);
      confirm.setActionCommand(id);
      confirm.addActionListener(event -> {
        accepted.set(true);
        dialog.dismiss();
      });
    }
    dialog.showModal(owner, title);
    return accepted.get();
  }

  static String details(WorldConversion.Review review) {
    var preview = review.preview().orElse(null);
    if (preview != null) return details(preview, review.refusals());
    var interrupted = (WorldInspection.Interrupted) review.inspection();
    return findings(review.refusals())
        + interrupted.path()
        + "\n"
        + interrupted.reason()
        + "\n"
        + Objects.toString(interrupted.operation(), "Operation unknown");
  }

  static String details(ConversionPreview preview, List<Finding> refusals) {
    return findings(refusals)
        + "World "
        + preview.world()
        + "\nAssembly "
        + preview.assembly()
        + "\nDimension "
        + preview.dimension()
        + "\nFree bytes "
        + preview.freeBytes()
        + "\nServer targets "
        + preview.servers()
        + "\n\n"
        + preview.canonical();
  }

  public static String findings(List<Finding> findings) {
    var text = new StringBuilder();
    for (var finding : findings)
      text.append(finding.path()).append("\n").append(finding.reason()).append("\n\n");
    return text.toString();
  }
}
