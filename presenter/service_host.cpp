/*
 * Same-app binder-RPC service host.
 *
 * droidlet has no binder driver and no servicemanager, but libbinder includes
 * binder RPC over a Unix domain socket.  A service declared with
 * android:process (or android:isolatedProcess) runs in a child droidlet
 * process; the two processes talk over a nameless socketpair:
 *
 *   parent: socketpair -> exec child -> RpcSession::getRootObject()
 *   child:  --service-host ... --rpc-fd N -> Service.onBind() -> RpcServer
 *
 * Only the launched app's own components use this path.  There is no service
 * manager registration, no cross-app lookup and no kernel binder.
 */

#include <jni.h>

#include <android_util_Binder.h>
#include <binder/IBinder.h>
#include <binder/Parcel.h>
#include <binder/RpcServer.h>
#include <binder/RpcSession.h>
#include <binder/unique_fd.h>
#include <log/log.h>

#include <fcntl.h>
#include <limits.h>
#include <signal.h>
#include <spawn.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

#include <cerrno>
#include <chrono>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

extern char** environ;

namespace {

using android::IBinder;
using android::RpcServer;
using android::RpcSession;
using android::sp;
using android::status_t;
using android::String8;

struct ServiceHost {
    pid_t pid = -1;
    int control_fd = -1;
    int client_fd = -1;
    sp<RpcSession> session;
    sp<IBinder> binder;
};

// Keyed by the native binder pointer behind the Java BinderProxy we hand to
// the app.  ibinderForJavaObject() returns that same pointer.
std::mutex gHostLock;
std::unordered_map<IBinder*, std::shared_ptr<ServiceHost>> gHosts;

// Children that have already installed the APK and initialised the runtime,
// waiting for a component assignment.  Apps with an app zygote start several
// content/GPU processes at once; pre-warming removes the runtime/install cost
// from that critical path.
std::mutex gPrewarmLock;
std::vector<std::shared_ptr<ServiceHost>> gPrewarmed;

// Child side: the RpcServer must stay alive for the process lifetime.
std::mutex gServerLock;
sp<RpcServer> gServer;

// Diagnostic serialization of child startup.  Gecko starts content processes
// in bursts and the parent's Renderer thread is sensitive to overlapping
// starts; DROIDLET_SERIALIZE_SERVICE_HOSTS=1 spawns one child at a time.
std::mutex gSpawnLock;

// Private transaction code used to ask the child host to stop its service
// gracefully (unbind + stop) before the parent tears down the session.
constexpr uint32_t kServiceHostStopTransaction = 0x7fffff01;

std::string jstringToString(JNIEnv* env, jstring value) {
    if (value == nullptr) {
        return {};
    }
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        return {};
    }
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

std::string executablePath() {
    char buf[PATH_MAX];
    ssize_t len = readlink("/proc/self/exe", buf, sizeof(buf) - 1);
    if (len <= 0) {
        return {};
    }
    buf[len] = '\0';
    return buf;
}

std::string errnoString() {
    return std::string(strerror(errno));
}

bool childAlive(pid_t pid) {
    if (pid <= 0) {
        return false;
    }
    int status = 0;
    pid_t result = waitpid(pid, &status, WNOHANG);
    // 0 means still running; -1 with ECHILD means it was already reaped.
    return result == 0;
}

sp<IBinder> waitForRoot(const std::shared_ptr<ServiceHost>& host,
                       const std::string& component) {
    sp<IBinder> root;
    for (int attempt = 0; attempt < 200; ++attempt) {
        root = host->session->getRootObject();
        if (root != nullptr) {
            return root;
        }
        if (!childAlive(host->pid)) {
            ALOGE("service host: child exited before publishing its binder");
            return nullptr;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
    }
    ALOGE("service host: timed out waiting for %s", component.c_str());
    return nullptr;
}

void terminateHost(const std::shared_ptr<ServiceHost>& host) {
    if (host == nullptr) {
        return;
    }
    if (host->control_fd >= 0) {
        close(host->control_fd);
        host->control_fd = -1;
    }
    if (host->client_fd >= 0) {
        close(host->client_fd);
        host->client_fd = -1;
    }
    if (host->binder != nullptr) {
        // Ask the child to run Service.onUnbind/onDestroy before we drop the
        // session.  A dead child just returns DEAD_OBJECT here.
        android::Parcel data;
        data.markForBinder(host->binder);
        (void)host->binder->transact(kServiceHostStopTransaction, data, nullptr,
                                     android::IBinder::FLAG_ONEWAY);
        if (host->pid > 0) {
            int status = 0;
            for (int i = 0; i < 40; ++i) {
                pid_t result = waitpid(host->pid, &status, WNOHANG);
                if (result == host->pid || (result < 0 && errno == ECHILD)) {
                    host->pid = -1;
                    break;
                }
                std::this_thread::sleep_for(std::chrono::milliseconds(25));
            }
        }
    }
    if (host->session != nullptr) {
        (void)host->session->shutdownAndWait(false);
        host->session.clear();
    }
    if (host->pid > 0) {
        kill(host->pid, SIGTERM);
        int status = 0;
        for (int i = 0; i < 40; ++i) {
            pid_t result = waitpid(host->pid, &status, WNOHANG);
            if (result == host->pid || (result < 0 && errno == ECHILD)) {
                host->pid = -1;
                break;
            }
            std::this_thread::sleep_for(std::chrono::milliseconds(50));
        }
        if (host->pid > 0) {
            kill(host->pid, SIGKILL);
            waitpid(host->pid, &status, 0);
            host->pid = -1;
        }
    }
    host->binder.clear();
}

bool spawnPrewarmedHost(const std::string& exe, const std::string& apk,
                        const std::string& data) {
    int rpc[2];
    int ctl[2];
    if (socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0, rpc) != 0) {
        ALOGE("service prewarm: rpc socketpair failed: %s", errnoString().c_str());
        return false;
    }
    if (socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0, ctl) != 0) {
        ALOGE("service prewarm: control socketpair failed: %s", errnoString().c_str());
        close(rpc[0]);
        close(rpc[1]);
        return false;
    }

