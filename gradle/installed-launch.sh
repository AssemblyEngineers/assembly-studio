# The installed launcher selects one immutable image before Java can open any JAR.
# Standalone copies of the installed tree can still use Gradle's launcher below.
studio_image=$APP_HOME/../.assembly-studio.tar
if [ -f "$studio_image" ]; then
    studio_runs=$APP_HOME/../.assembly-studio-runs
    (umask 077 && mkdir -p "$studio_runs") || exit
    if [ -L "$studio_runs" ]; then
        printf '%s\n' "Studio's run directory must be a real directory: $studio_runs" >&2
        exit 1
    fi

    # The shell becomes the JVM, so its PID protects the entire tree through late class and
    # resource reads. Reap finished runs on the next launch, including after a forced quit.
    for studio_old in "$studio_runs"/run-*-????????; do
        [ -d "$studio_old" ] && [ ! -L "$studio_old" ] || continue
        studio_name=${studio_old##*/run-}
        studio_pid=${studio_name%%-*}
        case $studio_pid in ''|0*|*[!0-9]*) continue ;; esac
        if ! kill -0 "$studio_pid" 2>/dev/null; then
            rm -rf -- "$studio_old" || exit
        fi
    done

    studio_run=$(mktemp -d "$studio_runs/run-$$-XXXXXXXX") || exit
    trap 'rm -rf -- "$studio_run"' 0
    trap 'exit 129' HUP
    trap 'exit 130' INT
    trap 'exit 143' TERM
    # Open the archive once. A concurrent rename cannot change the bytes tar reads.
    tar -xf - -C "$studio_run" < "$studio_image" || exit
    exec "$studio_run/assembly-studio/bin/assembly-studio" "$@"
fi
