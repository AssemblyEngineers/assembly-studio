package org.assemblyengine.studio.agent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.studio.agent.AgentProtocol.ConfigOption;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.jspecify.annotations.Nullable;

/// Builds the session policy and filtered process environment for one site.
///
/// The Claude adapter reads [#meta()] from `session/new`. Its rules allow selected local Engine
/// commands, require the builder's permission for `ae plan`, and deny commands such as `apply`,
/// `fetch` and `receipt`. Server access and world changes remain in Studio's separate command
/// workflow, where the builder reviews and confirms the command.
///
/// The policy disables Claude Code settings sources so user and site rules or hooks cannot widen
/// the session's permissions. Every supervised agent receives [#environment()]. Other adapters may
/// ignore the metadata.
public final class AgentPolicy {
  /// Engine commands that change nothing and reach no server, so the agent runs them without
  /// asking. `fmt --check` is the one form of `fmt` that writes nothing.
  static final List<String> QUIET = List.of("check", "explain", "query");

  /// Commands eligible for an exact `--help` allowance. These forms only print help. The help for
  /// `plan` still requires permission, and deny rules also cover help for denied commands.
  static final List<String> HELP =
      List.of("fmt", "fix", "prune", "check", "render", "query", "assets", "index", "explain");

  /// Engine commands reserved for the builder. `info` and `fetch` contact a server, and `component`
  /// can contact the host named by its index. `receipt` can write the inspection record required
  /// for a live apply. Conversion requires Studio to close the original site before it runs.
  static final List<String> REFUSED =
      List.of("apply", "rollback", "fetch", "info", "component", "receipt", "world");

  /// Names a deny rule refuses a command under, whatever folder the program is in: the engine's
  /// `ae`, and the `assembly` name some installs give it.
  private static final List<String> PROGRAMS = List.of("ae", "assembly");

  /// The name the Claude adapter reports for itself. It builds its list of modes from settings
  /// files alone, so it offers auto mode although the `disableAutoMode` this policy sends makes
  /// Claude Code refuse it.
  private static final String CLAUDE_ADAPTER = "@agentclientprotocol/claude-agent-acp";

  /// A path that a Bash rule can name as written: the agent writes it unquoted, and no character in
  /// it is a wildcard of the rule.
  private static final Pattern PLAIN = Pattern.compile("[A-Za-z0-9._/+@%,:=-]+");

  /// Variables of Studio's environment the agent's process gets, by exact name. Each is there for
  /// the agent to start and sign in: who and where the user is, the shell its commands run in,
  /// where temporary files go, how text and times are shown, the proxy, and how Claude Code signs
  /// in. The last one is for the Engine. `ANTHROPIC_*` and `LC_*` pass as well.
  private static final List<String> PASSED =
      List.of(
          "HOME",
          "USER",
          "LOGNAME",
          "SHELL",
          "TMPDIR",
          "LANG",
          "TERM",
          "TZ",
          "HTTP_PROXY",
          "HTTPS_PROXY",
          "NO_PROXY",
          "ALL_PROXY",
          "http_proxy",
          "https_proxy",
          "no_proxy",
          "all_proxy",
          // How Claude Code signs in and where its own files are.
          "CLAUDE_CODE_OAUTH_TOKEN",
          "CLAUDE_CONFIG_DIR",
          // The providers Claude Code can use other than Anthropic's, which it reads as these.
          "CLAUDE_CODE_USE_BEDROCK",
          "CLAUDE_CODE_USE_VERTEX",
          "CLAUDE_CODE_USE_FOUNDRY",
          "CLAUDE_CODE_USE_ANTHROPIC_AWS",
          "CLAUDE_CODE_USE_ANTHROPIC_GOOGLE_CLOUD",
          "CLAUDE_CODE_USE_MANTLE",
          // Certificates a network that inspects its traffic needs Node.js to trust.
          "NODE_EXTRA_CA_CERTS",
          // Turns off the log file of the Engine commands the agent runs.
          "AE_LOG");

  /// Starts each shell command in the site folder. Claude Code stages atomic writes in
  /// `.claude/.cc-writes` under the command's starting directory. Resetting the directory keeps
  /// that staging folder out of a plan even after a command runs `cd` into it.
  static final Map<String, String> SHELL_STAYS =
      Map.of("CLAUDE_BASH_MAINTAIN_PROJECT_WORKING_DIR", "1");

