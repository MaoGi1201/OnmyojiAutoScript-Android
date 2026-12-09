// SPDX-License-Identifier: Apache-2.0
/*
 * Native launcher for the OASA shell bridge.
 *
 * Ported from AzurPilot-for-Android (app/app/src/main/native/launcher.c), which
 * follows RikkaApps/Shizuku (starter.cpp) on the adb-shell path.
 *
 * Why a native launcher:
 *   The old shell command wrapped `app_process` in `setsid ... &` and then waited
 *   a blind 30s for the binder. A failed exec was indistinguishable from a slow
 *   start. This launcher forks once, has the child setsid() and redirect its
 *   stdio, then writes one byte to a pipe. The parent returns only after that
 *   byte arrives, so the caller knows the daemon detached before waiting for the
 *   binder. Any app_process exec failure lands in --log-file instead of being
 *   lost with the closing adb session.
 *
 *   The child also installs the full shell supplementary GID set before exec.
 *   On the adb path adbd already set these, so setgroups() usually fails with
 *   EPERM and is only a warning; on a root path it is what grants media/storage/
 *   log access without leaving a long-lived service as root.
 *
 * Built as liboas_launcher.so so the shell can execve it straight from
 * nativeLibraryDir; a plain executable in /data/local/tmp would need a copy.
 */

#include <errno.h>
#include <fcntl.h>
#include <grp.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

#include <android/log.h>

#define LOG_TAG "OasLauncher"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static const char *kAppProcessPath = "/system/bin/app_process";
static const char *kRuntimeDir = "/system/bin";
static const uid_t kShellUid = 2000;

/*
 * Supplemental GIDs required by a shell process. Values and AID names come from
 * Android platform definitions; they cannot be derived from the app package.
 */
static const gid_t kRequiredShellGids[] = {
    2000, /* AID_SHELL */
    1002, /* AID_BLUETOOTH */
    1004, /* AID_INPUT */
    1005, /* AID_AUDIO */
    1007, /* AID_LOG */
    1011, /* AID_ADB */
    1013, /* AID_MEDIA */
    1015, /* AID_SDCARD_RW */
    1024, /* AID_MTP */
    1028, /* AID_SDCARD_R */
    1065, /* AID_RESERVED_DISK */
    1078, /* AID_EXT_DATA_RW */
    1079, /* AID_EXT_OBB_RW */
    1096, /* AID_UPDATE_ENGINE_LOG */
    3001, /* AID_NET_BT_ADMIN */
    3002, /* AID_NET_BT */
    3003, /* AID_INET */
    3006, /* AID_NET_BW_STATS */
    3007, /* AID_NET_BW_ACCT */
    3009, /* AID_READPROC */
    3010, /* AID_WAKELOCK */
    3011, /* AID_UHID */
    3012, /* AID_READTRACEFS */
    3013, /* AID_VIRTUALMACHINE */
};

typedef struct {
    const char *apk_path;
    const char *process_name;
    const char *starter_class;
    const char *token;
    const char *log_file;
    const char *android_data;
    bool daemonize;
    bool context_only;
} LauncherArgs;

/* Opened as the launcher identity; the fd stays valid after UID demotion. */
static int g_log_fd = -1;

static void flogf(const char *fmt, ...) {
    if (g_log_fd < 0) return;
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    int n = vsnprintf(buf, sizeof(buf) - 1, fmt, ap);
    va_end(ap);
    if (n <= 0) return;
    size_t length = (size_t)n;
    if (length > sizeof(buf) - 2) length = sizeof(buf) - 2;
    buf[length] = '\n';
    ssize_t ignored = write(g_log_fd, buf, length + 1);
    (void)ignored;
}

