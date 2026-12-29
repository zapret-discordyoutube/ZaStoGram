/*
 * ZaStoGram: JNI functions Telegram does not have. Included by TgNetWrapper.cpp only.
 */

struct ConnectionDiagnosticsRequest {
    std::mutex mutex;
    std::condition_variable ready;
    bool completed = false;
    std::string result;
};

static std::mutex connectionDiagnosticsPendingMutex;
struct PendingConnectionDiagnostics {
    uint64_t token;
    std::chrono::steady_clock::time_point started;
};
static uint64_t connectionDiagnosticsToken;
static std::unordered_map<int32_t, PendingConnectionDiagnostics> connectionDiagnosticsPendingAccounts;

static MtProxyOptions readMtProxyOptions(JNIEnv *env, jobject options) {
    if (options == nullptr) {
        return MtProxyOptions();
    }
    MtProxyOptions nativeOptions;
    nativeOptions.tlsProfile = (int32_t) env->GetIntField(options, jclass_MtProxyOptions_tlsProfile);
    nativeOptions.clientHelloFragmentation = (int32_t) env->GetIntField(options, jclass_MtProxyOptions_clientHelloFragmentation);
    nativeOptions.connectionPatternMode = (int32_t) env->GetIntField(options, jclass_MtProxyOptions_connectionPatternMode);
    nativeOptions.recordSizingMode = (int32_t) env->GetIntField(options, jclass_MtProxyOptions_recordSizingMode);
    nativeOptions.timingMode = (int32_t) env->GetIntField(options, jclass_MtProxyOptions_timingMode);
    nativeOptions.startupCoverMode = (int32_t) env->GetIntField(options, jclass_MtProxyOptions_startupCoverMode);
    nativeOptions.webBridge = env->GetBooleanField(options, jclass_MtProxyOptions_webBridge) == JNI_TRUE;
    nativeOptions.naive = env->GetBooleanField(options, jclass_MtProxyOptions_naive) == JNI_TRUE;
    return normalizeMtProxyOptions(nativeOptions);
}

jstring getDatacenterConnectionDiagnostics(JNIEnv *env, jclass c, jint instanceNum, jint datacenterId) {
    uint64_t requestToken;
    {
        std::lock_guard<std::mutex> lock(connectionDiagnosticsPendingMutex);
        auto now = std::chrono::steady_clock::now();
        auto pending = connectionDiagnosticsPendingAccounts.find(instanceNum);
        if (pending != connectionDiagnosticsPendingAccounts.end()
                && std::chrono::duration_cast<std::chrono::seconds>(now - pending->second.started).count() < 5) {
            return env->NewStringUTF("snapshot_pending (retry_after_5s)");
        }
        requestToken = ++connectionDiagnosticsToken;
        connectionDiagnosticsPendingAccounts[instanceNum] = {requestToken, now};
    }
    auto request = std::make_shared<ConnectionDiagnosticsRequest>();
    ConnectionsManager &manager = ConnectionsManager::getInstance(instanceNum);
    manager.collectConnectionDiagnosticsAsync((uint32_t) datacenterId, [request, instanceNum, requestToken](std::string result) {
        {
            std::lock_guard<std::mutex> lock(request->mutex);
            request->result = std::move(result);
            request->completed = true;
        }
        {
            std::lock_guard<std::mutex> lock(connectionDiagnosticsPendingMutex);
            auto pending = connectionDiagnosticsPendingAccounts.find(instanceNum);
            if (pending != connectionDiagnosticsPendingAccounts.end() && pending->second.token == requestToken) {
                connectionDiagnosticsPendingAccounts.erase(pending);
            }
        }
        request->ready.notify_one();
    });

    std::unique_lock<std::mutex> lock(request->mutex);
    if (!request->ready.wait_for(lock, std::chrono::milliseconds(750), [&request] { return request->completed; })) {
        return env->NewStringUTF("snapshot_timeout");
    }
    return env->NewStringUTF(request->result.c_str());
}

void setProxyActivationContext(JNIEnv *env, jclass c, jint instanceNum, jint activationGeneration, jstring activationOrigin) {
    const char *activationOriginStr = activationOrigin != nullptr ? env->GetStringUTFChars(activationOrigin, 0) : nullptr;
    ConnectionsManager::getInstance(instanceNum).setProxyActivationContext(activationGeneration > 0 ? (uint32_t) activationGeneration : 0, activationOriginStr != nullptr ? activationOriginStr : "active_socket");
    if (activationOriginStr != 0 && activationOrigin != nullptr) {
        env->ReleaseStringUTFChars(activationOrigin, activationOriginStr);
    }
}

jboolean isDatacenterTunneled(JNIEnv *env, jclass c, jint instanceNum, jint datacenterId, jboolean media) {
    return ConnectionsManager::getInstance(instanceNum).isDatacenterTunneled((uint32_t) datacenterId, media != 0) ? JNI_TRUE : JNI_FALSE;
}

void setWssTransportEnabled(JNIEnv *env, jclass c, jint instanceNum, jboolean enabled) {
    ConnectionsManager::getInstance(instanceNum).setWssTransportEnabled(enabled != 0);
}

void setLivePingInterval(JNIEnv *env, jclass c, jint instanceNum, jint intervalMs) {
    ConnectionsManager::getInstance(instanceNum).setLivePingInterval(intervalMs);
}

void keepAwakeInBackground(JNIEnv *env, jclass c, jint instanceNum) {
    ConnectionsManager::getInstance(instanceNum).keepAwakeInBackground();
}

void cancelProxyCheck(JNIEnv *env, jclass c, jint instanceNum, jlong pingId) {
    ConnectionsManager::getInstance(instanceNum).cancelProxyCheck((int64_t) pingId);
}

void cancelProxyEndpointAttempts(JNIEnv *env, jclass c, jint instanceNum, jstring endpointKey, jstring probeKey, jstring reason) {
    const char *endpointKeyStr = endpointKey != nullptr ? env->GetStringUTFChars(endpointKey, 0) : nullptr;
    const char *probeKeyStr = probeKey != nullptr ? env->GetStringUTFChars(probeKey, 0) : nullptr;
    const char *reasonStr = reason != nullptr ? env->GetStringUTFChars(reason, 0) : nullptr;
    ConnectionsManager::getInstance(instanceNum).cancelProxyEndpointAttempts(endpointKeyStr != nullptr ? endpointKeyStr : "", probeKeyStr != nullptr ? probeKeyStr : "", reasonStr != nullptr ? reasonStr : "unknown");
    if (endpointKeyStr != nullptr) {
        env->ReleaseStringUTFChars(endpointKey, endpointKeyStr);
    }
    if (probeKeyStr != nullptr) {
        env->ReleaseStringUTFChars(probeKey, probeKeyStr);
    }
    if (reasonStr != nullptr) {
        env->ReleaseStringUTFChars(reason, reasonStr);
    }
}
