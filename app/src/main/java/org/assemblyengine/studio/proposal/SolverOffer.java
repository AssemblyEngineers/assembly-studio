package org.assemblyengine.studio.proposal;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.jspecify.annotations.Nullable;

/// A complete offer bound to the component that actually started this job, not the id claimed in
/// its document change. All filesystem operations use these checked, site-relative paths.
///
/// @param solved the solved files, the first member's first, none for a survey
/// @param companions the store files of a solve
/// @param data the new data files of a survey
/// @param edits the design files the offer edits or creates
/// @param design the design file of the solved element, or null for a survey
public record SolverOffer(
    String job,
    @Nullable Path store,
    @Nullable String capture,
    List<Solved> solved,
    List<Artifact> companions,
    List<Artifact> data,
    List<DesignEdit> edits,
    @Nullable Path design,
    @Nullable String designFingerprint,
    @Nullable Long version,
    @Nullable String storeDesignFingerprint,
    @Nullable String storeSolutionFingerprint) {
  public record Artifact(Path from, Path to, String fingerprint) {}

  /// One solved file and the digest of the file it replaces, or null when there is none.
  public record Solved(Artifact file, @Nullable String previousFingerprint) {}

  /// The text edits of one design file.
  ///
  /// @param version the version of the open buffer, or null when the file was not open
  /// @param fingerprint the digest of the text the edits apply to, or null for a file to create
  public record DesignEdit(
      Path file,
      @Nullable Long version,
      @Nullable String fingerprint,
      List<WorkspaceEdit.TextEdit> edits) {
    public DesignEdit {
      edits = List.copyOf(edits);
    }

    public boolean creates() {
      return fingerprint == null;
    }
  }

  /// Every file accepting this offer writes, in the order the offer lists them.
  public List<Path> destinations() {
    var paths = new ArrayList<Path>();
    solved.forEach(file -> paths.add(file.file().to()));
    companions.forEach(file -> paths.add(file.to()));
    data.forEach(file -> paths.add(file.to()));
    edits.forEach(edit -> paths.add(edit.file()));
    return paths;
  }

  static final Pattern ELEMENT = Pattern.compile("[a-z][a-z0-9_]*");
  static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*(?:\\.[a-z0-9_]+)?");
  static final Pattern ROOT = Pattern.compile("data/stores/[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)*");
  static final Pattern HASH = Pattern.compile("sha256:[a-f0-9]{64}");
  static final Pattern DATA = Pattern.compile("data/solved/([a-z][a-z0-9_]*)\\.([a-z][a-z0-9_]*)");

  static final class Invalid extends IOException {
    Invalid(String reason) {
      super(reason);
    }
  }

  /// The offer has a change Studio cannot accept, or breaks the engine's contract. The message is
  /// for the builder as it stands, since another run would offer the same.
  static final class Unsupported extends IOException {
    Unsupported(String reason) {
      super(reason);
    }
  }

  static void require(boolean ok, String why) throws IOException {
    if (!ok) throw new Invalid(why);
  }

  static boolean designPath(Path p) {
    if (p.isAbsolute()
        || !p.normalize().equals(p)
        || p.startsWith("..")
        || p.getName(0).toString().equalsIgnoreCase("data")
        || !p.toString().endsWith(".ae")) return false;
    for (int i = 0; i < p.getNameCount() - 1; i++)
      if (p.getName(i).toString().startsWith(".")) return false;
    return true;
  }

  /// Keep the wire offer until acceptance: recovering the journal and checking its shape must
  /// precede looking up the retained declaration or resolving any of its URIs.
  ///
  /// @param binding the element the solve answers for, or null for a survey
  /// @param survey the survey's name, or null for a solve
  /// @param check the engine and selections that must still be available at acceptance
  public record Request(
      String job,
      @Nullable String component,
      JobClient.@Nullable Binding binding,
      JobClient.@Nullable Result result,
      @Nullable String survey,
      @Nullable Invocation check) {
    public Request(
        String job,
        @Nullable String component,
        JobClient.@Nullable Binding binding,
        JobClient.@Nullable Result result,
        @Nullable String survey) {
      this(job, component, binding, result, survey, null);
    }

    public Request(
        String job,
        @Nullable String component,
        JobClient.@Nullable Binding binding,
        JobClient.@Nullable Result result) {
      this(job, component, binding, result, null);
    }

    void supported() throws IOException {
      var result = this.result;
      if (result == null)
        throw new Invalid("Studio can’t read the whole job result. No files were changed.");
      require(
          result.outcome() == JobClient.Outcome.DONE
              && result.refused().isEmpty()
              && result.edit().isPresent(),
          "This result is not for the requested " + (survey == null ? "solve." : "survey."));
      var edit = result.edit().orElseThrow();
      var refused = edit.unsupported();
      if (refused.isPresent()) throw new Unsupported(refused.get());
      if (!ordered(edit.changes(), survey != null))
        throw new Unsupported(
            "The result lists its changes in an order the engine doesn’t allow, so Studio refused"
                + " all of it. No files changed.");
      if (result.guard().isPresent()) {
        var guard = result.guard().orElseThrow();
        require(
            job.equals(guard.job()) && result.guardedResult() != null,
            "Studio can’t verify this solve condition. Solve again.");
      }
    }

    SolverOffer bind(Path site) throws IOException {
      return bound(site, this);
    }
  }

  /// A solve offers its solved files, then its store if it has one, then design files. A survey
  /// offers its data files and then design files.
  private static boolean ordered(List<WorkspaceEdit.Change> changes, boolean survey) {
    int last = 0, stores = 0;
    for (var change : changes) {
      int rank =
          switch (change) {
            case WorkspaceEdit.SolvedFile ignored -> survey ? -1 : 0;
            case WorkspaceEdit.SolverStore ignored -> survey || stores++ > 0 ? -1 : 1;
            case WorkspaceEdit.DataFile ignored -> survey ? 0 : -1;
            case WorkspaceEdit.DesignFile ignored -> 2;
            case WorkspaceEdit.SolveGuard ignored -> survey || last == 3 ? -1 : 3;
            default -> -1;
          };
      if (rank < last) return false;
      last = rank;
    }
    return !changes.isEmpty() && (survey || changes.getFirst() instanceof WorkspaceEdit.SolvedFile);
  }

  public static SolverOffer decode(
      Path site, String job, String component, JobClient.Binding binding, JobClient.Result result)
      throws IOException {
    return decode(site, new Request(job, component, binding, result));
  }

  public static SolverOffer decode(Path site, Request request) throws IOException {
    request.supported();
    return request.bind(site);
  }

  private static SolverOffer bound(Path site, Request request) throws IOException {
    // Only bind() gets here, after supported() has refused a missing result.
    var result = Objects.requireNonNull(request.result());
    var job = request.job();
    var kind = request.survey() == null ? "solve" : "survey";
    require(
        job.equals(result.job()) && job.matches("[0-9a-f]{64}"),
        "The files belong to a different " + kind + ". Solve again.");
    var changes = result.edit().orElseThrow().changes();
    var paths = JobPaths.at(site, job);
    var edits = ProposedFiles.designEdits(paths, of(changes, WorkspaceEdit.DesignFile.class));
    var offer =
        request.survey() == null
            ? boundSolve(paths, request, changes, edits)
            : boundSurvey(paths, job, of(changes, WorkspaceEdit.DataFile.class), edits);
    ProposedFiles.requireStaged(result, offer);
    return offer;
  }

  private static <T> List<T> of(List<WorkspaceEdit.Change> changes, Class<T> kind) {
    return changes.stream().filter(kind::isInstance).map(kind::cast).toList();
  }

  private static SolverOffer boundSurvey(
      JobPaths paths, String job, List<WorkspaceEdit.DataFile> data, List<DesignEdit> edits)
      throws IOException {
    return new SolverOffer(
        job,
        null,
        null,
        List.of(),
        List.of(),
        ProposedFiles.data(paths, data),
        edits,
        null,
        null,
        null,
        null,
        null);
  }

  private static SolverOffer boundSolve(
      JobPaths paths, Request request, List<WorkspaceEdit.Change> changes, List<DesignEdit> edits)
      throws IOException {
    var binding = request.binding();
    var component = request.component();
    if (binding == null || component == null)
      throw new Invalid("Studio no longer has the element for this solve. Solve again.");
    var files = of(changes, WorkspaceEdit.SolvedFile.class);
    var op = files.getFirst();
    var design = paths.relative(op.designUri());
    var solved = solvedFiles(paths, binding, design, files);
    var store = of(changes, WorkspaceEdit.SolverStore.class).stream().findFirst().orElse(null);
    var companions =
        store == null ? List.<Artifact>of() : bindStore(paths, binding, component, store);
    for (var edit : edits)
      if (edit.file().equals(design)
          && !(Objects.equals(edit.fingerprint(), op.designFingerprint())
              && Objects.equals(edit.version(), op.version())))
        throw new Unsupported(
            "The result edits a different design than it solved. No files changed.");
    return new SolverOffer(
        request.job(),
        store == null ? null : Path.of(store.directory()),
        store == null ? null : store.fingerprint(),
        solved,
        companions,
        List.of(),
        edits,
        design,
        op.designFingerprint(),
        op.version(),
        store == null ? null : store.designFingerprint(),
        store == null ? null : store.solutionFingerprint());
  }

  /// The first member keeps the staged name `solution`, the others add theirs, in name order. All
  /// share the element, the design and its guard.
  private static List<Solved> solvedFiles(
      JobPaths paths, JobClient.Binding binding, Path design, List<WorkspaceEdit.SolvedFile> files)
      throws IOException {
    var solved = new ArrayList<Solved>();
    var members = new HashSet<String>();
    var first = files.getFirst();
    String last = "";
    for (var file : files) {
      var artifact =
          new Artifact(
              paths.relative(file.oldUri()),
              paths.relative(file.newUri()),
              file.solutionFingerprint());
      var member = validateSolution(paths, binding, file, artifact, design, solved.isEmpty());
      require(
          members.add(member)
              && (solved.isEmpty() || member.compareTo(last) > 0)
              && file.designUri().equals(first.designUri())
              && Objects.equals(file.version(), first.version())
              && file.designFingerprint().equals(first.designFingerprint()),
          "The result names a different element, member or design file. Solve again.");
      if (!solved.isEmpty()) last = member;
      solved.add(new Solved(artifact, file.previousFingerprint()));
    }
    return solved;
  }

  /// @return the solved member
  private static String validateSolution(
      JobPaths paths,
      JobClient.Binding binding,
      WorkspaceEdit.SolvedFile op,
      Artifact solved,
      Path design,
      boolean first)
      throws IOException {
    var slot = DATA.matcher(solved.to().toString());
    require(
        slot.matches()
            && binding.element().equals(slot.group(1))
            && binding.solvedMembers().contains(slot.group(2))
            && solved
                .from()
                .equals(paths.directory().resolve(first ? "solution" : "solution." + slot.group(2)))
            && designPath(design)
            && design.equals(Path.of(binding.path())),
        "The result names a different element, member or design file. Solve again.");
    require(
        HASH.matcher(op.solutionFingerprint()).matches()
            && HASH.matcher(op.designFingerprint()).matches()
            && (op.previousFingerprint() == null
                || HASH.matcher(op.previousFingerprint()).matches()),
        "The result has an invalid file fingerprint.");
    return slot.group(2);
  }

  private static List<Artifact> bindStore(
      JobPaths paths, JobClient.Binding binding, String component, WorkspaceEdit.SolverStore store)
      throws IOException {
    require(
        ROOT.matcher(store.directory()).matches()
            && store.directory().equals("data/stores/" + component),
        "These saved files belong to a different component. Solve again.");
    var root = Path.of(store.directory());
    var staged = paths.directory().resolve("store");
    var files = new ArrayList<Artifact>();
    String last = "";
    for (var file : store.files()) {
      var from = paths.relative(file.oldUri());
      var to = paths.relative(file.newUri());
      var name = file.path();
      require(
          writablePath(name, binding.element())
              && to.equals(root.resolve(name))
              && name.compareTo(last) > 0
              && from.equals(staged.resolve(name))
              && HASH.matcher(file.fingerprint()).matches(),
          "A saved file is repeated, out of order, or outside this solve.");
      files.add(new Artifact(from, to, file.fingerprint()));
      last = name;
    }
    if (store.files().size() > 1)
      SitePath.requireNoFileDirectoryCollision(
          store.files().stream().map(WorkspaceEdit.StoreFile::path).toList());
    return List.copyOf(files);
  }

  // The engine resolves the site root while Studio may still hold the alias it opened.
  record JobPaths(Path alias, Path real, Path directory) {
    static JobPaths at(Path site, String job) throws IOException {
      var alias = site.toAbsolutePath().normalize();
      try {
        return new JobPaths(alias, alias.toRealPath(), Path.of(".ae/jobs", job));
      } catch (IOException failure) {
        throw new SitePath.ReadFailure(StoreDisk.ROOT, true, failure);
      }
    }

    Path relative(String uri) throws IOException {
      try {
        var u = URI.create(uri);
        require(
            "file".equals(u.getScheme())
                && !u.isOpaque()
                && u.getRawAuthority() == null
                && !u.getRawPath().matches("(?i).*%(?:2f|5c).*"),
            "The result needs local file paths.");
        // Engine job URIs can include `<site>/./.ae/jobs/…`. Reject empty and parent
        // segments before normalizing the harmless `.` segment.
        var segments = u.getPath().split("/", -1);
        require(
            Arrays.stream(segments).skip(1).noneMatch(s -> s.isEmpty() || s.equals("..")),
            "A result path is outside the site or is not canonical.");
        var p = Path.of(u).normalize();
        var root = p.startsWith(real) ? real : alias;
        require(
            p.isAbsolute() && p.startsWith(root) && !p.equals(root),
            "A result path is outside the site or is not canonical.");
        return root.relativize(p);
      } catch (IllegalArgumentException | FileSystemNotFoundException e) {
        throw new IOException("The result contains an invalid local file path.", e);
      }
    }
  }

  static boolean writablePath(String path, String element) {
    int slash = path.indexOf('/');
    return slash < 0
        ? validName(path)
        : path.substring(0, slash).equals(element) && validName(path.substring(slash + 1));
  }

  static boolean validName(String name) {
    return name.length() <= 128 && NAME.matcher(name).matches();
  }
}
