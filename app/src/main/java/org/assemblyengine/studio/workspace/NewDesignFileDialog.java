package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JTextField;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.NewDesignFile;
import org.assemblyengine.studio.documents.NewDesignFile.Names;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.editor.BlockMove;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.SnapshotExtent;
import org.jspecify.annotations.Nullable;

/// Asks for the name of a new design file and creates it in the site.
///
/// The site folder is read and written on a worker, so a slow volume leaves the dialog able to be
/// cancelled. Only an empty file can be taken back if creation finishes after Cancel.
final class NewDesignFileDialog {
  static final String ACTION = "file.new-design";
  static final String FIELD = "newDesignFileName";
  static final String PROBLEM = "newDesignFileProblem";
  static final String MOVE_PROBLEM = "moveBlockProblem";
  private static final String HINT =
      "Put a folder before the name to group design files, such as plots/east.ae."
          + " Studio adds .ae when you leave it out.";
  private static final String CANNOT_CHECK = "Studio couldn’t check the name. Try again.";

  private NewDesignFileDialog() {}

  /// Where the dialog's work on the site folder runs.
  interface Io {
    /// Runs `work` off the event thread and then `done` with its result on the event thread.
    ///
    /// @throws RuntimeException if the work cannot be started
    <T extends @Nullable Object> void run(Supplier<T> work, Consumer<T> done);
  }

  private sealed interface Attempt {
    record Made(NewDesignFile.Created created) implements Attempt {}

    record Refused(String reason, @Nullable Path incomplete) implements Attempt {
      Refused(String reason) {
        this(reason, null);
      }
    }

    record Cancelled() implements Attempt {}
  }

  /// Makes the dialog, which the workspace shows and keeps hold of while it is open.
  ///
  /// @param suggested the name to start from, which may be a folder ending in `/`, or empty
  /// @param blocked why a file cannot be created at this moment, or null, read again on Create
  /// @param created receives the file once it exists, as a path relative to the site folder
  /// @param left receives a file that remains after cancellation or an incomplete write, so the
  ///   site lists it without opening it
  static DialogScaffold createScaffold(
      Path root,
      String suggested,
      Supplier<@Nullable String> blocked,
      Io io,
      Consumer<Path> created,
      Consumer<Path> left) {
    return createScaffold(new Names(root), suggested, blocked, io, created, left, null);
  }

  static DialogScaffold createScaffold(
      Names names,
      String suggested,
      Supplier<@Nullable String> blocked,
      Io io,
      Consumer<Path> created,
      Consumer<Path> left) {
    return createScaffold(names, suggested, blocked, io, created, left, null);
  }

  /// Reads bounds on the site worker, then renders the example using the view on the event thread.
  static DialogScaffold exampleScaffold(
      Path root,
      Supplier<@Nullable String> blocked,
      Io io,
      Function<SnapshotExtent.@Nullable SiteBounds, String> example,
      Consumer<Path> created,
      Consumer<Path> left) {
    return createScaffold(
        new Names(root),
        "example.ae",
        blocked,
        io,
        created,
        left,
        new Example(SiteScope.legacy(root), example));
  }

  static DialogScaffold exampleScaffold(
      DemoSite site,
      Supplier<@Nullable String> blocked,
      Io io,
      Function<SnapshotExtent.@Nullable SiteBounds, String> example,
      Consumer<Path> created,
      Consumer<Path> left) {
    return createScaffold(
        new Names(site),
        "example.ae",
        blocked,
        io,
        created,
        left,
        new Example(new SiteScope(site), example));
  }

  private record Example(
      SiteScope scope, Function<SnapshotExtent.@Nullable SiteBounds, String> render) {}

