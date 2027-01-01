#!/usr/bin/env python3
"""Guard: an idle or hidden app does not wake the processor.

Telegram's own code runs animations nobody sees. Each rule below is a fix measured on 2026-12-27 (wakeups of the process
per second with nothing touched): in the background 71 -> 1, the chat list under "Connecting..." 340 -> 8. An upstream
merge that brings the old code back fails here.
"""
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "TMessagesProj/src/main/java/org/telegram"
JNI = ROOT / "TMessagesProj/jni"

errors = []


def read(path):
    return path.read_text(encoding="utf-8", errors="replace")


def need(path, *snippets, why):
    text = read(path)
    for snippet in snippets:
        if snippet not in text:
            errors.append(f"{path.relative_to(ROOT)}: missing {snippet!r}: {why}")


def refuse(path, pattern, why):
    if re.search(pattern, read(path)):
        errors.append(f"{path.relative_to(ROOT)}: found {pattern!r}: {why}")


clock = ROOT / "TMessagesProj/src/zastogram/java/org/telegram/messenger/utils/Choreographer60FpsContent.java"
need(clock, "private int getTicksToNextWork()", "postFrameCallbackDelayed(this, delayMs)",
     why="the animation clock must stop without subscribers and sleep between slow ones")
refuse(clock, r"private Choreographer60FpsContent\(\) \{\s*mChoreographer\.postFrameCallback",
       "the animation clock must not start by itself: it wakes the main thread on every vsync for ever")

need(clock, "callbacks.isEmpty() && (hidden || runnableCallbacks.isEmpty())", "if (!hidden) {",
     why="a view that unsubscribes in onDraw() must not keep the clock going while the app is hidden (115 000 wakeups in a night)")
for path in ("ui/Components/AnimatedEmojiDrawable.java", "ui/Components/Premium/ProfilePremiumCell.java", "ui/Cells/ChatMessageCell.java"):
    need(JAVA / path, "LoadingFrames.nextSparks(invalidate", why="the sparks of a status or a paid reaction end with the last draw and rest")
    refuse(JAVA / path, r"addFrameCallback\(invalidate\w*, 15\)", "the same")
need(JAVA / "ui/Components/SnowflakesEffect.java", "if (!org.telegram.zastogram.power.LoadingFrames.nextPicture(parent)) return;", "LoadingFrames.limitFrameTime(newTime - lastAnimationTime)",
     why="the snow of January 1 drew every chat at the full rate of the display, 100 frames a second")
need(JAVA / "zastogram/power/UntouchedScreen.java", "Choreographer60FpsContent.onAppShown();", why="what stood while the app was hidden goes on when it is back")
need(JAVA / "messenger/utils/BitmapsCache.java", "UntouchedScreen.waitUntilShown();",
     why="pictures of animated emoji are not prepared behind another app (36 s of the processor after leaving)")

need(JAVA / "ui/Components/EllipsizeSpanAnimator.java", "new StatusDots(ellSpans, ellipsizedViews)",
     why='the dots of "Connecting..." must not draw the window at the full rate of the display')
refuse(JAVA / "ui/Components/EllipsizeSpanAnimator.java", r"ValueAnimator\.of", "the same")
need(JAVA / "ui/Components/RadialProgressView.java", "stoppedByAlpha = true;", "LoadingFrames.next(this)",
     why="a transparent spinner must not ask for frames")
need(JAVA / "ui/Components/FlickerLoadingView.java", "LoadingFrames.next(this)",
     why="loading placeholders are limited to 60 fps")
need(JAVA / "ui/Components/Premium/GLIcon/GLIconTextureView.java", "onVisibilityAggregated", "!visibleToUser",
     why="the 3D icon must not animate while it is hidden")
need(JAVA / "ui/Cells/ChatMessageCell.java", "LoadingFrames.next(this)",
     why="the clock of a message being sent does not draw the chat at the full rate")
need(JAVA / "ui/Components/MediaActionDrawable.java", "LoadingFrames.next(this)", "LoadingFrames.limitFrameTime(dt)",
     why="a picture that waits for the network must not draw the open chat at the full rate (312 wakeups a second)")
need(JAVA / "zastogram/power/LoadingFrames.java", "LiteMode.getValue() == 0 || isConnectionGone()", "if (!held || !isWaitingForConnection())", "NotificationCenter.didUpdateConnectionState",
     why="without a connection nothing is loaded: the spinners stand still until it is back")
need(JAVA / "ui/Components/EditTextBoldCursor.java", "stillCursor.schedule(action)", "stillCursor.remove()", "stillCursor.onDraw()",
     why="with the effects off the cursor of an idle field does not blink: an open chat draws nothing")
