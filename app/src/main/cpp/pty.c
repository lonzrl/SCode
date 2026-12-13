// PTY bridge for SCode terminal.
// Creates a pseudo terminal and runs a child process attached to it.
#include <jni.h>
#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

#define LOG_TAG "SCodePty"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#ifndef TIOCSPTLCK
#define TIOCSPTLCK _IOW('T', 0x31, int)
#endif
#ifndef TIOCGPTN
#define TIOCGPTN _IOR('T', 0x30, unsigned int)
#endif

static char **to_c_array(JNIEnv *env, jobjectArray array) {
    if (array == NULL) return NULL;
    jsize len = (*env)->GetArrayLength(env, array);
    char **out = (char **) calloc((size_t) len + 1, sizeof(char *));
    if (out == NULL) return NULL;
    for (jsize i = 0; i < len; i++) {
        jstring s = (jstring) (*env)->GetObjectArrayElement(env, array, i);
        const char *utf = s ? (*env)->GetStringUTFChars(env, s, NULL) : NULL;
        out[i] = utf ? strdup(utf) : strdup("");
        if (s) (*env)->ReleaseStringUTFChars(env, s, utf);
        if (s) (*env)->DeleteLocalRef(env, s);
    }
    out[len] = NULL;
    return out;
}

static void free_c_array(char **array) {
    if (array == NULL) return;
    for (int i = 0; array[i] != NULL; i++) free(array[i]);
    free(array);
}

// Returns the master fd, or -1. The child pid is written to out_pid[0].
JNIEXPORT jint JNICALL
Java_com_scode_ide_TerminalSession_nativeStartPty(JNIEnv *env, jclass clazz,
                                                  jobjectArray argv, jobjectArray envp,
                                                  jstring cwd, jintArray out_pid) {
    int master = open("/dev/ptmx", O_RDWR | O_CLOEXEC);
    if (master < 0) {
        LOGE("open /dev/ptmx failed: %s", strerror(errno));
        return -1;
    }

    int unlock = 0;
    if (ioctl(master, TIOCSPTLCK, &unlock) < 0) {
        LOGE("unlockpt failed: %s", strerror(errno));
        close(master);
        return -1;
    }
    unsigned int ptn = 0;
    if (ioctl(master, TIOCGPTN, &ptn) < 0) {
        LOGE("ptsname failed: %s", strerror(errno));
        close(master);
        return -1;
    }
    char slave_name[64];
    snprintf(slave_name, sizeof(slave_name), "/dev/pts/%u", ptn);

    const char *cwd_utf = cwd ? (*env)->GetStringUTFChars(env, cwd, NULL) : NULL;
    char *cwd_copy = cwd_utf ? strdup(cwd_utf) : NULL;
    if (cwd) (*env)->ReleaseStringUTFChars(env, cwd, cwd_utf);

    char **argv_c = to_c_array(env, argv);
    char **env_c = to_c_array(env, envp);
    if (argv_c == NULL || argv_c[0] == NULL) {
        free_c_array(argv_c);
        free_c_array(env_c);
        free(cwd_copy);
        close(master);
        return -1;
    }

    pid_t pid = fork();
    if (pid < 0) {
        LOGE("fork failed: %s", strerror(errno));
        free_c_array(argv_c);
        free_c_array(env_c);
        free(cwd_copy);
        close(master);
        return -1;
    }

    if (pid == 0) {
        // child
        setsid();
        int slave = open(slave_name, O_RDWR);
        if (slave < 0) _exit(126);
#ifdef TIOCSCTTY
        ioctl(slave, TIOCSCTTY, 0);
#endif
        dup2(slave, STDIN_FILENO);
        dup2(slave, STDOUT_FILENO);
        dup2(slave, STDERR_FILENO);
        if (slave > STDERR_FILENO) close(slave);
        close(master);
        if (cwd_copy != NULL) {
            if (chdir(cwd_copy) != 0) chdir("/");
        }
        execve(argv_c[0], argv_c, env_c);
        {
            // 启动失败时把原因写回终端，便于用户直接看到
            const char *prog = argv_c[0] ? argv_c[0] : "?";
            const char *reason = strerror(errno);
            char msg[512];
            int n = snprintf(msg, sizeof(msg),
                             "\r\n[SCode] 无法启动: %s\r\n[SCode] 原因: %s (errno=%d)\r\n",
                             prog, reason, errno);
            if (n > 0) {
                ssize_t ignored = write(STDERR_FILENO, msg, (size_t) n);
                (void) ignored;
            }
        }
        _exit(127);
    }

    // parent
    free_c_array(argv_c);
    free_c_array(env_c);
    free(cwd_copy);

    if (out_pid != NULL) {
        jint value = (jint) pid;
        (*env)->SetIntArrayRegion(env, out_pid, 0, 1, &value);
    }
    LOGI("pty started pid=%d master=%d slave=%s", (int) pid, master, slave_name);
    return master;
}

JNIEXPORT jint JNICALL
Java_com_scode_ide_TerminalSession_nativeRead(JNIEnv *env, jclass clazz, jint fd,
                                              jbyteArray buffer) {
    jsize len = (*env)->GetArrayLength(env, buffer);
    jbyte *bytes = (*env)->GetByteArrayElements(env, buffer, NULL);
    ssize_t n = read(fd, bytes, (size_t) len);
    (*env)->ReleaseByteArrayElements(env, buffer, bytes, 0);
    if (n < 0) {
        if (errno == EINTR) return 0;
        return -1;
    }
    return (jint) n;
}

JNIEXPORT jint JNICALL
Java_com_scode_ide_TerminalSession_nativeWrite(JNIEnv *env, jclass clazz, jint fd,
                                               jbyteArray buffer, jint length) {
    jbyte *bytes = (*env)->GetByteArrayElements(env, buffer, NULL);
    ssize_t n = write(fd, bytes, (size_t) length);
    (*env)->ReleaseByteArrayElements(env, buffer, bytes, JNI_ABORT);
    if (n < 0) return -1;
    return (jint) n;
}

JNIEXPORT jint JNICALL
Java_com_scode_ide_TerminalSession_nativeSetSize(JNIEnv *env, jclass clazz, jint fd,
                                                 jint rows, jint cols) {
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short) rows;
    ws.ws_col = (unsigned short) cols;
    ws.ws_xpixel = 0;
    ws.ws_ypixel = 0;
    if (ioctl(fd, TIOCSWINSZ, &ws) < 0) return -1;
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_scode_ide_TerminalSession_nativeClose(JNIEnv *env, jclass clazz, jint fd) {
    return close(fd);
}

JNIEXPORT jint JNICALL
Java_com_scode_ide_TerminalSession_nativeWaitPid(JNIEnv *env, jclass clazz, jint pid) {
    int status = 0;
    pid_t r;
    do {
        r = waitpid((pid_t) pid, &status, 0);
    } while (r < 0 && errno == EINTR);
    if (r < 0) return -1;
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_scode_ide_TerminalSession_nativeKill(JNIEnv *env, jclass clazz, jint pid, jint sig) {
    return kill((pid_t) pid, sig);
}
