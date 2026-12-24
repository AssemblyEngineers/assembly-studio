// The executable of the "Assembly Studio" app people download. package.py puts everything Studio
// needs beside it in Contents/app: its libraries, `ae`, and the Java runtime the two share.
//
// Java runs inside this process. If this started a separate java program instead, macOS would ask
// for access to folders and the local network in the name of java, not of Assembly Studio.
#include "launch-log.h"

#include <dlfcn.h>
#include <mach-o/dyld.h>
#include <pwd.h>

// JLI_Launch, which the JDK's own java program calls. Its header is not part of a JDK.
typedef int (*Launch)(int argc, char **argv, int jargc, const char **jargv, int appclassc,
    const char **appclassv, const char *fullversion, const char *dotversion, const char *pname,
    const char *lname, unsigned char javaargs, unsigned char cpwildcard, unsigned char javaw,
    int ergo);

enum { MAX_ARGUMENTS = 256, MAX_LINE = 16 * 1024 };

static const char PLACE[] = "$APP_HOME";

static struct {
  Launch launch;
  int count;
  char *arguments[MAX_ARGUMENTS + 1];
} java;

static int run_java(void) {
  return java.launch(java.count, java.arguments, 0, NULL, 0, NULL, "", "", "java", "java", 0, 1, 0, 0);
}

static int add(const char *argument) {
  if (java.count == MAX_ARGUMENTS) return 0;
  char *copy = strdup(argument);
  if (copy == NULL) return 0;
  java.arguments[java.count++] = copy;
  return 1;
}

// Adds a line of the launch file, with the app's folder in each place that names it.
static int add_line(const char *line, const char *app) {
  char whole[MAX_LINE];
  size_t used = 0;
  while (*line != 0) {
    const char *piece = line;
    size_t length = 1;
    if (strncmp(line, PLACE, sizeof(PLACE) - 1) == 0) {
      piece = app;
      length = strlen(app);
      line += sizeof(PLACE) - 1;
    } else {
      line++;
    }
    if (used + length >= sizeof(whole)) return 0;
    memcpy(whole + used, piece, length);
    used += length;
  }
  whole[used] = 0;
  return add(whole);
}

// The launch file holds the arguments of the java command, one to a line. package.py takes them
// from the start script Gradle writes, so they are the ones in the root build.gradle.kts.
static int read_arguments(const char *app) {
  char path[PATH_MAX];
  int length = snprintf(path, sizeof(path), "%s/launch", app);
  if (length < 0 || (size_t)length >= sizeof(path)) return 0;
  FILE *file = fopen(path, "r");
  if (file == NULL) {
    perror(path);
    return 0;
  }
  char line[MAX_LINE];
  int complete = 1;
  while (complete && fgets(line, sizeof(line), file) != NULL) {
    size_t end = strcspn(line, "\n");
    complete = line[end] == '\n';
    line[end] = 0;
    complete = complete && add_line(line, app);
  }
  complete = complete && !ferror(file);
  fclose(file);
  if (!complete) fprintf(stderr, "Studio can't read %s.\n", path);
  return complete;
}

static void open_user_log(void) {
  // A launch from a terminal prints there.
  if (isatty(STDERR_FILENO)) return;
  const char *home = getenv("HOME");
  struct passwd *user = home == NULL ? getpwuid(getuid()) : NULL;
  if (user != NULL) home = user->pw_dir;
  if (home == NULL) return;
  char path[PATH_MAX];
  static const char *const folders[] = {"Library", "Library/Logs", "Library/Logs/Assembly Studio"};
  for (size_t i = 0; i < sizeof(folders) / sizeof(folders[0]); i++) {
    int length = snprintf(path, sizeof(path), "%s/%s", home, folders[i]);
    if (length < 0 || (size_t)length >= sizeof(path)) return;
    mkdir(path, 0700);
  }
  if (strlcat(path, "/runtime.log", sizeof(path)) < sizeof(path)) open_launch_log(path);
}

// The app's folder, Contents/app, from the real path of this file in Contents/MacOS.
static int find_app(char app[PATH_MAX]) {
  char path[PATH_MAX];
  uint32_t size = sizeof(path);
  if (_NSGetExecutablePath(path, &size) != 0 || realpath(path, app) == NULL) return 0;
  for (int i = 0; i < 2; i++) {
    char *slash = strrchr(app, '/');
    if (slash == NULL) return 0;
    *slash = 0;
  }
  return strlcat(app, "/app", PATH_MAX) < PATH_MAX;
}

int main(int argc, char **argv) {
  // macOS wants the windows on the first thread, so JLI_Launch keeps that one for them, and calls
  // main again on the thread that is to run Java.
  if (java.launch != NULL) return run_java();

  open_user_log();
  char app[PATH_MAX];
  if (!find_app(app)) {
    fprintf(stderr, "Studio can't find its own files.\n");
    return 1;
  }
  if (!add(argv[0]) || !read_arguments(app)) return 1;
  for (int i = 1; i < argc; i++) {
    if (!add(argv[i])) {
      fprintf(stderr, "Studio was given too many arguments.\n");
      return 1;
    }
  }

  char library[PATH_MAX];
  int length = snprintf(library, sizeof(library), "%s/engine/jdk/lib/libjli.dylib", app);
  if (length < 0 || (size_t)length >= sizeof(library)) return 1;
  void *loaded = dlopen(library, RTLD_NOW | RTLD_LOCAL);
  Launch launch = loaded == NULL ? NULL : (Launch)dlsym(loaded, "JLI_Launch");
  if (launch == NULL) {
    fprintf(stderr, "Studio can't start its Java runtime: %s\n", dlerror());
    return 1;
  }
  java.launch = launch;
  return run_java();
}