need(JAVA / "ui/Components/LoadingDrawable.java", "LoadingFrames.next(this)", why="loading placeholders are limited to 60 fps")
need(JAVA / "ui/Stories/UploadingDotsSpannable.java", "LoadingFrames.nextUnlessStill(parent)",
     why="the dots of a story being sent do not draw at the full rate")
need(JAVA / "ui/Components/spoilers/SpoilerEffect2.java", "LoadingFrames.pauseThread()",
     why="the spoiler over a picture has its own drawing thread")
need(JAVA / "ui/Components/StatusDrawable.java", "LiteMode.getValue() == 0) return;",
     why='with the effects off "typing" stands still')
need(JAVA / "messenger/SharedConfig.java", "zastogram.power.Motion.apply()",
     why='the "Animations" switch turns every animation off')
need(JAVA / "ui/Components/AnimatedFloat.java", "zastogram.power.Motion.isOff()", why="the same")
need(JAVA / "messenger/MediaController.java", "RaiseSensors.areNeeded(playingMessageObject)",
     why="an open chat must not listen to the motion sensors while no voice message plays")
need(JAVA / "ui/IntroActivity.java", "if (drawPaused) {", "drawPaused = true;",
     why="the 3D logo must not be drawn behind another app")

for name, source in (
    ("ui/DialogsActivity.java", "iBlur3SourceColor"),
    ("ui/TopicsFragment.java", "iBlur3SourceColor"),
    ("ui/Components/EmojiView.java", "blurredBackgroundSourceColor"),
):
    path = JAVA / name
    need(path, "GlassEngine.getCurrentGlassSettings().isBlurEnabled", why="no capture with the blur off")
    for match in re.finditer(r"new BlurredBackgroundDrawableViewFactory\(([^;]*)\);", read(path)):
        arguments = [argument.strip() for argument in match.group(1).split(",")]
        if len(arguments) == 1 and arguments[0] != source:
            errors.append(f"{name}: a glass factory with the only source {arguments[0]}: it is blurred with the blur off too")
need(JAVA / "ui/GroupCreateActivity.java", "GlassEngine.getCurrentGlassSettings().isBlurEnabled",
     why="no capture with the blur off")

launch = read(JAVA / "ui/LaunchActivity.java")
if "setPreferredMaxRefreshRate(getWindow())" in launch:
    errors.append("ui/LaunchActivity.java: the main window must not pin the display at the maximum refresh rate")
need(JAVA / "messenger/AndroidUtilities.java", "LiteMode.getValue() == 0 ? 0 : screenMaxRefreshRate",
     why="no window asks for the maximum refresh rate with every effect off")

need(JAVA / "messenger/DownloadController.java", "if (!org.telegram.zastogram.power.AheadDownloads.isOn()) return;",
     "if (!org.telegram.zastogram.power.AheadDownloads.isOn() || ",
     why="media of chats nobody opens is not downloaded ahead (3 GB a day on a phone with four accounts)")
need(JAVA / "messenger/MessagesStorage.java", "downloadMask != 0 && org.telegram.zastogram.power.AheadDownloads.isOn()",
     why="the same: nothing is put into the queue")
need(JNI / "zsg_net/tgnet/ConnectionsManager.cpp", "sleepTime = awakeSleepMs(now);", "livePingInterval = AWAKE_PING_MS;",
     "&& !awakeInBackground && proxyAddress.empty()",
     why='"do not pause the network in the background" must not wake every account once a second (17 wakeups a second)')
need(JAVA / "messenger/LiteMode.java", "|| org.telegram.zastogram.power.SystemPowerSave.isOn()) {",
     why="while the phone saves the battery the effects are off")
need(JAVA / "messenger/LiteMode.java", "(oldValue ^ newValue) & FLAGS_ANIMATED_EMOJI",
     why="emoji already on the screen must stop when the effects go off: one in the name of a folder redrew the whole list, 38 % of a core")
need(JAVA / "ui/Components/RLottieDrawable.java", "UntouchedScreen.rests(this);", why="emoji of an untouched screen rest (27 % of a core)")
need(JAVA / "ui/LaunchActivity.java", "UntouchedScreen.touched();", why="a touch starts them again")
need(JAVA / "ui/Cells/DialogCell.java", "LoadingFrames.nextPicture(this); // ZaStoGram: it was the full rate", "Motion.step(16f / 200f)",
     why='somebody "typing" or a photo under a spoiler in the chat list must not redraw it at the full rate of the display')