    // Move the child ends above the fixed target descriptors so the spawn
    // file actions cannot collide with fd 3/4.
    const int rpc_child = fcntl(rpc[1], F_DUPFD_CLOEXEC, 10);
    const int ctl_child = fcntl(ctl[1], F_DUPFD_CLOEXEC, 10);
    close(rpc[1]);
    close(ctl[1]);
    if (rpc_child < 0 || ctl_child < 0) {
        ALOGE("service prewarm: fd duplication failed: %s", errnoString().c_str());
        if (rpc_child >= 0) close(rpc_child);
        if (ctl_child >= 0) close(ctl_child);
        close(rpc[0]);
        close(ctl[0]);
        return false;
    }

    std::vector<std::string> argv_strings = {
            exe,
            "--service-prewarm",
            apk,
            "--rpc-fd",
            "3",
            "--control-fd",
            "4",
    };
    if (!data.empty()) {
        argv_strings.emplace_back("--data");
        argv_strings.emplace_back(data);
    }
    std::vector<char*> argv;
    argv.reserve(argv_strings.size() + 1);
    for (std::string& value : argv_strings) {
        argv.push_back(const_cast<char*>(value.c_str()));
    }
    argv.push_back(nullptr);

    posix_spawn_file_actions_t actions;
    posix_spawn_file_actions_init(&actions);
    posix_spawn_file_actions_adddup2(&actions, rpc_child, 3);
    posix_spawn_file_actions_addclose(&actions, rpc_child);
    posix_spawn_file_actions_adddup2(&actions, ctl_child, 4);
    posix_spawn_file_actions_addclose(&actions, ctl_child);
    for (int fd : {rpc[0], ctl[0]}) {
        if (fd != 3 && fd != 4) {
            posix_spawn_file_actions_addclose(&actions, fd);
        }
    }