  private static DialogScaffold createScaffold(
      Names names,
      String suggested,
      Supplier<@Nullable String> blocked,
      Io io,
      Consumer<Path> created,
      Consumer<Path> left,
      @Nullable Example example) {
    var dialog =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading("What should the design file be named?")
            .closeLabel("Cancel");
    var submission = namedSubmission(dialog, "Create", suggested, PROBLEM);
    var creation = new Creation(names, io, submission, blocked, created, left, example);
    // Read by the worker, which must not start writing for a dialog that has been cancelled.
    var cancelled = new AtomicBoolean();
    dialog.onDismiss(() -> cancelled.set(true));
    creation.checkSuggestion(suggested);
    submission.action().addActionListener(event -> creation.submit(cancelled));
    return dialog;
  }

  private record Creation(
      Names names,
      Io io,
      Submission submission,
      Supplier<@Nullable String> blocked,
      Consumer<Path> created,
      Consumer<Path> left,
      @Nullable Example example) {
    void checkSuggestion(String suggested) {
      // A whole suggestion may already name a file. A suggested folder needs no early check.
      if (suggested.isBlank() || suggested.endsWith("/")) return;
      try {
        io.run(
            () -> refusalOf(names, suggested),
            problem -> {
              // Said only while the suggestion is still in the field and nothing is being created,
              // so a name typed since is not blamed for it.
              if (problem != null
                  && !submission.dialog().dismissed()
                  && submission.action().isEnabled()
                  && submission.nameField().getText().equals(suggested))
                submission.showRefusal(problem);
            });
      } catch (RuntimeException notStarted) {
        // Create checks the name again, so an early check that could not start loses nothing.
      }
    }

    void submit(AtomicBoolean cancelled) {
      if (!submission.ready() || !submission.allowed(blocked)) return;
      var typed = submission.nameField().getText();
      if (submission.refuseSpelling(typed)) return;
      submission.working(true);
      if (example == null) write(typed, "", cancelled);
      else prepareExample(typed, cancelled);
    }

    private void prepareExample(String typed, AtomicBoolean cancelled) {
      try {
        io.run(
            () -> SnapshotExtent.readSiteBounds(requireNonNull(example).scope()).orElse(null),
            bounds -> exampleBoundsRead(typed, bounds, cancelled));
      } catch (RuntimeException notStarted) {
        submission.retry(CANNOT_CHECK);
      }
    }

    private void exampleBoundsRead(
        String typed, SnapshotExtent.@Nullable SiteBounds bounds, AtomicBoolean cancelled) {
      if (cancelled.get() || !submission.allowed(blocked)) return;
      String text;
      try {
        // Bounds are read only for an example.
        text = requireNonNull(example).render().apply(bounds);
      } catch (RuntimeException unavailable) {
        submission.retry("Studio couldn’t prepare the example. Try again.");
        return;
      }
      // Submit before releasing the read's reservation. Close, quit and format still see work
      // pending until the write is finished and its result is delivered.
      write(typed, text, cancelled);
    }

    private void write(String typed, String text, AtomicBoolean cancelled) {
      try {
        io.run(() -> attempt(names, typed, text, cancelled), this::completed);
      } catch (RuntimeException notStarted) {
        submission.retry(CANNOT_CHECK);
      }
    }

    private void completed(Attempt attempt) {
      switch (attempt) {
        case Attempt.Cancelled ignored -> {}
        case Attempt.Made made -> publish(made.created());
        case Attempt.Refused no -> {
          if (no.incomplete() != null) left.accept(no.incomplete());
          if (!submission.dialog().dismissed()) submission.retry(no.reason());
        }
      }
    }

    private void publish(NewDesignFile.Created file) {
      if (submission.dialog().dismissed()) {
        takeBack(io, file, left);
        return;
      }
      submission.working(false);
      submission.dialog().dismiss();
      created.accept(file.file());
    }
  }

  /// What Move block asks of the workspace once the builder has said where the block goes.
  interface Mover {
    /// @param destination the chosen design file, relative to the site folder
    /// @param active whether the dialog still authorizes starting the edit
    /// @param done receives the result once the edit and its saves have finished
    void move(
        BlockMove.Destination destination,
        BooleanSupplier active,
        Consumer<BlockMove.Outcome> done);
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
      @Nullable Path existing,
      @Nullable String unsaved,
      @Nullable String problem,
      Supplier<@Nullable String> blocked,
      Io io,
      Mover mover) {
    return moveScaffold(new Names(root), suggested, existing, unsaved, problem, blocked, io, mover);
  }