refuse(JAVA / "ui/Cells/DialogCell.java", r"(statusDrawable|thumbSpoiler)\.draw\(canvas\);\s*invalidate\(\);", "the same")
for path in ("ui/Components/ChatGreetingsView.java",):
    need(JAVA / path, "LoadingFrames.nextPicture(this); // ZaStoGram", why="the open emoji panel and a gift in a chat drew at the full rate of the display")
need(JAVA / "ui/Cells/Messages/ButtonCardActionLayout.java", "LoadingFrames.nextPicture(cell); // ZaStoGram",
     why="the card with a button (a gift) in a chat drew it at the full rate of the display")
need(JAVA / "ui/Components/StatusDrawable.java", "UntouchedScreen.standsStill(this)", why='"typing" in the header of a chat rests too')
need(JAVA / "ui/DialogsActivity.java", "UntouchedScreen.waitsForTouch(listViewTick)", why="the report of the rows seen woke the app twice a second for ever")
need(JAVA / "ui/Components/chat/ChatActivityMessageMetricsView.java", "UntouchedScreen.waitsForTouch(tick)",
     why="the report of the posts read woke the app 10 times a second in an open channel and 2.5 in the background")
for dialog in ("AlertDialog", "BottomSheet"):
    need(JAVA / f"ui/ActionBar/{dialog}.java", "UntouchedScreen.shown(this);", "UntouchedScreen.touched();",
         why="under a dialog nobody touches (the offer of an update) the emoji rest too: 33 frames a second for 20 minutes")
need(JAVA / "messenger/MessagesController.java", "if (promoDialogId == 0 && !checkingPromoInfo && checkingPromoInfoRequestId == 0 && nextPromoInfoCheckTime >",
     why="the promo check with the ads off wrote mainconfig.xml every second in every account")
need(JAVA / "ui/Components/AnimatedFileDrawable.java", "isWebmSticker && org.telegram.zastogram.power.UntouchedScreen.rests(this)",
     why="video emoji rest too")
need(JAVA / "ui/Components/spoilers/SpoilerEffect.java", "SpoilerDots.next(this);",
     why="the dots over a hidden text go at the 30 fps of their pictures, not 60, and rest with the emoji")
refuse(JAVA / "ui/Components/spoilers/SpoilerEffect.java", r"postInvalidateDrawable\(this\)", "the same")
need(JAVA / "ui/Components/spoilers/SpoilerEffectBitmapFactory.java", "new org.telegram.zastogram.power.SpoilerDots(backgroundBitmap)", "SpoilerDots) backgroundCanvas).moveTo(",
     why="thousands of dots by Canvas.drawPoints() take a third of a core")
need(JAVA / "ui/Components/RLottieDrawable.java", "nextFrameIsLast = org.telegram.messenger.LiteMode.getValue() == 0",
     why="with the effects off no animation repeats for ever")
need(JAVA / "zastogram/power/Motion.java", "|| SystemPowerSave.isOn();",
     why="the battery saver of Android stops the animators: we must not start them again")
need(JAVA / "ui/CameraScanActivity.java", "CameraOffScreen.watch(viewGroup, this::closeCamera, this::openCamera);",
     "if (handler == null) {",
     why="the QR scanner must not go on behind a locked screen: 812 s of the processor in 47 minutes")
need(JNI / "zsg_net/tgnet/ConnectionsManager.cpp", "if (dontSleep && !isWorthStayingAwake(now)) dontSleep = false;",
     why="a request nobody answers must not keep the network of a hidden app awake (11 000 connections in a night)")
need(JNI / "zsg_net/tgnet/Connection.cpp", "std::max(pausedReconnectDelay(), ", "onHeard(); // ZaStoGram",
     why="a connection opened while the network sleeps must not be tried again every second for ever")
engine = JNI / "zsg_naive/core/src/wg/warp_engine.cc"
if engine.exists():
    need(engine, "Poll(fds.data(), fds.size(), waitMs);",
         why="WARP must wait for its sockets and timers, not look every 10 ms (99 wakeups a second)")
for store in ("ZaStoDeletedStore", "ZaStoEditHistoryStore"):
    refuse(JAVA / f"messenger/{store}.java", r"SharedPreferences",
           "what grows for ever must not be a preferences file: every change writes the whole of it")
need(JNI / "zsg_net/tgnet/ConnectionsManager.cpp", "PAUSED_MAX_SLEEP_MS;", 'wssPool->clear("paused")',
     why="a paused account must not wake its network thread every second")

if errors:
    print("Idle power guard failed:")
    for error in errors:
        print(" -", error)
    sys.exit(1)
print("Idle power guard passed.")