  /// How many remembered site states are looked through for servers files. Studio keeps one per
  /// site opened, so this is far more than a person has.
  private static final int SITE_STATES = 10_000;

  private final Path site;
  private final @Nullable WorldFormat world;
  private final Optional<Path> engine;
  private final List<Path> secrets;
  private final Map<String, String> inherited;
  // The engine's folders the agent's commands may read, or none when [#engineShut] is.
  private final List<Path> engineFolders;
  private final boolean engineShut;
  // The servers files and folders refused to the agent, as the rules and the sandbox name them.
  private final List<Path> refused;

  /// @param site the site folder, which is the agent's working folder
  /// @param engine the `ae` program Studio checks the site with, or null when it has none
  /// @param secrets files and folders that hold server keys, such as [#secrets(StudioPreferences)]
  /// @param inherited Studio's own environment, which only [#environment()] reads from
  public AgentPolicy(
      Path site, @Nullable Path engine, Collection<Path> secrets, Map<String, String> inherited) {
    this(site, engine, secrets, inherited, null);
  }

  AgentPolicy(
      Path site,
      @Nullable Path engine,
      Collection<Path> secrets,
      Map<String, String> inherited,
      @Nullable WorldFormat world) {
    this.site = site.toAbsolutePath().normalize();
    this.world = world;
    if (world != null && !world.root().equals(this.site))
      throw new IllegalArgumentException("World root mismatch");
    this.engine = Optional.ofNullable(engine).map(path -> path.toAbsolutePath().normalize());
    var known = new LinkedHashSet<Path>();
    for (var secret : secrets) known.addAll(real(secret.toAbsolutePath().normalize()));
    this.secrets = List.copyOf(known);
    this.inherited = Map.copyOf(inherited);
    var folders = this.engine.map(AgentPolicy::engineFolders).orElse(List.of());
    this.engineShut = folders.stream().anyMatch(this::holdsWhatIsHidden);
    this.engineFolders = engineShut ? List.of() : folders;
    var open = new ArrayList<Path>(sites());
    open.addAll(engineFolders);
    var hidden = new LinkedHashSet<Path>();
    for (var secret : this.secrets) hidden.addAll(hiddenAround(secret, open, new int[] {0}));
    this.refused = List.copyOf(hidden);
  }

  /// Builds deny paths around directories the sandbox must allow. A Read deny rule also hides the
  /// path in the sandbox, so denying a parent would hide an allowed child, such as an Engine
  /// installation in Studio's preferences directory. Enumerate the other entries down to that
  /// child. The listing covers existing entries only. Known servers files have separate rules.
  private static List<Path> hiddenAround(Path folder, List<Path> open, int[] listed) {
    if (open.stream().noneMatch(path -> path.startsWith(folder) && !path.equals(folder)))
      return open.contains(folder) ? List.of() : List.of(folder);
    var hidden = new ArrayList<Path>();
    try (var entries = Files.list(folder)) {
      for (var entry : (Iterable<Path>) entries::iterator) {
        // Bound the total number of entries visited for this deny path.
        if (++listed[0] > SITE_STATES) break;
        hidden.addAll(hiddenAround(entry, open, listed));
      }
    } catch (IOException | RuntimeException unlisted) {
      // Keep the entries already found. Known servers files still have separate rules.
    }
    return hidden;
  }

  /// The folders the engine reads as it runs: the one that holds its `lib`, found as
  /// [org.assemblyengine.studio.cli.EngineCheck] finds it, which is the program's folder or, for an
  /// install with a `bin` folder, the one above it, and the Java its launcher runs from `jdk`
  /// there. Each as given and where it really is. Studio runs the engine with no `JAVA_HOME`, so an
  /// engine it uses brings its own Java and the agent needs none passed.
  static List<Path> engineFolders(Path program) {
    var folder = program.getParent();
    if (folder == null) return List.of();
    var root =
        folder.getFileName() != null
                && folder.getFileName().toString().equals("bin")
                && folder.getParent() != null
            ? folder.getParent()
            : folder;
    var found = new LinkedHashSet<Path>();
    found.addAll(real(root));
    found.addAll(real(folder));
    // A jdk that is a link to elsewhere is read where it leads.
    for (var java : real(root.resolve("jdk")))
      if (found.stream().noneMatch(java::startsWith)) found.add(java);
    return List.copyOf(found);
  }

