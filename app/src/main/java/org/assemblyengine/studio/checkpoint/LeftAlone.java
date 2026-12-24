package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/// A kit file that a comparison cannot show and a restore neither writes nor deletes, or that a
/// restore did not put back, and why. One such file never stops a checkpoint, a comparison or a
/// restore of the others.
///
/// @param path the file's path relative to the site, joined with `/`
/// @param reason why, as the end of a sentence about the file
public record LeftAlone(String path, String reason) {
  static final String LINK = "it is a link";
  static final String BEHIND_LINK = "it is behind a link";
  static final String TOO_DEEP = "it is too many folders deep";
  static final String BACKSLASH = "its name holds a backslash";
  static final String UNREADABLE = "Studio can’t read it";
  static final String FOLDER_IN_PLACE = "a folder is in its place";
  static final String FILE_IN_PLACE = "a file is in place of its folder";
  static final String MISSING = "it is missing";
  static final String RESPELLED = "its name is spelled differently now";
  static final String REPLACED = "another file is in its place";
  static final String WAS_LINKED = "its folder was a link that Studio doesn’t restore";
  static final String NOT_COVERED = "this checkpoint does not cover it";
  static final String GONE = "it is gone and this checkpoint does not cover it";
  static final String MAY_BE_MOVED = "it may be a kit this checkpoint does not cover, moved";
  static final String UNWRITABLE = "Studio isn’t allowed to write to its folder";
  static final String LOST = "Studio can’t read its own stored copy";

  /// Whether the checkpoint has no copy of the file left that it could be put back from.
  public boolean lost() {
    return LOST.equals(reason);
  }

  static String writeFailure(IOException failure) {
    // Such a failure names only a path, which the kit's own path already says.
    if (failure instanceof AccessDeniedException) return UNWRITABLE;
    var why =
        failure instanceof FileSystemException file && file.getReason() != null
            ? file.getReason()
            : Objects.requireNonNullElse(failure.getMessage(), failure.getClass().getSimpleName());
    return "writing it failed: " + sentenceEnd(why);
  }

  /// `sentence` without its full stop, to end another sentence with.
  static String sentenceEnd(String sentence) {
    return sentence.endsWith(".") ? sentence.substring(0, sentence.length() - 1) : sentence;
  }

  /// The reason as a sentence of its own, then what the builder can do so that the command named
  /// `undo` puts the file back.
  public String advice(String undo) {
    var said = Character.toUpperCase(reason.charAt(0)) + reason.substring(1) + ". ";
    var then = ", then choose " + undo + ".";
    return said
        + switch (reason) {
          case LINK -> "Remove the link" + then;
          case BEHIND_LINK -> "Remove the link to its folder" + then;
          case FOLDER_IN_PLACE -> "Move the folder aside" + then;
          case FILE_IN_PLACE -> "Move aside the file that has its folder’s name" + then;
          case UNREADABLE -> "Let Studio read it" + then;
          case RESPELLED -> "Move aside the file under the other spelling" + then;
          case REPLACED -> "Move that file aside" + then;
          case MISSING -> "Choose " + undo + " to put it back.";
          case LOST -> undo + " can’t put it back.";
          case UNWRITABLE -> "Allow writing to that folder" + then;
          // A folder Studio reads under one name only says so in its reason.
          default ->
              (reason.contains(" must be spelled ")
                      ? "Rename that folder"
                      : "Clear what stops Studio writing it")
                  + then;
        };
  }

  /// `path (reason)` for the first `limit` of `files`, then how many more there are.
  public static String list(List<LeftAlone> files, int limit, String between) {
    var shown =
        files.stream()
            .limit(limit)
            .map(file -> file.path() + " (" + file.reason() + ")")
            .collect(Collectors.joining(between));
    int more = files.size() - limit;
    return more > 0 ? shown + between + "and " + more + " more" : shown;
  }
}
