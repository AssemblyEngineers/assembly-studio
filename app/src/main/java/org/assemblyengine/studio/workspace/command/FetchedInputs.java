package org.assemblyengine.studio.workspace.command;

import java.util.Objects;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.settings.StudioPreferences.SiteContext;
import org.jspecify.annotations.Nullable;

/// The files stored by a fetch. Each input is optional because a fetch can store just one file.
public record FetchedInputs(@Nullable String snapshot, @Nullable String registry) {
  public static final FetchedInputs NONE = new FetchedInputs(null, null);

  public boolean empty() {
    return snapshot == null && registry == null;
  }

  /// A newer fetch supersedes the older fetch only for the inputs it stored.
  public FetchedInputs over(FetchedInputs older) {
    return new FetchedInputs(
        snapshot != null ? snapshot : older.snapshot, registry != null ? registry : older.registry);
  }

  /// Plans the inputs to send, using the fallback only for files the fetch did not store. An
  /// unchanged input stays out of the request so it cannot undo a choice made while it travels.
  public Changes changes(SiteContext remembered, SiteContext current, SiteContext fallback) {
    return new Changes(
        change(snapshot, remembered.snapshot(), current.snapshot(), fallback.snapshot()),
        change(registry, remembered.registry(), current.registry(), fallback.registry()));
  }

  private static LanguageContext.Change change(
      @Nullable String fetched,
      @Nullable String remembered,
      @Nullable String current,
      @Nullable String fallback) {
    var selected = fetched == null ? fallback : follow(fetched, remembered, current);
    return selected == null || Objects.equals(selected, current)
        ? LanguageContext.Change.KEEP
        : LanguageContext.Change.select(selected);
  }

  /// Projects the selection while waiting for an engine. Whether it can restore a remembered input
  /// is still unknown when no file is current.
  public SiteContext projected(SiteContext remembered, SiteContext current) {
    return new SiteContext(
        projected(snapshot, remembered.snapshot(), current.snapshot()),
        projected(registry, remembered.registry(), current.registry()));
  }

  private static @Nullable String projected(
      @Nullable String fetched, @Nullable String remembered, @Nullable String current) {
    if (fetched == null) return current;
    if (current == null && remembered != null) return null;
    return follow(fetched, remembered, current);
  }

  private static @Nullable String follow(
      String fetched, @Nullable String remembered, @Nullable String current) {
    return remembered != null && remembered.equals(current) ? current : fetched;
  }

  public record Changes(LanguageContext.Change snapshot, LanguageContext.Change registry) {
    public boolean empty() {
      return snapshot == LanguageContext.Change.KEEP && registry == LanguageContext.Change.KEEP;
    }
  }
}
