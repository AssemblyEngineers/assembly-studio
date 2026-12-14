package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JTextField;
import org.assemblyengine.studio.documents.NewDesignFile;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;

/// Asks for the name of a new design file and creates it in the site.
///
/// The site folder is read and written on a worker, so a slow volume leaves the dialog able to be
/// cancelled. A creation that finishes after Cancel is taken back.
final class NewDesignFileDialog {
  static final String ACTION = "file.new-design";
  static final String FIELD = "newDesignFileName";
  private static final String HINT =
      "Put a folder before the name to group design files, such as plots/east.ae."
          + " Studio adds .ae when you leave it out.";

  private NewDesignFileDialog() {}

  /// Where the dialog's work on the site folder runs.
  interface Io {
    /// Runs `work` off the event thread and then `done` with its result on the event thread.
    ///
    /// @throws RuntimeException if the work cannot be started
    <T> void run(Supplier<T> work, Consumer<T> done);
  }

  /// What one press of Create came to: a created file, a reason, or neither after Cancel.
  private record Attempt(NewDesignFile.Created created, String problem) {}

  /// Makes the dialog, which the workspace shows and keeps hold of while it is open.
  ///
  /// @param suggested the name to start from, which may be a folder ending in `/`, or empty
  /// @param blocked why a file cannot be created at this moment, or null, read again on Create
  /// @param created receives the file once it exists, as a path relative to the site folder
  /// @param left receives a file that was made as Cancel was pressed and could not be taken back,
  ///   so the site lists it though nobody opens it
  static DialogScaffold createScaffold(
      Path root,
      String suggested,
      Supplier<String> blocked,
      Io io,
      Consumer<Path> created,
      Consumer<Path> left) {
    var field = new JTextField(suggested);
    field.setName(FIELD);
    // A suggested folder keeps its place so the name is typed after it. A whole suggested name is
    // selected so typing replaces it.
    if (suggested.endsWith("/")) field.setCaretPosition(suggested.length());
    else field.selectAll();
    var form = FormLayout.form().field("Name", field, HINT);
    var dialog =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading("What should the design file be named?")
            .body(form)
            .closeLabel("Cancel")
            .initialFocus(field);
    var create = dialog.primary("Create");
    create.setActionCommand(ACTION);
    // Read by the worker, which must not start writing for a dialog that has been cancelled.
    var cancelled = new AtomicBoolean();
    dialog.onDismiss(() -> cancelled.set(true));
    Consumer<String> refuse =
        problem -> {
          var hint = form.hintAt(0, 0);
          hint.setText(problem);
          StudioTheme.fg(hint, "danger-text");
          field.getAccessibleContext().setAccessibleDescription(problem);
          dialog.fit();
          field.requestFocusInWindow();
        };
    Consumer<Boolean> working =
        busy -> {
          create.setEnabled(!busy);
          field.setEditable(!busy);
        };
    // A whole suggested name is checked as the dialog opens, so a name the site already has is
    // refused before the builder presses Create.
    if (!suggested.isBlank() && !suggested.endsWith("/")) {
      try {
        io.<String>run(
            () -> refusalOf(root, suggested),
            problem -> {
              // Said only while the suggestion is still in the field and nothing is being created,
              // so a name typed since is not blamed for it.
              if (problem != null
                  && !dialog.dismissed()
                  && create.isEnabled()
                  && field.getText().equals(suggested)) refuse.accept(problem);
            });
      } catch (RuntimeException notStarted) {
        // Create checks the name again, so an early check that could not start loses nothing.
      }
    }
    create.addActionListener(event -> {
      if (!create.isEnabled()) return;
      var typed = field.getText();
      var problem = blocked.get();
      // The spelling needs no folder, so a misspelt name is refused without waiting.
      if (problem == null && NewDesignFile.spelled(typed) instanceof NewDesignFile.Refused no)
        problem = no.reason();
      if (problem != null) {
        refuse.accept(problem);
        return;
      }
      working.accept(true);
      try {
        io.<Attempt>run(
            () -> attempt(root, typed, cancelled),
            attempt -> {
              if (dialog.dismissed()) {
                // Cancel came while the file was being made, so nobody will open it.
                if (attempt.created() != null) takeBack(io, attempt.created(), left);
                return;
              }
              working.accept(false);
              if (attempt.problem() != null) {
                refuse.accept(attempt.problem());
                return;
              }
              dialog.dismiss();
              created.accept(attempt.created().file());
            });
      } catch (RuntimeException notStarted) {
        working.accept(false);
        refuse.accept("Studio couldn’t check the name. Try again.");
      }
    });
    return dialog;
  }

  /// What Move block asks of the workspace once the builder has said where the block goes.
  interface Mover {
    /// @param file the design file, relative to the site folder
    /// @param refused hears why the block was not moved, which the dialog shows
    /// @param moved hears once the block is in the file: null when the files are saved, or why they
    ///   aren't, which the dialog shows in place of what it promised
    void move(Path file, Consumer<String> refused, Consumer<String> moved);
  }