    pid_t pid = -1;
    const int spawn_status =
            posix_spawn(&pid, exe.c_str(), &actions, nullptr, argv.data(), environ);
    posix_spawn_file_actions_destroy(&actions);
    close(rpc_child);
    close(ctl_child);
    if (spawn_status != 0) {
        ALOGE("service prewarm: posix_spawn failed: %s", strerror(spawn_status));
        close(rpc[0]);
        close(ctl[0]);
        return false;
    }

    auto host = std::make_shared<ServiceHost>();
    host->pid = pid;
    host->control_fd = ctl[0];
    host->client_fd = rpc[0];
    // Do not start the RPC bootstrap yet: the child only starts its RpcServer
    // after it receives the component, and the bootstrap client would block
    // waiting for that handshake.

    {
        std::lock_guard<std::mutex> lock(gPrewarmLock);
        gPrewarmed.push_back(host);
    }
    ALOGW("service prewarm: child pid=%d ready for assignment", pid);
    return true;
}

std::shared_ptr<ServiceHost> takePrewarmedHost() {
    std::lock_guard<std::mutex> lock(gPrewarmLock);
    while (!gPrewarmed.empty()) {
        auto host = gPrewarmed.back();
        gPrewarmed.pop_back();
        if (host != nullptr && host->pid > 0 && childAlive(host->pid)) {
            return host;
        }
        if (host != nullptr) {
            terminateHost(host);
        }
    }
    return nullptr;
}

}  // namespace