  static DialogScaffold moveScaffold(
      Names names,
      String suggested,
      @Nullable Path existing,
      @Nullable String unsaved,
      @Nullable String problem,
      Supplier<@Nullable String> blocked,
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
    var label = unsaved == null ? "Move" : "Save and move";
    var submission =
        existing == null
            ? namedSubmission(dialog, label, names.suggestion(suggested), MOVE_PROBLEM)
            : existingFileSubmission(dialog, label);
    if (problem != null) submission.showRefusal(problem);
    var movement = new Movement(names, io, submission, mover);
    submission.action().addActionListener(event -> movement.submit(existing, blocked));
    return dialog;
  }

  private record Movement(Names names, Io io, Submission submission, Mover mover) {
    void submit(@Nullable Path existing, Supplier<@Nullable String> blocked) {
      if (!submission.ready() || !submission.allowed(blocked)) return;
      if (existing != null) {
        submission.working(true);
        moveTo(new BlockMove.Destination(existing, BlockMove.DestinationKind.EXISTING));
        return;
      }
      var typed = submission.nameField().getText();
      if (submission.refuseSpelling(typed)) return;
      submission.working(true);
      try {
        io.run(() -> checked(names, typed), answer -> nameChecked(answer, blocked));
      } catch (RuntimeException notStarted) {
        submission.retry(CANNOT_CHECK);
      }
    }

    private void nameChecked(NewDesignFile.Answer answer, Supplier<@Nullable String> blocked) {
      if (submission.dialog().dismissed()) return;
      switch (answer) {
        case NewDesignFile.Refused no -> submission.retry(no.reason());
        case NewDesignFile.Accepted named -> {
          if (submission.allowed(blocked))
            moveTo(new BlockMove.Destination(named.file(), BlockMove.DestinationKind.NEW));
        }
      }
    }

    private void moveTo(BlockMove.Destination destination) {
      mover.move(destination, () -> !submission.dialog().dismissed(), this::completed);
    }

    private void completed(BlockMove.Outcome outcome) {
      var dialog = submission.dialog();
      if (dialog.dismissed()) return;
      switch (outcome) {
        case BlockMove.Outcome.Declined no -> submission.retry(no.message());
        case BlockMove.Outcome.Saved ignored -> dialog.dismiss();
        case BlockMove.Outcome.MovedNotSaved partial -> {
          // The edit already happened, so the button stays disabled after a save failure. The
          // question and the promise that both files are saved no longer hold.
          dialog.heading("The block move stopped partway.");
          if (dialog.introText() != null) dialog.introText().setVisible(false);
          submission.showRefusal(partial.message());
          dialog.closeLabel("Close");
        }
      }
    }
  }

  private record Submission(
      DialogScaffold dialog, JButton action, @Nullable JTextField field, Consumer<String> refusal) {
    /// The name field, which only a submission that asks for a name has.
    JTextField nameField() {
      return requireNonNull(field);
    }

    boolean ready() {
      return !dialog.dismissed() && action.isEnabled();
    }

    boolean allowed(Supplier<@Nullable String> blocked) {
      var reason = blocked.get();
      if (reason == null) return true;
      retry(reason);
      return false;
    }

    void working(boolean busy) {
      action.setEnabled(!busy);
      if (field != null) field.setEditable(!busy);
    }

    void showRefusal(String reason) {
      refusal.accept(reason);
    }

    void retry(String reason) {
      working(false);
      showRefusal(reason);
    }

    boolean refuseSpelling(String typed) {
      // Spelling requires no disk access, so report errors before starting the worker.
      if (!(NewDesignFile.spelled(typed) instanceof NewDesignFile.Refused refused)) return false;
      showRefusal(refused.reason());
      return true;
    }
  }