  /// The dialog of Move block. It asks for the name of a new design file when `existing` is null,
  /// and says why when the move will save edits that are not saved yet. Nothing is made until the
  /// move is: the new file is made by the move itself, and a move that is refused leaves the dialog
  /// open with the reason.
  ///
  /// @param existing the design file the block goes to, or null to ask for a new one's name
  /// @param unsaved the sentence that says which files have unsaved edits, or null when none has
  /// @param problem why an earlier try did not move the block, or null
  static DialogScaffold moveScaffold(
      Path root,
      String suggested,
      Path existing,
      String unsaved,
      String problem,
      Supplier<String> blocked,
      Io io,
      Mover mover) {
    var dialog =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading(
                existing == null
                    ? "Move the block to a new design file"
                    : "Move the block to " + existing.toString().replace('\\', '/') + "?")
            .closeLabel("Cancel");
    if (unsaved != null) dialog.intro(unsaved);
    var field = new JTextField(suggested);
    field.setName(FIELD);
    var said = org.assemblyengine.studio.ui.Prose.small("", "danger-text");
    said.setName("moveBlockProblem");
    javax.swing.JComponent body;
    Consumer<String> refuse;
    if (existing == null) {
      if (suggested.endsWith("/")) field.setCaretPosition(suggested.length());
      else field.selectAll();
      var form = FormLayout.form().field("Name", field, HINT);
      body = form;
      refuse =
          reason -> {
            var hint = form.hintAt(0, 0);
            hint.setText(reason);
            StudioTheme.fg(hint, "danger-text");
            field.getAccessibleContext().setAccessibleDescription(reason);
            dialog.fit();
            field.requestFocusInWindow();
          };
      dialog.initialFocus(field);
    } else {
      body = said;
      refuse =
          reason -> {
            said.setText(reason);
            said.getAccessibleContext().setAccessibleName(reason);
            said.setVisible(true);
            dialog.fit();
          };
    }
    said.setVisible(false);
    dialog.body(body);
    var move = dialog.primary(unsaved == null ? "Move" : "Save and move");
    move.setActionCommand(ACTION);
    if (problem != null) refuse.accept(problem);
    Consumer<Boolean> working =
        busy -> {
          move.setEnabled(!busy);
          field.setEditable(!busy);
        };
    Consumer<Path> moveTo =
        file ->
            mover.move(
                file,
                reason -> {
                  if (dialog.dismissed()) return;
                  working.accept(false);
                  refuse.accept(reason);
                },
                notSaved -> {
                  if (dialog.dismissed()) return;
                  if (notSaved == null) {
                    dialog.dismiss();
                    return;
                  }
                  // The move is made: the button that would make it again stays off.
                  refuse.accept(notSaved);
                  dialog.closeLabel("Close");
                });
    move.addActionListener(event -> {
      if (!move.isEnabled()) return;
      var reason = blocked.get();
      if (reason != null) {
        refuse.accept(reason);
        return;
      }
      if (existing != null) {
        working.accept(true);
        moveTo.accept(existing);
        return;
      }
      var typed = field.getText();
      if (NewDesignFile.spelled(typed) instanceof NewDesignFile.Refused no) {
        refuse.accept(no.reason());
        return;
      }
      working.accept(true);
      try {
        io.<NewDesignFile.Answer>run(
            () -> checked(root, typed),
            answer -> {
              if (dialog.dismissed()) return;
              switch (answer) {
                case NewDesignFile.Refused no -> {
                  working.accept(false);
                  refuse.accept(no.reason());
                }
                case NewDesignFile.Accepted named -> moveTo.accept(named.file());
              }
            });
      } catch (RuntimeException notStarted) {
        working.accept(false);
        refuse.accept("Studio couldn’t check the name. Try again.");
      }
    });
    return dialog;
  }

  /// The site's answer for a name, read on the worker. A name that can't be checked is refused.
  private static NewDesignFile.Answer checked(Path root, String typed) {
    try {
      return NewDesignFile.check(root, typed);
    } catch (RuntimeException unknown) {
      return new NewDesignFile.Refused("Studio couldn’t check the name. Try again.");
    }
  }

  /// Why the site cannot hold a name, or null when it can. Runs on the worker.
  private static String refusalOf(Path root, String name) {
    try {
      return NewDesignFile.check(root, name) instanceof NewDesignFile.Refused refused
          ? refused.reason()
          : null;
    } catch (RuntimeException unknown) {
      return null;
    }
  }

  /// Checks the name against the site folder and creates the file. Runs on the worker.
  private static Attempt attempt(Path root, String typed, AtomicBoolean cancelled) {
    Path file = null;
    try {
      if (cancelled.get()) return new Attempt(null, null);
      switch (NewDesignFile.check(root, typed)) {
        case NewDesignFile.Refused refused -> {
          return new Attempt(null, refused.reason());
        }
        case NewDesignFile.Accepted accepted -> file = accepted.file();
      }
      if (cancelled.get()) return new Attempt(null, null);
      return new Attempt(NewDesignFile.create(root, file), null);
    } catch (IOException failure) {
      return new Attempt(null, failureText(file, failure));
    } catch (RuntimeException failure) {
      return new Attempt(null, "Studio couldn’t create the file. Nothing was added to the site.");
    }
  }

  private static void takeBack(Io io, NewDesignFile.Created created, Consumer<Path> left) {
    try {
      io.<Boolean>run(
          () -> {
            created.remove();
            // The removal keeps a file that gained text, and one it could not delete.
            return java.nio.file.Files.exists(
                created.added().getFirst(), java.nio.file.LinkOption.NOFOLLOW_LINKS);
          },
          stays -> {
            if (stays) left.accept(created.file());
          });
    } catch (RuntimeException notStarted) {
      // The removal could not start, as when the site's files are locked for formatting, so the
      // empty file stays. The site is told, since a file on disk that the tree does not list
      // would be found only at the next refresh.
      left.accept(created.file());
    }
  }

  private static String failureText(Path file, IOException failure) {
    var shown = file.toString().replace('\\', '/');
    if (failure instanceof FileAlreadyExistsException)
      return shown + " already exists. Choose another name.";
    if (failure instanceof AccessDeniedException)
      return "Studio couldn’t create " + shown + ". Restore write permission for its folder.";
    return "Studio couldn’t create " + shown + ". Nothing was added to the site.";
  }
}
