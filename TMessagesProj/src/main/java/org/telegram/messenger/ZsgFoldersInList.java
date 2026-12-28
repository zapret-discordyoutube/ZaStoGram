package org.telegram.messenger;

import org.telegram.messenger.support.LongSparseIntArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;

/** Shows the folders of {@link ZsgFolders} among Telegram's own and takes back what the ordinary folder screens change. */
public final class ZsgFoldersInList {

    private ZsgFoldersInList() {
    }

    /**
     * ZaStoGram's own folders (ZsgFolders) live in controller.dialogFilters next to Telegram's, with ids
     * above ZsgFolders.ID_BASE. This brings the list in line with the store.
     */
    public static void apply(MessagesController controller) {
        final ZsgFolders store = ZsgFolders.getInstance(controller.currentAccount);
        store.load();
        final ArrayList<ZsgFolders.Folder> wanted = store.list();
        final HashSet<Integer> wantedIds = new HashSet<>();
        for (int i = 0; i < wanted.size(); i++) {
            wantedIds.add(wanted.get(i).id);
        }
        for (int i = controller.dialogFilters.size() - 1; i >= 0; i--) {
            final MessagesController.DialogFilter filter = controller.dialogFilters.get(i);
            if (ZsgFolders.isLocalId(filter.id) && !wantedIds.contains(filter.id)) {
                controller.dialogFilters.remove(i);
                controller.dialogFiltersById.remove(filter.id);
                for (int a = 0; a < controller.selectedDialogFilter.length; a++) {
                    if (controller.selectedDialogFilter[a] == filter) {
                        controller.selectedDialogFilter[a] = null;
                    }
                }
            }
        }
        for (int i = 0; i < wanted.size(); i++) {
            final ZsgFolders.Folder folder = wanted.get(i);
            MessagesController.DialogFilter filter = controller.dialogFiltersById.get(folder.id);
            if (filter == null) {
                filter = new MessagesController.DialogFilter();
                filter.id = folder.id;
                filter.color = -1;
                controller.dialogFilters.add(filter);
                controller.dialogFiltersById.put(filter.id, filter);
            }
            // Nested folders are shown as tabs with their whole path.
            final String plainTitle = store.isNested(folder.id) ? store.pathTitle(folder.id) : folder.title;
            filter.name = folder.icon == null || folder.icon.isEmpty() ? plainTitle : folder.icon + " " + plainTitle;
            filter.flags = 0;
            filter.order = 1000 + i;
            filter.locked = false;
            final ArrayList<Long> always = new ArrayList<>();
            for (String key : store.peersOf(folder.id)) {
                final long dialogId = ZsgFolders.dialogIdOf(key);
                if (dialogId != 0) {
                    always.add(dialogId);
                }
            }
            filter.alwaysShow = always;
            filter.neverShow = new ArrayList<>();
            final LongSparseIntArray pinned = new LongSparseIntArray();
            final ArrayList<Long> pins = store.pinnedOf(folder.id);
            for (int j = 0; j < pins.size(); j++) {
                if (always.contains(pins.get(j))) {
                    pinned.put(pins.get(j), j + 1);
                }
            }
            filter.pinnedDialogs = pinned;
        }
        // Telegram's folders first, ours after them.
        Collections.sort(controller.dialogFilters, (a, b) -> {
            final boolean localA = ZsgFolders.isLocalId(a.id);
            final boolean localB = ZsgFolders.isLocalId(b.id);
            if (localA != localB) {
                return localA ? 1 : -1;
            }
            return Integer.compare(a.order, b.order);
        });
        controller.getMessagesStorage().saveDialogFiltersOrder();
        controller.getNotificationCenter().postNotificationName(NotificationCenter.dialogFiltersUpdated);
        for (int a = 0; a < controller.selectedDialogFilter.length; a++) {
            if (controller.selectedDialogFilter[a] != null && ZsgFolders.isLocalId(controller.selectedDialogFilter[a].id)) {
                controller.onFilterUpdate(controller.selectedDialogFilter[a]);
            }
        }
    }

    /**
     * A change of a ZaStoGram folder made through the ordinary folder UI (saveFilterToServer):
     * the chats are compared with the store, because the UI edits the lists in place first.
     */
    public static void save(MessagesController controller, MessagesController.DialogFilter filter, String newName, ArrayList<Long> newAlwaysShow, LongSparseIntArray newPinned) {
        final ZsgFolders store = ZsgFolders.getInstance(controller.currentAccount);
        if (store.find(filter.id) == null) {
            return;
        }
        final LinkedHashSet<Long> desired = new LinkedHashSet<>(newAlwaysShow);
        final ArrayList<Long> pins = new ArrayList<>();
        for (int a = 0; a < newPinned.size(); a++) {
            final long key = newPinned.keyAt(a);
            if (!DialogObject.isEncryptedDialog(key)) {
                pins.add(key);
                desired.add(key);
            }
        }
        Collections.sort(pins, (o1, o2) -> Integer.compare(newPinned.get(o1), newPinned.get(o2)));
        final HashSet<Long> current = new HashSet<>();
        for (String key : store.peersOf(filter.id)) {
            current.add(ZsgFolders.dialogIdOf(key));
        }
        for (Long dialogId : current) {
            if (!desired.contains(dialogId)) {
                store.removeChatDeep(filter.id, dialogId);
            }
        }
        for (Long dialogId : desired) {
            if (!current.contains(dialogId) && !DialogObject.isEncryptedDialog(dialogId)) {
                store.addChat(filter.id, dialogId);
            }
        }
        store.setPinned(filter.id, pins);
        if (newName != null && !newName.trim().isEmpty() && !newName.equals(filter.name)) {
            store.rename(filter.id, newName);
        }
    }

    /** Keeps the order of ZaStoGram's top-level folders after the user reordered the tabs. */
    public static void saveOrder(MessagesController controller) {
        final ArrayList<Integer> ids = new ArrayList<>();
        for (int i = 0; i < controller.dialogFilters.size(); i++) {
            if (ZsgFolders.isLocalId(controller.dialogFilters.get(i).id)) {
                ids.add(controller.dialogFilters.get(i).id);
            }
        }
        if (!ids.isEmpty()) {
            ZsgFolders.getInstance(controller.currentAccount).reorderTop(ids);
        }
    }
}
