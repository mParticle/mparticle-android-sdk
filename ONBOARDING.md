# mParticle Android SDK Onboarding Guide

## Getting Started

### Core SDK

First access the mParticle Core SDK repository via the following
link: [mParticle GitHub Repo](https://github.com/mParticle/mparticle-android-sdk)
You can easily "fork" the repository by clicking the **Fork** tab in the upper right corner, once
that is done you should be able to see it in your own Github account under the **Repositories** tab.
Open your forked version and in the green **Code** tab copy the https link. Go ahead and open
Android Studio and select Project from Version Control or Get from VCS, paste the Repository link
you just copied and select **Clone**.

### Testing the Core SDK

Once the project is loaded, run the default tests to validate that your environment is set up
correctly and to check that the code is working correctly before making changes of your own.

You can do so locally using the the following gradle wrapper commands in your terminal:

For Lint Checks:
`./gradlew lint`

For Unit Tests:
`./gradlew test`

For Instrumented Tests:
`./gradlew :android-core:cAT :android-kit-base:cAT --stacktrace`

In some machines running windows you may need to type the commands without **./**
eg. `gradlew lint`

#### Issues with JAVA_HOME

When running the tests for the first time, It is possible that you run into the following issue:

**ERROR: JAVA_HOME is not set and no 'java' command could be found in your PATH.**

**Please set the JAVA_HOME variable in your environment to match the location of your Java
installation.**

Make sure that you have installed the Java 11 JDK and the path **JAVA_HOME** is created in the
system Environment Variables.

To install the JDK software, do the following:
Go to [Official Oracle JDK download Website](https://www.oracle.com/java/technologies/downloads/)
select the appropriate JDK software and click Download. The JDK software is installed on your
computer in the default location; for example, at C:\Program Files\Java\jdk1.6.0_02.

To set JAVA_HOME, do the following:

In Windows:
Right click My Computer and select Properties. On the Advanced tab, select Environment Variables,
and then edit _JAVA_HOME_ to point to where the JDK software is located, for example, C:\Program
Files\Java\jdk1.6.0_02

In Mac: Open the `.bash_profile` file and add the following
line: `export PATH="{PATH_TO_MY_JAVA}:$PATH"`, where _PATH_TO_MY_JAVA_ is the file path for you JDK
installation, for example, /usr/libexec/java_home

Lastly, edit the **Path** system variable and add a new variable _%JAVA_Home%\bin_.

Additionally If you have multiple JDKs downloaded make sure that your Gradle JDK matches Java Home.
You can do this by going in Android Studio to:  
Settings -> Build, Execution, Deployment -> Build Tools -> Gradle -> and choose the matching JDK
version in the **Gradle JDK** dropdown menu.

Remember to close and reopen your project after you've made your changes or the error message may
persist.

### mParticle Kits

All kits are included in the monorepo under the `kits/` directory. Clone the repository and you
will have the full SDK with all available kits. No submodule initialization is required.

An error regarding the Javadoc file generation, **Illegal Package Name** may come up referencing
some files with the .kt extension, a current quick fix for this is adding the following code in
the `build.gradle` file:

```groovy
tasks.withType(Javadoc) {
    excludes = ['**/*.kt']    //Excludes all kotlin files from javadoc file
}
```

Kit files are located in the Project view -> **Kits** folder.

### Building and publishing core modules to the Maven Local Repository

Now we will build our Local Maven repository, this will allow us to make changes to our Kits and
publish it locally so that we can test them.

Run the following command in the terminal:
`./gradlew clean publishMavenPublicationToMavenLocal -PVERSION="$(head -n 1 VERSION)"`

This will publish the core modules to mavenLocal(), you should see all .pom and .aar files located
in your local /.m2 folder.)

Now add mavenLocal() in repositories in the project-level `build.gradle` file:

```groovy
buildscript {
    repositories {
        mavenLocal()
    }
}
```

### Testing and Publishing Kits to the Maven Local Repository

To publish the Kits to mavenLocal first make sure you have only selected the current Kit you are
working on in the `settings-kits.gradle`, you can do so easily by commenting out the ones not
needed:

```groovy
include(
        ':kits:adjust:adjust-5',
        ':kits:adobe:adobe',
        /* ':kits:appsflyer:appsflyer-6',
            ':kits:braze:braze-41',
            ...                     */
)
```

This will ensure faster running times and easier error troubleshooting.

Now run the following command in the terminal:

`./gradlew clean testRelease publishMavenPublicationToMavenLocal -PVERSION="$(head -n 1 VERSION)" -c settings-kits.gradle`

You can now work on the specific kits you need, test them and even contribute through pull requests.

### Isolated Kits (different Kotlin version)

Some kits require a higher Kotlin version than the main SDK and cannot be
included in the multi-kit `settings-kits.gradle` build. These kits are built
standalone from their own directory, using their own Gradle wrapper and
Kotlin version.

**Currently isolated:**

- `kits/urbanairship/urbanairship-20` (Kotlin 2.2.x, `urbanairship-core:20.3.0`)
- `kits/braze/braze-43` (Kotlin 2.2.x, `com.braze:android-sdk-ui:[43.0.0,44.0.0)`)
- `kits/braze/braze-44` (Kotlin 2.2.x, `com.braze:android-sdk-ui:[44.0.0,45.0.0)`)
- `kits/ga/ga-23` (Kotlin 2.2.x, `firebase-analytics:23.x`)
- `kits/ga4/ga4-23` (Kotlin 2.2.x, `firebase-analytics:23.x`)

To build an isolated kit after publishing core to mavenLocal, run from the repository root:

```bash
./gradlew -Pmparticle.kit.mparticleFromMavenLocalOnly=true \
  -p kits/urbanairship/urbanairship-20 \
  -PVERSION="$(head -n 1 VERSION)" \
  testRelease publishMavenPublicationToMavenLocal
```

The kit resolves `android-kit-base` from mavenLocal, so you must publish
the core first with the same exact `VERSION`.

To verify all kits (main + isolated):

```bash
./gradlew publishMavenPublicationToMavenLocal -PVERSION="$(head -n 1 VERSION)"
./gradlew testRelease publishMavenPublicationToMavenLocal \
  -PVERSION="$(head -n 1 VERSION)" \
  -c settings-kits.gradle
./gradlew -Pmparticle.kit.mparticleFromMavenLocalOnly=true \
  -p kits/urbanairship/urbanairship-20 \
  -PVERSION="$(head -n 1 VERSION)" \
  testRelease publishMavenPublicationToMavenLocal
```

**Adding a new isolated kit:** If a kit upgrades to a Kotlin version
incompatible with the root KGP (`kotlin_version` in the root `build.gradle`),
remove it from `settings-kits.gradle` with a comment, and add standalone build steps
to the CI workflows following the urbanairship pattern. Also add a
matching isolated publish step to the release build
(the aggregate `settings-kits.gradle` publish will not include it).
Include `build-logic` from the standalone settings file, declare the shared
publication plugin with `apply false`, and set `mparticleMavenPublish.artifactId`
explicitly in the kit `build.gradle`.

## Read More

- [Official Oracle JDK download Website](https://www.oracle.com/java/technologies/downloads/)
- [Adding a new SSH key to your Github account](https://docs.github.com/en/authentication/connecting-to-github-with-ssh/adding-a-new-ssh-key-to-your-github-account)
- [Adding a new GPG key to your Github account](https://docs.github.com/en/authentication/managing-commit-signature-verification/adding-a-new-gpg-key-to-your-github-account)
