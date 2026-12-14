// The executable of the local "Assembly Studio" app bundle. It starts the installed build through
// the script Gradle writes, so the JVM arguments are the ones in the root build.gradle.kts and cannot
// drift from them. install.sh compiles it with the three paths below.
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#ifndef STUDIO_REPO
#error "Compile with -DSTUDIO_REPO, -DSTUDIO_JAVA_HOME and -DSTUDIO_LOG. See install.sh."
#endif

enum { RETAINED_LOGS = 10 };

static int runtime_log(const struct dirent *entry) {
  const char *name = entry->d_name;
  if (strcmp(name, "runtime-legacy.log") == 0) return 1;
  size_t length = strlen(name);
  if (length < 40 || strncmp(name, "runtime-", 8) != 0 ||
      strcmp(name + length - 4, ".log") != 0 ||
      name[16] != 'T' || name[23] != '.' || name[33] != 'Z' || name[34] != '-')
    return 0;
  for (size_t i = 8; i < length - 4; i++) {
    if (i != 16 && i != 23 && i != 33 && i != 34 && !isdigit((unsigned char)name[i])) return 0;
  }
  return 1;
}

static int active_launch(const char *name) {
  const char *last_dash = strrchr(name, '-');
  char *end;
  long pid = strtol(last_dash + 1, &end, 10);
  return pid > 0 && pid <= INT_MAX && strcmp(end, ".log") == 0 &&
      (kill((pid_t)pid, 0) == 0 || errno == EPERM);
}

static void record_latest(const char *directory, const char *name) {
  char temp[PATH_MAX];
  int length = snprintf(temp, sizeof(temp), "%s/.runtime-latest-%ld", directory, (long)getpid());
  if (length < 0 || (size_t)length >= sizeof(temp)) return;
  struct stat existing;
  if (lstat(STUDIO_LOG, &existing) == 0 && S_ISREG(existing.st_mode)) {
    char previous[PATH_MAX];
    int n = snprintf(previous, sizeof(previous), "%s/runtime-legacy.log", directory);
    if (n < 0 || (size_t)n >= sizeof(previous) || rename(STUDIO_LOG, previous) != 0) return;
  }
  unlink(temp);
  if (symlink(name, temp) == 0) {
    if (rename(temp, STUDIO_LOG) != 0) unlink(temp);
  }
}

static void rotate(const char *directory, const char *current) {
  char lock_path[PATH_MAX];
  int length = snprintf(lock_path, sizeof(lock_path), "%s/.runtime-rotation", directory);
  if (length < 0 || (size_t)length >= sizeof(lock_path)) return;
  int lock = open(lock_path, O_WRONLY | O_CREAT | O_NOFOLLOW | O_CLOEXEC | O_NONBLOCK, 0600);
  if (lock < 0) return;
  if (flock(lock, LOCK_EX) != 0) {
    close(lock);
    return;
  }
  struct dirent **entries = NULL;
  int count = scandir(directory, &entries, runtime_log, alphasort);
  if (count > 0) {
    // Keep all active launches as well as the latest finished launches.
    const char *newest = entries[count - 1]->d_name;
    if (strcmp(newest, "runtime-legacy.log") == 0)
      newest = count > 1 ? entries[count - 2]->d_name : current;
    record_latest(directory, newest);
    int finished = 0;
    for (int i = count - 1; i >= 0; i--) {
      const char *name = entries[i]->d_name;
      if (strcmp(name, newest) != 0 && !active_launch(name) && ++finished > RETAINED_LOGS) {
        char old[PATH_MAX];
        int n = snprintf(old, sizeof(old), "%s/%s", directory, name);
        if (n >= 0 && (size_t)n < sizeof(old)) unlink(old);
      }
    }
  }
  for (int i = 0; i < count; i++) free(entries[i]);
  free(entries);
  close(lock);
}

static void open_launch_log(void) {
  char directory[] = STUDIO_LOG;
  char *slash = strrchr(directory, '/');
  if (slash == NULL || slash == directory) return;
  *slash = 0;
  struct timespec now;
  struct tm utc;
  char time[32];
  if (clock_gettime(CLOCK_REALTIME, &now) != 0 || gmtime_r(&now.tv_sec, &utc) == NULL ||
      strftime(time, sizeof(time), "%Y%m%dT%H%M%S", &utc) == 0) return;
  char name[96];
  snprintf(name, sizeof(name), "runtime-%s.%09ldZ-%ld.log", time, now.tv_nsec, (long)getpid());
  char path[PATH_MAX];
  int length = snprintf(path, sizeof(path), "%s/%s", directory, name);
  if (length < 0 || (size_t)length >= sizeof(path)) return;
  int log = open(path, O_WRONLY | O_APPEND | O_CREAT | O_EXCL | O_CLOEXEC, 0600);
  if (log < 0) return;
  dup2(log, STDOUT_FILENO);
  dup2(log, STDERR_FILENO);
  if (log <= STDERR_FILENO) fcntl(log, F_SETFD, 0);
  if (log > STDERR_FILENO) close(log);
  dprintf(STDERR_FILENO, "Studio launcher pid=%ld utc=%sZ stage=native-entry\n", (long)getpid(), time);
  rotate(directory, name);
}

int main(void) {
  // A bundle opened from Finder has no terminal, so what Studio prints goes to a log file.
  open_launch_log();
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