  /// Whether letting the agent's commands read `folder` would let them read the home folder,
  /// Studio's preferences or a servers file, which the sandbox hides.
  private boolean holdsWhatIsHidden(Path folder) {
    var hidden = new ArrayList<Path>(secrets);
    for (var home : homes()) hidden.addAll(real(home));
    return hidden.stream().anyMatch(path -> path.startsWith(folder));
  }

  /// The home folders a `~` or `$HOME` in an agent's path can mean: the one in Studio's
  /// environment, which the agent inherits, and the one Java reports. They differ only when Studio
  /// is started oddly, and a path is checked against both.
  List<Path> homes() {
    var homes = new LinkedHashSet<Path>();
    for (var home :
        List.of(inherited.getOrDefault("HOME", ""), System.getProperty("user.home", "")))
      if (!home.isBlank() && Path.of(home).isAbsolute())
        homes.add(Path.of(home).toAbsolutePath().normalize());
    return List.copyOf(homes);
  }

  /// A policy that knows of no servers file.
  public AgentPolicy(Path site, @Nullable Path engine, Map<String, String> inherited) {
    this(site, engine, List.of(), inherited);
  }

  /// The policy for `site` with Studio's own environment.
  public static AgentPolicy of(Path site, @Nullable Path engine, Collection<Path> secrets) {
    return new AgentPolicy(site, engine, secrets, System.getenv());
  }

  /// Use the workspace's selection. A conversion since opening requires a fresh session.
  public static AgentPolicy forSession(
      Path site, @Nullable Path engine, Collection<Path> secrets, @Nullable WorldFormat world)
      throws IOException {
    if (world == null) NewerWorld.requireOlderForm(site);
    else world.checkCurrent();
    return new AgentPolicy(site, engine, secrets, System.getenv(), world);
  }

  @Nullable WorldFormat world() {
    return world;
  }

  /// The policy for `site` with Studio's own environment, knowing of no servers file.
  public static AgentPolicy of(Path site, @Nullable Path engine) {
    return of(site, engine, List.of());
  }

  /// Every servers file Studio knows of, and the folder of its preferences, which holds the shared
  /// one. A servers file holds the keys of the servers in it, which the agent must never read or
  /// show: the file chosen in the Servers window, `servers.json` in the preferences folder, and the
  /// file each site remembers. Reads the disk: call it off the event dispatch thread.
  public static List<Path> secrets(StudioPreferences preferences) {
    var found = new LinkedHashSet<Path>();
    found.add(preferences.directory());
    found.add(preferences.directory().resolve("servers.json"));
    preferences.serverSelection().ifPresent(selection -> found.add(selection.configuration()));
    try (var folders = Files.list(preferences.siteStatesDirectory())) {
      folders
          .limit(SITE_STATES)
          .forEach(folder -> remembered(folder.resolve("state.json")).ifPresent(found::add));
    } catch (IOException | RuntimeException none) {
      // No site has remembered a servers file yet.
    }
    return List.copyOf(found);
  }

  /// The servers file a site's remembered state names, read as
  /// [org.assemblyengine.studio.settings.SiteStateStore] reads it.
  private static Optional<Path> remembered(Path state) {
    try {
      if (!Files.isRegularFile(state) || Files.size(state) > 1024 * 1024) return Optional.empty();
      if (Json.read(state) instanceof Map<?, ?> top
          && top.get("serversFile") instanceof String text
          && !text.isBlank()) {
        var path = Path.of(text);
        if (path.isAbsolute()) return Optional.of(path.normalize());
      }
    } catch (IOException | RuntimeException unreadable) {
      // A state Studio can't read names no file Studio would use.
    }
    return Optional.empty();
  }

  public Path site() {
    return site;
  }

  public Optional<Path> engine() {
    return engine;
  }

  /// The servers files and folders the agent is refused, each as given and where it really is.
  public List<Path> secrets() {
    return secrets;
  }

  /// Whether an Engine directory contains a protected path. This withholds the Engine directory
  /// allowances and disables the rules for running quiet commands without asking.
  public boolean engineShut() {
    return engineShut;
  }

