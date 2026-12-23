package org.assemblyengine.studio.proposal;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;

/// A complete offer bound to the component that actually started this job, not the id claimed in
/// its document change. All filesystem operations use these checked, site-relative paths.
public record SolverOffer(
    String job,
    Path store,
    String capture,
    Artifact solved,
    List<Artifact> companions,
    Path design,
    String designFingerprint,
    Long version,
    String previousFingerprint,
    String storeDesignFingerprint,
    String storeSolutionFingerprint) {
  public record Artifact(Path from, Path to, String fingerprint) {}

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

  /// The offer has a change Studio cannot accept yet. The message names it and is for the builder
  /// as it stands, since solving again would offer the same.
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
  public record Request(
      String job, String component, JobClient.Binding binding, JobClient.Result result) {
    void supported() throws IOException {
      require(result != null, "Studio can’t read the whole job result. No files were changed.");
      require(
          result.outcome() == JobClient.Outcome.DONE
              && result.refused().isEmpty()
              && result.edit().isPresent(),
          "This result is not for the requested solve.");
      var refused = result.edit().get().unsupported();
      if (refused.isPresent()) throw new Unsupported(refused.get());
      var changes = result.edit().get().changes();
      require(
          (changes.size() == 1
                  || changes.size() == 2 && changes.get(1) instanceof WorkspaceEdit.SolverStore)
              && changes.getFirst() instanceof WorkspaceEdit.SolvedFile,
          "Studio can’t save this result as one change.");
    }

    SolverOffer bind(Path site) throws IOException {
      return bound(site, this);
    }
  }

  public static SolverOffer decode(
      Path site, String job, String component, JobClient.Binding binding, JobClient.Result result)
      throws IOException {
    var request = new Request(job, component, binding, result);
    request.supported();
    return request.bind(site);
  }

  private static SolverOffer bound(Path site, Request request) throws IOException {
    var binding = request.binding();
    var component = request.component();
    var job = request.job();
    var result = request.result();
    require(
        job.equals(result.job()) && job.matches("[0-9a-f]{64}"),
        "The files belong to a different solve. Solve again.");
    require(
        binding != null && component != null,
        "Studio no longer has the element for this solve. Solve again.");
    var changes = result.edit().orElseThrow().changes();
    var op = (WorkspaceEdit.SolvedFile) changes.getFirst();
    var paths = JobPaths.at(site, job);
    var solved =
        new Artifact(
            paths.relative(op.oldUri()), paths.relative(op.newUri()), op.solutionFingerprint());
    var design = paths.relative(op.designUri());
    validateSolution(paths, binding, op, solved, design);

    var store = changes.size() == 2 ? (WorkspaceEdit.SolverStore) changes.get(1) : null;
    var files = store == null ? List.<Artifact>of() : bindStore(paths, binding, component, store);
    validateStagedFiles(result, solved, files);
    return new SolverOffer(
        job,
        store == null ? null : Path.of(store.directory()),
        store == null ? null : store.fingerprint(),
        solved,
        files,
        design,
        op.designFingerprint(),
        op.version(),
        op.previousFingerprint(),
        store == null ? null : store.designFingerprint(),
        store == null ? null : store.solutionFingerprint());
  }

  private static void validateSolution(
      JobPaths paths,
      JobClient.Binding binding,
      WorkspaceEdit.SolvedFile op,
      Artifact solved,
      Path design)
      throws IOException {
    var slot = DATA.matcher(solved.to().toString());
    require(
        solved.from().equals(paths.directory().resolve("solution"))
            && slot.matches()
            && binding.element().equals(slot.group(1))
            && binding.solvedMembers().contains(slot.group(2))
            && designPath(design)
            && design.equals(Path.of(binding.path())),
        "The result names a different element, member or design file. Solve again.");
    require(
        HASH.matcher(op.solutionFingerprint()).matches()
            && HASH.matcher(op.designFingerprint()).matches()
            && (op.previousFingerprint() == null
                || HASH.matcher(op.previousFingerprint()).matches()),
        "The result has an invalid file fingerprint.");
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

  private static void validateStagedFiles(
      JobClient.Result result, Artifact solved, List<Artifact> files) throws IOException {
    var sources = new TreeSet<String>();
    sources.add(solved.from().toString());
    for (var file : files) sources.add(file.from().toString());
    require(
        files.size() <= 1024 && result.files().equals(List.copyOf(sources)),
        "The staged files do not match the solve result.");
  }

  // The engine resolves the site root while Studio may still hold the alias it opened.
  private record JobPaths(Path alias, Path real, Path directory) {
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
