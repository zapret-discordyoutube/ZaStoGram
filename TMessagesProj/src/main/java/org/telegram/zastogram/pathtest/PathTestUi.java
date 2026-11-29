package org.telegram.zastogram.pathtest;

import static org.telegram.messenger.LocaleController.getString;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;

import java.io.File;

/**
 * Dialogs of the "Check connection" module: the start question (masked ids, or real host names for this run), the
 * progress, the result with a share button, and the offer shown after a failed connection.
 */
public final class PathTestUi {

    private static final long OFFER_COOLDOWN_MS = 30 * 60 * 1000L;
    private static long lastOfferAt;

    private PathTestUi() {
    }

    public static void showStartDialog(BaseFragment fragment) {
        Activity activity = fragment.getParentActivity();
        if (activity == null) {
            return;
        }
        if (PathTestRunner.isRunning()) {
            Toast.makeText(activity, getString(R.string.PathTestAlreadyRunning), Toast.LENGTH_SHORT).show();
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle(getString(R.string.PathTest));
        builder.setMessage(getString(R.string.PathTestMessage));
        builder.setPositiveButton(getString(R.string.PathTestStart), (dialog, which) -> run(fragment, false, false));
        builder.setNeutralButton(getString(R.string.PathTestMore), (dialog, which) -> showMore(fragment));
        builder.setNegativeButton(getString(R.string.Cancel), null);
        fragment.showDialog(builder.create());
    }

    /** The other starts: real host names, and every proxy of the list (one at a time, with pauses). */
    private static void showMore(BaseFragment fragment) {
        Activity activity = fragment.getParentActivity();
        if (activity == null) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle(getString(R.string.PathTest));
        builder.setItems(new CharSequence[]{
                getString(R.string.PathTestStartNames),
                getString(R.string.PathTestStartAll),
                getString(R.string.PathTestStartAllNames)
        }, (dialog, which) -> run(fragment, which != 1, which != 0));
        builder.setNegativeButton(getString(R.string.Cancel), null);
        fragment.showDialog(builder.create());
    }

    /** Shown after a failed proxy check; at most once in 30 minutes, never while a test is running. */
    public static void offerAfterFailure(BaseFragment fragment) {
        Activity activity = fragment.getParentActivity();
        long now = System.currentTimeMillis();
        if (activity == null || PathTestRunner.isRunning() || now - lastOfferAt < OFFER_COOLDOWN_MS) {
            return;
        }
        lastOfferAt = now;
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle(getString(R.string.PathTest));
        builder.setMessage(getString(R.string.PathTestOffer));
        builder.setPositiveButton(getString(R.string.PathTestStart), (dialog, which) -> run(fragment, false, false));
        builder.setNegativeButton(getString(R.string.PathTestLater), null);
        fragment.showDialog(builder.create());
    }

    private static void run(BaseFragment fragment, boolean realNames, boolean allServers) {
        Activity activity = fragment.getParentActivity();
        if (activity == null) {
            return;
        }
        final PathTestRunner[] holder = new PathTestRunner[1];
        AlertDialog.Builder progressBuilder = new AlertDialog.Builder(activity);
        progressBuilder.setTitle(getString(R.string.PathTest));
        progressBuilder.setMessage(String.format(getString(R.string.PathTestRunning), 0));
        progressBuilder.setNegativeButton(getString(R.string.Cancel), (dialog, which) -> {
            if (holder[0] != null) {
                holder[0].cancel();
            }
        });
        final AlertDialog progress = progressBuilder.create();
        progress.setCanCancel(false);
        holder[0] = PathTestRunner.start(realNames, allServers, new PathTestRunner.Listener() {
            @Override
            public void onProgress(int percent) {
                AndroidUtilities.runOnUIThread(() -> progress.setMessage(
                        String.format(getString(R.string.PathTestRunning), percent)));
            }

            @Override
            public void onDone(File text, File jsonl) {
                AndroidUtilities.runOnUIThread(() -> {
                    progress.dismiss();
                    showResult(fragment, text);
                });
            }

            @Override
            public void onFailed(String reason) {
                AndroidUtilities.runOnUIThread(() -> {
                    progress.dismiss();
                    Toast.makeText(ApplicationLoader.applicationContext, getString(R.string.ErrorOccurred),
                            Toast.LENGTH_SHORT).show();
                });
            }
        });
        if (holder[0] == null) {
            Toast.makeText(activity, getString(R.string.PathTestAlreadyRunning), Toast.LENGTH_SHORT).show();
            return;
        }
        progress.show();
    }

    private static void showResult(BaseFragment fragment, File text) {
        Activity activity = fragment.getParentActivity();
        if (activity == null) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle(getString(R.string.PathTest));
        builder.setMessage(String.format(getString(R.string.PathTestDone), text.getName()));
        builder.setPositiveButton(getString(R.string.PathTestShare), (dialog, which) -> share(activity, text));
        builder.setNegativeButton(getString(R.string.Close), null);
        fragment.showDialog(builder.create());
    }

    /** One file: the text log. Its JSONL twin stays in the logs folder and rides along in the logs zip export. */
    private static void share(Context context, File file) {
        try {
            Uri uri = Build.VERSION.SDK_INT >= 24
                    ? FileProvider.getUriForFile(context, ApplicationLoader.getApplicationId() + ".provider", file)
                    : Uri.fromFile(file);
            Intent intent = new Intent(Intent.ACTION_SEND);
            if (Build.VERSION.SDK_INT >= 24) {
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            intent.setType("text/plain");
            intent.putExtra(Intent.EXTRA_SUBJECT, file.getName());
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            Intent chooser = Intent.createChooser(intent, getString(R.string.PathTestShare));
            if (!(context instanceof Activity)) {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(chooser);
        } catch (Exception e) {
            FileLog.e(e);
        }
    }
}