  /// Whether the engine's quiet commands run without asking: a rule can name its path as written,
  /// and its folder can be opened to the agent's commands.
  boolean engineRunsUnasked() {
    return engine.isPresent() && !engineShut && PLAIN.matcher(engine.get().toString()).matches();
  }

  /// The options without the modes this policy turns off and the adapter lists anyway, so that no
  /// mode is offered that would be refused. Another agent may have an `auto` mode of its own, which
  /// stays.
  ///
  /// @param adapter the name the agent reported for itself
  static List<ConfigOption> offered(String adapter, List<ConfigOption> options) {
    if (!adapter.equals(CLAUDE_ADAPTER)) return options;
    return options.stream().map(AgentPolicy::withoutTurnedOffModes).toList();
  }

  private static ConfigOption withoutTurnedOffModes(ConfigOption option) {
    if (!option.category().equals("mode")) return option;
    var choices =
        option.choices().stream().filter(choice -> !choice.value().equals("auto")).toList();
    return new ConfigOption(
        option.id(),
        option.name(),
        option.category(),
        option.type(),
        option.currentValue(),
        choices,
        option.moreChoices());
  }

  /// The `_meta` of `session/new`.
  public Map<String, Object> meta() {
    var options = new LinkedHashMap<String, Object>();
    // No settings file is read: not the user's, whose hooks and rules are for their own work, and
    // not the site's, where rules an agent was once allowed would widen what it may do here.
    options.put("settingSources", List.of());
    options.put("strictMcpConfig", true);
    options.put("allowDangerouslySkipPermissions", false);
    var env = new TreeMap<String, String>(SHELL_STAYS);
    env.put("PATH", path());
    options.put("env", env);
    var settings = new LinkedHashMap<String, Object>();
    settings.put("permissions", permissions());
    settings.put("sandbox", sandbox());
    options.put("settings", settings);
    var meta = new LinkedHashMap<String, Object>();
    meta.put("systemPrompt", Map.of("append", instructions()));
    meta.put("claudeCode", Map.of("options", options));
    return meta;
  }

  private Map<String, Object> permissions() {
    var allow = new ArrayList<String>();
    var ask = new ArrayList<String>();
    var deny = new ArrayList<String>();
    for (var folder : sites()) {
      var named = "//" + gitignore(folder.toString().substring(1));
      // Claude Code checks Glob and Grep against Read rules and Write against Edit rules. Allow
      // edits to design files and files under data without a question, since what a design is made
      // of there (kit files and named data) is what Review lets the builder keep or undo.
      allow.add("Read(" + named + "/**)");
      var designs = world == null ? named : named + "/" + world.assembly();
      allow.add("Edit(" + designs + "/**/*.ae)");
      allow.add("Edit(" + designs + "/data/**)");
      if (world != null) {
        deny.add("Edit(" + named + "/.ae-world/**)");
        deny.add("Edit(" + named + "/world.ae)");
        deny.add("Edit(" + designs + "/assembly.ae)");
      }
      // The engine's and Studio's own records are not the agent's to change by hand. Claude
      // Code's protected paths already ask for `.claude`.
      ask.add("Edit(" + named + "/.ae/**)");
      // Ask rules override allows. This covers design files and data files in hidden directories
      // that Review omits.
      ask.add("Edit(" + named + "/**/.*/**)");
    }
    if (engineRunsUnasked()) {
      var program = engine.orElseThrow();
      for (var form : List.of(program.toString(), program + " --json")) {
        allow.add("Bash(" + form + " fmt --check)");
        for (var command : QUIET) allow.add("Bash(" + form + " " + command + " *)");
        ask.add("Bash(" + form + " plan *)");
      }
      allow.add("Bash(" + program + " --help)");
      for (var command : HELP) allow.add("Bash(" + program + " " + command + " --help)");
    }
    var programs = new LinkedHashSet<>(PROGRAMS);
    // An engine with another name is refused by that name too.
    engine.ifPresent(program -> programs.add(program.getFileName().toString()));
    // Deny rules take precedence over allowances. Match these subcommands by executable name
    // across install directories. For other subcommands, only the selected path gets the
    // allowances above. Unmatched commands remain subject to permission and sandbox checks.
    // A Bash wildcard spans spaces. Require a command, path or word boundary before the
    // executable so that "--assembly world" cannot match a denial of "assembly world".
    for (var command : REFUSED)
      for (var name : programs)
        for (var program : List.of(name, "*/" + name, "* " + name)) {
          deny.add("Bash(" + program + " " + command + "*)");
          deny.add("Bash(" + program + " --json " + command + "*)");
        }
    // Deny reads of servers files because an approved read could expose keys to the transcript
    // and model. Claude Code also hides Read deny paths from sandboxed commands.
    for (var secret : refused) {
      var named = "//" + gitignore(secret.toString().substring(1));
      for (var tool : List.of("Read", "Edit")) {
        deny.add(tool + "(" + named + ")");
        deny.add(tool + "(" + named + "/**)");
      }
    }
    var permissions = new LinkedHashMap<String, Object>();
    permissions.put("defaultMode", "default");
    permissions.put("disableBypassPermissionsMode", "disable");
    permissions.put("disableAutoMode", "disable");
    // The file tools refuse anything outside the site, and a command that names a path outside it
    // is asked about even when Claude Code counts it as only reading. The sandbox refuses such
    // reads as well.
    permissions.put("blockReadsOutsideWorkingDirectories", true);
    permissions.put("allow", allow);
    permissions.put("ask", ask);
    permissions.put("deny", deny);
    return permissions;
  }

