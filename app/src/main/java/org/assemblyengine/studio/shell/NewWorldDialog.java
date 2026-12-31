package org.assemblyengine.studio.shell;

import java.awt.Component;
import java.nio.file.Path;
import java.util.Optional;
import java.util.stream.Collectors;
import org.assemblyengine.studio.artifacts.WorldInspection.Assembly;
import org.assemblyengine.studio.artifacts.WorldInspection.Point;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.WorldCreate;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.kit.BoxField;
import org.assemblyengine.studio.ui.kit.CoordinateField;
import org.assemblyengine.studio.ui.kit.TextField;
import org.assemblyengine.studio.workspace.setup.NewWorld;
import org.jspecify.annotations.Nullable;

/// Collect a single assembly and review the exact publication before handing it to the worker.
public final class NewWorldDialog {
  public static final String ID = "file.new-world";
  private final Path parent;
  private final TextField folder = new TextField("Folder name", "");
  private final TextField world = new TextField("World name", "");
  private final TextField assembly = new TextField("Assembly name", "");
  private final TextField dimension = new TextField("Dimension", "minecraft:overworld");
  final BoxField bounds =
      new BoxField("Bounds", new BoxField.Point(0, 0, 0), new BoxField.Point(15, 15, 15));
  private @Nullable NewWorld request;

  NewWorldDialog(Path parent) {
    this.parent = parent;
    bounds.onCommit(bounds::setValues);
  }

  public static Optional<NewWorld> review(Component owner, Engine engine, Path parent) {
    return new NewWorldDialog(parent).review(owner, engine);
  }

  private Optional<NewWorld> review(Component owner, Engine engine) {
    var form =
        FormLayout.form()
            .field("New folder name", folder)
            .pair("World name", world, "Assembly name", assembly)
            .field("Dimension", dimension)
            .field("Bounds, inclusive", bounds);
    var error = Prose.small("", "danger-text");
    var dialog =
        new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY)
            .heading("Name the world and its assembly")
            .intro(parent.toString())
            .body(form)
            .buttonNote(error)
            .closeLabel("Cancel")
            .initialFocus(folder.input());
    dialog
        .primary("Review files")
        .addActionListener(event -> {
          try {
            request = request();
            dialog.dismiss();
          } catch (IllegalArgumentException invalid) {
            error.setText(invalid.getMessage());
            dialog.fit();
          }
        });
    dialog.showModal(owner, "New world");
    var proposed = request;
    if (proposed == null) return Optional.empty();
    var review =
        new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY)
            .heading("Create this world?")
            .intro(
                "Studio will create a new folder and run these commands with "
                    + engine.executable()
                    + ".\n"
                    + "ae "
                    + String.join(" ", WorldCreate.arguments(proposed.world(), proposed.assembly()))
                    + "\nae world inspect --json")
            .body(Prose.mono(publication(proposed), "text-primary"))
            .closeLabel("Cancel")
            .cancelByDefault();
    request = null;
    review
        .primary("Create world")
        .addActionListener(event -> {
          request = proposed;
          review.dismiss();
        });
    review.showModal(owner, "New world");
    return Optional.ofNullable(request);
  }

  NewWorld request() {
    if (!SiteFile.validFolderName(folder.value()))
      throw new IllegalArgumentException("Enter a name for a new folder.");
    var scope =
        new Assembly(
            assembly.value(), dimension.value(), point(bounds.minimum()), point(bounds.maximum()));
    return new NewWorld(parent.resolve(folder.value()), world.value(), scope);
  }

  // Read the draft in each editor. A rejected corner must never silently reuse an earlier value.
  private static Point point(CoordinateField corner) {
    try {
      return new Point(coordinate(corner, 0), coordinate(corner, 1), coordinate(corner, 2));
    } catch (NumberFormatException invalid) {
      throw new IllegalArgumentException("Enter whole numbers for all six coordinates.");
    }
  }

  private static long coordinate(CoordinateField corner, int axis) {
    var field = corner.axis(axis);
    if (field.invalidMessage() != null) throw new IllegalArgumentException(field.invalidMessage());
    return Long.parseLong(field.input().getText().strip());
  }

  static String publication(NewWorld proposed) {
    return proposed.files().stream()
        .map(file -> file.path() + "\n" + file.text())
        .collect(Collectors.joining("\n\n"));
  }
}
