package org.assemblyengine.studio.checkpoint;

import java.util.List;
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
