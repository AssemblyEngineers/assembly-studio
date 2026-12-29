package org.assemblyengine.studio.settings;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.jspecify.annotations.Nullable;

/// Stores local Studio preferences without coupling callers to a platform-specific location.
public final class StudioPreferences {
  private static final String FORMAT_VERSION = "1";
  private static final int MAX_RECENT_SITES = 1000;
  private static final int MAX_SITE_SETTINGS = 1000;
  private static final int MAX_AGENT_OPTIONS = 64;

  /// How many values are kept for an option an agent offers.
  public static final int MAX_AGENT_CHOICES = 5;

  private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
  private static final java.util.Set<CompletableFuture<Void>> PENDING_WRITES =
      ConcurrentHashMap.newKeySet();
  private final Path file;
  private final Object updates = new Object();
  private final Executor writer;
  private final CompletableFuture<Void> loaded = new CompletableFuture<>();
  private final List<UnaryOperator<StoredPreferences>> duringLoad = new ArrayList<>();
  private final List<Runnable> recentSiteListeners = new CopyOnWriteArrayList<>();
  private final List<Runnable> sidebarListeners = new CopyOnWriteArrayList<>();
  private boolean loading = true;
  private volatile StoredPreferences state = StoredPreferences.empty();

  /// Creates preferences backed by the given file. Missing or malformed files use defaults.
  public StudioPreferences(Path file) {
    this(
        file,
        Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("studio-preferences-disk-", 0).factory()),
        false);
  }

  /// Allows the first window to show while optional preferences are read.
  public static StudioPreferences deferred(Path file) {
    return new StudioPreferences(
        file,
        Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("studio-preferences-disk-", 0).factory()),
        true);
  }

  StudioPreferences(Path file, Executor writer, boolean defer) {
    this.file = file.toAbsolutePath().normalize();
    this.writer = writer;
    if (defer) writer.execute(this::load);
    else load();
  }

  private void load() {
    StoredPreferences initial;
    try {
      initial = read(file);
    } catch (RuntimeException inaccessible) {
      initial = StoredPreferences.empty();
    }
    synchronized (updates) {
      var merged = initial;
      for (var edit : duringLoad) merged = edit.apply(merged);
      duringLoad.clear();
      loading = false;
      publish(merged);
    }
    loaded.complete(null);
  }

  public CompletableFuture<Void> loaded() {
    return loaded.copy();
  }

  public CompletableFuture<Void> flushWrites() {
    return CompletableFuture.runAsync(() -> {}, writer);
  }

  /// Captures accepted writes from every preferences file, including independently opened sites.
  public static CompletableFuture<Void> flushPendingWrites() {
    var accepted =
        PENDING_WRITES.stream()
            .map(write -> write.handle((ignored, failed) -> null))
            .toArray(CompletableFuture<?>[]::new);
    return CompletableFuture.allOf(accepted);
  }

  /// The folder that holds the preferences file, which is also where Studio keeps its other
  /// per-user files, such as saved pane layouts.
  public Path directory() {
    // The preferences file is a file, made absolute, so it has a folder.
    return Objects.requireNonNull(file.getParent());
  }

  /// The folder beside the preferences where an installed engine is looked for, one folder each.
  public Path runtimesDirectory() {
    return directory().resolve("runtimes");
  }

  /// The folder beside the preferences where each site's checkpoints are kept. They are not a cache
  /// that can be thrown away: a restore reads them, so they live with the user's own files.
  public Path checkpointsDirectory() {
    return directory().resolve("checkpoints");
  }

  /// The folder beside the preferences where each site's remembered state is kept: its server,
  /// region, camera, layers and tabs. See [SiteStateStore].
  public Path siteStatesDirectory() {
    return directory().resolve("sites");
  }

  /// Returns recent sites in most-recent order, including ones that are no longer available.
  public List<RecentSite> recentSites() {
    return state.recentSites();
  }

  /// Listens for changes to the in-memory recents on the event thread. The result unsubscribes.
  public Runnable onRecentSitesChanged(Runnable listener) {
    recentSiteListeners.add(listener);
    return () -> recentSiteListeners.remove(listener);
  }

  /// Records a successfully opened local site.
  public void recordSuccessfulOpen(Path site) throws IOException {
    recordSuccessfulOpen(site, Instant.now(), false, null);
  }

  /// Records the time the site opened, and replaces its old recent entry after a successful Locate.
  public void recordSuccessfulOpen(
      Path site, Instant openedAt, boolean demo, @Nullable Path previousLocation)
      throws IOException {
    var normalized = normalize(site);
    var replaced = previousLocation == null ? null : normalize(previousLocation);
    var opened = new RecentSite(normalized, java.util.Objects.requireNonNull(openedAt), demo);
    change(stored -> {
      var updated = new ArrayList<RecentSite>();
      updated.add(opened);
      for (var recent : stored.recentSites()) {
        if (updated.size() == MAX_RECENT_SITES) break;
        if (!recent.path().equals(normalized) && !recent.path().equals(replaced))
          updated.add(recent);
      }
      return stored.withRecentSites(List.copyOf(updated));
    });
  }

  /// Forgets recent sites, for the ones that are no longer where they were. The folders stay.
  public void forgetRecentSites(java.util.Collection<Path> sites) throws IOException {
    var gone = new java.util.HashSet<Path>();
    for (var site : sites) gone.add(normalize(site));
    change(stored ->
        stored.withRecentSites(
            stored.recentSites().stream()
                .filter(recent -> !gone.contains(recent.path()))
                .toList()));
  }

  public record SidebarLabels(boolean workspace, boolean preview) {}

  public SidebarLabels sidebarLabels() {
    return state.labels();
  }

  public Runnable onSidebarLabelsChanged(Runnable listener) {
    sidebarListeners.add(listener);
    return () -> sidebarListeners.remove(listener);
  }

  public CompletableFuture<Void> setSidebarLabels(SidebarLabels labels) {
    return queueChange(stored -> stored.withLabels(labels), false, false);
  }

  /// Returns the saved theme identifier, if one has been selected.
  public Optional<String> selectedTheme() {
    return Optional.ofNullable(state.selectedTheme());
  }

  /// Saves the selected theme identifier; null clears the preference.
  public void setSelectedTheme(@Nullable String theme) throws IOException {
    if (theme != null && theme.isBlank()) {
      throw new IllegalArgumentException("theme must not be blank");
    }
    change(stored -> stored.withSelectedTheme(theme));
  }

  /// Whether long source lines in this site wrap instead of scrolling horizontally.
  public boolean sourceSoftWrap(Path site) {
    var settings = state.sites().get(normalize(site));
    return settings != null && settings.sourceSoftWrap();
  }

  public void setSourceSoftWrap(Path site, boolean enabled) throws IOException {
    change(
        siteEdit(site, current -> new SiteSettings(current.trust(), current.context(), enabled)));
  }

  public boolean reopenSitesAtStartup() {
    return state.startup().reopen();
  }

  public void setReopenSitesAtStartup(boolean reopen) throws IOException {
    change(stored -> stored.withStartup(new Startup(reopen, stored.startup().sites())));
  }

  /// The windows to reopen, in their previous order. Recent sites do not affect this list.
  public List<RecentSite> startupSites() {
    var startup = state.startup();
    return startup.reopen() ? startup.sites() : List.of();
  }

  /// Saves the open windows as part of an approved quit without waiting on the event thread.
  public void rememberOpenSites(List<RecentSite> sites) {
    var snapshot = List.copyOf(sites);
    queueChange(
        stored -> stored.withStartup(new Startup(stored.startup().reopen(), snapshot)),
        false,
        false);
  }

  /// Whether confirmations show the exact command without being asked. Off by default: a
  /// confirmation says what will happen, and the command is one click away.
  public boolean showCommands() {
    return state.showCommands();
  }

  /// Remembers whether confirmations show the exact command. A person who opens one keeps seeing
  /// them, so a failed write only costs the next start its default.
  public void setShowCommands(boolean show) {
    if (state.showCommands() == show) return;
    queueChange(stored -> stored.withShowCommands(show), false, false)
        .exceptionallyAsync(failure -> {
          System.getLogger(StudioPreferences.class.getName())
              .log(System.Logger.Level.WARNING, "Could not save Studio preferences", failure);
          return null;
        });
  }

  /// Whether Studio keeps every transition instant. Off by default, so controls ease between
  /// states.
  public boolean reduceMotion() {
    return state.reduceMotion();
  }

  /// Remembers whether Studio keeps every transition instant. The caller applies the change to the
  /// running Studio at once, so a failed write only costs the next start its setting.
  public void setReduceMotion(boolean reduce) {
    if (state.reduceMotion() == reduce) return;
    queueChange(stored -> stored.withReduceMotion(reduce), false, false)
        .exceptionallyAsync(failure -> {
          System.getLogger(StudioPreferences.class.getName())
              .log(System.Logger.Level.WARNING, "Could not save Studio preferences", failure);
          return null;
        });
  }

  /// Whether a solve starts as soon as it is asked for, without showing what will run. Off by
  /// default.
  public boolean skipSolvePreview() {
    return state.skipSolvePreview();
  }

  /// Remembers whether solves start without the preview.
  public void setSkipSolvePreview(boolean skip) {
    if (state.skipSolvePreview() == skip) return;
    queueChange(stored -> stored.withSkipSolvePreview(skip), false, false)
        .exceptionallyAsync(failure -> {
          System.getLogger(StudioPreferences.class.getName())
              .log(System.Logger.Level.WARNING, "Could not save Studio preferences", failure);
          return null;
        });
  }

  /// Whether the builder has orbited or zoomed a 3D view, on any site. Until then the view shows
  /// how, since neither move is found by trying; after it the hint would only be in the way.
  public boolean viewControlsUsed() {
    return state.viewControlsUsed();
  }

  /// Remembers that the 3D view's hint has done its work. The view is not kept waiting for the
  /// file: a hint that comes back once after a failed write costs nothing.
  public void markViewControlsUsed() {
    if (state.viewControlsUsed()) return;
    queueChange(StoredPreferences::withViewControlsUsed, false, false)
        .exceptionallyAsync(failure -> {
          System.getLogger(StudioPreferences.class.getName())
              .log(System.Logger.Level.WARNING, "Could not save Studio preferences", failure);
          return null;
        });
  }

  /// An ACP command line, with quoted arguments but without shell expansion.
  public Optional<String> agentCommand() {
    return Optional.ofNullable(state.agentCommand());
  }

  /// Saves a command line for any ACP agent; null clears it and restores discovery.
  public void setAgentCommand(@Nullable String command) throws IOException {
    if (command != null && command.isBlank())
      throw new IllegalArgumentException("agent command must not be blank");
    change(stored -> stored.withAgentCommand(command));
  }

  /// What the builder last chose for one option of an agent, such as its model, newest first and at
  /// most [#MAX_AGENT_CHOICES] values. The agent is the key Studio keeps its choices under, which
  /// is its resolved command. A key an earlier version wrote, the agent's display name, matches no
  /// command, so those choices are no longer offered.
  public List<String> agentChoices(String agent, String option) {
    return state.agentChoices().getOrDefault(new AgentOption(agent, option), List.of());
  }

  /// Remembers a choice, so the next session can offer it again. It is not worth keeping the
  /// builder waiting for the file: a choice that is not saved is chosen once more.
  public void rememberAgentChoice(String agent, String option, String value) {
    var key = new AgentOption(agent, option);
    queueChange(
            stored -> {
              var choices = new ArrayList<String>();
              choices.add(value);
              for (var earlier : stored.agentChoices().getOrDefault(key, List.of()))
                if (choices.size() < MAX_AGENT_CHOICES && !earlier.equals(value))
                  choices.add(earlier);
              // The options that were chosen most lately are kept.
              var all = new LinkedHashMap<>(stored.agentChoices());
              all.remove(key);
              all.put(key, List.copyOf(choices));
              while (all.size() > MAX_AGENT_OPTIONS) all.remove(all.keySet().iterator().next());
              return stored.withAgentChoices(all);
            },
            false,
            false)
        .exceptionallyAsync(failure -> {
          System.getLogger(StudioPreferences.class.getName())
              .log(System.Logger.Level.WARNING, "Could not save Studio preferences", failure);
          return null;
        });
  }

  /// Returns the selected engine server, if one has been selected.
  public Optional<ServerSelection> serverSelection() {
    return Optional.ofNullable(state.serverSelection());
  }

  /// Saves the configuration file path and engine server name for the selected server.
  public void setServerSelection(Path configuration, String serverName) throws IOException {
    if (configuration == null) {
      throw new IllegalArgumentException("configuration must not be null");
    }
    if (!ServerConfiguration.validName(serverName)) {
      throw new IllegalArgumentException("serverName must be a valid engine server name");
    }
    var selection = new ServerSelection(configuration.toAbsolutePath().normalize(), serverName);
    change(stored -> stored.withServerSelection(selection));
  }

  /// Clears the selected engine server.
  public void clearServerSelection() throws IOException {
    change(stored -> stored.withServerSelection(null));
  }

  /// The chosen `ae` executable. An older preference can name its folder until it first resolves.
  public Optional<Path> enginePath() {
    return Optional.ofNullable(state.enginePath());
  }

  /// Remembers the engine; null forgets it.
  public void setEnginePath(@Nullable Path engine) throws IOException {
    var normalized = engine == null ? null : normalize(engine);
    change(stored -> stored.withEnginePath(normalized));
  }

  /// Remembers the engine immediately and reports when the disk write finishes.
  public CompletableFuture<Void> setEnginePathObserved(@Nullable Path engine) {
    var normalized = engine == null ? null : normalize(engine);
    return queueChange(stored -> stored.withEnginePath(normalized), false, false);
  }

  /// What the user has said about running the Engine for a site, which may load its locked
  /// components.
  public enum SiteTrust {
    /// Nobody has been asked.
    UNASKED,
    /// The user chose to run the Engine for this site.
    TRUSTED,
    /// The user was asked and chose not to.
    DECLINED
  }

  /// The stored files Studio last set the language service to use for a site. Either may be null.
  ///
  /// @param snapshot the digest of the snapshot or manifest
  /// @param registry the digest of the registry dump
  public record SiteContext(@Nullable String snapshot, @Nullable String registry) {
    private boolean empty() {
      return snapshot == null && registry == null;
    }
  }

  /// What is known about a site, keyed by its real path.
  private record SiteSettings(SiteTrust trust, SiteContext context, boolean sourceSoftWrap) {
    private boolean empty() {
      return trust == SiteTrust.UNASKED && context.empty() && !sourceSoftWrap;
    }
  }

  /// Whether the user has trusted a site, declined to, or not been asked.
  public SiteTrust siteTrust(Path site) {
    var settings = state.sites().get(normalize(site));
    return settings == null ? SiteTrust.UNASKED : settings.trust();
  }

  /// Records the answer to the question of running the Engine for a site.
  public void setSiteTrust(Path site, boolean trusted) throws IOException {
    change(siteTrustEdit(site, trusted ? SiteTrust.TRUSTED : SiteTrust.DECLINED));
  }

  /// Records the trust choice immediately and reports when the disk write finishes.
  public CompletableFuture<Void> setSiteTrustObserved(Path site, boolean trusted) {
    return queueChange(
        siteTrustEdit(site, trusted ? SiteTrust.TRUSTED : SiteTrust.DECLINED), false, false);
  }

  /// Forgets the answer, so the site is asked about again the next time it opens.
  public void forgetSiteTrust(Path site) throws IOException {
    change(siteTrustEdit(site, SiteTrust.UNASKED));
  }

  /// Forgets the trust choice immediately and reports when the disk write finishes.
  public CompletableFuture<Void> forgetSiteTrustObserved(Path site) {
    return queueChange(siteTrustEdit(site, SiteTrust.UNASKED), false, false);
  }

  private static UnaryOperator<StoredPreferences> siteTrustEdit(Path site, SiteTrust trust) {
    return siteEdit(
        site, current -> new SiteSettings(trust, current.context(), current.sourceSoftWrap()));
  }

  /// The stored files last chosen for a site, if any were.
  public Optional<SiteContext> siteContext(Path site) {
    var settings = state.sites().get(normalize(site));
    return settings == null || settings.context().empty()
        ? Optional.empty()
        : Optional.of(settings.context());
  }

  /// Remembers the stored files chosen for a site. A null digest forgets that input.
  ///
  /// @throws IllegalArgumentException if a digest is not 64 lower-case hexadecimal digits
  public void setSiteContext(Path site, @Nullable String snapshot, @Nullable String registry)
      throws IOException {
    change(siteContextEdit(site, snapshot, registry));
  }

  /// Remembers the selection immediately and reports when the disk write finishes.
  public CompletableFuture<Void> setSiteContextObserved(
      Path site, @Nullable String snapshot, @Nullable String registry) {
    return queueChange(siteContextEdit(site, snapshot, registry), false, false);
  }

  private static UnaryOperator<StoredPreferences> siteContextEdit(
      Path site, @Nullable String snapshot, @Nullable String registry) {
    if ((snapshot != null && !DIGEST.matcher(snapshot).matches())
        || (registry != null && !DIGEST.matcher(registry).matches())) {
      throw new IllegalArgumentException("A stored file is named by its 64-digit digest.");
    }
    var selection = new SiteContext(snapshot, registry);
    return siteEdit(
        site, current -> new SiteSettings(current.trust(), selection, current.sourceSoftWrap()));
  }

  private static UnaryOperator<StoredPreferences> siteEdit(
      Path site, UnaryOperator<SiteSettings> edit) {
    var key = normalize(site);
    return stored -> {
      var current = stored.sites().get(key);
      if (current == null)
        current = new SiteSettings(SiteTrust.UNASKED, new SiteContext(null, null), false);
      var updated = edit.apply(current);
      if (updated.equals(current)) return stored;
      // Keep the most recently changed entries.
      var sites = new LinkedHashMap<>(stored.sites());
      sites.remove(key);
      if (!updated.empty()) sites.put(key, updated);
      while (sites.size() > MAX_SITE_SETTINGS) sites.remove(sites.keySet().iterator().next());
      return stored.withSites(sites);
    };
  }

  /// Retries saving the latest preferences, without replaying an older selection.
  public CompletableFuture<Void> retryPersist() {
    return queueChange(UnaryOperator.identity(), false, true);
  }

  private void publish(StoredPreferences next) {
    var previous = state;
    state = next;
    if (!sidebarListeners.isEmpty() && !previous.labels().equals(next.labels()))
      SwingUtilities.invokeLater(() -> sidebarListeners.forEach(Runnable::run));
    if (!recentSiteListeners.isEmpty() && !previous.recentSites().equals(next.recentSites())) {
      SwingUtilities.invokeLater(() -> recentSiteListeners.forEach(Runnable::run));
    }
  }

  private CompletableFuture<Void> queueChange(
      UnaryOperator<StoredPreferences> edit, boolean revertOnFailure, boolean force) {
    synchronized (updates) {
      var previous = state;
      var updated = edit.apply(previous);
      if (updated == previous && !loading && !force) {
        return CompletableFuture.completedFuture(null);
      }
      publish(updated);
      if (loading && !force) duringLoad.add(edit);
      var written = new CompletableFuture<Void>();
      PENDING_WRITES.add(written);
      try {
        writer.execute(() -> {
          try {
            writeLatest(
                written,
                () -> {
                  if (!revertOnFailure) return;
                  synchronized (updates) {
                    if (state == updated) publish(previous);
                  }
                });
          } finally {
            PENDING_WRITES.remove(written);
          }
        });
      } catch (RuntimeException rejected) {
        PENDING_WRITES.remove(written);
        throw rejected;
      }
      return written;
    }
  }

  private void change(UnaryOperator<StoredPreferences> edit) throws IOException {
    boolean onEdt = SwingUtilities.isEventDispatchThread();
    var written = queueChange(edit, !onEdt, false);
    if (onEdt) {
      written.exceptionallyAsync(failure -> {
        System.getLogger(StudioPreferences.class.getName())
            .log(System.Logger.Level.WARNING, "Could not save Studio preferences", failure);
        return null;
      });
    } else {
      try {
        written.get();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException("Studio preferences write interrupted", interrupted);
      } catch (ExecutionException failure) {
        if (failure.getCause() instanceof IOException io) throw io;
        throw new IOException("Could not save Studio preferences", failure.getCause());
      }
    }
  }

  private void writeLatest(CompletableFuture<Void> written, Runnable revert) {
    var snapshot = state;
    try {
      persist(snapshot);
      written.complete(null);
    } catch (IOException | RuntimeException failure) {
      revert.run();
      written.completeExceptionally(failure);
    }
  }

  private void persist(StoredPreferences stored) throws IOException {
    var properties = new Properties();
    properties.setProperty("version", FORMAT_VERSION);
    writeRecentSites(properties, stored.recentSites());
    writeApplicationSettings(properties, stored);
    writeStartup(properties, stored.startup());
    writeSiteSettings(properties, stored.sites());

    var parent = file.getParent();
    if (parent == null) {
      throw new IOException("Preferences file has no parent directory: " + file);
    }
    Files.createDirectories(parent);
    var temporary = Files.createTempFile(parent, file.getFileName().toString(), ".tmp");
    try {
      try (OutputStream output = Files.newOutputStream(temporary)) {
        properties.store(output, "Assembly Studio preferences");
      }
      DurableFiles.force(temporary);
      try {
        DurableFiles.replace(temporary, file);
      } catch (AtomicMoveNotSupportedException exception) {
        throw new IOException(
            "Atomic preference replacement is not supported for " + file, exception);
      }
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  private static void writeRecentSites(Properties properties, List<RecentSite> sites) {
    if (sites.size() > MAX_RECENT_SITES) {
      throw new IllegalArgumentException("recent sites must not exceed " + MAX_RECENT_SITES);
    }
    properties.setProperty("recent.count", Integer.toString(sites.size()));
    for (int index = 0; index < sites.size(); index++) {
      var recent = sites.get(index);
      var key = "recent." + index;
      properties.setProperty(key, recent.path().toString());
      if (recent.lastOpened() != null) {
        properties.setProperty(key + ".opened", recent.lastOpened().toString());
      }
      if (recent.demo()) properties.setProperty(key + ".demo", "true");
    }
  }

  private static void writeApplicationSettings(Properties properties, StoredPreferences stored) {
    if (stored.selectedTheme() != null) {
      properties.setProperty("theme", stored.selectedTheme());
    }
    var selection = stored.serverSelection();
    if (selection != null) {
      properties.setProperty("server.configuration", selection.configuration().toString());
      properties.setProperty("server.name", selection.serverName());
    }
    if (stored.enginePath() != null) {
      properties.setProperty("engine.path", stored.enginePath().toString());
    }
    if (stored.agentCommand() != null)
      properties.setProperty("agent.command", stored.agentCommand());
    writeAgentChoices(properties, stored.agentChoices());
    if (stored.viewControlsUsed()) properties.setProperty("hint.view-controls-used", "true");
    if (!stored.labels().workspace()) properties.setProperty("labels.workspace", "false");
    if (!stored.labels().preview()) properties.setProperty("labels.preview", "false");
    if (stored.showCommands()) properties.setProperty("confirmation.show-commands", "true");
    if (stored.reduceMotion()) properties.setProperty("appearance.reduce-motion", "true");
    if (stored.skipSolvePreview()) properties.setProperty("solve.skip-preview", "true");
  }

  private static void writeAgentChoices(
      Properties properties, Map<AgentOption, List<String>> choices) {
    properties.setProperty("agent.choice.count", Integer.toString(choices.size()));
    int index = 0;
    for (var entry : choices.entrySet()) {
      var prefix = "agent.choice." + index++;
      properties.setProperty(prefix + ".agent", entry.getKey().agent());
      properties.setProperty(prefix + ".option", entry.getKey().option());
      var values = entry.getValue();
      for (int at = 0; at < values.size(); at++)
        properties.setProperty(prefix + "." + at, values.get(at));
    }
  }

  /// A choice that cannot be read costs only itself, as the rest of the preferences stay usable.
  private static Map<AgentOption, List<String>> readAgentChoices(Properties properties) {
    var choices = new LinkedHashMap<AgentOption, List<String>>();
    int count = 0;
    try {
      count = Integer.parseInt(properties.getProperty("agent.choice.count", "0"));
    } catch (NumberFormatException unreadable) {
      return choices;
    }
    for (int index = 0; index < Math.min(count, MAX_AGENT_OPTIONS); index++) {
      var prefix = "agent.choice." + index;
      var agent = properties.getProperty(prefix + ".agent");
      var option = properties.getProperty(prefix + ".option");
      var values = new ArrayList<String>();
      for (int at = 0; at < MAX_AGENT_CHOICES; at++) {
        var value = properties.getProperty(prefix + "." + at);
        if (value != null && !value.isEmpty() && !values.contains(value)) values.add(value);
      }
      if (agent != null && option != null && !values.isEmpty())
        choices.put(new AgentOption(agent, option), List.copyOf(values));
    }
    return choices;
  }

  private static void writeStartup(Properties properties, Startup startup) {
    if (!startup.reopen()) properties.setProperty("startup.reopen-sites", "false");
    properties.setProperty("startup.count", Integer.toString(startup.sites().size()));
    for (int i = 0; i < startup.sites().size(); i++) {
      var site = startup.sites().get(i);
      var prefix = "startup." + i;
      properties.setProperty(prefix, site.path().toString());
      if (site.demo()) properties.setProperty(prefix + ".demo", "true");
    }
  }

  private static void writeSiteSettings(Properties properties, Map<Path, SiteSettings> sites) {
    properties.setProperty("site.count", Integer.toString(sites.size()));
    int index = 0;
    for (var entry : sites.entrySet()) {
      var prefix = "site." + index++ + ".";
      var settings = entry.getValue();
      properties.setProperty(prefix + "path", entry.getKey().toString());
      if (settings.trust() != SiteTrust.UNASKED) {
        properties.setProperty(
            prefix + "trust", settings.trust() == SiteTrust.TRUSTED ? "trusted" : "declined");
      }
      if (settings.context().snapshot() != null) {
        properties.setProperty(prefix + "snapshot", settings.context().snapshot());
      }
      if (settings.context().registry() != null) {
        properties.setProperty(prefix + "registry", settings.context().registry());
      }
      if (settings.sourceSoftWrap()) properties.setProperty(prefix + "soft-wrap", "true");
    }
  }

  private static StoredPreferences read(Path file) {
    if (!Files.isRegularFile(file)) {
      return StoredPreferences.empty();
    }
    var properties = new Properties();
    try (InputStream input = Files.newInputStream(file)) {
      properties.load(input);
      if (!FORMAT_VERSION.equals(properties.getProperty("version"))) {
        return StoredPreferences.empty();
      }
      var sites = readRecentSites(properties);
      var theme = properties.getProperty("theme");
      return new StoredPreferences(
          sites,
          theme == null || theme.isBlank() ? null : theme,
          readServerSelection(properties),
          enginePath(properties),
          readSites(properties),
          properties.getProperty("agent.command"),
          readAgentChoices(properties),
          readStartup(properties),
          "true".equals(properties.getProperty("hint.view-controls-used")),
          new SidebarLabels(
              !"false".equals(properties.getProperty("labels.workspace")),
              !"false".equals(properties.getProperty("labels.preview"))),
          "true".equals(properties.getProperty("confirmation.show-commands")),
          "true".equals(properties.getProperty("appearance.reduce-motion")),
          "true".equals(properties.getProperty("solve.skip-preview")));
    } catch (IOException | IllegalArgumentException exception) {
      return StoredPreferences.empty();
    }
  }

  /// The base format requires a recent site count and absolute paths. Optional settings such as the
  /// last server selection can be recovered independently.
  private static List<RecentSite> readRecentSites(Properties properties) {
    int count = Integer.parseInt(properties.getProperty("recent.count"));
    if (count < 0 || count > MAX_RECENT_SITES)
      throw new IllegalArgumentException("Invalid recent site count: " + count);
    var sites = new LinkedHashMap<Path, RecentSite>();
    for (int index = 0; index < count; index++) {
      var key = "recent." + index;
      var path = absolute(properties.getProperty(key));
      if (path == null) throw new IllegalArgumentException("Invalid recent site path: " + key);
      sites.putIfAbsent(
          path,
          new RecentSite(
              path,
              openedAt(properties.getProperty(key + ".opened")),
              "true".equals(properties.getProperty(key + ".demo"))));
    }
    return List.copyOf(sites.values());
  }

  private static @Nullable ServerSelection readServerSelection(Properties properties) {
    var name = properties.getProperty("server.name");
    if (!ServerConfiguration.validName(name)) return null;
    var path = absolute(properties.getProperty("server.configuration"));
    return path == null ? null : new ServerSelection(path, name);
  }

  private static Startup readStartup(Properties properties) {
    boolean reopen = !"false".equals(properties.getProperty("startup.reopen-sites"));
    int count;
    try {
      count = Integer.parseInt(properties.getProperty("startup.count", "0"));
    } catch (NumberFormatException malformed) {
      return new Startup(reopen, List.of());
    }
    var sites = new ArrayList<RecentSite>();
    for (int i = 0; i < Math.min(count, MAX_RECENT_SITES); i++) {
      var key = "startup." + i;
      var path = absolute(properties.getProperty(key));
      if (path != null)
        sites.add(new RecentSite(path, null, "true".equals(properties.getProperty(key + ".demo"))));
    }
    return new Startup(reopen, List.copyOf(sites));
  }

  private static @Nullable Instant openedAt(@Nullable String value) {
    if (value == null) return null;
    try {
      return Instant.parse(value);
    } catch (DateTimeParseException malformed) {
      return null;
    }
  }

  /// Reads the per-site entries, leaving out any that is malformed rather than all of them.
  private static Map<Path, SiteSettings> readSites(Properties properties) {
    var sites = new LinkedHashMap<Path, SiteSettings>();
    int count;
    try {
      count = Integer.parseInt(properties.getProperty("site.count", "0"));
    } catch (NumberFormatException malformed) {
      return Map.of();
    }
    for (int index = 0; index < Math.min(count, MAX_SITE_SETTINGS); index++) {
      var prefix = "site." + index + ".";
      var path = absolute(properties.getProperty(prefix + "path"));
      if (path == null) {
        continue;
      }
      var trust =
          switch (String.valueOf(properties.getProperty(prefix + "trust"))) {
            case "trusted" -> SiteTrust.TRUSTED;
            case "declined" -> SiteTrust.DECLINED;
            default -> SiteTrust.UNASKED;
          };
      var settings =
          new SiteSettings(
              trust,
              new SiteContext(
                  digest(properties.getProperty(prefix + "snapshot")),
                  digest(properties.getProperty(prefix + "registry"))),
              "true".equals(properties.getProperty(prefix + "soft-wrap")));
      if (!settings.empty()) {
        sites.put(path, settings);
      }
    }
    return sites;
  }

  /// Older installations remembered the folder holding `ae`. Read it only when the new key is
  /// absent, so a cleared or invalid new choice does not resurrect an old engine.
  private static @Nullable Path enginePath(Properties properties) {
    return absolute(properties.getProperty("engine.path", properties.getProperty("runtime.last")));
  }

  private static @Nullable String digest(@Nullable String value) {
    return value != null && DIGEST.matcher(value).matches() ? value : null;
  }

  private static @Nullable Path absolute(@Nullable String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      var path = Path.of(value);
      return path.isAbsolute() ? path.normalize() : null;
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  private static Path normalize(Path site) {
    if (site == null) {
      throw new IllegalArgumentException("site must not be null");
    }
    return site.toAbsolutePath().normalize();
  }

  /// An option of an agent, which is what a remembered choice belongs to.
  private record AgentOption(String agent, String option) {}

  /// A persisted server choice containing no server credentials or configuration contents.
  public record ServerSelection(Path configuration, String serverName) {}

  /// The mode and moment of a successful open. Dates are unknown in older preferences.
  public record RecentSite(Path path, @Nullable Instant lastOpened, boolean demo) {}

  private record Startup(boolean reopen, List<RecentSite> sites) {}

  private record StoredPreferences(
      List<RecentSite> recentSites,
      @Nullable String selectedTheme,
      @Nullable ServerSelection serverSelection,
      @Nullable Path enginePath,
      Map<Path, SiteSettings> sites,
      @Nullable String agentCommand,
      Map<AgentOption, List<String>> agentChoices,
      Startup startup,
      boolean viewControlsUsed,
      SidebarLabels labels,
      boolean showCommands,
      boolean reduceMotion,
      boolean skipSolvePreview) {
    private StoredPreferences {
      sites = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(sites));
      agentChoices = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(agentChoices));
    }

    private static StoredPreferences empty() {
      return new StoredPreferences(
          List.of(),
          null,
          null,
          null,
          Map.of(),
          null,
          Map.of(),
          new Startup(true, List.of()),
          false,
          new SidebarLabels(false, true),
          false,
          false,
          false);
    }

    private StoredPreferences withLabels(SidebarLabels updated) {
      return new StoredPreferences(
          recentSites,
          selectedTheme,
          serverSelection,
          enginePath,
          sites,
          agentCommand,
          agentChoices,
          startup,
          viewControlsUsed,
          updated,
          showCommands,
          reduceMotion,
          skipSolvePreview);
    }

    private StoredPreferences withRecentSites(List<RecentSite> updated) {
      return new StoredPreferences(
          updated,
          selectedTheme,
          serverSelection,
          enginePath,
          sites,
          agentCommand,
          agentChoices,
          startup,
          viewControlsUsed,
          labels,
          showCommands,
          reduceMotion,
          skipSolvePreview);
    }

    private StoredPreferences withSelectedTheme(@Nullable String updated) {
      return new StoredPreferences(
          recentSites,
          updated,
          serverSelection,
          enginePath,
          sites,
          agentCommand,
          agentChoices,
          startup,
          viewControlsUsed,
          labels,
          showCommands,
          reduceMotion,
          skipSolvePreview);
    }

    private StoredPreferences withServerSelection(@Nullable ServerSelection updated) {
      return new StoredPreferences(
          recentSites,
          selectedTheme,
          updated,
          enginePath,
          sites,
          agentCommand,
          agentChoices,
          startup,
          viewControlsUsed,
          labels,
          showCommands,
          reduceMotion,
          skipSolvePreview);
    }

    private StoredPreferences withEnginePath(@Nullable Path updated) {
      return new StoredPreferences(
          recentSites,
          selectedTheme,
          serverSelection,
          updated,
          sites,
          agentCommand,
          agentChoices,
          startup,
          viewControlsUsed,
          labels,
          showCommands,
          reduceMotion,
          skipSolvePreview);
    }

    private StoredPreferences withSites(Map<Path, SiteSettings> updated) {
      return new StoredPreferences(
          recentSites,
          selectedTheme,
          serverSelection,
          enginePath,
          updated,
          agentCommand,
          agentChoices,
          startup,
          viewControlsUsed,
          labels,
          showCommands,
          reduceMotion,
          skipSolvePreview);
    }

    private StoredPreferences withAgentCommand(@Nullable String updated) {
      return new StoredPreferences(
          recentSites,
          selectedTheme,
          serverSelection,
          enginePath,
          sites,
          updated,
          agentChoices,
          startup,
          viewControlsUsed,
          labels,
          showCommands,
          reduceMotion,
          skipSolvePreview);
    }

    private StoredPreferences withStartup(Startup updated) {
      return new StoredPreferences(
          recentSites,
          selectedTheme,
          serverSelection,
          enginePath,
          sites,
          agentCommand,
          agentChoices,
          updated,
          viewControlsUsed,
          labels,
          showCommands,
          reduceMotion,
          skipSolvePreview);
    }

    private StoredPreferences withAgentChoices(Map<AgentOption, List<String>> updated) {
      return new StoredPreferences(
          recentSites,
          selectedTheme,
          serverSelection,
          enginePath,
          sites,
          agentCommand,
          updated,
          startup,
          viewControlsUsed,
          labels,
          showCommands,
          reduceMotion,
          skipSolvePreview);
    }

    private StoredPreferences withViewControlsUsed() {
      return viewControlsUsed
          ? this
          : new StoredPreferences(
              recentSites,
              selectedTheme,
              serverSelection,
              enginePath,
              sites,
              agentCommand,
              agentChoices,
              startup,
              true,
              labels,
              showCommands,
              reduceMotion,
              skipSolvePreview);
    }

    private StoredPreferences withShowCommands(boolean updated) {
      return new StoredPreferences(
          recentSites,
          selectedTheme,
          serverSelection,
          enginePath,
          sites,
          agentCommand,
          agentChoices,
          startup,
          viewControlsUsed,
          labels,
          updated,
          reduceMotion,
          skipSolvePreview);
    }

    private StoredPreferences withReduceMotion(boolean updated) {
      return new StoredPreferences(
          recentSites,
          selectedTheme,
          serverSelection,
          enginePath,
          sites,
          agentCommand,
          agentChoices,
          startup,
          viewControlsUsed,
          labels,
          showCommands,
          updated,
          skipSolvePreview);
    }

    private StoredPreferences withSkipSolvePreview(boolean updated) {
      return new StoredPreferences(
          recentSites,
          selectedTheme,
          serverSelection,
          enginePath,
          sites,
          agentCommand,
          agentChoices,
          startup,
          viewControlsUsed,
          labels,
          showCommands,
          reduceMotion,
          updated);
    }
  }
}