  /// Requires Claude Code's shell sandbox. The adapter refuses startup if it cannot enable it.
  private Map<String, Object> sandbox() {
    var readable = new ArrayList<String>();
    for (var folder : sites()) readable.add(folder.toString());
    // The engine's launcher runs the Java in its own folder, and reads nothing else.
    for (var folder : engineFolders) readable.add(folder.toString());
    var filesystem = new LinkedHashMap<String, Object>();
    // Other sites, other engines and the user's files are in the home folder.
    var hidden = new ArrayList<String>();
    hidden.add("~/");
    // Servers files can be anywhere, such as /config/servers.json. A path named here is narrower
    // than the site or engine folder that holds it, so it stays hidden there too.
    for (var secret : refused) hidden.add(secret.toString());
    filesystem.put("denyRead", List.copyOf(new LinkedHashSet<>(hidden)));
    filesystem.put("allowRead", List.copyOf(new LinkedHashSet<>(readable)));
    // Protect the inspection records a live apply uses as evidence of the builder's review.
    // Shell commands cannot write them. The world store and headers also have file-tool denials.
    var records = new ArrayList<String>();
    for (var folder : sites()) {
      if (world == null) records.add(folder.resolve(".ae/reviews").toString());
      else {
        records.add(folder.resolve(".ae-world/reviews").toString());
        records.add(folder.resolve("world.ae").toString());
        records.add(folder.resolve(world.assembly()).resolve("assembly.ae").toString());
      }
    }
    filesystem.put("denyWrite", records);
    var sandbox = new LinkedHashMap<String, Object>();
    sandbox.put("enabled", true);
    sandbox.put("failIfUnavailable", true);
    sandbox.put("allowUnsandboxedCommands", false);
    sandbox.put("autoAllowBashIfSandboxed", false);
    sandbox.put("filesystem", filesystem);
    // No host is reachable without asking, so each attempt comes to the builder as a request.
    // Claude Code's default is the same; the policy says it rather than relying on that.
    sandbox.put("network", Map.of("allowedDomains", List.of()));
    return sandbox;
  }

  /// The heading of [#instructionsBlock()], which the thread also uses to mark that it was sent.
  public static final String INSTRUCTIONS_HEADING = "Site instructions from Assembly Studio";

  /// [#instructions()] as the first text block of a session's first prompt. Only the Claude adapter
  /// reads the system prompt in [#meta()]; other agents ignore `_meta`, so every agent is told the
  /// same thing this way too, and the Claude adapter reads it twice.
  public String instructionsBlock() {
    return INSTRUCTIONS_HEADING + "\n" + instructions();
  }

