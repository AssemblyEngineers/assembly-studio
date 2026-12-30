package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// One background read supplies all design match decisions for an artifact refresh.
public record PlanDesignMatches(
    SiteArtifacts.@Nullable Plan preferred, Map<String, PlanDesignMatch> matches) {
  public static boolean matchesBytes(
      Path site, List<Path> designs, PlanDesignInputs manifest, String fingerprint)
      throws IOException {
    var source = DesignFingerprint.source(site, designs);
    return fingerprint.equals(DesignFingerprint.read(site, source, manifest));
  }

  public static boolean matchesBytes(SiteScope scope, PlanDesignInputs manifest, String fingerprint)
      throws IOException {
    return fingerprint.equals(DesignFingerprint.read(scope, manifest));
  }

  /// Only a run in this assembly can establish local byte continuity. A historical plan's model
  /// uses the archived site header and logical paths. File dates cannot establish either model.
  static PlanDesignMatches readWorld(
      SiteScope scope, List<SiteArtifacts.Plan> plans, SiteState.@Nullable Planned saved) {
    SiteArtifacts.@Nullable Plan preferred = null;
    var matches = new HashMap<String, PlanDesignMatch>();
    for (var plan : plans) {
      if (plan.historical() || plan.designInputs() == null) continue;
      if (preferred == null) preferred = plan;
      var confirmation = CommandFlowFacts.confirmation(plan, saved);
      if (confirmation == null || confirmation.manifestFingerprint() == null) continue;
      var fingerprint = confirmation.designFingerprint();
      var match =
          fingerprint == null
              ? PlanDesignMatch.UNCONFIRMED
              : worldMatch(scope, plan.designInputs(), fingerprint);
      matches.put(plan.id(), match);
      if (match.confirmed() && saved != null && saved.planId().equals(plan.id())) preferred = plan;
    }
    return new PlanDesignMatches(preferred, Map.copyOf(matches));
  }

  private static PlanDesignMatch worldMatch(
      SiteScope scope, PlanDesignInputs inputs, String fingerprint) {
    try {
      return matchesBytes(scope, inputs, fingerprint)
          ? PlanDesignMatch.CONFIRMED
          : PlanDesignMatch.CHANGED;
    } catch (NoSuchFileException deleted) {
      return PlanDesignMatch.CHANGED;
    } catch (IOException | SecurityException | IllegalArgumentException unreadable) {
      return PlanDesignMatch.UNREADABLE;
    }
  }

  static PlanDesignMatches read(
      Path site,
      List<Path> designs,
      List<SiteArtifacts.Plan> plans,
      SiteState.@Nullable Planned saved) {
    if (plans.isEmpty()) return new PlanDesignMatches(null, Map.of());
    var disk = new Comparison(site, designs);
    var confirmed =
        plans.stream()
            .filter(plan -> saved != null && saved.planId().equals(plan.id()))
            .findFirst()
            .orElse(null);
    var confirmation = disk.confirmed(confirmed, CommandFlowFacts.confirmation(confirmed, saved));
    // Only a plan that is listed is ever confirmed.
    var preferred =
        confirmation != null && confirmation.confirmed()
            ? Objects.requireNonNull(confirmed)
            : plans.getFirst();
    var matches = new HashMap<String, PlanDesignMatch>();
    for (var plan : plans) {
      var match =
          plan == confirmed
              ? confirmation
              : disk.confirmed(plan, CommandFlowFacts.confirmation(plan, saved));
      matches.put(plan.id(), match == null ? disk.compare(plan, preferred, confirmation) : match);
    }
    return new PlanDesignMatches(preferred, Map.copyOf(matches));
  }

  private static final class Comparison {
    private final Path site;
    private final List<Path> designs;
    private final Optional<Instant> sourceTime;
    private final Map<String, Optional<Instant>> dataTimes = new HashMap<>();
    // Every exact confirmation in this read shares one design fingerprint. Identical dependency
    // lists need one comparison, even when their manifests describe different stages.
    private final Map<List<String>, PlanDesignMatch> exact = new HashMap<>();

    Comparison(Path site, List<Path> designs) {
      this.site = site;
      this.designs = designs;
      sourceTime = sourceTime(site, designs);
    }

    private static Optional<Instant> sourceTime(Path site, List<Path> designs) {
      try {
        return Optional.of(DesignFingerprint.sourceTime(site, designs));
      } catch (IOException | SecurityException unreadable) {
        return Optional.empty();
      }
    }

    /// The caller has already matched the generation before giving its confirmation to this read.
    @Nullable PlanDesignMatch confirmed(
        SiteArtifacts.@Nullable Plan plan, SiteState.@Nullable Planned saved) {
      // A confirmation is only found for a plan.
      if (plan == null || saved == null) return null;
      var fingerprint = saved.designFingerprint();
      if (fingerprint == null) return PlanDesignMatch.UNCONFIRMED;
      var inputs = plan.designInputs();
      if (inputs == null) return PlanDesignMatch.UNKNOWN;
      if (saved.manifestFingerprint() != null)
        return exact.computeIfAbsent(
            inputs.dataFiles(), ignored -> matchBytes(inputs, fingerprint));
      try {
        return legacy(plan, saved);
      } catch (NoSuchFileException deleted) {
        return PlanDesignMatch.CHANGED;
      } catch (IOException | SecurityException unreadable) {
        return PlanDesignMatch.UNREADABLE;
      }
    }

    private PlanDesignMatch matchBytes(PlanDesignInputs manifest, String fingerprint) {
      try {
        return matchesBytes(site, designs, manifest, fingerprint)
            ? PlanDesignMatch.CONFIRMED
            : PlanDesignMatch.CHANGED;
      } catch (NoSuchFileException deleted) {
        return PlanDesignMatch.CHANGED;
      } catch (IOException | SecurityException unreadable) {
        return PlanDesignMatch.UNREADABLE;
      }
    }

    private PlanDesignMatch legacy(SiteArtifacts.Plan plan, SiteState.Planned saved)
        throws IOException {
      // confirmed() came here only with a fingerprint and design inputs.
      if (!Objects.requireNonNull(saved.designFingerprint())
          .equals(DesignFingerprint.read(site, designs))) return PlanDesignMatch.CHANGED;
      var dated =
          byDate(plan, Instant.ofEpochMilli(saved.createdAt()), DesignFingerprint.lockTime(site));
      // A source-only digest must not turn date evidence for referenced data into a match.
      var inputs = Objects.requireNonNull(plan.designInputs());
      return dated == PlanDesignMatch.DATES && inputs.dataFiles().isEmpty()
          ? PlanDesignMatch.LEGACY_SOURCE
          : dated;
    }

    PlanDesignMatch compare(
        SiteArtifacts.Plan plan,
        SiteArtifacts.Plan preferred,
        @Nullable PlanDesignMatch confirmation) {
      var inputs = plan.designInputs();
      if (inputs == null) return PlanDesignMatch.UNKNOWN;
      if (plan != preferred
          && confirmation != null
          && confirmation.confirmed()
          && plan.model() != null
          && preferred.model() != null) {
        if (!plan.model().equals(preferred.model())) return PlanDesignMatch.CHANGED;
        // Model equality alone cannot transfer the confirmation of another plan's data bytes.
        // A confirmation that holds was found with the preferred plan's design inputs.
        if (inputs.dataFiles().isEmpty()
            && Objects.requireNonNull(preferred.designInputs()).dataFiles().isEmpty())
          return PlanDesignMatch.SAME_MODEL;
      }
      return sourceTime.isPresent()
          ? byDate(plan, plan.modified(), sourceTime.orElseThrow())
          : PlanDesignMatch.UNREADABLE;
    }

    private PlanDesignMatch byDate(SiteArtifacts.Plan plan, Instant through, Instant localTime) {
      boolean newer = localTime.isAfter(through);
      // Both callers have seen that the plan records its design inputs.
      for (var dependency : Objects.requireNonNull(plan.designInputs()).dataFiles()) {
        var modified = dataTimes.computeIfAbsent(dependency, this::dataTime);
        if (modified.isEmpty()) return PlanDesignMatch.UNREADABLE;
        newer |= modified.orElseThrow().isAfter(through);
      }
      return newer ? PlanDesignMatch.NEWER_FILES : PlanDesignMatch.DATES;
    }

    private Optional<Instant> dataTime(String dependency) {
      try {
        return Optional.of(
            DesignFingerprint.modified(site, DesignFingerprint.dataPath(site, dependency)));
      } catch (IOException | SecurityException unreadable) {
        return Optional.empty();
      }
    }
  }
}
