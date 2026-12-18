#include "github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative.h"
#include "github_kasuminova_ssoptimizer_common_runtime_NativeRuntime.h"

#include <jni.h>

#include <cstdint>
#include <cstring>
#include <deque>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

#if defined(__linux__)
#include <dlfcn.h>

namespace {

// libdbus-1 稳定 C ABI 常量与结构体定义（运行时通过 dlopen 加载 libdbus-1.so.3，无编译期链接依赖）
constexpr int kDbusBusSession = 0;
constexpr int kDbusMessageTypeSignal = 4;

constexpr int kDbusTypeInvalid = 0;
constexpr int kDbusTypeBoolean = 'b';
constexpr int kDbusTypeInt32 = 'i';
constexpr int kDbusTypeUint32 = 'u';
constexpr int kDbusTypeUint64 = 't';
constexpr int kDbusTypeString = 's';
constexpr int kDbusTypeObjectPath = 'o';
constexpr int kDbusTypeArray = 'a';
constexpr int kDbusTypeStruct = 'r';
constexpr int kDbusTypeVariant = 'v';

constexpr uint64_t kCapClientSideUI = (1ULL << 0);
constexpr uint64_t kCapPreedit = (1ULL << 1);
constexpr uint64_t kCapFormattedPreedit = (1ULL << 4);
constexpr uint64_t kCapReportKeyRepeat = (1ULL << 38);
constexpr uint64_t kCapClientSideInputPanel = (1ULL << 39);
constexpr uint64_t kDesiredCapability =
        kCapClientSideUI | kCapPreedit | kCapFormattedPreedit | kCapReportKeyRepeat | kCapClientSideInputPanel;

constexpr uint32_t kBatchEventCommitString = 0;
constexpr uint32_t kBatchEventUpdateFormattedPreedit = 1;

constexpr int kDbusTimeoutMs = 1500;
constexpr size_t kMaxCommittedQueue = 512;

using dbus_bool_t = uint32_t;

struct DBusConnection;
struct DBusMessage;

struct DBusError {
    const char* name;
    const char* message;
    unsigned int dummy1 : 1;
    unsigned int dummy2 : 1;
    unsigned int dummy3 : 1;
    unsigned int dummy4 : 1;
    unsigned int dummy5 : 1;
    void* padding1;
};

struct DBusMessageIter {
    void* dummy1;
    void* dummy2;
    uint32_t dummy3;
    int dummy4;
    int dummy5;
    int dummy6;
    int dummy7;
    int dummy8;
    int dummy9;
    int dummy10;
    int dummy11;
    int pad1;
    void* pad2;
    void* pad3;
};

struct DbusApi {
    void* lib = nullptr;
    bool attempted = false;
    bool loaded = false;

    void (*error_init)(DBusError*) = nullptr;
    void (*error_free)(DBusError*) = nullptr;
    dbus_bool_t (*error_is_set)(const DBusError*) = nullptr;

    DBusConnection* (*bus_get_private)(int, DBusError*) = nullptr;
    void (*bus_add_match)(DBusConnection*, const char*, DBusError*) = nullptr;
    void (*connection_set_exit_on_disconnect)(DBusConnection*, dbus_bool_t) = nullptr;
    void (*connection_close)(DBusConnection*) = nullptr;
    void (*connection_unref)(DBusConnection*) = nullptr;
    dbus_bool_t (*connection_send)(DBusConnection*, DBusMessage*, uint32_t*) = nullptr;
    void (*connection_flush)(DBusConnection*) = nullptr;
    DBusMessage* (*connection_send_with_reply_and_block)(DBusConnection*, DBusMessage*, int, DBusError*) = nullptr;
    dbus_bool_t (*connection_read_write)(DBusConnection*, int) = nullptr;
    DBusMessage* (*connection_pop_message)(DBusConnection*) = nullptr;

    DBusMessage* (*message_new_method_call)(const char*, const char*, const char*, const char*) = nullptr;
    void (*message_unref)(DBusMessage*) = nullptr;
    int (*message_get_type)(DBusMessage*) = nullptr;
    dbus_bool_t (*message_is_signal)(DBusMessage*, const char*, const char*) = nullptr;
    const char* (*message_get_path)(DBusMessage*) = nullptr;

    void (*message_iter_init_append)(DBusMessage*, DBusMessageIter*) = nullptr;
    dbus_bool_t (*message_iter_open_container)(DBusMessageIter*, int, const char*, DBusMessageIter*) = nullptr;
    dbus_bool_t (*message_iter_close_container)(DBusMessageIter*, DBusMessageIter*) = nullptr;
    dbus_bool_t (*message_iter_append_basic)(DBusMessageIter*, int, const void*) = nullptr;

