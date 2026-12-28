package org.telegram.messenger;

import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_stories;

/** ZaStoGram: while a proxy is starting, file loads wait for {@link ProxyWarmupGate} instead of crowding its first connections. */
final class ProxyWarmupLoads {

    private final int currentAccount;
    private final DispatchQueue2 workerQueue;
    private final FileLoaderPriorityQueue[] smallFilesQueue;
    private final FileLoaderPriorityQueue[] largeFilesQueue;

    ProxyWarmupLoads(int account, DispatchQueue2 workerQueue, FileLoaderPriorityQueue[] smallFilesQueue, FileLoaderPriorityQueue[] largeFilesQueue) {
        this.currentAccount = account;
        this.workerQueue = workerQueue;
        this.smallFilesQueue = smallFilesQueue;
        this.largeFilesQueue = largeFilesQueue;
    }

    /** The load that asks the gate first and comes back later when it has to wait. */
    Runnable delayable(Runnable load, TLRPC.Document document, WebFile webDocument, ImageLocation imageLocation, Object parentObject, int priority, int cacheType) {
        return new Runnable() {
            @Override
            public void run() {
                ProxyWarmupGate.NetworkRequestClass requestClass = classify(document, webDocument, imageLocation, parentObject, priority, cacheType);
                if (requestClass == ProxyWarmupGate.NetworkRequestClass.MEDIA_VISIBLE
                        || !ProxyWarmupGate.delayNetworkHeavyOperationIfNeeded(currentAccount, 0, requestClass, this, (operation, delay) -> workerQueue.postRunnable(operation, delay))) {
                    load.run();
                }
            }
        };
    }

    boolean canStart(FileLoadOperation operation, int plannedStarts) {
        if (operation == null || operation.preFinished) {
            return true;
        }
        ProxyWarmupGate.NetworkRequestClass requestClass = operation.proxyWarmupRequestClass();
        if (!ProxyWarmupGate.canStartNetworkHeavyOperation(currentAccount, 0, requestClass)) {
            return false;
        }
        if (ProxyWarmupGate.maxUploadGetFileOffsetsPerFile(currentAccount, 1, requestClass) <= 0) {
            return false;
        }
        int limit = ProxyWarmupGate.maxActiveMediaRequestsPerEndpoint(currentAccount, Integer.MAX_VALUE, requestClass);
        if (limit == Integer.MAX_VALUE || operation.wasStarted()) {
            return true;
        }
        return countActive() + plannedStarts < limit;
    }

    void scheduleRecheck(FileLoaderPriorityQueue queue, FileLoadOperation operation) {
        ProxyWarmupGate.NetworkRequestClass requestClass = operation == null ? ProxyWarmupGate.NetworkRequestClass.MEDIA_VISIBLE : operation.proxyWarmupRequestClass();
        int delay = (int) ProxyWarmupGate.delayForNetworkHeavyOperation(currentAccount, 0, requestClass);
        if (delay <= 0) {
            return;
        }
        workerQueue.postRunnable(() -> queue.checkLoadingOperations(), delay);
    }

    private int countActive() {
        return countActive(smallFilesQueue) + countActive(largeFilesQueue);
    }

    private int countActive(FileLoaderPriorityQueue[] queues) {
        int count = 0;
        for (int i = 0; i < queues.length; i++) {
            FileLoaderPriorityQueue queue = queues[i];
            if (queue == null) {
                continue;
            }
            for (int a = 0; a < queue.allOperations.size(); a++) {
                FileLoadOperation operation = queue.allOperations.get(a);
                if (operation != null && operation.wasStarted() && !operation.preFinished) {
                    count++;
                }
            }
        }
        return count;
    }

    private static ProxyWarmupGate.NetworkRequestClass classify(final TLRPC.Document document, final WebFile webDocument, final ImageLocation imageLocation, final Object parentObject, final int priority, final int cacheType) {
        if (parentObject instanceof TL_stories.StoryItem && priority <= FileLoader.PRIORITY_LOW) {
            return ProxyWarmupGate.NetworkRequestClass.STORIES_PREFETCH;
        }
        if (isSticker(document, imageLocation)) {
            return ProxyWarmupGate.NetworkRequestClass.STICKER_PREFETCH;
        }
        if (cacheType == FileLoader.PRELOAD_CACHE_TYPE || webDocument != null && priority <= FileLoader.PRIORITY_LOW) {
            return ProxyWarmupGate.NetworkRequestClass.MEDIA_PREFETCH;
        }
        return ProxyWarmupGate.NetworkRequestClass.MEDIA_VISIBLE;
    }

    private static boolean isSticker(final TLRPC.Document document, final ImageLocation imageLocation) {
        if (imageLocation != null) {
            if (imageLocation.stickerSet != null
                    || imageLocation.imageType == FileLoader.IMAGE_TYPE_LOTTIE
                    || imageLocation.imageType == FileLoader.IMAGE_TYPE_SVG
                    || imageLocation.imageType == FileLoader.IMAGE_TYPE_SVG_WHITE) {
                return true;
            }
            if (imageLocation.document != null) {
                return isSticker(imageLocation.document, null);
            }
        }
        return document != null
                && ("application/x-tgsticker".equals(document.mime_type)
                || "application/x-tgwallpattern".equals(document.mime_type)
                || MessageObject.isAnimatedStickerDocument(document, true)
                || MessageObject.isVideoSticker(document));
    }
}
