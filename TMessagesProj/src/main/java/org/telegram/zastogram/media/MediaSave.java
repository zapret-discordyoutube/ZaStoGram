package org.telegram.zastogram.media;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.view.SurfaceView;
import android.view.TextureView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.Bitmaps;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.Utilities;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/** Saving of media Telegram itself does not offer to save. */
public final class MediaSave {

    private MediaSave() {
    }

    // Returns a plaintext File usable by saveFile(), decrypting an at-rest ".enc" copy
    // (secret-chat media, voice-once / round-once) into cache when there is no plaintext on disk.
    // Blocking I/O — must be called off the UI thread.
    public static File plaintextFile(int account, MessageObject messageObject) {
        if (messageObject == null || messageObject.messageOwner == null) {
            return null;
        }
        String ap = messageObject.messageOwner.attachPath;
        if (!TextUtils.isEmpty(ap)) {
            File f = new File(ap);
            if (f.exists()) {
                return f;
            }
        }
        File base = FileLoader.getInstance(account).getPathToMessage(messageObject.messageOwner);
        if (base == null) {
            return null;
        }
        if (base.exists()) {
            return base;
        }
        File enc = new File(base.getAbsolutePath() + ".enc");
        File key = new File(FileLoader.getInternalCacheDir(), base.getName() + ".enc.key");
        if (!enc.exists() || !key.exists()) {
            return null;
        }
        File out = new File(FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE), "zsave_" + base.getName());
        try (org.telegram.messenger.secretmedia.EncryptedFileInputStream in = new org.telegram.messenger.secretmedia.EncryptedFileInputStream(enc, key)) {
            AndroidUtilities.copyFile(in, out);
        } catch (Throwable t) {
            FileLog.e(t);
            return null;
        }
        return out;
    }

    /** Saves the frame a video shows now; the player draws either into a texture or into a surface. */
    public static void frameToGallery(Context context, TextureView textureView, SurfaceView surfaceView, Runnable onSaved, Runnable onError) {
        Bitmap bitmap = captureFrame(textureView, surfaceView);
        if (bitmap == null) {
            onError.run();
            return;
        }
        bitmapToGallery(bitmap, context, uri -> (uri != null ? onSaved : onError).run());
    }

    private static Bitmap captureFrame(TextureView textureView, SurfaceView surfaceView) {
        try {
            if (textureView != null && textureView.isAvailable() && textureView.getWidth() > 0 && textureView.getHeight() > 0) {
                Bitmap bitmap = textureView.getBitmap();
                if (bitmap != null && !bitmap.isRecycled()) {
                    return bitmap;
                }
            }
            if (surfaceView != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && surfaceView.getWidth() > 0 && surfaceView.getHeight() > 0 && surfaceView.getHolder().getSurface().isValid()) {
                Bitmap bitmap = Bitmaps.createBitmap(surfaceView.getWidth(), surfaceView.getHeight(), Bitmap.Config.ARGB_8888);
                AndroidUtilities.getBitmapFromSurface(surfaceView, bitmap);
                return bitmap;
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
        return null;
    }

    private static void bitmapToGallery(Bitmap bitmap, Context context, final Utilities.Callback<Uri> onSaved) {
        if (bitmap == null || bitmap.isRecycled() || context == null) {
            if (onSaved != null) {
                AndroidUtilities.runOnUIThread(() -> onSaved.run(null));
            }
            return;
        }

        new Thread(() -> {
            Uri savedUri = null;
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    final String filename = AndroidUtilities.generateFileName(0, "jpg");
                    final ContentValues cv = new ContentValues();
                    final Uri uriToInsert = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                    final File dirDest = new File(Environment.DIRECTORY_PICTURES, "Telegram");
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH, dirDest + File.separator);
                    cv.put(MediaStore.Images.Media.DISPLAY_NAME, filename);
                    cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                    cv.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
                    final Uri dst = ApplicationLoader.applicationContext.getContentResolver().insert(uriToInsert, cv);
                    if (dst != null) {
                        boolean ok = false;
                        try (OutputStream os = ApplicationLoader.applicationContext.getContentResolver().openOutputStream(dst)) {
                            ok = os != null && bitmap.compress(Bitmap.CompressFormat.JPEG, 95, os);
                        }
                        if (ok) {
                            savedUri = dst;
                        } else {
                            try {
                                ApplicationLoader.applicationContext.getContentResolver().delete(dst, null, null);
                            } catch (Exception ignored) {}
                        }
                    }
                } else {
                    final File destDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Telegram");
                    destDir.mkdirs();
                    File destFile = new File(destDir, AndroidUtilities.generateFileName(0, "jpg"));
                    if (!destFile.exists()) {
                        destFile.createNewFile();
                    }
                    boolean ok;
                    try (FileOutputStream fos = new FileOutputStream(destFile)) {
                        ok = bitmap.compress(Bitmap.CompressFormat.JPEG, 95, fos);
                    }
                    if (ok) {
                        AndroidUtilities.addMediaToGallery(destFile.getAbsoluteFile());
                        savedUri = Uri.fromFile(destFile);
                    } else {
                        destFile.delete();
                    }
                }
            } catch (Exception e) {
                FileLog.e(e);
            }
            if (onSaved != null) {
                final Uri finalUri = savedUri;
                AndroidUtilities.runOnUIThread(() -> onSaved.run(finalUri));
            }
        }).start();
    }

    /** A voice or round video message that is played once lies encrypted: it is decrypted to a temporary file and saved. */
    public static boolean saveOnce(org.telegram.ui.ChatActivity chat, MessageObject message) {
        if (!org.telegram.messenger.ZaStoPrivacy.ALLOW_SAVE_PROTECTED || message == null || !message.isVoiceOnce() && !message.isRoundOnce()) {
            return false;
        }
        final org.telegram.tgnet.TLRPC.Document document = message.getDocument();
        final String name = FileLoader.getDocumentFileName(document);
        Utilities.globalQueue.postRunnable(() -> {
            final File file = plaintextFile(chat.getCurrentAccount(), message);
            if (file != null) {
                AndroidUtilities.runOnUIThread(() -> org.telegram.messenger.MediaController.saveFile(
                        file.getAbsolutePath(), chat.getParentActivity(), 2, TextUtils.isEmpty(name) ? message.getFileName() : name,
                        document != null ? document.mime_type : "", null));
            }
        });
        return true;
    }
}