    dbus_bool_t (*message_iter_init)(DBusMessage*, DBusMessageIter*) = nullptr;
    int (*message_iter_get_arg_type)(DBusMessageIter*) = nullptr;
    dbus_bool_t (*message_iter_next)(DBusMessageIter*) = nullptr;
    void (*message_iter_recurse)(DBusMessageIter*, DBusMessageIter*) = nullptr;
    void (*message_iter_get_basic)(DBusMessageIter*, void*) = nullptr;
};

DbusApi g_dbus;
std::mutex g_dbus_load_mutex;
thread_local std::string g_last_error;

void setLastError(const std::string& msg) {
    g_last_error = msg;
}

void clearLastError() {
    g_last_error.clear();
}

template <typename Fn>
bool loadSymbol(void* lib, const char* name, Fn& out) {
    void* sym = dlsym(lib, name);
    if (sym == nullptr) {
        setLastError(std::string("dlsym 缺少符号: ") + name);
        return false;
    }
    out = reinterpret_cast<Fn>(sym);
    return true;
}

bool ensureDbusLoaded() {
    std::lock_guard<std::mutex> lock(g_dbus_load_mutex);
    if (g_dbus.attempted) {
        return g_dbus.loaded;
    }
    g_dbus.attempted = true;

    void* lib = dlopen("libdbus-1.so.3", RTLD_LAZY | RTLD_LOCAL);
    if (lib == nullptr) {
        lib = dlopen("libdbus-1.so", RTLD_LAZY | RTLD_LOCAL);
    }
    if (lib == nullptr) {
        const char* err = dlerror();
        setLastError(std::string("dlopen libdbus-1 失败: ") + (err != nullptr ? err : "unknown"));
        return false;
    }

    bool ok = true;
    ok = ok && loadSymbol(lib, "dbus_error_init", g_dbus.error_init);
    ok = ok && loadSymbol(lib, "dbus_error_free", g_dbus.error_free);
    ok = ok && loadSymbol(lib, "dbus_error_is_set", g_dbus.error_is_set);
    ok = ok && loadSymbol(lib, "dbus_bus_get_private", g_dbus.bus_get_private);
    ok = ok && loadSymbol(lib, "dbus_bus_add_match", g_dbus.bus_add_match);
    ok = ok && loadSymbol(lib, "dbus_connection_set_exit_on_disconnect", g_dbus.connection_set_exit_on_disconnect);
    ok = ok && loadSymbol(lib, "dbus_connection_close", g_dbus.connection_close);
    ok = ok && loadSymbol(lib, "dbus_connection_unref", g_dbus.connection_unref);
    ok = ok && loadSymbol(lib, "dbus_connection_send", g_dbus.connection_send);
    ok = ok && loadSymbol(lib, "dbus_connection_flush", g_dbus.connection_flush);
    ok = ok && loadSymbol(lib, "dbus_connection_send_with_reply_and_block", g_dbus.connection_send_with_reply_and_block);
    ok = ok && loadSymbol(lib, "dbus_connection_read_write", g_dbus.connection_read_write);
    ok = ok && loadSymbol(lib, "dbus_connection_pop_message", g_dbus.connection_pop_message);
    ok = ok && loadSymbol(lib, "dbus_message_new_method_call", g_dbus.message_new_method_call);
    ok = ok && loadSymbol(lib, "dbus_message_unref", g_dbus.message_unref);
    ok = ok && loadSymbol(lib, "dbus_message_get_type", g_dbus.message_get_type);
    ok = ok && loadSymbol(lib, "dbus_message_is_signal", g_dbus.message_is_signal);
    ok = ok && loadSymbol(lib, "dbus_message_get_path", g_dbus.message_get_path);
    ok = ok && loadSymbol(lib, "dbus_message_iter_init_append", g_dbus.message_iter_init_append);
    ok = ok && loadSymbol(lib, "dbus_message_iter_open_container", g_dbus.message_iter_open_container);
    ok = ok && loadSymbol(lib, "dbus_message_iter_close_container", g_dbus.message_iter_close_container);
    ok = ok && loadSymbol(lib, "dbus_message_iter_append_basic", g_dbus.message_iter_append_basic);
    ok = ok && loadSymbol(lib, "dbus_message_iter_init", g_dbus.message_iter_init);
    ok = ok && loadSymbol(lib, "dbus_message_iter_get_arg_type", g_dbus.message_iter_get_arg_type);
    ok = ok && loadSymbol(lib, "dbus_message_iter_next", g_dbus.message_iter_next);
    ok = ok && loadSymbol(lib, "dbus_message_iter_recurse", g_dbus.message_iter_recurse);
    ok = ok && loadSymbol(lib, "dbus_message_iter_get_basic", g_dbus.message_iter_get_basic);

    if (!ok) {
        dlclose(lib);
        return false;
    }

    g_dbus.lib = lib;
    g_dbus.loaded = true;
    clearLastError();
    return true;
}

struct Fcitx5Context {
    std::mutex mutex;
    DBusConnection* conn = nullptr;
    std::string serviceName;
    std::string icPath;

    std::string preedit;
    int32_t preeditCursor = 0;
    std::string auxUp;
    std::string auxDown;
    std::vector<std::pair<std::string, std::string>> candidates;
    int32_t selectedIndex = -1;
    bool vertical = false;
    bool hasPrev = false;
    bool hasNext = false;