  private static Submission namedSubmission(
      DialogScaffold dialog, String label, String suggested, String problem) {
    var field = new JTextField(suggested);
    field.setName(FIELD);
    // Keep the folder prefix when typing starts. A suggested file name is ready to replace.
    if (suggested.endsWith("/")) field.setCaretPosition(suggested.length());
    else field.selectAll();
    var form = FormLayout.form().field("Name", field, HINT);
    dialog.body(form).initialFocus(field);
    var action = dialog.primary(label);
    action.setActionCommand(ACTION);
    var note = refusalNote(dialog, problem);
    return new Submission(
        dialog,
        action,
        field,
        reason -> {
          say(dialog, note, reason);
          field.getAccessibleContext().setAccessibleDescription(reason);
          field.requestFocusInWindow();
        });
  }

  private static Submission existingFileSubmission(DialogScaffold dialog, String label) {
    var action = dialog.primary(label);
    action.setActionCommand(ACTION);
    var note = refusalNote(dialog, MOVE_PROBLEM);
    return new Submission(dialog, action, null, reason -> say(dialog, note, reason));
  }

  /// The line under the buttons that says why a name or a move was refused. It sits below them, so
  /// the button pressed to try again does not move when the reason appears or changes.
  private static Prose refusalNote(DialogScaffold dialog, String name) {
    var note = Prose.small("", "danger-text");
    note.setName(name);
    note.setVisible(false);
    dialog.buttonNote(note);
    return note;
  }

  private static void say(DialogScaffold dialog, Prose note, String reason) {
    note.setText(reason);
    note.getAccessibleContext().setAccessibleName(reason);
    note.setVisible(true);
    dialog.fit();
  }

  /// The site's answer for a name, read on the worker. A name that can't be checked is refused.
  private static NewDesignFile.Answer checked(Names names, String typed) {
    try {
      return names.check(typed);
    } catch (RuntimeException unknown) {
      return new NewDesignFile.Refused(CANNOT_CHECK);
    }
  }

  /// Why the site cannot hold a name, or null when it can. Runs on the worker.
  private static @Nullable String refusalOf(Names names, String name) {
    try {
      return names.check(name) instanceof NewDesignFile.Refused refused ? refused.reason() : null;
    } catch (RuntimeException unknown) {
      return null;
    }
  }

  /// Checks the name against the site folder and creates the file. Runs on the worker.
  private static Attempt attempt(Names names, String typed, String text, AtomicBoolean cancelled) {
    if (cancelled.get()) return new Attempt.Cancelled();
    return switch (checked(names, typed)) {
      case NewDesignFile.Refused no -> new Attempt.Refused(no.reason());
      case NewDesignFile.Accepted named ->
          cancelled.get() ? new Attempt.Cancelled() : create(names, named.file(), text);
    };
  }

  private static Attempt create(Names names, Path file, String text) {
    try {
      return new Attempt.Made(names.create(file, text));
    } catch (NewDesignFile.Incomplete incomplete) {
      return new Attempt.Refused(
          "Studio couldn’t finish writing " + file + ". Check the file in the site tree.", file);
    } catch (IOException failure) {
      return new Attempt.Refused(failureText(file, failure));
    } catch (RuntimeException failure) {
      return new Attempt.Refused("Studio couldn’t create the file. Nothing was added to the site.");
    }
  }

  private static void takeBack(Io io, NewDesignFile.Created created, Consumer<Path> left) {
    try {
      io.<Boolean>run(
          () -> {
            created.remove();
            // The removal keeps a file that gained text, and one it could not delete.
            return Files.exists(created.added().getFirst(), LinkOption.NOFOLLOW_LINKS);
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
    if (failure instanceof NewerWorld.Refused) return NewerWorld.SENTENCE;
    if (failure instanceof FileAlreadyExistsException)
      return shown + " already exists. Choose another name.";
    if (failure instanceof AccessDeniedException)
      return "Studio couldn’t create " + shown + ". Restore write permission for its folder.";
    return "Studio couldn’t create " + shown + ". Nothing was added to the site.";
  }
}