  /// What the agent is told about this site, added to its system prompt. It is the one place the
  /// agent learns which engine to run and what not to run.
  public String instructions() {
    var text = new StringBuilder();
    if (world == null)
      text.append("You are working in an Assembly Studio site, the folder ")
          .append(site)
          .append(". Work only inside this folder.");
    else
      text.append("You are working in world ")
          .append(world.world())
          .append(", the folder ")
          .append(site)
          .append(". Work only in assembly ")
          .append(world.assembly())
          .append(". Edit design and data files inside that folder only. Leave world.ae,")
          .append(" assembly.ae, .ae-world and other assemblies alone.");
    text.append(" Studio shows the builder every change you make")
        .append(" to its .ae files, to .aekit files under data and to the data files a design")
        .append(" names in Review, where they keep or undo it. Review names any kit file it")
        .append(" can’t restore, such as a link or one more than eight folders deep, so do not")
        .append(" change or move those. It can leave out other files under data. The builder is")
        .append(" asked before you edit a file that is neither a .ae")
        .append(" file nor under data.\n\n");
    describeEngine(text);
    text.append(
            "Never run apply, rollback, fetch, info, component, receipt or world with this or any")
        .append(" other program. A change to a world, and anything that reaches a server, is the")
        .append(" builder's to make from Studio after reading it.\n\n")
        .append("When the builder denies a request, don't look for another way to do the same")
        .append(" thing and don't start on something else: say what you couldn't do, and ask")
        .append(" what they want instead.\n\n")
        // Both come from the engine's language: block state is a cells member, and the overlap rule
        // lets one wall be written whole with its openings after it.
        .append("A cells element takes block state in properties, such as properties = { facing =")
        .append(" south hinge = left } for a door. Within one design file the element written")
        .append(" later takes a cell two elements share, so write a wall whole and the door or")
        .append(" opening after it. Elements in different files that share a cell still conflict")
        .append(" (AE3004).\n\n")
        // For two nine-block-wide elements, a 20-block offset between corresponding edges leaves
        // an 11-block gap.
        .append("If you notice spacing, overlap or ambiguity in a request, such as a distance")
        .append(" that could be measured from either edge, mention it briefly before or after")
        .append(" you do it.");
    return text.toString();
  }

  private void describeEngine(StringBuilder text) {
    String assembly = world == null ? "" : " --assembly " + world.assembly();
    if (engine.isPresent()) {
      var program = engine.orElseThrow();
      text.append("The Assembly Engine program for this site is ")
          .append(program)
          .append(". Run it by that path, never as a bare ae and never another copy. These")
          .append(
              engineRunsUnasked()
                  ? " change nothing and run without asking: "
                  : " change nothing, and the builder is asked before each run: ")
          .append(program)
          .append(" fmt --check, explain <code>, query --snapshot <hash> --min <x,y,z> --max")
          .append(" <x,y,z>, check <receipt> --snapshot <hash>, --help, and --help after one of")
          .append(" these command words: ")
          .append(String.join(", ", HELP))
          .append(". ")
          .append(program)
          .append(" plan --snapshot <hash> --registry <hash>")
          .append(assembly)
          .append(" reaches no server and writes only a plan under ")
          .append(world == null ? ".ae/plans" : ".ae-world/plans")
          .append(" and the site's protections file; the builder is asked")
          .append(" first.\n\n")
          // A fetch stores a whole-site snapshot and tiles of it, all from the same moment. A plan
          // made from a tile was out of date in Studio at once, so the agent is told which.
          .append("Plan only with the world snapshot and block list the site uses now. Each")
          .append(" message from the builder comes with site details whose snapshot and registry")
          .append(" give them, so run exactly ")
          .append(program)
          .append(" plan --snapshot <snapshot> --registry <registry>")
          .append(assembly)
          .append(" with those two values. A")
          .append(" fetch stores several snapshots, such as the whole site and tiles of it, and")
          .append(" Studio compares a plan only with the one the site uses.\n\n")
          // A height difference of one block can change which cells an element replaces.
          .append("Before you tell the builder what the world holds, such as the height of the")
          .append(" ground or what the site's world snapshot holds, or what a part of the design")
          .append(" replaces, check it with ")
          .append(program)
          .append(" query against the snapshot the site uses. If you didn't check something,")
          .append(" say so plainly rather than state it as fact.\n\n")
          // Cells already in place can still be released when a built element is renamed.
          .append("Warning AE5007 with cause nothing_written means the element's cells already")
          .append(" hold its blocks in the world snapshot. If the plan releases no element, the")
          .append(" design is already in the world and nothing needs fixing: it is the expected")
          .append(" result after the builder applies a plan and fetches the world again. If the")
          .append(" plan's manifest has releases, as it does when a built element is renamed, the")
          .append(" new name owns none of those cells, and after Apply no element owns them: tell")
          .append(" the builder, who can keep the old name to keep them owned.\n\n")
          // Each of these forms runs without asking. Any other form, even the same command with
          // an echo after it or in a loop, comes to the builder as a request.
          .append(
              engineRunsUnasked()
                  ? "Run each engine command on its own, exactly in one of the forms above, with"
                      + " no cd, ;, &&, pipe, loop or echo around it: the result already shows"
                      + " its exit code. Any other form asks the builder first. "
                  : "")
          .append("Read and search files with your file tools, not the shell, and change design")
          .append(" files with your edit tools, never with a script.\n\n");
    } else text.append("Studio has no engine for this site yet, so don't run any ae program.\n\n");
  }

