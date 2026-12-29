package org.telegram.messenger.web;

/**
 * Only for Telegram's ApplicationLoaderImpl to compile. The generated class is off (buildFeatures.buildConfig): it holds the
 * version code, so every release would shrink the whole code again. The id of the app is taken in ZaStoGramApp.
 */
public final class BuildConfig {

    public static final String APPLICATION_ID = "org.zastogram.messenger";

    private BuildConfig() {
    }
}