#define LOG_IF(level_macro, level, fmt, ...) \
    do { \
        level_macro(fmt, ##__VA_ARGS__); \
        flogf("[" level "] " fmt, ##__VA_ARGS__); \
    } while (0)

#define LOGFI(...) LOG_IF(LOGI, "I", __VA_ARGS__)
#define LOGFW(...) LOG_IF(LOGW, "W", __VA_ARGS__)
#define LOGFE(...) LOG_IF(LOGE, "E", __VA_ARGS__)

static bool starts_with(const char *value, const char *prefix) {
    return strncmp(value, prefix, strlen(prefix)) == 0;
}

/* Accepts only --key=value so arbitrary argv is never passed through to app_process. */
static bool parse_args(int argc, char **argv, LauncherArgs *out) {
    memset(out, 0, sizeof(*out));
    for (int i = 1; i < argc; ++i) {
        if (starts_with(argv[i], "--apk=")) out->apk_path = argv[i] + 6;
        else if (starts_with(argv[i], "--process-name=")) out->process_name = argv[i] + 15;
        else if (starts_with(argv[i], "--starter-class=")) out->starter_class = argv[i] + 16;
        else if (starts_with(argv[i], "--token=")) out->token = argv[i] + 8;
        else if (starts_with(argv[i], "--log-file=")) out->log_file = argv[i] + 11;
        else if (starts_with(argv[i], "--android-data=")) out->android_data = argv[i] + 15;
        else if (strcmp(argv[i], "--daemonize") == 0) out->daemonize = true;
        else if (strcmp(argv[i], "--context-only") == 0) out->context_only = true;
    }
    return out->apk_path != NULL && out->process_name != NULL &&
           out->starter_class != NULL && out->token != NULL;
}

static char *format_arg(const char *prefix, const char *value) {
    size_t size = strlen(prefix) + strlen(value) + 1;
    char *out = (char *)malloc(size);
    if (out == NULL) {
        LOGE("malloc failed: %s", strerror(errno));
        return NULL;
    }
    snprintf(out, size, "%s%s", prefix, value);
    return out;
}

/* Replaces the child with app_process. Never returns after a successful execv. */
static void exec_app_process(const LauncherArgs *args) {
    char *class_path_arg = NULL;
    char *nice_name_arg = NULL;
    char *exec_args[11];
    size_t index = 0;

    class_path_arg = format_arg("-Djava.class.path=", args->apk_path);
    nice_name_arg = format_arg("--nice-name=", args->process_name);
    if (class_path_arg == NULL || nice_name_arg == NULL) {
        free(class_path_arg);
        free(nice_name_arg);
        LOGFE("argument allocation failed: %s", strerror(errno));
        _exit(1);
    }

    if (setenv("CLASSPATH", args->apk_path, 1) != 0) {
        LOGFE("setenv(CLASSPATH) failed: %s", strerror(errno));
        free(class_path_arg);
        free(nice_name_arg);
        _exit(1);
    }
    if (args->android_data != NULL && setenv("ANDROID_DATA", args->android_data, 1) != 0) {
        LOGFE("setenv(ANDROID_DATA) failed: %s", strerror(errno));
        free(class_path_arg);
        free(nice_name_arg);
        _exit(1);
    }

    /*
     * Keep the OASA-specific ART flags: -Xcompiler-option --compiler-filter=verify
     * stops dex2oat from burning hundreds of MB on a debug APK's uncompiled DEX,
     * and a writable ANDROID_DATA (set above) avoids the dalvik-cache ownership
     * abort. Both were hard-won fixes and must survive the launcher rewrite.
     */
    exec_args[index++] = (char *)kAppProcessPath;
    exec_args[index++] = "-Xcompiler-option";
    exec_args[index++] = "--compiler-filter=verify";
    exec_args[index++] = class_path_arg;
    exec_args[index++] = (char *)kRuntimeDir;
    exec_args[index++] = nice_name_arg;
    exec_args[index++] = (char *)args->starter_class;
    /* ShellBridgeMain reads args[0] as the one-shot handshake token. */
    exec_args[index++] = (char *)args->token;
    if (args->context_only) exec_args[index++] = "--context-only";
    exec_args[index] = NULL;

    LOGFI("execv: %s CLASSPATH=%s nice-name=%s context-only=%d",
          kAppProcessPath, args->apk_path, args->process_name, args->context_only ? 1 : 0);

    /* Java stderr now enters the same diagnostic file as launcher events. */
    if (g_log_fd >= 0) {
        dup2(g_log_fd, STDOUT_FILENO);
        dup2(g_log_fd, STDERR_FILENO);
    }
    execv(kAppProcessPath, exec_args);
    LOGFE("execv(%s) failed: %s", kAppProcessPath, strerror(errno));
    free(class_path_arg);
    free(nice_name_arg);
    _exit(1);
}

int main(int argc, char **argv) {
    LauncherArgs args;
    if (!parse_args(argc, argv, &args)) {
        LOGE("Missing required launcher args");
        return 1;
    }

    if (args.log_file != NULL) {
        g_log_fd = open(args.log_file, O_WRONLY | O_CREAT | O_TRUNC, 0644);
        if (g_log_fd < 0) {
            LOGW("Cannot open log file %s: %s", args.log_file, strerror(errno));
        } else {
            /* Keep the file readable by the app process for diagnostics. */
            fchmod(g_log_fd, 0644);
        }
    }
    LOGFI("launcher start: apk=%s", args.apk_path);

    /* --daemonize waits only for session detachment; the binder confirms readiness. */
    int ready_pipe[2] = {-1, -1};
    if (args.daemonize && pipe(ready_pipe) != 0) {
        LOGFE("daemon readiness pipe failed: %s", strerror(errno));
        return 1;
    }

    pid_t child = fork();
    if (child < 0) {
        LOGFE("fork failed: %s", strerror(errno));
        if (args.daemonize) {
            close(ready_pipe[0]);
            close(ready_pipe[1]);
        }
        return 1;
    }

    if (child == 0) {
        if (args.daemonize) {
            close(ready_pipe[0]);
            if (setsid() < 0) {
                LOGFE("setsid failed: %s", strerror(errno));
                _exit(1);
            }
            int null_fd = open("/dev/null", O_RDWR);
            if (null_fd < 0 ||
                dup2(null_fd, STDIN_FILENO) < 0 ||
                dup2(g_log_fd >= 0 ? g_log_fd : null_fd, STDOUT_FILENO) < 0 ||
                dup2(g_log_fd >= 0 ? g_log_fd : null_fd, STDERR_FILENO) < 0) {
                LOGFE("daemon stdio redirect failed: %s", strerror(errno));
                _exit(1);
            }
            if (null_fd > STDERR_FILENO) close(null_fd);
            char ready = '1';
            if (write(ready_pipe[1], &ready, 1) != 1) _exit(1);
            close(ready_pipe[1]);
        }

        static const size_t kGidCount = sizeof(kRequiredShellGids) / sizeof(kRequiredShellGids[0]);
        if (setgroups((int)kGidCount, kRequiredShellGids) != 0) {
            /* Expected on the adb path: adbd already owns the group set. */
            LOGFW("setgroups(%zu gids) failed: %s - continuing", kGidCount, strerror(errno));
        } else {
            LOGFI("setgroups(%zu gids): ok", kGidCount);
        }
        if (setresgid(kShellUid, kShellUid, kShellUid) != 0) {
            LOGFE("setresgid(%u) failed: %s", (unsigned)kShellUid, strerror(errno));
            _exit(1);
        }
        if (setresuid(kShellUid, kShellUid, kShellUid) != 0) {
            LOGFE("setresuid(%u) failed: %s", (unsigned)kShellUid, strerror(errno));
            _exit(1);
        }
        LOGFI("setresgid/setresuid(%u): ok - exec app_process", (unsigned)kShellUid);
        exec_app_process(&args);
        _exit(1);
    }

    if (args.daemonize) {
        close(ready_pipe[1]);
        char ready = 0;
        ssize_t count;
        do {
            count = read(ready_pipe[0], &ready, 1);
        } while (count < 0 && errno == EINTR);
        close(ready_pipe[0]);
        if (count != 1 || ready != '1') {
            LOGFE("daemon child failed before session detachment");
            waitpid(child, NULL, 0);
            return 1;
        }
        return 0;
    }

    int status = 0;
    waitpid(child, &status, 0);
    if (WIFEXITED(status) && WEXITSTATUS(status) == 0) {
        LOGFI("child exited cleanly");
        return 0;
    }
    LOGFE("child exited with status=%d", status);
    return 1;
}
