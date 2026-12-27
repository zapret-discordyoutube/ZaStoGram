package org.telegram.zastogram.power;

import org.telegram.messenger.MessageObject;
import org.telegram.messenger.SharedConfig;

/**
 * When the motion and proximity sensors of "raise to listen" and "raise to speak" have work.
 * <p>
 * Telegram turns them on for as long as a chat is open, about 50 to 100 events a second on the main thread. "Raise to
 * speak" (off by default) does need that: it starts a recording from nothing. "Raise to listen" only moves the sound of
 * a playing voice or round video message to the ear, and MediaController starts the sensors when such a message plays.
 */
public final class RaiseSensors {

    private RaiseSensors() {
    }

    /** @param playing the message that plays now, or null */
    public static boolean areNeeded(MessageObject playing) {
        return SharedConfig.enabledRaiseTo(true) || playing != null && (playing.isVoice() || playing.isRoundVideo());
    }
}