extern "C" {

/*
 * Spawn a child that installs the APK and initialises the runtime without a
 * component, then waits for the parent to assign one over the control fd.
 * Used for apps with an app zygote so the GPU/content processes are already
 * warm when Gecko asks for their compositor surfaces.
 */
JNIEXPORT jboolean JNICALL
Java_android_app_DroidletLauncher_nativePrewarmServiceHost(JNIEnv* env, jclass, jstring apk,
                                                           jstring data_dir) {
    const std::string apk_path = jstringToString(env, apk);
    const std::string data = jstringToString(env, data_dir);
    if (apk_path.empty()) {
        ALOGE("service prewarm: missing APK");
        return JNI_FALSE;
    }
    const std::string exe = executablePath();
    if (exe.empty()) {
        ALOGE("service prewarm: cannot resolve /proc/self/exe");
        return JNI_FALSE;
    }
    return spawnPrewarmedHost(exe, apk_path, data) ? JNI_TRUE : JNI_FALSE;
}

/*
 * Starts a child droidlet process for a same-app service and returns the
 * service's binder through binder RPC.  The caller runs this off the app main
 * thread; startup pays full runtime initialization.
 */
JNIEXPORT jobject JNICALL
Java_android_app_DroidletLauncher_nativeStartServiceHost(JNIEnv* env, jclass, jstring apk,
                                                         jstring data_dir, jstring component,
                                                         jstring action) {
    const std::string apk_path = jstringToString(env, apk);
    const std::string data = jstringToString(env, data_dir);
    const std::string component_name = jstringToString(env, component);
    const std::string service_action = jstringToString(env, action);
    if (apk_path.empty() || component_name.empty()) {
        ALOGE("service host: missing APK or component");
        return nullptr;
    }

    const std::string exe = executablePath();
    if (exe.empty()) {
        ALOGE("service host: cannot resolve /proc/self/exe");
        return nullptr;
    }

    auto prewarmed = takePrewarmedHost();
    if (prewarmed != nullptr) {
        const std::string assignment = component_name + "\n" + service_action + "\n";
        bool assigned = false;
        if (prewarmed->control_fd >= 0) {
            size_t written = 0;
            while (written < assignment.size()) {
                const ssize_t n = write(prewarmed->control_fd, assignment.data() + written,
                                        assignment.size() - written);
                if (n > 0) {
                    written += static_cast<size_t>(n);
                } else if (n < 0 && errno == EINTR) {
                    continue;
                } else {
                    break;
                }
            }
            assigned = written == assignment.size();
            close(prewarmed->control_fd);
            prewarmed->control_fd = -1;
        }
        if (assigned) {
            prewarmed->session = RpcSession::make();
            prewarmed->session->setFileDescriptorTransportMode(
                    RpcSession::FileDescriptorTransportMode::UNIX);
            prewarmed->session->setMaxIncomingThreads(4);
            ::android::binder::unique_fd client_fd(prewarmed->client_fd);
            prewarmed->client_fd = -1;
            const status_t bootstrap = prewarmed->session->setupUnixDomainSocketBootstrapClient(
                    std::move(client_fd));
            if (bootstrap != android::OK) {
                ALOGE("service host: prewarmed bootstrap failed: %s", strerror(-bootstrap));
                assigned = false;
            }
        }
        if (assigned) {
            sp<IBinder> root = waitForRoot(prewarmed, component_name);
            if (root != nullptr) {
                prewarmed->binder = root;
                {
                    std::lock_guard<std::mutex> lock(gHostLock);
                    gHosts[root.get()] = prewarmed;
                }
                ALOGW("service host: %s ready pid=%d (prewarmed)", component_name.c_str(),
                      prewarmed->pid);
                spawnPrewarmedHost(exe, apk_path, data);
                return javaObjectForIBinder(env, root);
            }
        }
        ALOGE("service host: prewarmed child failed for %s", component_name.c_str());
        terminateHost(prewarmed);
    }

    std::unique_lock<std::mutex> spawnLock(gSpawnLock, std::defer_lock);
    if (std::getenv("DROIDLET_SERIALIZE_SERVICE_HOSTS") != nullptr) {
        spawnLock.lock();
    }

    int sockets[2];
    if (socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0, sockets) != 0) {
        ALOGE("service host: socketpair failed: %s", errnoString().c_str());
        return nullptr;
    }

    // The child gets the RPC end on a stable descriptor.  dup2 clears
    // FD_CLOEXEC, so the descriptor survives exec.
    const int child_fd = 3;
    std::vector<std::string> argv_strings = {
            exe,
            "--service-host",
            apk_path,
            component_name,
            "--rpc-fd",
            std::to_string(child_fd),
    };
    if (!service_action.empty()) {
        argv_strings.emplace_back("--service-action");
        argv_strings.emplace_back(service_action);
    }
    if (!data.empty()) {
        argv_strings.emplace_back("--data");
        argv_strings.emplace_back(data);
    }
    std::vector<char*> argv;
    argv.reserve(argv_strings.size() + 1);
    for (std::string& value : argv_strings) {
        argv.push_back(const_cast<char*>(value.c_str()));
    }
    argv.push_back(nullptr);

    posix_spawn_file_actions_t actions;
    posix_spawn_file_actions_init(&actions);
    // Keep the action order safe when socketpair() happened to allocate the
    // target descriptor: dup2 replaces it first, then unrelated ends close.
    if (sockets[0] != child_fd) {
        posix_spawn_file_actions_addclose(&actions, sockets[0]);
    }
    posix_spawn_file_actions_adddup2(&actions, sockets[1], child_fd);
    if (sockets[1] != child_fd) {
        posix_spawn_file_actions_addclose(&actions, sockets[1]);
    } else {
        // dup2(fd, fd) does not clear FD_CLOEXEC.
        fcntl(sockets[1], F_SETFD, 0);
    }

    pid_t pid = -1;
    int spawn_status = posix_spawn(&pid, exe.c_str(), &actions, nullptr, argv.data(), environ);
    posix_spawn_file_actions_destroy(&actions);
    close(sockets[1]);
    if (spawn_status != 0) {
        ALOGE("service host: posix_spawn failed: %s", strerror(spawn_status));
        close(sockets[0]);
        return nullptr;
    }

    auto host = std::make_shared<ServiceHost>();
    host->pid = pid;
    host->session = RpcSession::make();
    host->session->setFileDescriptorTransportMode(
            RpcSession::FileDescriptorTransportMode::UNIX);
    // ServiceConnection.linkToDeath() requires at least one incoming thread
    // on the client session, even when the interface itself never calls back.
    // Gecko's child processes also call back into the parent's
    // IProcessManager (surface allocator, editable parent, ...) while the
    // parent may already be inside a synchronous child transaction, so give
    // the session more than one incoming thread.
    host->session->setMaxIncomingThreads(4);

    ::android::binder::unique_fd client_fd(sockets[0]);
    status_t status = host->session->setupUnixDomainSocketBootstrapClient(
            std::move(client_fd));
    if (status != android::OK) {
        ALOGE("service host: bootstrap client failed: %s", strerror(-status));
        terminateHost(host);
        return nullptr;
    }

    // The child creates and binds the Service before it starts the RpcServer,
    // so the root object is normally available on the first query.  Retry to
    // cover the exec/startup window and stop early if the child dies.
    sp<IBinder> root;
    for (int attempt = 0; attempt < 200; ++attempt) {
        root = host->session->getRootObject();
        if (root != nullptr) {
            break;
        }
        if (!childAlive(pid)) {
            ALOGE("service host: child exited before publishing its binder");
            terminateHost(host);
            return nullptr;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
    }
    if (root == nullptr) {
        ALOGE("service host: timed out waiting for %s", component_name.c_str());
        terminateHost(host);
        return nullptr;
    }

    host->binder = root;
    {
        std::lock_guard<std::mutex> lock(gHostLock);
        gHosts[root.get()] = host;
    }
    ALOGW("service host: %s ready pid=%d", component_name.c_str(), pid);
    return javaObjectForIBinder(env, root);
}

/*
 * Child side: publish the Service.onBind() binder as the RPC root and start
 * the server on the socketpair end supplied by the parent.
 */
JNIEXPORT jboolean JNICALL
Java_android_app_DroidletLauncher_nativeServiceHostSetRoot(JNIEnv* env, jclass, jobject binder,
                                                           jint fd) {
    sp<IBinder> root = android::ibinderForJavaObject(env, binder);
    if (root == nullptr) {
        ALOGE("service host: onBind returned no binder");
        return JNI_FALSE;
    }
    if (fd < 0) {
        ALOGE("service host: missing RPC file descriptor");
        return JNI_FALSE;
    }

    sp<RpcServer> server = RpcServer::make();
    server->setSupportedFileDescriptorTransportModes(
            {RpcSession::FileDescriptorTransportMode::UNIX});
    server->setMaxThreads(4);

    status_t status = server->setupUnixDomainSocketBootstrapServer(
            ::android::binder::unique_fd(static_cast<int>(fd)));
    if (status != android::OK) {
        ALOGE("service host: bootstrap server failed: %s", strerror(-status));
        return JNI_FALSE;
    }
    server->setRootObject(root);
    server->start();

    {
        std::lock_guard<std::mutex> lock(gServerLock);
        gServer = server;
    }
    ALOGW("service host: RPC server started");
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_android_app_DroidletLauncher_nativeIsServiceHostAlive(JNIEnv* env, jclass, jobject binder) {
    sp<IBinder> native = android::ibinderForJavaObject(env, binder);
    if (native == nullptr) {
        return JNI_FALSE;
    }
    std::lock_guard<std::mutex> lock(gHostLock);
    auto it = gHosts.find(native.get());
    if (it == gHosts.end() || it->second == nullptr) {
        return JNI_FALSE;
    }
    return childAlive(it->second->pid) ? JNI_TRUE : JNI_FALSE;
}

/*
 * Parent side: stop the child process and tear down the RPC session.
 */
JNIEXPORT void JNICALL
Java_android_app_DroidletLauncher_nativeStopServiceHost(JNIEnv* env, jclass, jobject binder) {
    sp<IBinder> native = android::ibinderForJavaObject(env, binder);
    if (native == nullptr) {
        return;
    }

    std::shared_ptr<ServiceHost> host;
    {
        std::lock_guard<std::mutex> lock(gHostLock);
        auto it = gHosts.find(native.get());
        if (it != gHosts.end()) {
            host = it->second;
            gHosts.erase(it);
        }
    }
    if (host == nullptr) {
        return;
    }
    ALOGW("service host: stopping pid=%d", host->pid);
    terminateHost(host);
}

}  // extern "C"