  /// The search path of the agent's commands: the engine's folder first, so `ae` is Studio's
  /// engine, then Studio's own path, where discovery found Node.js and npx.
  String path() {
    var rest = inherited.getOrDefault("PATH", "");
    if (rest.isBlank()) rest = "/usr/bin:/bin";
    return engine.map(program -> program.getParent() + ":").orElse("") + rest;
  }

  /// The environment of the agent's process. Studio's own environment is not passed on whole:
  /// tokens for forges and other services in the shell Studio was started from are not the agent's.
  /// What passes is what the adapter, Node.js, npm and Claude Code need to start and sign in.
  public Map<String, String> environment() {
    var result = new TreeMap<String, String>();
    inherited.forEach((name, value) -> {
      if (passes(name)) result.put(name, value);
    });
    result.putAll(SHELL_STAYS);
    result.put("PATH", path());
    return result;
  }

  static boolean passes(String name) {
    // Limit prefix matching to locale and Anthropic settings. A broader match could pass a parent
    // session's messaging token or NODE_OPTIONS, which can load code into the agent process.
    return PASSED.contains(name) || name.startsWith("LC_") || name.startsWith("ANTHROPIC_");
  }

  /// The site settings files Claude Code would have read permission rules from, which the agent no
  /// longer uses. Studio says so once, and never changes them.
  public static List<Path> ignoredSettings(Path site) {
    var found = new ArrayList<Path>();
    for (var name : List.of("settings.local.json", "settings.json")) {
      var file = site.resolve(".claude").resolve(name);
      if (Files.isRegularFile(file) && hasPermissions(file)) found.add(file);
    }
    return found;
  }

  private static boolean hasPermissions(Path file) {
    try {
      // A settings file is small. One that is not is not read whole for this note.
      if (Files.size(file) > 1024 * 1024) return true;
      if (!(Json.parse(Files.readString(file)) instanceof Map<?, ?> settings)) return false;
      if (!(settings.get("permissions") instanceof Map<?, ?> permissions)) return false;
      for (var value : permissions.values()) {
        if (value instanceof List<?> rules && !rules.isEmpty()) return true;
        if (value instanceof String) return true;
      }
      return false;
    } catch (IOException | RuntimeException unreadable) {
      // A file Studio can't read is one Claude Code might have read rules from.
      return true;
    }
  }

  /// The site as given and where it really is, when a link leads there. A path rule allows only
  /// when both the path asked for and the file it leads to match.
  private List<Path> sites() {
    return real(site);
  }

  private static List<Path> real(Path folder) {
    var paths = new LinkedHashSet<Path>();
    paths.add(folder);
    try {
      paths.add(folder.toRealPath());
    } catch (IOException missing) {
      // The folder as given is still the one the agent is told about.
    }
    return List.copyOf(paths);
  }

  /// A path in a Read or Edit rule, which Claude Code reads as a gitignore pattern: its wildcard
  /// characters stand for themselves.
  static String gitignore(String path) {
    var escaped = new StringBuilder();
    for (char c : path.toCharArray()) {
      if ("\\*?[]".indexOf(c) >= 0) escaped.append('\\');
      escaped.append(c);
    }
    return escaped.toString();
  }
}
