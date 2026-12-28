package org.telegram.zastogram.net;

import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.ProxyConnectionEvent;
import org.telegram.messenger.ProxyRuntimeStateStore;
import org.telegram.messenger.SharedConfig;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Stages of proxy connections on their way from tgnet to the interface. */
public final class ProxyStages {

    private ProxyStages() {
    }

    // UI-thread-confined (every write happens in processProxyConnectionStage): last logged
    // proxy_connection_stage per account, used to log only on an actual stage transition.
    private static final java.util.HashMap<Integer, String> lastLoggedProxyStage = new java.util.HashMap<>();
    private static final java.util.HashMap<Integer, String> lastLoggedProxyDiagnosis = new java.util.HashMap<>();

    // Native MTProxy sockets can publish thousands of stage callbacks per second while the first
    // control/media connections fan out or reconnect. Posting one main-looper Runnable per callback
    // starves input and rendering before the reducer gets a chance to discard telemetry-only events.
    // Keep only the newest copy of an identical semantic event and give the UI looper a frame between
    // bounded batches. remove+put keeps the map ordered by the latest occurrence, which preserves the
    // final success/failure ordering when different phases alternate during a reconnect storm.
    private static final Object proxyStageDispatchLock = new Object();
    private static final LinkedHashMap<String, ProxyConnectionEvent> pendingProxyStageEvents = new LinkedHashMap<>();
    private static final int MAX_PENDING_PROXY_STAGE_EVENTS = 256;
    private static final int MAX_PROXY_STAGE_EVENTS_PER_FRAME = 12;
    private static final long PROXY_STAGE_NEXT_BATCH_DELAY_MS = 16L;
    private static boolean proxyStageDrainScheduled;

    public static void enqueueProxyConnectionStage(ProxyConnectionEvent event) {
        boolean scheduleDrain = false;
        synchronized (proxyStageDispatchLock) {
            String key = proxyStageEventKey(event);
            pendingProxyStageEvents.remove(key);
            pendingProxyStageEvents.put(key, event);
            if (pendingProxyStageEvents.size() > MAX_PENDING_PROXY_STAGE_EVENTS) {
                Iterator<Map.Entry<String, ProxyConnectionEvent>> iterator = pendingProxyStageEvents.entrySet().iterator();
                if (iterator.hasNext()) {
                    iterator.next();
                    iterator.remove();
                }
            }
            if (!proxyStageDrainScheduled) {
                proxyStageDrainScheduled = true;
                scheduleDrain = true;
            }
        }
        if (scheduleDrain) {
            AndroidUtilities.runOnUIThread(ProxyStages::drainProxyConnectionStages);
        }
    }

    private static String proxyStageEventKey(ProxyConnectionEvent event) {
        return event.account + "|" + event.phase + "|" + event.endpointKey + "|" + event.probeKey + "|"
                + event.origin.wireName + "|" + event.socketRole.wireName + "|" + event.activationGeneration;
    }

    private static void drainProxyConnectionStages() {
        ArrayList<ProxyConnectionEvent> batch = new ArrayList<>(MAX_PROXY_STAGE_EVENTS_PER_FRAME);
        synchronized (proxyStageDispatchLock) {
            Iterator<Map.Entry<String, ProxyConnectionEvent>> iterator = pendingProxyStageEvents.entrySet().iterator();
            while (iterator.hasNext() && batch.size() < MAX_PROXY_STAGE_EVENTS_PER_FRAME) {
                batch.add(iterator.next().getValue());
                iterator.remove();
            }
        }
        for (int i = 0; i < batch.size(); i++) {
            processProxyConnectionStage(batch.get(i));
        }
        boolean hasMore;
        synchronized (proxyStageDispatchLock) {
            hasMore = !pendingProxyStageEvents.isEmpty();
            if (!hasMore) {
                proxyStageDrainScheduled = false;
            }
        }
        if (hasMore) {
            AndroidUtilities.runOnUIThread(ProxyStages::drainProxyConnectionStages, PROXY_STAGE_NEXT_BATCH_DELAY_MS);
        }
    }

    private static void processProxyConnectionStage(ProxyConnectionEvent event) {
        if (!SharedConfig.isProxyEnabled()) {
            return;
        }
        int currentAccount = event.account;
        String endpointKey = event.endpointKey;
        ProxyRuntimeStateStore.Decision decision = ProxyRuntimeStateStore.onNativeStage(event);
        String normalizedDiagnostic = event.phase;
        if (BuildVars.LOGS_ENABLED && decision != null) {
            long lastSuccessAgeMs = ProxyRuntimeStateStore.lastUsableSuccessAgeMs(SharedConfig.currentProxy, event.timestamp);
            String diagnosisKey = normalizedDiagnostic + "|" + endpointKey + "|" + event.origin.wireName + "|" + event.socketRole.wireName + "|" + event.probeKey + "|" + event.activationGeneration + "|" + decision.decision + "|" + decision.visibleChanged + "|" + decision.rotationTrigger;
            if (!diagnosisKey.equals(lastLoggedProxyDiagnosis.get(currentAccount))) {
                lastLoggedProxyDiagnosis.put(currentAccount, diagnosisKey);
                FileLog.d("proxy_diagnosis owner=ConnectionsManager.onProxyConnectionStageChanged account=" + currentAccount + " origin=" + event.origin.wireName + " role=" + event.socketRole.wireName + " phase=" + normalizedDiagnostic + " layer=" + decision.verdict.layer + " failure_class=" + decision.verdict.failureClass + " action=" + decision.verdict.action + " decision=" + decision.decision + " endpoint=" + endpointKey + " probe=" + event.probeKey + " activation_generation=" + event.activationGeneration + " last_success_age_ms=" + lastSuccessAgeMs + " visible_changed=" + (decision.visibleChanged ? 1 : 0) + " rotation_trigger=" + (decision.rotationTrigger ? 1 : 0) + " shadowed=" + (decision.shadowed ? 1 : 0));
            }
        }
        if (!shouldNotifyProxyConnectionStage(decision)) {
            return;
        }
        if (BuildVars.LOGS_ENABLED) {
            String stageKey = normalizedDiagnostic + "|" + endpointKey + "|" + event.origin.wireName + "|" + event.socketRole.wireName + "|" + event.probeKey + "|" + event.activationGeneration;
            if (!stageKey.equals(lastLoggedProxyStage.get(currentAccount))) {
                lastLoggedProxyStage.put(currentAccount, stageKey);
                FileLog.d("proxy_connection_stage owner=ConnectionsManager.onProxyConnectionStageChanged account=" + currentAccount + " origin=" + event.origin.wireName + " role=" + event.socketRole.wireName + " phase=" + normalizedDiagnostic + " endpoint=" + endpointKey + " probe=" + event.probeKey + " activation_generation=" + event.activationGeneration);
            }
        }
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxyConnectionStageChanged, normalizedDiagnostic, endpointKey, event.origin.wireName, event.activationGeneration, event.socketRole.wireName, decision.decision, decision.rotationTrigger ? 1 : 0);
        AccountInstance.getInstance(currentAccount).getNotificationCenter().postNotificationName(NotificationCenter.proxyConnectionStageChanged, normalizedDiagnostic, endpointKey, event.origin.wireName, event.activationGeneration, event.socketRole.wireName, decision.decision, decision.rotationTrigger ? 1 : 0);
    }

    private static boolean shouldNotifyProxyConnectionStage(ProxyRuntimeStateStore.Decision decision) {
        return decision != null && (decision.visibleChanged || decision.rotationTrigger);
    }
}
