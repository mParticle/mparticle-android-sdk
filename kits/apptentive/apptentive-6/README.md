# Apptentive Kit Integration

This directory contains the [Apptentive](https://www.apptentive.com/) integration for the [mParticle Android SDK](https://github.com/mParticle/mparticle-android-sdk).

## Adding the integration

1. Add the kit dependency to your app's build.gradle:

    ```groovy
    dependencies {
        implementation 'com.mparticle:apptentive-6:6.0.0'
    }
    ```

2. Follow the mParticle Android SDK [quick-start](https://github.com/mParticle/mparticle-android-sdk), then rebuild and launch your app, and verify that you see `"Apptentive detected"` in the output of `adb logcat`.
3. Reference mParticle's integration docs below to enable the integration.
4. Reference Apptentive's integration doc below for more features.
5. Check out the example app below.

## User switching

When the active mParticle user changes (for example on logout or login to another user), this kit updates the Apptentive `MParticleId`, clears custom person data keys it tracked for the previous user, and overwrites the person name and email when the new user provides them. The kit tracks those keys across app restarts when storage encryption is disabled.

The Apptentive Android SDK 6.x API does not provide a method to clear the stored person name or email. If the next user has no name or email, the previous user's person name and email remain in Apptentive until new values are set.

## Documentation

[Apptentive integration](https://docs.mparticle.com/integrations/apptentive/event/)

[Apptentive-mParticle Integration](https://learn.apptentive.com/knowledge-base/mparticle-integration-android)

## Example App

[Apptentive Android mParticle Example](https://github.com/apptentive/android-mparticle-example)

## License

[Apache License 2.0](http://www.apache.org/licenses/LICENSE-2.0)