    std::deque<std::string> committedQueue;
};

std::string formatDbusError(const DBusError& err) {
    std::string out;
    if (err.name != nullptr) {
        out += err.name;
    }
    if (err.message != nullptr) {
        if (!out.empty()) {
            out += ": ";
        }
        out += err.message;
    }
    return out;
}

void pushCommitted(Fcitx5Context* ctx, const std::string& text) {
    if (text.empty()) {
        return;
    }
    if (ctx->committedQueue.size() >= kMaxCommittedQueue) {
        ctx->committedQueue.pop_front();
    }
    ctx->committedQueue.push_back(text);
}

std::string readFormattedTextArray(DBusMessageIter* iter) {
    std::string result;
    if (g_dbus.message_iter_get_arg_type(iter) != kDbusTypeArray) {
        return result;
    }
    DBusMessageIter arrayIter{};
    g_dbus.message_iter_recurse(iter, &arrayIter);
    while (g_dbus.message_iter_get_arg_type(&arrayIter) == kDbusTypeStruct) {
        DBusMessageIter structIter{};
        g_dbus.message_iter_recurse(&arrayIter, &structIter);
        if (g_dbus.message_iter_get_arg_type(&structIter) == kDbusTypeString) {
            const char* part = nullptr;
            g_dbus.message_iter_get_basic(&structIter, &part);
            if (part != nullptr) {
                result += part;
            }
        }
        g_dbus.message_iter_next(&arrayIter);
    }
    return result;
}

void readCandidatesArray(DBusMessageIter* iter, std::vector<std::pair<std::string, std::string>>& out) {
    out.clear();
    if (g_dbus.message_iter_get_arg_type(iter) != kDbusTypeArray) {
        return;
    }
    DBusMessageIter arrayIter{};
    g_dbus.message_iter_recurse(iter, &arrayIter);
    while (g_dbus.message_iter_get_arg_type(&arrayIter) == kDbusTypeStruct) {
        DBusMessageIter structIter{};
        g_dbus.message_iter_recurse(&arrayIter, &structIter);
        std::string label;
        std::string text;
        if (g_dbus.message_iter_get_arg_type(&structIter) == kDbusTypeString) {
            const char* rawLabel = nullptr;
            g_dbus.message_iter_get_basic(&structIter, &rawLabel);
            if (rawLabel != nullptr) {
                label = rawLabel;
            }
        }
        if (g_dbus.message_iter_next(&structIter)
                && g_dbus.message_iter_get_arg_type(&structIter) == kDbusTypeString) {
            const char* rawText = nullptr;
            g_dbus.message_iter_get_basic(&structIter, &rawText);
            if (rawText != nullptr) {
                text = rawText;
            }
        }
        out.emplace_back(std::move(label), std::move(text));
        g_dbus.message_iter_next(&arrayIter);
    }
}

void handleFormattedPreeditArgs(Fcitx5Context* ctx, DBusMessageIter* iter) {
    ctx->preedit = readFormattedTextArray(iter);
    if (g_dbus.message_iter_next(iter) && g_dbus.message_iter_get_arg_type(iter) == kDbusTypeInt32) {
        int32_t cursor = 0;
        g_dbus.message_iter_get_basic(iter, &cursor);
        ctx->preeditCursor = cursor;
    } else {
        ctx->preeditCursor = static_cast<int32_t>(ctx->preedit.size());
    }
}

void handleUpdateClientSideUISignal(Fcitx5Context* ctx, DBusMessage* msg) {
    DBusMessageIter iter{};
    if (!g_dbus.message_iter_init(msg, &iter)) {
        return;
    }
    // 0: panelPreedit a(si)
    std::string panelPreedit = readFormattedTextArray(&iter);
    int32_t panelCursor = -1;
    // 1: cursorPos i
    if (g_dbus.message_iter_next(&iter) && g_dbus.message_iter_get_arg_type(&iter) == kDbusTypeInt32) {
        g_dbus.message_iter_get_basic(&iter, &panelCursor);
    }
    if (!panelPreedit.empty() && ctx->preedit.empty()) {
        ctx->preedit = panelPreedit;
        ctx->preeditCursor = panelCursor >= 0 ? panelCursor : static_cast<int32_t>(panelPreedit.size());
    }
    // 2: auxUp a(si)
    if (g_dbus.message_iter_next(&iter)) {
        ctx->auxUp = readFormattedTextArray(&iter);
    }
    // 3: auxDown a(si)
    if (g_dbus.message_iter_next(&iter)) {
        ctx->auxDown = readFormattedTextArray(&iter);
    }
    // 4: candidates a(ss)
    if (g_dbus.message_iter_next(&iter)) {
        readCandidatesArray(&iter, ctx->candidates);
    }
    // 5: candidateIndex i
    if (g_dbus.message_iter_next(&iter) && g_dbus.message_iter_get_arg_type(&iter) == kDbusTypeInt32) {
        g_dbus.message_iter_get_basic(&iter, &ctx->selectedIndex);
    }
    // 6: layoutHint i (0=NotSet, 1=Vertical, 2=Horizontal)
    if (g_dbus.message_iter_next(&iter) && g_dbus.message_iter_get_arg_type(&iter) == kDbusTypeInt32) {
        int32_t layoutHint = 0;
        g_dbus.message_iter_get_basic(&iter, &layoutHint);
        ctx->vertical = (layoutHint == 1);
    }
    // 7: hasPrev b
    if (g_dbus.message_iter_next(&iter) && g_dbus.message_iter_get_arg_type(&iter) == kDbusTypeBoolean) {
        dbus_bool_t v = 0;
        g_dbus.message_iter_get_basic(&iter, &v);
        ctx->hasPrev = (v != 0);
    }
    // 8: hasNext b
    if (g_dbus.message_iter_next(&iter) && g_dbus.message_iter_get_arg_type(&iter) == kDbusTypeBoolean) {
        dbus_bool_t v = 0;
        g_dbus.message_iter_get_basic(&iter, &v);
        ctx->hasNext = (v != 0);
    }
}

void processSingleIncomingMessage(Fcitx5Context* ctx, DBusMessage* msg) {
    if (msg == nullptr || g_dbus.message_get_type(msg) != kDbusMessageTypeSignal) {
        return;
    }
    const char* path = g_dbus.message_get_path(msg);
    if (path == nullptr || ctx->icPath != path) {
        return;
    }
    const char* iface = "org.fcitx.Fcitx.InputContext1";
    if (g_dbus.message_is_signal(msg, iface, "CommitString")) {
        DBusMessageIter iter{};
        if (g_dbus.message_iter_init(msg, &iter) && g_dbus.message_iter_get_arg_type(&iter) == kDbusTypeString) {
            const char* text = nullptr;
            g_dbus.message_iter_get_basic(&iter, &text);
            if (text != nullptr) {
                pushCommitted(ctx, text);
            }
        }
    } else if (g_dbus.message_is_signal(msg, iface, "UpdateFormattedPreedit")) {
        DBusMessageIter iter{};
        if (g_dbus.message_iter_init(msg, &iter)) {
            handleFormattedPreeditArgs(ctx, &iter);
        }
    } else if (g_dbus.message_is_signal(msg, iface, "UpdateClientSideUI")) {
        handleUpdateClientSideUISignal(ctx, msg);
    }
}

void drainIncomingMessagesLocked(Fcitx5Context* ctx) {
    if (ctx->conn == nullptr) {
        return;
    }
    g_dbus.connection_read_write(ctx->conn, 0);
    while (DBusMessage* msg = g_dbus.connection_pop_message(ctx->conn)) {
        processSingleIncomingMessage(ctx, msg);
        g_dbus.message_unref(msg);
    }
}

bool sendNoArgIcMethodLocked(Fcitx5Context* ctx, const char* method) {
    if (ctx->conn == nullptr || ctx->icPath.empty()) {
        return false;
    }
    DBusMessage* msg = g_dbus.message_new_method_call(
            ctx->serviceName.c_str(),
            ctx->icPath.c_str(),
            "org.fcitx.Fcitx.InputContext1",
            method);
    if (msg == nullptr) {
        return false;
    }
    dbus_bool_t ok = g_dbus.connection_send(ctx->conn, msg, nullptr);
    g_dbus.connection_flush(ctx->conn);
    g_dbus.message_unref(msg);
    return ok != 0;
}

bool createInputContextOnService(DBusConnection* conn, const char* serviceName, std::string& outPath) {
    DBusMessage* msg = g_dbus.message_new_method_call(
            serviceName,
            "/org/freedesktop/portal/inputmethod",
            "org.fcitx.Fcitx.InputMethod1",
            "CreateInputContext");
    if (msg == nullptr) {
        return false;
    }

    DBusMessageIter args{};
    DBusMessageIter arrayIter{};
    DBusMessageIter structIter{};
    g_dbus.message_iter_init_append(msg, &args);
    const char* key = "program";
    const char* val = "starsector";
    bool encoded = false;
    if (g_dbus.message_iter_open_container(&args, kDbusTypeArray, "(ss)", &arrayIter)) {
        bool structOk = false;
        if (g_dbus.message_iter_open_container(&arrayIter, kDbusTypeStruct, nullptr, &structIter)) {
            const bool fieldsOk = g_dbus.message_iter_append_basic(&structIter, kDbusTypeString, &key)
                    && g_dbus.message_iter_append_basic(&structIter, kDbusTypeString, &val);
            const bool closedStruct = g_dbus.message_iter_close_container(&arrayIter, &structIter) != 0;
            structOk = fieldsOk && closedStruct;
        }
        const bool closedArray = g_dbus.message_iter_close_container(&args, &arrayIter) != 0;
        encoded = structOk && closedArray;
    }
    if (!encoded) {
        g_dbus.message_unref(msg);
        setLastError("failed to encode CreateInputContext arguments");
        return false;
    }

    DBusError err{};
    g_dbus.error_init(&err);
    DBusMessage* reply = g_dbus.connection_send_with_reply_and_block(conn, msg, kDbusTimeoutMs, &err);
    g_dbus.message_unref(msg);

    if (g_dbus.error_is_set(&err) || reply == nullptr) {
        setLastError(formatDbusError(err));
        g_dbus.error_free(&err);
        if (reply != nullptr) {
            g_dbus.message_unref(reply);
        }
        return false;
    }
    g_dbus.error_free(&err);

    DBusMessageIter replyIter{};
    bool parsed = false;
    if (g_dbus.message_iter_init(reply, &replyIter)
            && g_dbus.message_iter_get_arg_type(&replyIter) == kDbusTypeObjectPath) {
        const char* path = nullptr;
        g_dbus.message_iter_get_basic(&replyIter, &path);
        if (path != nullptr && path[0] != '\0') {
            outPath = path;
            parsed = true;
        }
    }
    g_dbus.message_unref(reply);
    return parsed;
}

bool setCapabilityLocked(Fcitx5Context* ctx, uint64_t cap) {
    DBusMessage* msg = g_dbus.message_new_method_call(
            ctx->serviceName.c_str(),
            ctx->icPath.c_str(),
            "org.fcitx.Fcitx.InputContext1",
            "SetCapability");
    if (msg == nullptr) {
        return false;
    }
    DBusMessageIter args{};
    g_dbus.message_iter_init_append(msg, &args);
    g_dbus.message_iter_append_basic(&args, kDbusTypeUint64, &cap);

    DBusError err{};
    g_dbus.error_init(&err);
    DBusMessage* reply = g_dbus.connection_send_with_reply_and_block(ctx->conn, msg, kDbusTimeoutMs, &err);
    g_dbus.message_unref(msg);
    bool ok = !g_dbus.error_is_set(&err) && reply != nullptr;
    if (!ok) {
        setLastError(formatDbusError(err));
    }
    g_dbus.error_free(&err);
    if (reply != nullptr) {
        g_dbus.message_unref(reply);
    }
    return ok;
}

void parseBatchEventsLocked(Fcitx5Context* ctx, DBusMessageIter* eventsArrayIter) {
    if (g_dbus.message_iter_get_arg_type(eventsArrayIter) != kDbusTypeArray) {
        return;
    }
    DBusMessageIter elemIter{};
    g_dbus.message_iter_recurse(eventsArrayIter, &elemIter);
    while (g_dbus.message_iter_get_arg_type(&elemIter) == kDbusTypeStruct) {
        DBusMessageIter structIter{};
        g_dbus.message_iter_recurse(&elemIter, &structIter);
        uint32_t eventType = 0xFFFFFFFFU;
        if (g_dbus.message_iter_get_arg_type(&structIter) == kDbusTypeUint32) {
            g_dbus.message_iter_get_basic(&structIter, &eventType);
        }
        if (g_dbus.message_iter_next(&structIter)
                && g_dbus.message_iter_get_arg_type(&structIter) == kDbusTypeVariant) {
            DBusMessageIter varIter{};
            g_dbus.message_iter_recurse(&structIter, &varIter);
            if (eventType == kBatchEventCommitString
                    && g_dbus.message_iter_get_arg_type(&varIter) == kDbusTypeString) {
                const char* committed = nullptr;
                g_dbus.message_iter_get_basic(&varIter, &committed);
                if (committed != nullptr) {
                    pushCommitted(ctx, committed);
                }
            } else if (eventType == kBatchEventUpdateFormattedPreedit
                    && g_dbus.message_iter_get_arg_type(&varIter) == kDbusTypeStruct) {
                DBusMessageIter preeditTupleIter{};
                g_dbus.message_iter_recurse(&varIter, &preeditTupleIter);
                handleFormattedPreeditArgs(ctx, &preeditTupleIter);
            }
        }
        g_dbus.message_iter_next(&elemIter);
    }
}

jstring utf8ToJstring(JNIEnv* env, const std::string& utf8) {
    if (utf8.empty()) {
        return env->NewString(nullptr, 0);
    }
    std::u16string utf16;
    utf16.reserve(utf8.size());
    const auto* data = reinterpret_cast<const unsigned char*>(utf8.data());
    const size_t len = utf8.size();
    size_t i = 0;
    while (i < len) {
        uint32_t cp = 0xFFFD;
        const unsigned char b0 = data[i];
        if (b0 < 0x80) {
            cp = b0;
            i += 1;
        } else if ((b0 & 0xE0) == 0xC0 && i + 1 < len) {
            const unsigned char b1 = data[i + 1];
            if ((b1 & 0xC0) == 0x80) {
                const uint32_t decoded = ((b0 & 0x1Fu) << 6) | (b1 & 0x3Fu);
                if (decoded >= 0x80) {
                    cp = decoded;
                    i += 2;
                } else {
                    i += 1;
                }
            } else {
                i += 1;
            }
        } else if ((b0 & 0xF0) == 0xE0 && i + 2 < len) {
            const unsigned char b1 = data[i + 1];
            const unsigned char b2 = data[i + 2];
            if ((b1 & 0xC0) == 0x80 && (b2 & 0xC0) == 0x80) {
                const uint32_t decoded = ((b0 & 0x0Fu) << 12) | ((b1 & 0x3Fu) << 6) | (b2 & 0x3Fu);
                if (decoded >= 0x800 && (decoded < 0xD800 || decoded > 0xDFFF)) {
                    cp = decoded;
                    i += 3;
                } else {
                    i += 1;
                }
            } else {
                i += 1;
            }
        } else if ((b0 & 0xF8) == 0xF0 && i + 3 < len) {
            const unsigned char b1 = data[i + 1];
            const unsigned char b2 = data[i + 2];
            const unsigned char b3 = data[i + 3];
            if ((b1 & 0xC0) == 0x80 && (b2 & 0xC0) == 0x80 && (b3 & 0xC0) == 0x80) {
                const uint32_t decoded = ((b0 & 0x07u) << 18)
                        | ((b1 & 0x3Fu) << 12)
                        | ((b2 & 0x3Fu) << 6)
                        | (b3 & 0x3Fu);
                if (decoded >= 0x10000 && decoded <= 0x10FFFF) {
                    cp = decoded;
                    i += 4;
                } else {
                    i += 1;
                }
            } else {
                i += 1;
            }
        } else {
            i += 1;
        }

        if (cp <= 0xFFFF) {
            utf16.push_back(static_cast<char16_t>(cp));
        } else {
            const uint32_t offset = cp - 0x10000u;
            utf16.push_back(static_cast<char16_t>(0xD800u + (offset >> 10)));
            utf16.push_back(static_cast<char16_t>(0xDC00u + (offset & 0x3FFu)));
        }
    }
    return env->NewString(reinterpret_cast<const jchar*>(utf16.data()), static_cast<jsize>(utf16.size()));
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeIsSupported(JNIEnv*, jclass) {
    return ensureDbusLoaded() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeConnect(JNIEnv*, jclass) {
    if (!ensureDbusLoaded()) {
        return 0;
    }
    DBusError err{};
    g_dbus.error_init(&err);
    DBusConnection* conn = g_dbus.bus_get_private(kDbusBusSession, &err);
    if (g_dbus.error_is_set(&err) || conn == nullptr) {
        setLastError(formatDbusError(err));
        g_dbus.error_free(&err);
        if (conn != nullptr) {
            g_dbus.connection_close(conn);
            g_dbus.connection_unref(conn);
        }
        return 0;
    }
    g_dbus.error_free(&err);
    g_dbus.connection_set_exit_on_disconnect(conn, 0);

    std::string icPath;
    std::string serviceName;
    const char* candidates[] = {"org.fcitx.Fcitx5", "org.freedesktop.portal.Fcitx"};
    for (const char* service : candidates) {
        if (createInputContextOnService(conn, service, icPath)) {
            serviceName = service;
            break;
        }
    }
    if (icPath.empty()) {
        g_dbus.connection_close(conn);
        g_dbus.connection_unref(conn);
        return 0;
    }

    auto* ctx = new Fcitx5Context();
    ctx->conn = conn;
    ctx->serviceName = std::move(serviceName);
    ctx->icPath = std::move(icPath);

    std::string matchRule = "type='signal',interface='org.fcitx.Fcitx.InputContext1',path='" + ctx->icPath + "'";
    DBusError matchErr{};
    g_dbus.error_init(&matchErr);
    g_dbus.bus_add_match(conn, matchRule.c_str(), &matchErr);
    g_dbus.error_free(&matchErr);
    g_dbus.connection_flush(conn);

    if (!setCapabilityLocked(ctx, kDesiredCapability)) {
        sendNoArgIcMethodLocked(ctx, "DestroyIC");
        g_dbus.connection_close(conn);
        g_dbus.connection_unref(conn);
        delete ctx;
        return 0;
    }

    drainIncomingMessagesLocked(ctx);
    clearLastError();
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeDisconnect(JNIEnv*, jclass, jlong handle) {
    auto* ctx = reinterpret_cast<Fcitx5Context*>(handle);
    if (ctx == nullptr) {
        return;
    }
    {
        std::lock_guard<std::mutex> lock(ctx->mutex);
        if (ctx->conn != nullptr) {
            sendNoArgIcMethodLocked(ctx, "DestroyIC");
            g_dbus.connection_close(ctx->conn);
            g_dbus.connection_unref(ctx->conn);
            ctx->conn = nullptr;
        }
    }
    delete ctx;
}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeFocusIn(JNIEnv*, jclass, jlong handle) {
    auto* ctx = reinterpret_cast<Fcitx5Context*>(handle);
    if (ctx == nullptr) {
        return;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    sendNoArgIcMethodLocked(ctx, "FocusIn");
}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeFocusOut(JNIEnv*, jclass, jlong handle) {
    auto* ctx = reinterpret_cast<Fcitx5Context*>(handle);
    if (ctx == nullptr) {
        return;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    ctx->preedit.clear();
    ctx->preeditCursor = 0;
    ctx->auxUp.clear();
    ctx->auxDown.clear();
    ctx->candidates.clear();
    ctx->selectedIndex = -1;
    ctx->hasPrev = false;
    ctx->hasNext = false;
    sendNoArgIcMethodLocked(ctx, "FocusOut");
}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeReset(JNIEnv*, jclass, jlong handle) {
    auto* ctx = reinterpret_cast<Fcitx5Context*>(handle);
    if (ctx == nullptr) {
        return;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    ctx->preedit.clear();
    ctx->preeditCursor = 0;
    ctx->auxUp.clear();
    ctx->auxDown.clear();
    ctx->candidates.clear();
    ctx->selectedIndex = -1;
    ctx->hasPrev = false;
    ctx->hasNext = false;
    sendNoArgIcMethodLocked(ctx, "Reset");
}

JNIEXPORT jboolean JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeProcessKeyEvent(
        JNIEnv*, jclass, jlong handle, jint keyval, jint keycode, jint state, jboolean isRelease, jint timeMs) {
    auto* ctx = reinterpret_cast<Fcitx5Context*>(handle);
    if (ctx == nullptr) {
        return JNI_FALSE;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    if (ctx->conn == nullptr) {
        return JNI_FALSE;
    }

    DBusMessage* msg = g_dbus.message_new_method_call(
            ctx->serviceName.c_str(),
            ctx->icPath.c_str(),
            "org.fcitx.Fcitx.InputContext1",
            "ProcessKeyEventBatch");
    if (msg == nullptr) {
        return JNI_FALSE;
    }

    uint32_t uKeyval = static_cast<uint32_t>(keyval);
    uint32_t uKeycode = static_cast<uint32_t>(keycode);
    uint32_t uState = static_cast<uint32_t>(state);
    dbus_bool_t bRelease = isRelease == JNI_TRUE ? 1 : 0;
    uint32_t uTime = static_cast<uint32_t>(timeMs);

    DBusMessageIter args{};
    g_dbus.message_iter_init_append(msg, &args);
    g_dbus.message_iter_append_basic(&args, kDbusTypeUint32, &uKeyval);
    g_dbus.message_iter_append_basic(&args, kDbusTypeUint32, &uKeycode);
    g_dbus.message_iter_append_basic(&args, kDbusTypeUint32, &uState);
    g_dbus.message_iter_append_basic(&args, kDbusTypeBoolean, &bRelease);
    g_dbus.message_iter_append_basic(&args, kDbusTypeUint32, &uTime);

    DBusError err{};
    g_dbus.error_init(&err);
    DBusMessage* reply = g_dbus.connection_send_with_reply_and_block(ctx->conn, msg, kDbusTimeoutMs, &err);
    g_dbus.message_unref(msg);

    if (g_dbus.error_is_set(&err) || reply == nullptr) {
        setLastError(formatDbusError(err));
        g_dbus.error_free(&err);
        if (reply != nullptr) {
            g_dbus.message_unref(reply);
        }
        return JNI_FALSE;
    }
    g_dbus.error_free(&err);

    dbus_bool_t handled = 0;
    DBusMessageIter replyIter{};
    if (g_dbus.message_iter_init(reply, &replyIter)) {
        parseBatchEventsLocked(ctx, &replyIter);
        if (g_dbus.message_iter_next(&replyIter)
                && g_dbus.message_iter_get_arg_type(&replyIter) == kDbusTypeBoolean) {
            g_dbus.message_iter_get_basic(&replyIter, &handled);
        }
    }
    g_dbus.message_unref(reply);

    drainIncomingMessagesLocked(ctx);
    return handled != 0 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativePollEvents(JNIEnv*, jclass, jlong handle) {
    auto* ctx = reinterpret_cast<Fcitx5Context*>(handle);
    if (ctx == nullptr) {
        return;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    drainIncomingMessagesLocked(ctx);
}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeSelectCandidate(
        JNIEnv*, jclass, jlong handle, jint index) {
    auto* ctx = reinterpret_cast<Fcitx5Context*>(handle);
    if (ctx == nullptr) {
        return;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    if (ctx->conn == nullptr) {
        return;
    }
    DBusMessage* msg = g_dbus.message_new_method_call(
            ctx->serviceName.c_str(),
            ctx->icPath.c_str(),
            "org.fcitx.Fcitx.InputContext1",
            "SelectCandidate");
    if (msg == nullptr) {
        return;
    }
    int32_t idx = static_cast<int32_t>(index);
    DBusMessageIter args{};
    g_dbus.message_iter_init_append(msg, &args);
    g_dbus.message_iter_append_basic(&args, kDbusTypeInt32, &idx);

    DBusError err{};
    g_dbus.error_init(&err);
    DBusMessage* reply = g_dbus.connection_send_with_reply_and_block(ctx->conn, msg, kDbusTimeoutMs, &err);
    g_dbus.message_unref(msg);
    g_dbus.error_free(&err);
    if (reply != nullptr) {
        g_dbus.message_unref(reply);
    }
    drainIncomingMessagesLocked(ctx);
}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativePrevPage(JNIEnv*, jclass, jlong handle) {
    auto* ctx = reinterpret_cast<Fcitx5Context*>(handle);
    if (ctx == nullptr) {
        return;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    sendNoArgIcMethodLocked(ctx, "PrevPage");
    drainIncomingMessagesLocked(ctx);
}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeNextPage(JNIEnv*, jclass, jlong handle) {
    auto* ctx = reinterpret_cast<Fcitx5Context*>(handle);
    if (ctx == nullptr) {
        return;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    sendNoArgIcMethodLocked(ctx, "NextPage");
    drainIncomingMessagesLocked(ctx);
}

JNIEXPORT jstring JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativePollCommittedText(
        JNIEnv* env, jclass, jlong handle) {
    auto* ctx = reinterpret_cast<Fcitx5Context*>(handle);
    if (ctx == nullptr) {
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    if (ctx->committedQueue.empty()) {
        return nullptr;
    }
    std::string text = std::move(ctx->committedQueue.front());
    ctx->committedQueue.pop_front();
    return utf8ToJstring(env, text);
}

JNIEXPORT jobjectArray JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeSnapshotState(
        JNIEnv* env, jclass, jlong handle) {
    auto* ctx = reinterpret_cast<Fcitx5Context*>(handle);
    if (ctx == nullptr) {
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    jclass strClass = env->FindClass("java/lang/String");
    if (strClass == nullptr) {
        return nullptr;
    }
    jsize total = static_cast<jsize>(8 + ctx->candidates.size() * 2);
    jobjectArray arr = env->NewObjectArray(total, strClass, nullptr);
    if (arr == nullptr) {
        return nullptr;
    }

    auto setStr = [&](jsize index, const std::string& val) {
        jstring s = utf8ToJstring(env, val);
        env->SetObjectArrayElement(arr, index, s);
        env->DeleteLocalRef(s);
    };

    setStr(0, ctx->preedit);
    setStr(1, std::to_string(ctx->preeditCursor));
    setStr(2, ctx->auxUp);
    setStr(3, ctx->auxDown);
    setStr(4, std::to_string(ctx->selectedIndex));
    setStr(5, ctx->vertical ? "1" : "0");
    setStr(6, ctx->hasPrev ? "1" : "0");
    setStr(7, ctx->hasNext ? "1" : "0");
    for (size_t i = 0; i < ctx->candidates.size(); ++i) {
        setStr(static_cast<jsize>(8 + i * 2), ctx->candidates[i].first);
        setStr(static_cast<jsize>(9 + i * 2), ctx->candidates[i].second);
    }
    return arr;
}

JNIEXPORT jstring JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeLastError(JNIEnv* env, jclass) {
    return utf8ToJstring(env, g_last_error);
}

}  // extern "C"

#else  // !defined(__linux__)

extern "C" {

JNIEXPORT jboolean JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeIsSupported(JNIEnv*, jclass) {
    return JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeConnect(JNIEnv*, jclass) {
    return 0;
}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeDisconnect(JNIEnv*, jclass, jlong) {}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeFocusIn(JNIEnv*, jclass, jlong) {}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeFocusOut(JNIEnv*, jclass, jlong) {}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeReset(JNIEnv*, jclass, jlong) {}

JNIEXPORT jboolean JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeProcessKeyEvent(
        JNIEnv*, jclass, jlong, jint, jint, jint, jboolean, jint) {
    return JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativePollEvents(JNIEnv*, jclass, jlong) {}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeSelectCandidate(JNIEnv*, jclass, jlong, jint) {}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativePrevPage(JNIEnv*, jclass, jlong) {}

JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeNextPage(JNIEnv*, jclass, jlong) {}

JNIEXPORT jstring JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativePollCommittedText(JNIEnv*, jclass, jlong) {
    return nullptr;
}

JNIEXPORT jobjectArray JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeSnapshotState(JNIEnv*, jclass, jlong) {
    return nullptr;
}

JNIEXPORT jstring JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_fcitx5_Fcitx5DbusNative_nativeLastError(JNIEnv* env, jclass) {
    static constexpr char16_t kMsg[] = u"Fcitx5 D-Bus 仅在 Linux 平台可用";
    return env->NewString(reinterpret_cast<const jchar*>(kMsg), static_cast<jsize>(sizeof(kMsg) / sizeof(char16_t) - 1));
}

}  // extern "C"

#endif

extern "C" {

JNIEXPORT jint JNICALL
Java_github_kasuminova_ssoptimizer_common_runtime_NativeRuntime_nativeImeAbiVersion(JNIEnv*, jclass) {
    return 1;
}

}  // extern "C"
