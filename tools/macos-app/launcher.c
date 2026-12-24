// The executable of the local "Assembly Studio" app bundle. It starts the installed build through
// the script Gradle writes, so the JVM arguments are the ones in the root build.gradle.kts and cannot
// drift from them. install.sh compiles it with the three paths below.
#include "launch-log.h"

#ifndef STUDIO_REPO
#error "Compile with -DSTUDIO_REPO, -DSTUDIO_JAVA_HOME and -DSTUDIO_LOG. See install.sh."
#endif

int main(void) {
  open_launch_log(STUDIO_LOG);
  if (chdir(STUDIO_REPO) != 0) {
    perror(STUDIO_REPO);
    return 1;
  }
  setenv("JAVA_HOME", STUDIO_JAVA_HOME, 1);
  const char *script = STUDIO_REPO "/build/install/assembly-studio/bin/assembly-studio";
  execl(script, script, (char *)NULL);
  perror(script);
  return 1;
}
