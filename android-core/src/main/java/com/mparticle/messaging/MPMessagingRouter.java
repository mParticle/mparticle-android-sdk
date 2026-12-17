package com.mparticle.messaging;

import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.annotation.RestrictTo;

import com.mparticle.MPServiceUtil;
import com.mparticle.internal.Logger;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public class MPMessagingRouter {
    private static final Charset UTF_8 = Charset.forName("UTF-8");
    static final String INTERNAL_BROADCAST_AUTH_EXTRA = "com.mparticle.push.internal_auth_token";
    static final String INTERNAL_RECEIVE_AUTH_CATEGORY_PREFIX = "com.mparticle.push.internal_auth:";
    static final String PERSISTENT_AUTH_FILE_NAME = "mp_push_internal_auth_token";
    private static final Object PERSISTENT_TOKEN_LOCK = new Object();
    private static File sCachedPersistentTokenFile;
    private static String sCachedPersistentToken;
    private static final String PROCESS_AUTH_TOKEN = UUID.randomUUID().toString();
    private static final String PROCESS_RECEIVE_AUTH_CATEGORY =
            INTERNAL_RECEIVE_AUTH_CATEGORY_PREFIX + PROCESS_AUTH_TOKEN;

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public static Intent markInternalBroadcast(Intent intent) {
        if (intent != null) {
            intent.putExtra(INTERNAL_BROADCAST_AUTH_EXTRA, PROCESS_AUTH_TOKEN);
        }
        return intent;
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public static Intent markInternalPushReceive(Context context, Intent intent) {
        if (intent != null) {
            String token = getOrCreatePersistentAuthToken(context);
            intent.addCategory(
                    INTERNAL_RECEIVE_AUTH_CATEGORY_PREFIX + (token != null ? token : PROCESS_AUTH_TOKEN));
        }
        return intent;
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public static boolean isInternalPushReceive(Context context, Intent intent) {
        if (intent == null) {
            return false;
        }
        try {
            if (intent.hasCategory(PROCESS_RECEIVE_AUTH_CATEGORY)) {
                return true;
            }
            String persistentToken = getPersistentAuthToken(context);
            if (persistentToken != null
                    && intent.hasCategory(INTERNAL_RECEIVE_AUTH_CATEGORY_PREFIX + persistentToken)) {
                return true;
            }
            if (persistentToken != null && hasAnyReceiveAuthCategory(intent)) {
                String refreshedToken = reloadPersistentAuthToken(context);
                if (refreshedToken != null
                        && intent.hasCategory(INTERNAL_RECEIVE_AUTH_CATEGORY_PREFIX + refreshedToken)) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException e) {
            Logger.warning("MPMessagingRouter", "Unable to verify push receive authenticity: " + e);
            return false;
        }
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public static void stripInternalPushReceiveAuth(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        intent.removeCategory(PROCESS_RECEIVE_AUTH_CATEGORY);
        String persistentToken = getPersistentAuthToken(context);
        if (persistentToken != null) {
            intent.removeCategory(INTERNAL_RECEIVE_AUTH_CATEGORY_PREFIX + persistentToken);
        }
        Set<String> categories = intent.getCategories();
        if (categories != null) {
            for (String category : new HashSet<>(categories)) {
                if (category != null && category.startsWith(INTERNAL_RECEIVE_AUTH_CATEGORY_PREFIX)) {
                    intent.removeCategory(category);
                }
            }
        }
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public static Intent markInternalNotificationTap(Context context, Intent intent) {
        if (intent != null) {
            String token = getOrCreatePersistentAuthToken(context);
            intent.putExtra(INTERNAL_BROADCAST_AUTH_EXTRA, token != null ? token : PROCESS_AUTH_TOKEN);
        }
        return intent;
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public static boolean isInternalBroadcast(Intent intent) {
        if (intent == null) {
            return false;
        }
        try {
            return PROCESS_AUTH_TOKEN.equals(intent.getStringExtra(INTERNAL_BROADCAST_AUTH_EXTRA));
        } catch (RuntimeException e) {
            Logger.warning("MPMessagingRouter", "Unable to verify push broadcast authenticity: " + e);
            return false;
        }
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public static boolean isInternalNotificationTap(Context context, Intent intent) {
        if (intent == null) {
            return false;
        }
        String token;
        try {
            token = intent.getStringExtra(INTERNAL_BROADCAST_AUTH_EXTRA);
        } catch (RuntimeException e) {
            Logger.warning("MPMessagingRouter", "Unable to verify internal notification tap authenticity: " + e);
            return false;
        }
        if (token == null || token.isEmpty()) {
            return false;
        }
        if (PROCESS_AUTH_TOKEN.equals(token)) {
            return true;
        }
        String persistentToken = getPersistentAuthToken(context);
        if (persistentToken != null && persistentToken.equals(token)) {
            return true;
        }
        if (persistentToken != null) {
            String refreshedToken = reloadPersistentAuthToken(context);
            return refreshedToken != null && refreshedToken.equals(token);
        }
        return false;
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public static void clearPersistentAuthTokenCache() {
        synchronized (PERSISTENT_TOKEN_LOCK) {
            sCachedPersistentTokenFile = null;
            sCachedPersistentToken = null;
        }
    }

    private static File getPersistentTokenFile(Context context) {
        if (context == null) {
            return null;
        }
        Context appContext = context.getApplicationContext();
        Context targetContext = appContext != null ? appContext : context;
        File dir = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            dir = targetContext.getNoBackupFilesDir();
        }
        if (dir == null) {
            dir = targetContext.getFilesDir();
        }
        return dir != null ? new File(dir, PERSISTENT_AUTH_FILE_NAME) : null;
    }

    private static String readTokenFile(File file) throws IOException {
        if (!file.isFile()) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[128];
        try (FileInputStream in = new FileInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                if (out.size() > 256) {
                    return null;
                }
            }
        }
        String token = new String(out.toByteArray(), UTF_8).trim();
        return token.isEmpty() ? null : token;
    }

    private static String getOrCreatePersistentAuthToken(Context context) {
        synchronized (PERSISTENT_TOKEN_LOCK) {
            try {
                File file = getPersistentTokenFile(context);
                if (file == null) {
                    return null;
                }
                if (file.equals(sCachedPersistentTokenFile) && sCachedPersistentToken != null) {
                    return sCachedPersistentToken;
                }
                String existing = readTokenFile(file);
                if (existing != null) {
                    sCachedPersistentTokenFile = file;
                    sCachedPersistentToken = existing;
                    return existing;
                }
                File parent = file.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    Logger.warning("MPMessagingRouter", "Unable to create directory for persistent push auth token.");
                    return null;
                }
                String token = UUID.randomUUID().toString();
                File tempFile = new File(parent, PERSISTENT_AUTH_FILE_NAME + "." + UUID.randomUUID().toString() + ".tmp");
                try {
                    try (FileOutputStream out = new FileOutputStream(tempFile)) {
                        out.write(token.getBytes(UTF_8));
                        out.flush();
                    }
                    if (!tempFile.renameTo(file)) {
                        String raced = readTokenFile(file);
                        if (raced != null) {
                            token = raced;
                        } else {
                            try (FileOutputStream out = new FileOutputStream(file)) {
                                out.write(token.getBytes(UTF_8));
                                out.flush();
                            }
                        }
                    }
                } finally {
                    if (tempFile.exists()) {
                        tempFile.delete();
                    }
                }
                sCachedPersistentTokenFile = file;
                sCachedPersistentToken = token;
                return token;
            } catch (IOException | RuntimeException e) {
                Logger.warning("MPMessagingRouter", "Unable to access persistent push auth token: " + e);
                return null;
            }
        }
    }

    private static String getPersistentAuthToken(Context context) {
        synchronized (PERSISTENT_TOKEN_LOCK) {
            File file;
            try {
                file = getPersistentTokenFile(context);
            } catch (RuntimeException e) {
                Logger.warning("MPMessagingRouter", "Unable to locate persistent push auth token: " + e);
                return null;
            }
            if (file == null) {
                return null;
            }
            if (file.equals(sCachedPersistentTokenFile) && sCachedPersistentToken != null) {
                return sCachedPersistentToken;
            }
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    String token = readTokenFile(file);
                    if (token != null) {
                        sCachedPersistentTokenFile = file;
                        sCachedPersistentToken = token;
                    }
                    return token;
                } catch (IOException | RuntimeException e) {
                    if (attempt == 1) {
                        Logger.warning("MPMessagingRouter", "Unable to read persistent push auth token: " + e);
                    }
                }
            }
            return null;
        }
    }

    private static boolean hasAnyReceiveAuthCategory(Intent intent) {
        Set<String> categories = intent.getCategories();
        if (categories == null) {
            return false;
        }
        for (String category : categories) {
            if (category != null && category.startsWith(INTERNAL_RECEIVE_AUTH_CATEGORY_PREFIX)) {
                return true;
            }
        }
        return false;
    }

    private static String reloadPersistentAuthToken(Context context) {
        synchronized (PERSISTENT_TOKEN_LOCK) {
            sCachedPersistentTokenFile = null;
            sCachedPersistentToken = null;
            return getPersistentAuthToken(context);
        }
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public static ProviderCloudMessage extractCloudMessage(Intent intent) {
        if (intent == null) {
            return null;
        }
        try {
            Object extra = intent.getParcelableExtra(MPMessagingAPI.CLOUD_MESSAGE_EXTRA);
            if (extra instanceof ProviderCloudMessage) {
                return (ProviderCloudMessage) extra;
            }
            if (extra != null) {
                Logger.warning("MPMessagingRouter", "Ignoring cloud message extra of unexpected type: " + extra.getClass().getName());
            }
        } catch (RuntimeException e) {
            Logger.warning("MPMessagingRouter", "Unable to read the cloud message extra: " + e);
        }
        return null;
    }

    /**
     * Parses the incoming intent and delegates functionality to the given {@code callback} if appropriate. This implementation checks for
     * MParticle-specific actions and will not handle messages outside of that scope. MParticle actions can be found in
     * {@link MPMessagingAPI} {@code BROADCAST_*} constants.
     *
     * @param context
     * @param intent
     * @param callback
     * @return {@code true} if the {@link Intent} was handled by MParticle
     */
    public static boolean onReceive(Context context, Intent intent, PushAnalyticsReceiverCallback callback) {
        if (intent == null || callback == null) {
            return false;
        }
        String action = intent.getAction();
        if (!MPMessagingAPI.BROADCAST_NOTIFICATION_TAPPED.equalsIgnoreCase(action)
                && !MPMessagingAPI.BROADCAST_NOTIFICATION_RECEIVED.equalsIgnoreCase(action)) {
            return false;
        }
        if (!isInternalBroadcast(intent)) {
            Logger.warning("MPMessagingRouter", "Ignoring unauthenticated push broadcast for action: " + action);
            return false;
        }
        ProviderCloudMessage message = extractCloudMessage(intent);
        if (message == null) {
            Logger.warning("MPMessagingRouter", "Ignoring push broadcast with missing or invalid cloud message extra for action: " + action);
            return false;
        }
        if (MPMessagingAPI.BROADCAST_NOTIFICATION_TAPPED.equalsIgnoreCase(action)) {
            if (!callback.onNotificationTapped(message)) {
                intent.putExtra(MPMessagingAPI.CLOUD_MESSAGE_EXTRA, message);
                MPServiceUtil.runIntentInService(context, intent);
            }
            return true;
        } else if (MPMessagingAPI.BROADCAST_NOTIFICATION_RECEIVED.equalsIgnoreCase(action)) {
            if (!callback.onNotificationReceived(message)) {
                intent.putExtra(MPMessagingAPI.CLOUD_MESSAGE_EXTRA, message);
                MPServiceUtil.runIntentInService(context, intent);
            }
            return true;
        }

        return false;
    }
}
