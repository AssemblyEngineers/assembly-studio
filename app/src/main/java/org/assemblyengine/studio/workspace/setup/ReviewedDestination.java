package org.assemblyengine.studio.workspace.setup;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.contracts.ServerConfiguration.Identity;
import org.assemblyengine.studio.contracts.ServerConfiguration.Server;
import org.assemblyengine.studio.settings.SiteState.ServerFacts;
import org.assemblyengine.studio.workspace.command.ServerFileLocation;
import org.jspecify.annotations.Nullable;

/// The selected server's connection and type, as shown for this wizard's reads. Engine requires the
/// site to be listed, but the other site paths and other entries do not identify this server.
record ReviewedDestination(Path file, Identity identity) {
  ReviewedDestination {
    file = file.toAbsolutePath().normalize();
  }

  static ReviewedDestination of(Path file, Server server) {
    return new ReviewedDestination(file, server.identity());
  }

  String name() {
    return identity.name();
  }

  ServerFacts facts() {
    return new ServerFacts(identity.sandbox(), identity.port());
  }

  static @Nullable Server named(ServerConfiguration configuration, @Nullable String name) {
    return configuration.servers().stream()
        .filter(server -> server.name().equals(name))
        .findFirst()
        .orElse(null);
  }

  sealed interface Inspection {
    record Found(ReviewedDestination destination) implements Inspection {}

    record Problem(String message) implements Inspection {}
  }

  /// Reads the same file and alias the command uses. Call on a worker.
  static Inspection inspect(Path file, String name, Path site) {
    if (SwingUtilities.isEventDispatchThread()) {
      throw new IllegalStateException("Read the reviewed servers file off the event thread.");
    }
    try {
      var refusal = ServerFileLocation.refusal(site, file, false);
      if (refusal != null) return new Inspection.Problem(refusal);
      var server = named(ServerConfiguration.read(file.toAbsolutePath().normalize()), name);
      if (server == null) {
        return new Inspection.Problem("The server " + name + " is no longer in the servers file.");
      }
      if (!listsSite(site, server)) {
        return new Inspection.Problem("The server " + name + " no longer lists this world.");
      }
      return new Inspection.Found(of(file, server));
    } catch (ServerConfiguration.ReadException | SecurityException failure) {
      return new Inspection.Problem("Studio couldn’t verify the server in " + file + ".");
    }
  }

  /// Engine compares normalized paths, ignoring entries this platform cannot represent.
  static boolean listsSite(Path site, Server server) {
    var folder = site.toAbsolutePath().normalize();
    for (var listed : server.sites()) {
      try {
        if (Path.of(listed).normalize().equals(folder)) return true;
      } catch (InvalidPathException unsupported) {
        // A path for another platform cannot grant or withdraw access to this folder.
      }
    }
    return false;
  }

  /// A successful observation is required even if the file was temporarily unavailable.
  Inspection.@Nullable Problem problem(Path site) {
    return switch (inspect(file, name(), site)) {
      case Inspection.Found found -> equals(found.destination()) ? null : changed(name());
      case Inspection.Problem problem -> problem;
    };
  }

  static Inspection.Problem changed(String name) {
    return new Inspection.Problem(
        "The definition of server " + name + " changed since you reviewed it.");
  }
}
