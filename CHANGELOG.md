<!-- markdownlint-disable MD024 MD041 -->

## [Unreleased]

## [6.3.0] - 2026-12-22

### Core

#### Added

- Add automatic screen tracking

#### Fixed

- Fix core nullability, screen_view_id, batch loop, tests
- Authenticate MPService notification intents
- Log fresh screen view ID after excluded screens
- Stop `MParticle.start` failing with a `VerifyError` under `enableAndroidTestCoverage` (6.1.16–6.2.1)
- Manual screen logging disables automatic tracking for the current app version. Calls made while opted out do not disable it. Entering an excluded route suspends the previous screen ID.

### Kits

#### Apptentive

##### Fixed

- Fix Branch, Kochava, Iterable, Apptentive, Rokt kits

#### Braze

##### Fixed

- Set Gradle JVM heap in standalone Braze kits

#### Rokt

##### Added

- Add internal wrapper route SPI for auto-tracking

##### Fixed

- Strip case-colliding profile keys on selectPlacements override

## [6.2.1] - 2026-12-16

### Core

#### Added

- Scaffold empty android-compose module

### Kits

#### Braze

##### Added

- Add braze-44 standalone kit module

## [6.2.0] - 2026-12-16

### Core

#### Changed

- File the hand-written changelog entries under the releases that shipped them

### Kits

#### Rokt

##### Changed

- Pass the wrapper SDK version to the Rokt SDK, and require Rokt Android SDK 6.6.0

##### Fixed

- Report the MAUI wrapper to the Rokt SDK, and report a wrapper set before the kit started

## [6.1.16] - 2026-12-15

### Core

#### Breaking Changes

- Disable unverified WebView reads of MPID and user attributes

#### Changed

- Require sideloaded kit IDs to be `>= 1000000` (`MPSideloadedKit.MIN_SIDELOADED_KIT`); sideloaded kits with lower IDs are skipped with a warning log (see `MIGRATING.md`)

#### Fixed

- Enforce sideloaded kit isolation on live remote config updates and apply sideloaded attribute-value and user-attribute filters that were previously inert
- Keep ConfigManager UserStorage lookups on the requested MPID
- Omit raw user identity values from setUserIdentity logs
- Resolve credentials before starting on internal restart
- Keep user attribute data out of increment logs
- Align screen view correlation lifecycle
- Harden the binary compatibility report

### Kits

#### Apptentive

##### Fixed

- Gate Apptentive debug logging in production

#### Branch

##### Fixed

- Forward IdentityApi.logout to KitManager.logout
- Stop enabling Branch SDK debug logging in production

#### Braze

##### Fixed

- Omit user data from Android kit warnings

#### Rokt

##### Fixed

- Keep identity values out of Rokt kit logs
- Capture screen_view_id at placement entry
- Require the Rokt Android SDK and payment extension 6.5.0

## [6.1.15] - 2026-12-10

### Core

#### Fixed

- Fail closed when certificate pinning can't be set up

### Kits

#### Apptentive

##### Fixed

- Scope kit activation broadcasts to the app package

#### Rokt

##### Fixed

- Stop carrying payment and order attributes into later placement calls
- Pin Rokt Android SDK 6.4.3

## [6.1.14] - 2026-12-07

### Core

#### Fixed

- Bound JSON response length and nesting depth
- Bound launch-intent extras nesting depth
- Stop pinning the expired ISRG Root X2 cross-signed certificate

#### Changed

- Convert MParticleUserDelegate to Kotlin

## [6.1.13] - 2026-12-03

### Core

#### Fixed

- Hash filter names with the root locale on every device
- Apply kit product filters to name, SKU, price, quantity

#### Changed

- Convert MParticleIdentityClient to Kotlin

### Kits

#### Rokt

##### Added

- Map GDPR consent to privacy flags

##### Fixed

- Log Android placement events without custom attributes

## [6.1.12] - 2026-11-25

### Core

#### Added

- Add a per-screen screen_view_id to screen views in apps using the Rokt kit ([#1031](https://github.com/mParticle/mparticle-android-sdk/pull/1031))

#### Fixed

- Harden push analytics receiver against foreign broadcasts ([#1040](https://github.com/mParticle/mparticle-android-sdk/pull/1040))
- Filter the map getUserAttributes(listener) returns to kits ([#1039](https://github.com/mParticle/mparticle-android-sdk/pull/1039))
- Notify identity task listeners added after the task completes ([#1036](https://github.com/mParticle/mparticle-android-sdk/pull/1036))
- Stop documenting MPService as an exported service ([#1025](https://github.com/mParticle/mparticle-android-sdk/pull/1025))
- Validate config cache headers and isolate refresh failures ([#1029](https://github.com/mParticle/mparticle-android-sdk/pull/1029))
- Clear saved location request on disable ([#1028](https://github.com/mParticle/mparticle-android-sdk/pull/1028))
- Keep japicmp cache in a private user directory ([#1026](https://github.com/mParticle/mparticle-android-sdk/pull/1026))
- Keep the session-end message when session attributes are oversized ([#1024](https://github.com/mParticle/mparticle-android-sdk/pull/1024))

### Kits

#### Apptentive

##### Fixed

- Ignore identity callbacks for a non-current user ([#1038](https://github.com/mParticle/mparticle-android-sdk/pull/1038))
- Rebind the Apptentive person when the app user changes ([#1022](https://github.com/mParticle/mparticle-android-sdk/pull/1022))

#### Iterable

##### Fixed

- Disable push and log out of Iterable on opt-out ([#1021](https://github.com/mParticle/mparticle-android-sdk/pull/1021))

#### Leanplum

##### Fixed

- Honour opt-out and leave the logged-out user's profile ([#1023](https://github.com/mParticle/mparticle-android-sdk/pull/1023))

#### Rokt

##### Added

- Attach core screen_view_id to placement requests ([#1032](https://github.com/mParticle/mparticle-android-sdk/pull/1032))

##### Fixed

- Update SDK and payment extension to 6.4.1 ([#1044](https://github.com/mParticle/mparticle-android-sdk/pull/1044))
- Remove $NoTargeting like web and sync it on identity changes ([#1042](https://github.com/mParticle/mparticle-android-sdk/pull/1042))
- Exempt privacy attributes from persistence and filters and sync $NoTargeting ([#1035](https://github.com/mParticle/mparticle-android-sdk/pull/1035))

## [6.1.11] - 2026-11-16

### Core

#### Changed

- Convert MParticleApiClientImpl to Kotlin ([#1006](https://github.com/mParticle/mparticle-android-sdk/pull/1006))
- Convert NetworkConnection and MParticleBaseClientImpl to Kotlin ([#1005](https://github.com/mParticle/mparticle-android-sdk/pull/1005))
- Convert MessageManager to Kotlin ([#1002](https://github.com/mParticle/mparticle-android-sdk/pull/1002))
- Convert UploadHandler to Kotlin ([#1001](https://github.com/mParticle/mparticle-android-sdk/pull/1001))
- Convert MessageHandler to Kotlin ([#1000](https://github.com/mParticle/mparticle-android-sdk/pull/1000))
- Convert BaseHandler and MessageBatch to Kotlin ([#996](https://github.com/mParticle/mparticle-android-sdk/pull/996))
- Convert the D1 event message classes to Kotlin ([#995](https://github.com/mParticle/mparticle-android-sdk/pull/995))
- Correct the Rokt callback migration in MIGRATING.md ([#994](https://github.com/mParticle/mparticle-android-sdk/pull/994))

### Kits

#### Kochava

##### Added

- Add Kochava Android SDK 7 kit (kochava-7) ([#1014](https://github.com/mParticle/mparticle-android-sdk/pull/1014))

#### Rokt

##### Fixed

- Keep paypalpayerid off the user profile and the selectPlacements event ([#1013](https://github.com/mParticle/mparticle-android-sdk/pull/1013))

## [6.1.10] - 2026-11-06

### Core

#### Changed

- Convert four B1 networking classes to Kotlin ([#985](https://github.com/mParticle/mparticle-android-sdk/pull/985))
- Convert MParticleDBManager to Kotlin ([#984](https://github.com/mParticle/mparticle-android-sdk/pull/984))
- Convert SessionService and MessageService to Kotlin ([#983](https://github.com/mParticle/mparticle-android-sdk/pull/983))
- Convert the four A3 services to Kotlin ([#981](https://github.com/mParticle/mparticle-android-sdk/pull/981))
- Convert the three A2 persistence classes to Kotlin ([#979](https://github.com/mParticle/mparticle-android-sdk/pull/979))
- Convert internal.database tables to Kotlin ([#971](https://github.com/mParticle/mparticle-android-sdk/pull/971))
- Convert the four A1 part 2 classes to Kotlin ([#970](https://github.com/mParticle/mparticle-android-sdk/pull/970))

### Kits

#### Branch

##### Added

- Send the mParticle session ID to Branch ([#959](https://github.com/mParticle/mparticle-android-sdk/pull/959))

#### Rokt

##### Fixed

- Update Rokt SDK and payment extension to 6.3.2 ([#990](https://github.com/mParticle/mparticle-android-sdk/pull/990))

## [6.1.9] - 2026-10-15

### Core

#### Fixed

- Bound the preferences custom modules may read from the host app ([#939](https://github.com/mParticle/mparticle-android-sdk/pull/939))
- Exclude a kit whose configuration throws while parsing ([#937](https://github.com/mParticle/mparticle-android-sdk/pull/937))
- Keep plugin state files in a per-user directory ([#929](https://github.com/mParticle/mparticle-android-sdk/pull/929))
- Apply kit product attribute filters to products in impressions ([#927](https://github.com/mParticle/mparticle-android-sdk/pull/927))
- Stop the upload loop when no batch can be prepared ([#925](https://github.com/mParticle/mparticle-android-sdk/pull/925))
- Ignore provider persistence entries that name the SDK's own preference files ([#922](https://github.com/mParticle/mparticle-android-sdk/pull/922))
- Block unplanned product attributes in the data plan filter ([#921](https://github.com/mParticle/mparticle-android-sdk/pull/921))
- Count the batch header toward the upload size limit ([#919](https://github.com/mParticle/mparticle-android-sdk/pull/919))
- Exclude a kit whose configuration fails to parse instead of crashing ([#928](https://github.com/mParticle/mparticle-android-sdk/pull/928))
- Apply data plan identity blocking when a kit is created ([#916](https://github.com/mParticle/mparticle-android-sdk/pull/916))
- Ignore push service intents without an action or cloud message ([#914](https://github.com/mParticle/mparticle-android-sdk/pull/914))
- Apply sideloaded commerce entity filters ([#913](https://github.com/mParticle/mparticle-android-sdk/pull/913))

#### Changed

- Note who can create workstation release branches ([#938](https://github.com/mParticle/mparticle-android-sdk/pull/938))

### Kits

#### Braze

##### Fixed

- Use the kit's filtered user when the kit starts ([#915](https://github.com/mParticle/mparticle-android-sdk/pull/915))

#### Comscore

##### Fixed

- Disable comScore when the user opts out ([#924](https://github.com/mParticle/mparticle-android-sdk/pull/924))

#### Ga

##### Fixed

- Read Google consent from the typed consent state ([#926](https://github.com/mParticle/mparticle-android-sdk/pull/926))

#### Leanplum

##### Fixed

- Derive the start-up user id from the kit's filtered user ([#918](https://github.com/mParticle/mparticle-android-sdk/pull/918))

#### Radar

##### Fixed

- Stop location tracking when the kit is destroyed ([#917](https://github.com/mParticle/mparticle-android-sdk/pull/917))

#### Rokt

##### Fixed

- Update Rokt SDK and payment extension to 6.3.1 ([#950](https://github.com/mParticle/mparticle-android-sdk/pull/950))

#### Singular

##### Fixed

- Forward the new CCPA consent state ([#920](https://github.com/mParticle/mparticle-android-sdk/pull/920))

## [6.1.8] - 2026-10-12

### Core

#### Fixed

- Treat a workspace switch as a fresh app launch ([#887](https://github.com/mParticle/mparticle-android-sdk/pull/887))

### Kits

#### Rokt

##### Added

- Clear the Rokt session when the kit stops and add clearSession ([#906](https://github.com/mParticle/mparticle-android-sdk/pull/906))

##### Fixed

- Update Rokt SDK and payment extension to 6.3.0 ([#905](https://github.com/mParticle/mparticle-android-sdk/pull/905))
- Close Rokt and release the Rokt kit when it is shut down ([#888](https://github.com/mParticle/mparticle-android-sdk/pull/888))

## [6.1.7] - 2026-10-09

### Kits

#### Rokt

##### Fixed

- Send phone number identities under the shared key names ([#899](https://github.com/mParticle/mparticle-android-sdk/pull/899))
- Identify in the background instead of delaying placements ([#900](https://github.com/mParticle/mparticle-android-sdk/pull/900))
- Map hashed email identity case-insensitively ([#898](https://github.com/mParticle/mparticle-android-sdk/pull/898))

## [6.1.6] - 2026-10-09

### Core

#### Fixed

- Handle empty success responses and add end-to-end payload tests ([#880](https://github.com/mParticle/mparticle-android-sdk/pull/880))
- Include changelog notes in GitHub releases ([#874](https://github.com/mParticle/mparticle-android-sdk/pull/874))

#### Changed

- Add public repository confidentiality rules for agents ([#884](https://github.com/mParticle/mparticle-android-sdk/pull/884))
- Add the Kotlin migration playbook and tracker ([#846](https://github.com/mParticle/mparticle-android-sdk/pull/846))

### Kits

#### Comscore

##### Fixed

- Keep Comscore kit compatible with Android API 35 and update Mockito ([#860](https://github.com/mParticle/mparticle-android-sdk/pull/860))

#### Rokt

##### Fixed

- Update Rokt SDK and payment extension to 6.2.1 ([#886](https://github.com/mParticle/mparticle-android-sdk/pull/886))

## [6.1.5] - 2026-10-02

### Kits

#### Appsflyer

##### Fixed

- Honor Require Manual Start for AppsFlyer kit on Android ([#869](https://github.com/mParticle/mparticle-android-sdk/pull/869))

#### Rokt

##### Added

- Accept app-provided Typefaces in the Compose RoktLayout ([#871](https://github.com/mParticle/mparticle-android-sdk/pull/871))

## [6.1.3] - 2026-09-24

### Core

#### Fixed

- Restrict data-plan detector to known event builder types ([#817](https://github.com/mParticle/mparticle-android-sdk/pull/817))

### Kits

#### Braze

##### Fixed

- Respect product attribute filters for identifier, name, price and quantity ([#853](https://github.com/mParticle/mparticle-android-sdk/pull/853))

#### Rokt

##### Changed

- Bump Rokt SDK and payment extension to 6.1.4 ([#852](https://github.com/mParticle/mparticle-android-sdk/pull/852))

## [6.1.1] - 2026-09-16

### Kits

#### Rokt

##### Fixed

- Skip placements whose view was released before selection ([#815](https://github.com/mParticle/mparticle-android-sdk/pull/815))

## [6.1.0] - 2026-09-15

### Core

#### Changed

- Trim AGENTS.md to the non-derivable core and add CLAUDE.md ([#769](https://github.com/mParticle/mparticle-android-sdk/pull/769))

### Kits

#### Rokt

##### Added

- Add Rokt session handoff APIs ([#760](https://github.com/mParticle/mparticle-android-sdk/pull/760))

##### Changed

- Allow apps to shrink unused SDK code ([#812](https://github.com/mParticle/mparticle-android-sdk/pull/812))

## [6.0.4] - 2026-09-02

### Kits

#### Appsflyer

##### Added

- Add AppsFlyer SDK 7 kit (appsflyer-7) ([#748](https://github.com/mParticle/mparticle-android-sdk/pull/748))

#### Rokt

##### Added

- Bump Rokt SDK and payment extension to 6.1.1 ([#774](https://github.com/mParticle/mparticle-android-sdk/pull/774))

## [6.0.3] - 2026-08-28

### Core

#### Added

- Accept native GoDaddy R1 certificate chains ([#766](https://github.com/mParticle/mparticle-android-sdk/pull/766))

### Kits

#### Rokt

##### Added

- Report mParticle API usage through the Rokt kit ([#761](https://github.com/mParticle/mparticle-android-sdk/pull/761))

## [6.0.2] - 2026-08-07

### Core

#### Fixed

- Bound BaseHandler.disable() instead of spinning indefinitely ([#751](https://github.com/mParticle/mparticle-android-sdk/pull/751))
- Never generate empty random user identities ([#750](https://github.com/mParticle/mparticle-android-sdk/pull/750))

### Kits

#### Adjust

##### Changed

- Correct v6 Maven coordinates and source links ([#749](https://github.com/mParticle/mparticle-android-sdk/pull/749))

#### Adobemedia

##### Fixed

- Write resolved dependency versions into POM and re-include in publish ([#741](https://github.com/mParticle/mparticle-android-sdk/pull/741))

#### Braze

##### Added

- Support Braze 43 and recommended eCommerce events ([#728](https://github.com/mParticle/mparticle-android-sdk/pull/728))

##### Fixed

- Restore Maven Central publishing for isolated kits ([#753](https://github.com/mParticle/mparticle-android-sdk/pull/753))

#### Singular

##### Fixed

- Raise singular-12 sample app minSdk to 21 ([#745](https://github.com/mParticle/mparticle-android-sdk/pull/745))

## [6.0.1] - 2026-08-05

### Kits

#### Adjust

##### Changed

- Correct v6 Maven coordinates and source links ([#749](https://github.com/mParticle/mparticle-android-sdk/pull/749))

#### Adobemedia

##### Fixed

- Write resolved dependency versions into POM and re-include in publish ([#741](https://github.com/mParticle/mparticle-android-sdk/pull/741))

#### Braze

##### Added

- Support Braze 43 and recommended eCommerce events ([#728](https://github.com/mParticle/mparticle-android-sdk/pull/728))

#### Singular

##### Fixed

- Raise singular-12 sample app minSdk to 21 ([#745](https://github.com/mParticle/mparticle-android-sdk/pull/745))

## [6.0.0] - 2026-07-21

### Core

#### Fixed

- Wait for User Attributes to persist before Rokt selectPlacements ([#727](https://github.com/mParticle/mparticle-android-sdk/pull/727))

## [6.0.0-rc.1] - 2026-05-22

### Core

#### Added

- Split instrumented tests in CI for parallel execution ([#662](https://github.com/mParticle/mparticle-android-sdk/pull/662))

#### Changed

- Centralize active kit filtering in KitManagerImpl ([#697](https://github.com/mParticle/mparticle-android-sdk/pull/697))

### Kits

#### Kits

##### Added

- Migrate OneTrust kit ([#672](https://github.com/mParticle/mparticle-android-sdk/pull/672))
- Migrate Optimizely kit ([#664](https://github.com/mParticle/mparticle-android-sdk/pull/664))
- Migrate Singular 12 kit ([#667](https://github.com/mParticle/mparticle-android-sdk/pull/667))
- Migrate Radar kit ([#665](https://github.com/mParticle/mparticle-android-sdk/pull/665))
- Migrate ComScore 6 kit ([#668](https://github.com/mParticle/mparticle-android-sdk/pull/668))
- Migrate Iterable 3 kit ([#669](https://github.com/mParticle/mparticle-android-sdk/pull/669))
- Migrate Adobe 5 kit ([#670](https://github.com/mParticle/mparticle-android-sdk/pull/670))
- Migrate Adobe Media 5 kit ([#671](https://github.com/mParticle/mparticle-android-sdk/pull/671))
- Migrate Apptimize kit ([#658](https://github.com/mParticle/mparticle-android-sdk/pull/658))
- Migrate Apptentive kit ([#657](https://github.com/mParticle/mparticle-android-sdk/pull/657))
- Migrate CleverTap kit ([#660](https://github.com/mParticle/mparticle-android-sdk/pull/660))
- Migrate Localytics kit ([#661](https://github.com/mParticle/mparticle-android-sdk/pull/661))
- Migrate Adjust kit ([#656](https://github.com/mParticle/mparticle-android-sdk/pull/656))
- Kochava 5 Kit Migrate ([#654](https://github.com/mParticle/mparticle-android-sdk/pull/654))
- Migrate Rokt kit ([#659](https://github.com/mParticle/mparticle-android-sdk/pull/659))
- Braze 38 Kit Migrate ([#651](https://github.com/mParticle/mparticle-android-sdk/pull/651))
- Migrate appsflyer-kit from submodule to regular directory ([#650](https://github.com/mParticle/mparticle-android-sdk/pull/650))

#### Adjust

##### Fixed

- Resolve trunk issues for all kits ([#675](https://github.com/mParticle/mparticle-android-sdk/pull/675))

#### Adobe

##### Added

- Move onSetUserAttributeList to BaseAttributeListener ([#690](https://github.com/mParticle/mparticle-android-sdk/pull/690))
- Migrate setUserAttribute ([#689](https://github.com/mParticle/mparticle-android-sdk/pull/689))
- Inline user attribute removal in onRemoveUserAttribute ([#687](https://github.com/mParticle/mparticle-android-sdk/pull/687))
- Split LogoutListener from AttributeListener ([#685](https://github.com/mParticle/mparticle-android-sdk/pull/685))

##### Changed

- KitManagerImpl user-attribute forwarding and UserAttributeListener cleanup ([#693](https://github.com/mParticle/mparticle-android-sdk/pull/693))
- Rename AttributeListener to ModifyIdentityListener ([#692](https://github.com/mParticle/mparticle-android-sdk/pull/692))
- Route bulk user attribute sync through onSetAllUserAttributes ([#691](https://github.com/mParticle/mparticle-android-sdk/pull/691))

#### Apptentive

##### Added

- Migrate Branch 5 kit ([#666](https://github.com/mParticle/mparticle-android-sdk/pull/666))

#### Branch

##### Added

- Removing deprecations - Part 1 ([#676](https://github.com/mParticle/mparticle-android-sdk/pull/676))

#### Braze

##### Added

- Add Braze SDK 40 kit (braze-40) ([#679](https://github.com/mParticle/mparticle-android-sdk/pull/679))
- Add Braze SDK 41 kit (braze-41) ([#680](https://github.com/mParticle/mparticle-android-sdk/pull/680))
- Add Braze 39 kit ([#677](https://github.com/mParticle/mparticle-android-sdk/pull/677))
- Leanplum 7 Kit Migrate ([#655](https://github.com/mParticle/mparticle-android-sdk/pull/655))

#### Ga

##### Added

- GA 23 Kit Migrate ([#652](https://github.com/mParticle/mparticle-android-sdk/pull/652))

#### Ga4

##### Added

- GA4 23 Kit Migrate ([#653](https://github.com/mParticle/mparticle-android-sdk/pull/653))

#### Iterable

##### Added

- Migrate Urban Airship kit ([#673](https://github.com/mParticle/mparticle-android-sdk/pull/673))

#### Rokt

##### Added

- Add customBaseURL CNAME support to NetworkOptions ([#702](https://github.com/mParticle/mparticle-android-sdk/pull/702))
- Migrate Rokt kit to Rokt SDK 5.x and remove MpRoktEventCallback ([#704](https://github.com/mParticle/mparticle-android-sdk/pull/704))

##### Changed

- Migrate Rokt contracts and facade ownership to rokt-kit ([#700](https://github.com/mParticle/mparticle-android-sdk/pull/700))

## [5.80.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.79.2...v5.80.0) (2026-06-25)

### Features

- add device-based consent to override MPID-scoped consent ([#726](https://github.com/mParticle/mparticle-android-sdk/issues/726)) ([e92d352](https://github.com/mParticle/mparticle-android-sdk/commit/e92d3522a350be90a1f15eb3b81d5e6f089f1aed))

## [5.79.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.79.1...v5.79.2) (2026-06-22)

### Updates & Maintenance

- bump actions/checkout from 6.0.2 to 6.0.3 ([#720](https://github.com/mParticle/mparticle-android-sdk/issues/720)) ([d904edb](https://github.com/mParticle/mparticle-android-sdk/commit/d904edb0a944a2ce813e7dc31c026f0b2f7ccecb))
- remove cross-platform-tests and semantic PR/branch checks ([#712](https://github.com/mParticle/mparticle-android-sdk/issues/712)) ([6cdacf2](https://github.com/mParticle/mparticle-android-sdk/commit/6cdacf2926e02e2359352dbcf12b4e4bb66236fa))
- Update submodules ([976dd0d](https://github.com/mParticle/mparticle-android-sdk/commit/976dd0d13d6aa27f805a6b06a73d923f1a207e80))

## [5.79.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.79.0...v5.79.1) (2026-05-27)

### Bug Fixes

- **ci:** pin isolated-kit gradle version to prevent 6.0.0-rc.1 pull ([#714](https://github.com/mParticle/mparticle-android-sdk/issues/714)) ([eff10ea](https://github.com/mParticle/mparticle-android-sdk/commit/eff10ead69167f0ea3df248b2bbed089397600cd))

### Updates & Maintenance

- bump trunk-io/trunk-action from 1.2.4 to 1.3.1 ([#705](https://github.com/mParticle/mparticle-android-sdk/issues/705)) ([f4ceca7](https://github.com/mParticle/mparticle-android-sdk/commit/f4ceca7de2c2ba01ea87c98698ef7bb84991b4ab))
- Update submodules ([e435979](https://github.com/mParticle/mparticle-android-sdk/commit/e435979e1e966ef2b318bb29135852f9d55df55a))

## [5.79.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.78.5...v5.79.0) (2026-05-14)

### Features

- add customBaseURL CNAME support to NetworkOptions ([#701](https://github.com/mParticle/mparticle-android-sdk/issues/701)) ([5285149](https://github.com/mParticle/mparticle-android-sdk/commit/5285149118b58cbd5cf4fb90cb58627deb7538b9)), closes [mparticle-apple-sdk#760](https://github.com/mParticle/mparticle-apple-sdk/issues/760)
- Add max persistence age override option [TRIAGE-608] ([#699](https://github.com/mParticle/mparticle-android-sdk/issues/699)) ([ca88322](https://github.com/mParticle/mparticle-android-sdk/commit/ca88322ac7ef8649ed111cf28afb81d99cdb271a))

### Bug Fixes

- increase MPLatch timeout from 5s to 30s ([#695](https://github.com/mParticle/mparticle-android-sdk/issues/695)) ([20f723f](https://github.com/mParticle/mparticle-android-sdk/commit/20f723f27cf296c879ceebc9d234edca039ab371))

### Updates & Maintenance

- Update submodules ([59a4a9a](https://github.com/mParticle/mparticle-android-sdk/commit/59a4a9a68e3addfaf5c4eea1afd396889721819d))

## [5.78.5](https://github.com/mParticle/mparticle-android-sdk/compare/v5.78.4...v5.78.5) (2026-03-25)

### Updates & Maintenance

- Update submodules ([86d8d97](https://github.com/mParticle/mparticle-android-sdk/commit/86d8d9748a0c7a796dd0b0be6722f92acef301ea))

## [5.78.4](https://github.com/mParticle/mparticle-android-sdk/compare/v5.78.3...v5.78.4) (2026-03-23)

### Updates & Maintenance

- Update submodules ([08dab75](https://github.com/mParticle/mparticle-android-sdk/commit/08dab75e3715733f6f5655fbf39fbce16a2e01a2))

## [5.78.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.78.2...v5.78.3) (2026-03-11)

### Updates & Maintenance

- bump actions/upload-artifact from 6 to 7 ([#649](https://github.com/mParticle/mparticle-android-sdk/issues/649)) ([0a188b1](https://github.com/mParticle/mparticle-android-sdk/commit/0a188b1f88efde471f8d6bff2aa8611b1b4bf956))
- Update submodules ([cbb17d7](https://github.com/mParticle/mparticle-android-sdk/commit/cbb17d7e359d41d8d7577a9516cf7788c7288442))

## [5.78.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.78.1...v5.78.2) (2026-02-27)

### Bug Fixes

- ci - use Gradle properties for SDK version extraction in release ([63b39e7](https://github.com/mParticle/mparticle-android-sdk/commit/63b39e71ec952735ac26bf10dbe4f3968120e371))

## [5.78.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.78.0...v5.78.1) (2026-02-27)

### Updates & Maintenance

- Add AGENTS file ([#646](https://github.com/mParticle/mparticle-android-sdk/issues/646)) ([8e227fd](https://github.com/mParticle/mparticle-android-sdk/commit/8e227fd256d36bdcc92cfd58ecf81806e15d3c56))
- add isolated kit support for urbanairship-kit ([#647](https://github.com/mParticle/mparticle-android-sdk/issues/647)) ([2b24344](https://github.com/mParticle/mparticle-android-sdk/commit/2b24344cb338e9704a4cce2bc204eb32c8213492))
- Update submodules ([0200c4c](https://github.com/mParticle/mparticle-android-sdk/commit/0200c4c5b74f17ac55663651e80f6dfae84fe12d))

## [5.78.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.77.0...v5.78.0) (2026-02-12)

### Features

- Add PlacementOptions support to Rokt integration ([#639](https://github.com/mParticle/mparticle-android-sdk/issues/639)) ([61cc472](https://github.com/mParticle/mparticle-android-sdk/commit/61cc472fc42c0871380345cc74ba57a4d949310c))

### Updates & Maintenance

- Update submodules ([91191f6](https://github.com/mParticle/mparticle-android-sdk/commit/91191f64db292fe6a58de2c8ba1cd786e0e0a509))

## [5.77.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.76.1...v5.77.0) (2026-02-03)

### Features

- Add support for Get / Set SessionId on Rokt ([#645](https://github.com/mParticle/mparticle-android-sdk/issues/645)) ([2956a05](https://github.com/mParticle/mparticle-android-sdk/commit/2956a0547f93914e89e34c70f22820f0a3ea26ba))

### Bug Fixes

- Validate js-sdk-file input for Gradle 8 compatibility ([#644](https://github.com/mParticle/mparticle-android-sdk/issues/644)) ([2725387](https://github.com/mParticle/mparticle-android-sdk/commit/2725387df98c77dff9bf251fb528fc8241f4409c))

### Updates & Maintenance

- Update submodules ([d5d503f](https://github.com/mParticle/mparticle-android-sdk/commit/d5d503fe8443222777d08bbe667696402753a8b8))

## [5.76.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.76.0...v5.76.1) (2026-01-29)

### Updates & Maintenance

- bump actions/checkout from 6.0.1 to 6.0.2 ([#641](https://github.com/mParticle/mparticle-android-sdk/issues/641)) ([227b421](https://github.com/mParticle/mparticle-android-sdk/commit/227b4218fef761a82fe10ca0e0fdd5668b0f4979))
- Update submodules ([e6dbcb8](https://github.com/mParticle/mparticle-android-sdk/commit/e6dbcb8f57d491d1e43457dca2f44b192ad5be29))

## [5.76.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.75.1...v5.76.0) (2026-01-27)

### Features

- Add trunk rule to detect mParticle API keys ([#633](https://github.com/mParticle/mparticle-android-sdk/issues/633)) ([3f3c79f](https://github.com/mParticle/mparticle-android-sdk/commit/3f3c79faf8b6ee8bff407428c8f11839e75faa2e))
- Update Android Gradle plugin to 8.1.0 ([#575](https://github.com/mParticle/mparticle-android-sdk/issues/575)) ([fc6a25d](https://github.com/mParticle/mparticle-android-sdk/commit/fc6a25d354d180fc2e7a59e2a80b57880c608891))

### Bug Fixes

- Align ktlint rules for kits with Android Studio defaults ([#640](https://github.com/mParticle/mparticle-android-sdk/issues/640)) ([e5484a0](https://github.com/mParticle/mparticle-android-sdk/commit/e5484a0fcafed11852c580c6f3cc5e27db0934fb))
- migrate all generic logs to Logger class ([#630](https://github.com/mParticle/mparticle-android-sdk/issues/630)) ([9c9cb33](https://github.com/mParticle/mparticle-android-sdk/commit/9c9cb338424bf2f95038ed2456014f12bb7fe9b3))
- Override ktlint rules for kits to avoid editorconfig conflicts ([#642](https://github.com/mParticle/mparticle-android-sdk/issues/642)) ([e31027a](https://github.com/mParticle/mparticle-android-sdk/commit/e31027a9fe70f483fd188a97641aa53fffeddbb3))

### Updates & Maintenance

- bump actions/cache from 4 to 5 ([#635](https://github.com/mParticle/mparticle-android-sdk/issues/635)) ([fb471fa](https://github.com/mParticle/mparticle-android-sdk/commit/fb471fa5ffec283a03fd629ee2758262a726582e))
- bump actions/checkout from 5 to 6 ([#631](https://github.com/mParticle/mparticle-android-sdk/issues/631)) ([a0b2442](https://github.com/mParticle/mparticle-android-sdk/commit/a0b24424aaa43808a4fdac028d82cc4db8d40262))
- bump actions/checkout from 5.0.0 to 6.0.1 ([#637](https://github.com/mParticle/mparticle-android-sdk/issues/637)) ([449a0b5](https://github.com/mParticle/mparticle-android-sdk/commit/449a0b5c22293bfe21336002cf2835eb81c8a1af))
- bump actions/setup-java from 4 to 5 ([#625](https://github.com/mParticle/mparticle-android-sdk/issues/625)) ([46823b8](https://github.com/mParticle/mparticle-android-sdk/commit/46823b8d1174bdb5345483ab43407bbe82e34f88))
- bump actions/upload-artifact from 5 to 6 ([#636](https://github.com/mParticle/mparticle-android-sdk/issues/636)) ([05f6133](https://github.com/mParticle/mparticle-android-sdk/commit/05f6133f5e69f1bc1d331fd4772e8f4134fec539))
- Remove empty workflow file ([#634](https://github.com/mParticle/mparticle-android-sdk/issues/634)) ([0780abd](https://github.com/mParticle/mparticle-android-sdk/commit/0780abd0387a4b8281e0c8432180813719f080ad))
- Update submodules ([d6bf37f](https://github.com/mParticle/mparticle-android-sdk/commit/d6bf37f7ad63f467efeb7c706c40841be48fbc5b))

## [5.75.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.75.0...v5.75.1) (2025-11-20)

### Updates & Maintenance

- restore rokt-kit submodule ([#629](https://github.com/mParticle/mparticle-android-sdk/issues/629)) ([6bd0fba](https://github.com/mParticle/mparticle-android-sdk/commit/6bd0fbae72d1f587deb32fdda60612c0f90c6540))

## [5.75.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.74.3...v5.75.0) (2025-11-20)

### Features

- Implement Trunk tool ([#604](https://github.com/mParticle/mparticle-android-sdk/issues/604)) ([d02a125](https://github.com/mParticle/mparticle-android-sdk/commit/d02a1252ef7d08513cbdb8e53cd759755be2ef5d))

### Updates & Maintenance

- add token to checkout step for regression branch pushes ([#627](https://github.com/mParticle/mparticle-android-sdk/issues/627)) ([afe965e](https://github.com/mParticle/mparticle-android-sdk/commit/afe965edd8ec1eda5ca1864e0df0dde535092567))
- bump andymckay/cancel-action from 435124153eb37d6a62a29d053a7e449652f89d51 to a955d435292c0d409d104b57d8e78435a93a6ef1 ([#624](https://github.com/mParticle/mparticle-android-sdk/issues/624)) ([2f1644a](https://github.com/mParticle/mparticle-android-sdk/commit/2f1644a5a88053f60cb5696ff471fcfd9b1a4321))
- bump reactivecircus/android-emulator-runner from 2.34.0 to 2.35.0 ([#626](https://github.com/mParticle/mparticle-android-sdk/issues/626)) ([8f4b392](https://github.com/mParticle/mparticle-android-sdk/commit/8f4b3927b63cd8dd80e6ae703f50ad49982de634))
- update permissions to allow branch push and delete operations ([#628](https://github.com/mParticle/mparticle-android-sdk/issues/628)) ([d66079d](https://github.com/mParticle/mparticle-android-sdk/commit/d66079dc78ad8dbe8ab09415bf9a5af43528b4aa))

## [5.74.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.74.2...v5.74.3) (2025-11-04)

### Updates & Maintenance

- Add step to ensure deployment visibility ([#611](https://github.com/mParticle/mparticle-android-sdk/issues/611)) ([9b5af9e](https://github.com/mParticle/mparticle-android-sdk/commit/9b5af9e2ddc761dfe8552d5801fe1bac38df2a8e))
- bump actions/cache from 3 to 4 ([#622](https://github.com/mParticle/mparticle-android-sdk/issues/622)) ([7c46e93](https://github.com/mParticle/mparticle-android-sdk/commit/7c46e9320bc94f1ce72c9786fdcca0ddd89dd661))
- bump actions/checkout from 3 to 5 ([#617](https://github.com/mParticle/mparticle-android-sdk/issues/617)) ([59fd344](https://github.com/mParticle/mparticle-android-sdk/commit/59fd34423643f25aea5b0e5aac35256d789e7c86))
- bump actions/upload-artifact from 4 to 5 ([#614](https://github.com/mParticle/mparticle-android-sdk/issues/614)) ([d4f7882](https://github.com/mParticle/mparticle-android-sdk/commit/d4f788229a363fd150a9f43895d8e32425db0f64))
- bump crazy-max/ghaction-import-gpg from 6.0.0 to 6.3.0 ([#615](https://github.com/mParticle/mparticle-android-sdk/issues/615)) ([8881009](https://github.com/mParticle/mparticle-android-sdk/commit/88810095bd87f945d8476c66999b54aead05c758))
- bump reactivecircus/android-emulator-runner from 2.33.0 to 2.34.0 ([#623](https://github.com/mParticle/mparticle-android-sdk/issues/623)) ([15a16a8](https://github.com/mParticle/mparticle-android-sdk/commit/15a16a8275f29bb0f4e7a6239bed5d88d7c969f5))
- Enable Dependabot for Github Actions ([#608](https://github.com/mParticle/mparticle-android-sdk/issues/608)) ([0174ff2](https://github.com/mParticle/mparticle-android-sdk/commit/0174ff2483636bd519f2f597aefc2d19f4db9d5c))
- Remove target branch check ([#610](https://github.com/mParticle/mparticle-android-sdk/issues/610)) ([ac69641](https://github.com/mParticle/mparticle-android-sdk/commit/ac696417774da8c1f30593bc8c1b5d0e01f0c18a))
- Update submodules ([ec57498](https://github.com/mParticle/mparticle-android-sdk/commit/ec57498a5fc007a2f99f3183046093452d8d461e))

## [5.74.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.74.1...v5.74.2) (2025-10-28)

### Updates & Maintenance

- Update submodules ([c0b4106](https://github.com/mParticle/mparticle-android-sdk/commit/c0b4106618780ee0e80bff12ce9a042c19da81dc))

## [5.74.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.74.0...v5.74.1) (2025-10-21)

### Bug Fixes

- Add proguard rules to prevent stripping of Rokt class ([#607](https://github.com/mParticle/mparticle-android-sdk/issues/607)) ([18ef17b](https://github.com/mParticle/mparticle-android-sdk/commit/18ef17bdf23e388f736814b5d9f579af3258229c))

### Updates & Maintenance

- Change release to use main branch ([#609](https://github.com/mParticle/mparticle-android-sdk/issues/609)) ([7d41cc3](https://github.com/mParticle/mparticle-android-sdk/commit/7d41cc3230ea4df8f6d4b639414e5afa66705828))
- Update submodules ([e233046](https://github.com/mParticle/mparticle-android-sdk/commit/e233046a09d4de845d4cf4a7bf75d03dcb12aa3b))

## [5.74.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.73.2...v5.74.0) (2025-09-23)

### Features

- map selected identity 'emailsha256' ([#601](https://github.com/mParticle/mparticle-android-sdk/issues/601)) ([498575f](https://github.com/mParticle/mparticle-android-sdk/commit/498575f072f09ec683b9f57b173916647149f990))

### Documentation

- Updated readme file and add contributing and release file ([#603](https://github.com/mParticle/mparticle-android-sdk/issues/603)) ([975f0a3](https://github.com/mParticle/mparticle-android-sdk/commit/975f0a305ae6d8e7a2ee88e04f2bae83900d6ec8))

### Updates & Maintenance

- remove SonarCloud GitHub Actions workflow ([#606](https://github.com/mParticle/mparticle-android-sdk/issues/606)) ([41bb52f](https://github.com/mParticle/mparticle-android-sdk/commit/41bb52ff441a909d929dc3d8e3e99c9aefc416f5))
- Update submodules ([705a321](https://github.com/mParticle/mparticle-android-sdk/commit/705a321393c10c5e54f37a8f3232c576457e4d53))

## [5.73.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.73.1...v5.73.2) (2025-09-09)

### Bug Fixes

- Support mutable and immutable attributes in selectPlacement ([#602](https://github.com/mParticle/mparticle-android-sdk/issues/602)) ([9958327](https://github.com/mParticle/mparticle-android-sdk/commit/9958327261e51a76f3bb79ad1274ccb84958b89c))

### Updates & Maintenance

- Update submodules ([6ef9b59](https://github.com/mParticle/mparticle-android-sdk/commit/6ef9b5989abbecbcc27912fa6cacc3f1c338a9cc))

## [5.73.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.73.0...v5.73.1) (2025-08-28)

### Updates & Maintenance

- Update submodules ([8d129c2](https://github.com/mParticle/mparticle-android-sdk/commit/8d129c29ca9021321477e616a946416086e9c96f))

## [5.73.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.72.0...v5.73.0) (2025-08-21)

### Features

- Implement Rokt Jetpack compose ([#600](https://github.com/mParticle/mparticle-android-sdk/issues/600)) ([8b6a3d5](https://github.com/mParticle/mparticle-android-sdk/commit/8b6a3d5a27689fe116a9f956ec45e096376133a3))

### Updates & Maintenance

- Update submodules ([dda4cdd](https://github.com/mParticle/mparticle-android-sdk/commit/dda4cdd0aadd5f80228c8daa9a3b5e14c6ce6470))

## [5.72.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.71.0...v5.72.0) (2025-08-04)

### Features

- Handle hashed email for rokt ([#599](https://github.com/mParticle/mparticle-android-sdk/issues/599)) ([cd5f970](https://github.com/mParticle/mparticle-android-sdk/commit/cd5f970bd81f810d03a1657da4a46c039043d1da))

### Bug Fixes

- Print domain mapping logs only once per session ([#598](https://github.com/mParticle/mparticle-android-sdk/issues/598)) ([0d7e62e](https://github.com/mParticle/mparticle-android-sdk/commit/0d7e62ee94e2d7fd1781369602fb5a29ee945b34))

### Updates & Maintenance

- Update submodules ([7922018](https://github.com/mParticle/mparticle-android-sdk/commit/7922018dccfcb8f2f6c3c291118de47fa594369e))

## [5.71.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.70.3...v5.71.0) (2025-07-15)

### Features

- Add Rokt close implementation ([#596](https://github.com/mParticle/mparticle-android-sdk/issues/596)) ([371d27a](https://github.com/mParticle/mparticle-android-sdk/commit/371d27aa8c6ac13d604b68fb241bb5701f6f44ad))

### Updates & Maintenance

- Update submodules ([f2dfad0](https://github.com/mParticle/mparticle-android-sdk/commit/f2dfad0252e3e3a4112fde7d6fd30421192bed3a))

## [5.70.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.70.2...v5.70.3) (2025-07-09)

### Bug Fixes

- Refactor InstallReferrerClient to use reflection ([#592](https://github.com/mParticle/mparticle-android-sdk/issues/592)) ([2d00a6d](https://github.com/mParticle/mparticle-android-sdk/commit/2d00a6d6f29255c759115fa3baa605daa656ff94))

### Updates & Maintenance

- 5.70.3 (release) ([a7ad111](https://github.com/mParticle/mparticle-android-sdk/commit/a7ad111932a673e211e82441d5c3df5d54179b2a)), closes [#592](https://github.com/mParticle/mparticle-android-sdk/issues/592) [#594](https://github.com/mParticle/mparticle-android-sdk/issues/594) [#593](https://github.com/mParticle/mparticle-android-sdk/issues/593) [#595](https://github.com/mParticle/mparticle-android-sdk/issues/595)
- Migrate from OSSRH to Central Publishing Portal ([#594](https://github.com/mParticle/mparticle-android-sdk/issues/594)) ([c3eb8bf](https://github.com/mParticle/mparticle-android-sdk/commit/c3eb8bfecf333b9a18fad315ad058e5575407723))
- Update GitHub Actions workflow ([#593](https://github.com/mParticle/mparticle-android-sdk/issues/593)) ([48b546b](https://github.com/mParticle/mparticle-android-sdk/commit/48b546ba22a0bbbd3420321a887f0bf7aaa7f4b1))
- Update kit plugin publishing URL from OSSRH to CPP ([#595](https://github.com/mParticle/mparticle-android-sdk/issues/595)) ([bc546ea](https://github.com/mParticle/mparticle-android-sdk/commit/bc546ea072a4abe215d54cf90b648e1aafee567f))
- Update submodules ([8a7c97c](https://github.com/mParticle/mparticle-android-sdk/commit/8a7c97ce2d74a74f0f436e07d27360a923b253e8))

## [5.70.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.70.2...v5.70.3) (2025-07-08)

### Bug Fixes

- Refactor InstallReferrerClient to use reflection ([#592](https://github.com/mParticle/mparticle-android-sdk/issues/592)) ([2d00a6d](https://github.com/mParticle/mparticle-android-sdk/commit/2d00a6d6f29255c759115fa3baa605daa656ff94))

### Updates & Maintenance

- Migrate from OSSRH to Central Publishing Portal ([#594](https://github.com/mParticle/mparticle-android-sdk/issues/594)) ([c3eb8bf](https://github.com/mParticle/mparticle-android-sdk/commit/c3eb8bfecf333b9a18fad315ad058e5575407723))
- Update GitHub Actions workflow ([#593](https://github.com/mParticle/mparticle-android-sdk/issues/593)) ([48b546b](https://github.com/mParticle/mparticle-android-sdk/commit/48b546ba22a0bbbd3420321a887f0bf7aaa7f4b1))
- Update kit plugin publishing URL from OSSRH to CPP ([#595](https://github.com/mParticle/mparticle-android-sdk/issues/595)) ([bc546ea](https://github.com/mParticle/mparticle-android-sdk/commit/bc546ea072a4abe215d54cf90b648e1aafee567f))

## [5.70.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.70.1...v5.70.2) (2025-06-25)

### Updates & Maintenance

- Update submodules ([9ae94fa](https://github.com/mParticle/mparticle-android-sdk/commit/9ae94fa1731b3de321f41178736afbbbef39f63e))

## [5.70.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.70.0...v5.70.1) (2025-06-24)

### Bug Fixes

- Restore ProGuard rules to preserve Rokt class members ([#590](https://github.com/mParticle/mparticle-android-sdk/issues/590)) ([219b1d0](https://github.com/mParticle/mparticle-android-sdk/commit/219b1d006fbf5c678371dbac92d5161ae4bd207e))

### Updates & Maintenance

- Create CODEOWNERS ([#591](https://github.com/mParticle/mparticle-android-sdk/issues/591)) ([eee1e27](https://github.com/mParticle/mparticle-android-sdk/commit/eee1e2774ddc779521622bd43936675236a8cd79))

## [5.70.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.69.0...v5.70.0) (2025-06-23)

### Features

- Add support for the fontFilePathMap ([#589](https://github.com/mParticle/mparticle-android-sdk/issues/589)) ([71cd132](https://github.com/mParticle/mparticle-android-sdk/commit/71cd1323a2903c90a7f72aef40d49389cbda85bb))
- SQDSDKS-7420 update select placements ([#586](https://github.com/mParticle/mparticle-android-sdk/issues/586)) ([e583057](https://github.com/mParticle/mparticle-android-sdk/commit/e583057a1cfd1f6da29bf9fc5e99f1c91ac02233))
- SQDSDKS-7422 - Add all Rokt events ([#587](https://github.com/mParticle/mparticle-android-sdk/issues/587)) ([2487f70](https://github.com/mParticle/mparticle-android-sdk/commit/2487f703b1b110266d82db933dbd19384588cc7f))

### Bug Fixes

- Include missing overridesSubdirectory flag in networkOptions for domain mapping ([#588](https://github.com/mParticle/mparticle-android-sdk/issues/588)) ([88c73b8](https://github.com/mParticle/mparticle-android-sdk/commit/88c73b83c1fb8f72e88f289f00b9d038a9359fad))

### Updates & Maintenance

- Update submodules ([4429471](https://github.com/mParticle/mparticle-android-sdk/commit/4429471610d522b937c983f4478b5e3fa6b110e5))

## [5.69.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.68.0...v5.69.0) (2025-06-17)

### Features

- Always set the wrapperSdkVersion in KitManager ([#584](https://github.com/mParticle/mparticle-android-sdk/issues/584)) ([a473157](https://github.com/mParticle/mparticle-android-sdk/commit/a4731572656dccc0dc6e3511539bbe8db38792e1))

### Bug Fixes

- ensure user attributes are applied before proceeding with Rokt execution ([#585](https://github.com/mParticle/mparticle-android-sdk/issues/585)) ([df0450e](https://github.com/mParticle/mparticle-android-sdk/commit/df0450e724e9d5b2945739fc3304d87cb0b3a567))

## [5.68.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.67.0...v5.68.0) (2025-06-14)

### Features

- Passthrough SDK type to Rokt Kit ([#582](https://github.com/mParticle/mparticle-android-sdk/issues/582)) ([8114d84](https://github.com/mParticle/mparticle-android-sdk/commit/8114d847165b0f429ad367dd7a3cf1e6f5a2cd11))

### Updates & Maintenance

- Update submodules ([5b7bb9e](https://github.com/mParticle/mparticle-android-sdk/commit/5b7bb9e4728bd1ef44a53fa2699ed68ab372cbce))

## [5.67.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.66.0...v5.67.0) (2025-06-13)

### Features

- Add support purchaseFinalized API in android core ([#583](https://github.com/mParticle/mparticle-android-sdk/issues/583)) ([c041ddb](https://github.com/mParticle/mparticle-android-sdk/commit/c041ddb09ddb2bbe2d2640fc44ac9e64d1b2b795))

### Updates & Maintenance

- Update submodules ([9f98440](https://github.com/mParticle/mparticle-android-sdk/commit/9f98440b59ae75100fd9cedd90e7d47a3329a5bf))

## [5.66.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.65.0...v5.66.0) (2025-06-11)

### Features

- Add RoktConfig in MP layer ([#581](https://github.com/mParticle/mparticle-android-sdk/issues/581)) ([6a71621](https://github.com/mParticle/mparticle-android-sdk/commit/6a71621c506a5212e151ae30981aa04c2c2ce6b3))

### Updates & Maintenance

- Update submodules ([a05d1dd](https://github.com/mParticle/mparticle-android-sdk/commit/a05d1ddacc1c92613df108f04d33065ea866f60c))

## [5.65.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.64.0...v5.65.0) (2025-06-09)

### Features

- Add sandbox mode to attributes ([#559](https://github.com/mParticle/mparticle-android-sdk/issues/559)) ([cbccd13](https://github.com/mParticle/mparticle-android-sdk/commit/cbccd1322857c5c972ba236f7aaca6debc73fd98))

### Bug Fixes

- Add @NonNull and @Nullable annotations to execute method parameters ([#579](https://github.com/mParticle/mparticle-android-sdk/issues/579)) ([9089098](https://github.com/mParticle/mparticle-android-sdk/commit/908909886eecbc0dcefc95838c50d3851715d123))
- add Rokt dimensions layout to show embedded placements correctly ([#580](https://github.com/mParticle/mparticle-android-sdk/issues/580)) ([9d6813c](https://github.com/mParticle/mparticle-android-sdk/commit/9d6813c66aee6d8dc38740ee6366d7881de623c2))

### Updates & Maintenance

- Update submodules ([4ed38b5](https://github.com/mParticle/mparticle-android-sdk/commit/4ed38b55e5c6bbcdbe9025994ca669e601b31fe8))

## [5.64.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.63.0...v5.64.0) (2025-05-30)

### Features

- Fire Identify if Provided Email in Rokt SelectPlacements ([#578](https://github.com/mParticle/mparticle-android-sdk/issues/578)) ([8325080](https://github.com/mParticle/mparticle-android-sdk/commit/8325080ea251daf7e3f380db83c031b5ea91a960))

### Bug Fixes

- Removes `messageQueue` since produces memory leaks ([#576](https://github.com/mParticle/mparticle-android-sdk/issues/576)) ([5a2c35a](https://github.com/mParticle/mparticle-android-sdk/commit/5a2c35a791c2063942df73766129344f075ac59c))

### Updates & Maintenance

- Migrate Internal listeners class to kotlin ([#548](https://github.com/mParticle/mparticle-android-sdk/issues/548)) ([de96056](https://github.com/mParticle/mparticle-android-sdk/commit/de96056f03c0d812e492aff2cb1d8c83650df720))
- Update submodules ([5ffd95f](https://github.com/mParticle/mparticle-android-sdk/commit/5ffd95f67f4ee25d114ac9be4dfa57d7e77d03d1))

## [5.63.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.62.2...v5.63.0) (2025-05-12)

### Features

- Add user attributes mapping logic in Rokt execute flow ([#574](https://github.com/mParticle/mparticle-android-sdk/issues/574)) ([37666be](https://github.com/mParticle/mparticle-android-sdk/commit/37666be14d665addf769ff2059b4a94e944bd5c2))
- Added Callback Support ([#569](https://github.com/mParticle/mparticle-android-sdk/issues/569)) ([9976373](https://github.com/mParticle/mparticle-android-sdk/commit/99763736dd369d0a98042815b25821420d949e2d))

### Updates & Maintenance

- Update submodules ([4470ad1](https://github.com/mParticle/mparticle-android-sdk/commit/4470ad10ee710080de7078a98b6d88760862eedd))

## [5.62.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.62.1...v5.62.2) (2025-04-23)

### Updates & Maintenance

- Update submodules ([d2cebb2](https://github.com/mParticle/mparticle-android-sdk/commit/d2cebb2c8bac094f0512ee6142b59b469b58e81f))

## [5.62.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.62.0...v5.62.1) (2025-04-23)

### Bug Fixes

- Rename disabled kit method name ([#573](https://github.com/mParticle/mparticle-android-sdk/issues/573)) ([86f1558](https://github.com/mParticle/mparticle-android-sdk/commit/86f155877d8567336180a790784341d9b32e64ce))

## [5.62.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.61.2...v5.62.0) (2025-04-18)

### Features

- Add option to disable kits in MParticleOptions ([#570](https://github.com/mParticle/mparticle-android-sdk/issues/570)) ([d7e4154](https://github.com/mParticle/mparticle-android-sdk/commit/d7e4154466d5286f9febe420b561b6fb74073556))

### Bug Fixes

- Add ProGuard rule to preserve method visibility ([#571](https://github.com/mParticle/mparticle-android-sdk/issues/571)) ([f01e404](https://github.com/mParticle/mparticle-android-sdk/commit/f01e4042a969e6bc4b9a4b8bfae4c8e077e1839a))

### Updates & Maintenance

- Add Test Kits step to GitHub workflow ([#568](https://github.com/mParticle/mparticle-android-sdk/issues/568)) ([9415ded](https://github.com/mParticle/mparticle-android-sdk/commit/9415ded3be826e7ca7d6900be96eb5029709b98c))

## [5.61.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.61.1...v5.61.2) (2025-04-14)

### Bug Fixes

- Add a rule to make sure RoktEmbeddedView and related classes are not removed in release builds ([#566](https://github.com/mParticle/mparticle-android-sdk/issues/566)) ([1a78039](https://github.com/mParticle/mparticle-android-sdk/commit/1a78039dd3cb4383a82f74861254e995eca60c0c))
- Align Kotlin files with correct package structure ([#565](https://github.com/mParticle/mparticle-android-sdk/issues/565)) ([9b4bd7b](https://github.com/mParticle/mparticle-android-sdk/commit/9b4bd7b0000eed7eb1f2fbd10187cafb52ee30c6))
- Rokt Submodule link ([#564](https://github.com/mParticle/mparticle-android-sdk/issues/564)) ([e06bf8a](https://github.com/mParticle/mparticle-android-sdk/commit/e06bf8a0f403c571d76b5268305858b21387897c))

### Updates & Maintenance

- add rokt-kit as a new submodule ([b897439](https://github.com/mParticle/mparticle-android-sdk/commit/b897439ea06e3989a31a25ed1a014e82f1774856))
- set rokt-kit submodule to track main branch ([75b72f6](https://github.com/mParticle/mparticle-android-sdk/commit/75b72f67a521d2ac278bac26ce2a6f28c87de6a2))
- Update submodules ([735fc1f](https://github.com/mParticle/mparticle-android-sdk/commit/735fc1f1beb52fdaac7efbb65d3c66240ce625ed))

## [5.61.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.61.0...v5.61.1) (2025-04-11)

### Updates & Maintenance

- Update submodules ([f75499b](https://github.com/mParticle/mparticle-android-sdk/commit/f75499b62144c3d1bc442f2cbe257b54bf204998))

## [5.61.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.60.0...v5.61.0) (2025-04-11)

### Features

- Add support for Rokt first-party kit ([#550](https://github.com/mParticle/mparticle-android-sdk/issues/550)) ([8229921](https://github.com/mParticle/mparticle-android-sdk/commit/82299213847d89873b7ade46dbf6a59f0137c534))

### Bug Fixes

- changed rokt widget namespace ([#558](https://github.com/mParticle/mparticle-android-sdk/issues/558)) ([5910509](https://github.com/mParticle/mparticle-android-sdk/commit/5910509f5200cf290c7d66600403697309c75de5))
- Disable instrumentation tests temporarily ([#561](https://github.com/mParticle/mparticle-android-sdk/issues/561)) ([372b117](https://github.com/mParticle/mparticle-android-sdk/commit/372b1174a141fb96910a6d04097196bfaf46ee36))
- Remove broken job dependencies after disabling instrumentation t… ([#562](https://github.com/mParticle/mparticle-android-sdk/issues/562)) ([296582f](https://github.com/mParticle/mparticle-android-sdk/commit/296582f9d36ba3d21438a48bd655b8476a54ef9f))

### Updates & Maintenance

- Add rokt submodule ([#557](https://github.com/mParticle/mparticle-android-sdk/issues/557)) ([6a4cfda](https://github.com/mParticle/mparticle-android-sdk/commit/6a4cfda900351bacb160772f079a5146bcd6bc89))

## [5.60.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.59.0...v5.60.0) (2025-04-07)

### Features

- Remove the existing code and added new method 'getUserAudience' ([#542](https://github.com/mParticle/mparticle-android-sdk/issues/542)) ([cf8328a](https://github.com/mParticle/mparticle-android-sdk/commit/cf8328ab70dd7c92021dd31181d296519aebd135))

### Updates & Maintenance

- Remove manual build variant detection via isRelease flag ([#554](https://github.com/mParticle/mparticle-android-sdk/issues/554)) ([85f8c5c](https://github.com/mParticle/mparticle-android-sdk/commit/85f8c5c4f895717a31d399f4950f72cdb30eb14a))
- Remove need for -PisRelease=true flag in Gradle command ([#555](https://github.com/mParticle/mparticle-android-sdk/issues/555)) ([185b621](https://github.com/mParticle/mparticle-android-sdk/commit/185b62131da180d6ee91268f9da703bd1769160d))
- Update GitHub workflow to remove Test Kits step ([#556](https://github.com/mParticle/mparticle-android-sdk/issues/556)) ([6873903](https://github.com/mParticle/mparticle-android-sdk/commit/6873903e527154352b88e98e38fc8145b131431d))
- Update submodules ([3274ce7](https://github.com/mParticle/mparticle-android-sdk/commit/3274ce7c3ce87f1558ac057888c4633cc9d55897))

## [5.59.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.58.12...v5.59.0) (2025-04-03)

### Features

- Add Workspace Switching feature ([#551](https://github.com/mParticle/mparticle-android-sdk/issues/551)) ([de72f0a](https://github.com/mParticle/mparticle-android-sdk/commit/de72f0a0afe0917e1550ea9a31e212a9682fc4f4))

### Updates & Maintenance

- Downgrade API level to 28 for both instrument test and instrument… ([#552](https://github.com/mParticle/mparticle-android-sdk/issues/552)) ([ddf8f4f](https://github.com/mParticle/mparticle-android-sdk/commit/ddf8f4f19dd159193e9c80a764270f4eadc1973f))
- Downgrade API level to 28 for daily yml file ([#553](https://github.com/mParticle/mparticle-android-sdk/issues/553)) ([12eef85](https://github.com/mParticle/mparticle-android-sdk/commit/12eef852fe8329d46631206f158ec5c77bbacf2c))

## [5.58.12](https://github.com/mParticle/mparticle-android-sdk/compare/v5.58.11...v5.58.12) (2025-03-18)

### Updates & Maintenance

- Update submodules ([01c5f37](https://github.com/mParticle/mparticle-android-sdk/commit/01c5f37367fc928f8e3c42105f8af5b755bfb113))

## [5.58.11](https://github.com/mParticle/mparticle-android-sdk/compare/v5.58.10...v5.58.11) (2025-03-05)

### Bug Fixes

- Update Kotlin version to be compatible with Braze ([#547](https://github.com/mParticle/mparticle-android-sdk/issues/547)) ([50d73b3](https://github.com/mParticle/mparticle-android-sdk/commit/50d73b3168db250626afe6641bc691173c2024f4))

### Updates & Maintenance

- Update submodules ([b9ccc6c](https://github.com/mParticle/mparticle-android-sdk/commit/b9ccc6c68001267d0a962fdcbf9f58298f01ce0f))

## [5.58.10](https://github.com/mParticle/mparticle-android-sdk/compare/v5.58.9...v5.58.10) (2025-02-27)

### Bug Fixes

- previous Google ad Id from being null on cold launch ([#546](https://github.com/mParticle/mparticle-android-sdk/issues/546)) ([3051a82](https://github.com/mParticle/mparticle-android-sdk/commit/3051a823c48720c4810ace37f8a5241768ede0fc))

### Updates & Maintenance

- Migrate Internal Application context class to kotlin ([#545](https://github.com/mParticle/mparticle-android-sdk/issues/545)) ([ecd2833](https://github.com/mParticle/mparticle-android-sdk/commit/ecd2833a505059b95654b684b771595c92a146eb))
- Update submodules ([e9cb498](https://github.com/mParticle/mparticle-android-sdk/commit/e9cb49839ad7c77beff5ef8e6d3db60073b7ec21))

## [5.58.9](https://github.com/mParticle/mparticle-android-sdk/compare/v5.58.8...v5.58.9) (2025-02-13)

### Updates & Maintenance

- Update submodules ([9686aed](https://github.com/mParticle/mparticle-android-sdk/commit/9686aed591a7998f9edd539ecdf1d10e68b419d9))

## [5.58.8](https://github.com/mParticle/mparticle-android-sdk/compare/v5.58.7...v5.58.8) (2025-02-13)

### Updates & Maintenance

- Migrate Internal CoreCallback class to kotlin ([#543](https://github.com/mParticle/mparticle-android-sdk/issues/543)) ([c9c8cfb](https://github.com/mParticle/mparticle-android-sdk/commit/c9c8cfba4b9a9d8676c4d6bccd7910ff27527016))
- Remove Pilgrim-kit from cross-platform testing ([#544](https://github.com/mParticle/mparticle-android-sdk/issues/544)) ([08401bc](https://github.com/mParticle/mparticle-android-sdk/commit/08401bcd20212473a7ac8fd33580cd3b169f1ac6))
- Update submodules ([2386eba](https://github.com/mParticle/mparticle-android-sdk/commit/2386eba0bf094ace8ea002cfd6697e5a88ccdca0))

## [5.58.7](https://github.com/mParticle/mparticle-android-sdk/compare/v5.58.6...v5.58.7) (2025-02-07)

### Bug Fixes

- Disable location tracking to stop setting location updates ([#540](https://github.com/mParticle/mparticle-android-sdk/issues/540)) ([8f68edb](https://github.com/mParticle/mparticle-android-sdk/commit/8f68edb2dd06a9e606bd099a2334fdc389f01907))

### Updates & Maintenance

- Update submodules ([a9ca8d9](https://github.com/mParticle/mparticle-android-sdk/commit/a9ca8d90e93996936ebc57a46b2c7e5efc32f4e7))

## [5.58.6](https://github.com/mParticle/mparticle-android-sdk/compare/v5.58.5...v5.58.6) (2025-01-30)

### Updates & Maintenance

- Migrate Internal OS Helper class to kotlin ([#515](https://github.com/mParticle/mparticle-android-sdk/issues/515)) ([#536](https://github.com/mParticle/mparticle-android-sdk/issues/536)) ([6ce2e7d](https://github.com/mParticle/mparticle-android-sdk/commit/6ce2e7d08642e3b64c2c3251a44aca5967975d66))
- Migrate Internal user storage class to kotlin ([#516](https://github.com/mParticle/mparticle-android-sdk/issues/516)) ([#539](https://github.com/mParticle/mparticle-android-sdk/issues/539)) ([fab4925](https://github.com/mParticle/mparticle-android-sdk/commit/fab49257dd28495250ffca9ce8383ad60c0b728a))

## [5.58.5](https://github.com/mParticle/mparticle-android-sdk/compare/v5.58.4...v5.58.5) (2025-01-24)

### Updates & Maintenance

- Add issue autorespond and close workflow ([#526](https://github.com/mParticle/mparticle-android-sdk/issues/526)) ([28ccb97](https://github.com/mParticle/mparticle-android-sdk/commit/28ccb97f1dc709d25ed686dae241f8462c62b9cf))
- Update cross-platform-tests.yml ([#530](https://github.com/mParticle/mparticle-android-sdk/issues/530)) ([0924e88](https://github.com/mParticle/mparticle-android-sdk/commit/0924e88331d3f92fb7bdd774fd33e162c4fc0aa2))
- update emulator version tag ([#537](https://github.com/mParticle/mparticle-android-sdk/issues/537)) ([4f2fea6](https://github.com/mParticle/mparticle-android-sdk/commit/4f2fea6290e497e32d6045fb2d1d32f44538f1f2))
- Update submodules ([ab53cb1](https://github.com/mParticle/mparticle-android-sdk/commit/ab53cb1f54e5251980045b8f754fca14966d95fa))

## [5.58.4](https://github.com/mParticle/mparticle-android-sdk/compare/v5.58.3...v5.58.4) (2024-12-12)

### Updates & Maintenance

- Fix release action trying to push to old internal repo ([09101f2](https://github.com/mParticle/mparticle-android-sdk/commit/09101f2bd6e529b857bfb66c8196f7754d0e26e6))
- Update submodules ([36a6396](https://github.com/mParticle/mparticle-android-sdk/commit/36a6396a3f91293d74b77318ca06e3e44cd8c6ad))

## [5.58.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.58.2...v5.58.3) (2024-10-24)

### Updates & Maintenance

- Migrate Internal Constants class to kotlin ([#510](https://github.com/mParticle/mparticle-android-sdk/issues/510)) ([2fd32f6](https://github.com/mParticle/mparticle-android-sdk/commit/2fd32f6d068975b0c57bde1a50e25c3a1c5617bb))
- Migrate MPLifecycleCallbackDelegate and MPLocationListener class to Kotlin ([#506](https://github.com/mParticle/mparticle-android-sdk/issues/506)) ([687e623](https://github.com/mParticle/mparticle-android-sdk/commit/687e6234bdfc6b24680e92f348422f4a5c298529))
- Remove unused session history upload code ([#507](https://github.com/mParticle/mparticle-android-sdk/issues/507)) ([a86cd3b](https://github.com/mParticle/mparticle-android-sdk/commit/a86cd3b7bdc923a152ae9f5503244aadb50065de))
- Update submodules ([81e50ca](https://github.com/mParticle/mparticle-android-sdk/commit/81e50ca7f9f185c143dbc3567772e331588f72cd))

## [5.58.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.58.1...v5.58.2) (2024-09-11)

### Updates & Maintenance

- Update submodules ([ae9f719](https://github.com/mParticle/mparticle-android-sdk/commit/ae9f719f71e59f3b0c85a87f6083a053dfb7b348))

## [5.58.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.58.0...v5.58.1) (2024-08-29)

### Updates & Maintenance

- Update submodules ([3d79f75](https://github.com/mParticle/mparticle-android-sdk/commit/3d79f75fcc9baa7ed5631eac1e982e2160c1475b))

## [5.58.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.57.0...v5.58.0) (2024-08-21)

### Features

- Certificate pinning update ([#504](https://github.com/mParticle/mparticle-android-sdk/issues/504)) ([85b38cd](https://github.com/mParticle/mparticle-android-sdk/commit/85b38cd4703a92fc5ea692eab6660361f793dfed))

### Updates & Maintenance

- Update submodules ([2c359eb](https://github.com/mParticle/mparticle-android-sdk/commit/2c359eb7bcf5ed53a6cc3db0a6e39e9a2a0330c5))

## [5.57.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.56.5...v5.57.0) (2024-08-13)

### Features

- Support direct URL routing ([#499](https://github.com/mParticle/mparticle-android-sdk/issues/499)) ([d7aa30c](https://github.com/mParticle/mparticle-android-sdk/commit/d7aa30c8c5ed53b72ac4d9914ef07915f4c374e4))

### Bug Fixes

- Crash in KitConfiguration due to NumberFormatException ([#503](https://github.com/mParticle/mparticle-android-sdk/issues/503)) ([e1a23e7](https://github.com/mParticle/mparticle-android-sdk/commit/e1a23e786f22068da004084e363986cd2e377981))

## [5.56.5](https://github.com/mParticle/mparticle-android-sdk/compare/v5.56.4...v5.56.5) (2024-08-06)

### Bug Fixes

- Remove Code for Handling Google AdId on a Separate Thread ([#502](https://github.com/mParticle/mparticle-android-sdk/issues/502)) ([17928b9](https://github.com/mParticle/mparticle-android-sdk/commit/17928b99fc1ba69b8aba33a8f497095e8bbab1b3))

## [5.56.4](https://github.com/mParticle/mparticle-android-sdk/compare/v5.56.3...v5.56.4) (2024-07-31)

### Updates & Maintenance

- Update submodules ([8c59ab1](https://github.com/mParticle/mparticle-android-sdk/commit/8c59ab1c35d114313e61bf5a5ffd368a8451491f))

## [5.56.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.56.2...v5.56.3) (2024-07-25)

### Updates & Maintenance

- Update submodules ([e682c04](https://github.com/mParticle/mparticle-android-sdk/commit/e682c0499594e32a0ea43743ec386f2e6583fb8e))

## [5.56.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.56.1...v5.56.2) (2024-07-09)

### Updates & Maintenance

- Update submodules ([68ecba7](https://github.com/mParticle/mparticle-android-sdk/commit/68ecba79ed8b17e1db0cffa79c871b8d55fdeaa7))

## [5.56.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.56.0...v5.56.1) (2024-07-09)

### Bug Fixes

- Add enum value for event types ([#496](https://github.com/mParticle/mparticle-android-sdk/issues/496)) ([b6ecb8a](https://github.com/mParticle/mparticle-android-sdk/commit/b6ecb8ad1436cd703574e94c236c12882ab9908b))

## [5.56.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.55.9...v5.56.0) (2024-06-25)

### Features

- Add option to disable certificate pinning ([#495](https://github.com/mParticle/mparticle-android-sdk/issues/495)) ([7c53bad](https://github.com/mParticle/mparticle-android-sdk/commit/7c53badb8e7dcffb0210c63de5af6c9323814c7f))

## [5.55.9](https://github.com/mParticle/mparticle-android-sdk/compare/v5.55.8...v5.55.9) (2024-06-25)

### Bug Fixes

- Refactor code for accessing Google Ad info ([#491](https://github.com/mParticle/mparticle-android-sdk/issues/491)) ([ee1525c](https://github.com/mParticle/mparticle-android-sdk/commit/ee1525c5eae2ca88277a1f2ac6115b028b981a4f))

### Updates & Maintenance

- Update submodules ([d6a2ba5](https://github.com/mParticle/mparticle-android-sdk/commit/d6a2ba59462668cbf4b4dda5bb8c7b82696e5214))

## [5.55.8](https://github.com/mParticle/mparticle-android-sdk/compare/v5.55.7...v5.55.8) (2024-05-31)

### Bug Fixes

- Use DisplayMetrics instead of WindowManager for StrictMode Error ([#483](https://github.com/mParticle/mparticle-android-sdk/issues/483)) ([648c079](https://github.com/mParticle/mparticle-android-sdk/commit/648c079d26608314f117d3e96433d289b522228d))

### Updates & Maintenance

- Update submodules ([fa40e06](https://github.com/mParticle/mparticle-android-sdk/commit/fa40e06f8acd64d33f1f81e3ddbe0da8a01203da))

## [5.55.7](https://github.com/mParticle/mparticle-android-sdk/compare/v5.55.6...v5.55.7) (2024-05-29)

### Bug Fixes

- Update Java version, pin conventional commits ([#490](https://github.com/mParticle/mparticle-android-sdk/issues/490)) ([a4f1979](https://github.com/mParticle/mparticle-android-sdk/commit/a4f19790b2123d17a25692b00e0c638793d64672))
- Update mac version and JDK version into yml file ([#482](https://github.com/mParticle/mparticle-android-sdk/issues/482)) ([b67c108](https://github.com/mParticle/mparticle-android-sdk/commit/b67c108367e6e86f8a9c431f2e59afdea4ef5768))

### Updates & Maintenance

- Update submodules ([f4ce2a4](https://github.com/mParticle/mparticle-android-sdk/commit/f4ce2a4284f3ac7e32c34d7ee2858dba75daf8bc))

## [5.55.6](https://github.com/mParticle/mparticle-android-sdk/compare/v5.55.5...v5.55.6) (2024-04-24)

### Updates & Maintenance

- Update submodules ([72d925b](https://github.com/mParticle/mparticle-android-sdk/commit/72d925b1834f9dfa91b96f5e794c56c0efb1800f))

## [5.55.5](https://github.com/mParticle/mparticle-android-sdk/compare/v5.55.4...v5.55.5) (2024-04-19)

### Updates & Maintenance

- Update submodules ([e5f48b9](https://github.com/mParticle/mparticle-android-sdk/commit/e5f48b9b143c96f6bfee8f066bc0ab790f5f71a6))

## [5.55.4](https://github.com/mParticle/mparticle-android-sdk/compare/v5.55.3...v5.55.4) (2024-04-12)

### Updates & Maintenance

- Update submodules ([4ecd3de](https://github.com/mParticle/mparticle-android-sdk/commit/4ecd3de8db824ebe94ccbe55d46de0069fd5f1d9))

## [5.55.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.55.2...v5.55.3) (2024-04-12)

### Bug Fixes

- ANRs in android app due to multiple installReferrer API calls ([#479](https://github.com/mParticle/mparticle-android-sdk/issues/479)) ([353eac7](https://github.com/mParticle/mparticle-android-sdk/commit/353eac72ea53f78d620e2e0be3e3883675ec8df0))

### Updates & Maintenance

- Update submodules ([2e75a6d](https://github.com/mParticle/mparticle-android-sdk/commit/2e75a6db592a31db47c8599753a3e290483c4a5e))

## [5.55.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.55.1...v5.55.2) (2024-03-02)

### Bug Fixes

- make number parsing more strict ([a831780](https://github.com/mParticle/mparticle-android-sdk/commit/a8317807e60a6239181b44496b5707104421a96f))

### Updates & Maintenance

- Update submodules ([d8a2903](https://github.com/mParticle/mparticle-android-sdk/commit/d8a2903e249cfa8070687a482d3317fd67a295f2))

## [5.55.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.55.0...v5.55.1) (2024-02-06)

### Bug Fixes

- SQDSDK-5597 - Get ad id in background thread ([#463](https://github.com/mParticle/mparticle-android-sdk/issues/463)) ([679d987](https://github.com/mParticle/mparticle-android-sdk/commit/679d9875ba56d421e5d6f2d1d9dbb5cc2189f533))

### Updates & Maintenance

- Update submodules ([d4f2512](https://github.com/mParticle/mparticle-android-sdk/commit/d4f2512daaacf1c5d33545f13aae9e369fb9f02c))

## [5.55.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.54.0...v5.55.0) (2023-12-13)

### Features

- SQDSDKS-5723 - Remove custom attributes limit to MPEvents. ([#456](https://github.com/mParticle/mparticle-android-sdk/issues/456)) ([32c788e](https://github.com/mParticle/mparticle-android-sdk/commit/32c788ee15d532c2e93a9b50ab996b240341a1f8))

### Bug Fixes

- only delete branch if all succeeds ([f239ba8](https://github.com/mParticle/mparticle-android-sdk/commit/f239ba87fe32fb8fb86d2454b2495fb3890d0653))

## [5.54.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.53.2...v5.54.0) (2023-11-03)

### Features

- update CI in kits ([5b12dbc](https://github.com/mParticle/mparticle-android-sdk/commit/5b12dbc9b3bf1f72651d1d96882bab104fa434b1))

### Bug Fixes

- kit syntax for lint ([fc63aa1](https://github.com/mParticle/mparticle-android-sdk/commit/fc63aa11683bd8b95fb8300fadcb9a9753fe0eec))
- remove daily cron and fix branch deletion ([57fda36](https://github.com/mParticle/mparticle-android-sdk/commit/57fda36576e5967e5fc2b0cbb7a3f1f1f4c7c902))

### Updates & Maintenance

- pin all third party github actions ([74bcca8](https://github.com/mParticle/mparticle-android-sdk/commit/74bcca86215539a7d452588feb481f1c39554262))

## [5.53.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.53.1...v5.53.2) (2023-10-16)

### Updates & Maintenance

- Update submodules ([49a682d](https://github.com/mParticle/mparticle-android-sdk/commit/49a682daf437d3496253a1cf6bd5c73db739ecfa))

## [5.53.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.53.0...v5.53.1) (2023-09-07)

### Updates & Maintenance

- Update submodules ([4c8a106](https://github.com/mParticle/mparticle-android-sdk/commit/4c8a106316590850bd463e5492cae4d959767a57))

## [5.53.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.52.1...v5.53.0) (2023-08-01)

### Features

- SQDSDKS-5543 formatting, clean-up and reorganizing imports ([#406](https://github.com/mParticle/mparticle-android-sdk/issues/406)) ([341118c](https://github.com/mParticle/mparticle-android-sdk/commit/341118ca1817d389e05a08e5c79e3c076267e112))

### Updates & Maintenance

- Update submodules ([13594c5](https://github.com/mParticle/mparticle-android-sdk/commit/13594c56cf77f62785302cfa17632ace3732e683))

## [5.52.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.52.0...v5.52.1) (2023-07-24)

### Updates & Maintenance

- Update submodules ([11b4378](https://github.com/mParticle/mparticle-android-sdk/commit/11b437899c9a9549d30e2412557bff37f1b53317))

## [5.52.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.51.6...v5.52.0) (2023-07-24)

### Features

- sideloading kits ([#401](https://github.com/mParticle/mparticle-android-sdk/issues/401)) ([80de8ea](https://github.com/mParticle/mparticle-android-sdk/commit/80de8ea51253f73b04947c388d887b3ec4a05f6d)), closes [#378](https://github.com/mParticle/mparticle-android-sdk/issues/378)

### Updates & Maintenance

- Update submodules ([7d555ce](https://github.com/mParticle/mparticle-android-sdk/commit/7d555ce6e032d00a17b7c45a088c901a0ccb5592))

## [5.51.6](https://github.com/mParticle/mparticle-android-sdk/compare/v5.51.5...v5.51.6) (2023-07-20)

### Updates & Maintenance

- Update submodules ([a2bcc3a](https://github.com/mParticle/mparticle-android-sdk/commit/a2bcc3a9415ad56e2f7bfcae89ae3d75f9d2916c))

## [5.51.5](https://github.com/mParticle/mparticle-android-sdk/compare/v5.51.4...v5.51.5) (2023-07-11)

### Updates & Maintenance

- Update submodules ([4465359](https://github.com/mParticle/mparticle-android-sdk/commit/4465359deb062530fe513963deead6cc99c0426d))

## [5.51.4](https://github.com/mParticle/mparticle-android-sdk/compare/v5.51.3...v5.51.4) (2023-07-05)

### Bug Fixes

- Kit Initialization & De-Initialization. ([#398](https://github.com/mParticle/mparticle-android-sdk/issues/398)) ([42560f1](https://github.com/mParticle/mparticle-android-sdk/commit/42560f153b7d5636dbbb5a8ef01040514ddccc8d))

## [5.51.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.51.2...v5.51.3) (2023-06-28)

### Bug Fixes

- Fixing initialization & de-initialization issue on kits. ([#393](https://github.com/mParticle/mparticle-android-sdk/issues/393)) ([d02b5b3](https://github.com/mParticle/mparticle-android-sdk/commit/d02b5b37eb4863aa7b475c4117a4db691a324614))
- Kit integration forwarding unplanned/blocked events when fired early on app run ([#394](https://github.com/mParticle/mparticle-android-sdk/issues/394)) ([b99a1c6](https://github.com/mParticle/mparticle-android-sdk/commit/b99a1c6b961e18693808a18368c01572b3b4831e))

### Updates & Maintenance

- Update submodules ([1ba89e3](https://github.com/mParticle/mparticle-android-sdk/commit/1ba89e3006c35ea259c338fde022235fa2db4846))

## [5.51.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.51.1...v5.51.2) (2023-06-21)

### Updates & Maintenance

- Update submodules ([bfd28bc](https://github.com/mParticle/mparticle-android-sdk/commit/bfd28bc245af308e05bf28a046de7f979de889ae))

## [5.51.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.51.0...v5.51.1) (2023-06-13)

### Updates & Maintenance

- Update submodules ([3aabaae](https://github.com/mParticle/mparticle-android-sdk/commit/3aabaae963030555440d40272e22e09a290fb963))

## [5.51.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.50.4...v5.51.0) (2023-06-05)

### Features

- cache AVD for faster connected test runs ([#319](https://github.com/mParticle/mparticle-android-sdk/issues/319)) ([c24d38d](https://github.com/mParticle/mparticle-android-sdk/commit/c24d38d766b34421bf42d90105c5064521857183))

### Bug Fixes

- SQDSDKS-5287 unable to drop batches nullability ([#379](https://github.com/mParticle/mparticle-android-sdk/issues/379)) ([04af4e9](https://github.com/mParticle/mparticle-android-sdk/commit/04af4e932ea0b575df745d36c64a7fb0305dc2a8))

### Updates & Maintenance

- Update submodules ([03289e1](https://github.com/mParticle/mparticle-android-sdk/commit/03289e14e72b87f1e57b192152ad1dfcc1bf8608))

## [5.50.4](https://github.com/mParticle/mparticle-android-sdk/compare/v5.50.3...v5.50.4) (2023-05-03)

### Updates & Maintenance

- Update submodules ([9ed4e70](https://github.com/mParticle/mparticle-android-sdk/commit/9ed4e70d77aba4ada08d9a8b715b2115b75a7341))

## [5.50.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.50.2...v5.50.3) (2023-03-31)

### Updates & Maintenance

- Update submodules ([4e5e921](https://github.com/mParticle/mparticle-android-sdk/commit/4e5e921ff9a80dd2a1f0ad9615ebbf052029ecb4))

## [5.50.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.50.1...v5.50.2) (2023-03-30)

### Updates & Maintenance

- Update submodules ([d036eb8](https://github.com/mParticle/mparticle-android-sdk/commit/d036eb821519d2afd60eadede46cc3a6a6abbbbe))

## [5.50.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.50.0...v5.50.1) (2023-03-24)

### Updates & Maintenance

- Update submodules ([474b192](https://github.com/mParticle/mparticle-android-sdk/commit/474b1924162433ec8d3a48102688b131b0268dd9))

## [5.50.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.49.2...v5.50.0) (2023-02-28)

### Features

- Fixing dependabot automerged dependencies ([#331](https://github.com/mParticle/mparticle-android-sdk/issues/331)) ([#334](https://github.com/mParticle/mparticle-android-sdk/issues/334)) ([33f29a6](https://github.com/mParticle/mparticle-android-sdk/commit/33f29a6056a3b9954a42ea068c786ae6aac9cdd5))

### Updates & Maintenance

- Update submodules ([312800e](https://github.com/mParticle/mparticle-android-sdk/commit/312800edd6a7587f017dd73f4242031ea53b6b80))

## [5.49.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.49.1...v5.49.2) (2023-02-14)

### Updates & Maintenance

- Update submodules ([598dd69](https://github.com/mParticle/mparticle-android-sdk/commit/598dd69af7c546a790c6155d3731626d56f9e260))

## [5.49.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.49.0...v5.49.1) (2023-02-10)

### Bug Fixes

- Removing flaky tests ([#317](https://github.com/mParticle/mparticle-android-sdk/issues/317)) ([b937fbb](https://github.com/mParticle/mparticle-android-sdk/commit/b937fbb890691974356879ae9ee39e717cd1e67e)), closes [#311](https://github.com/mParticle/mparticle-android-sdk/issues/311)

### Updates & Maintenance

- Update submodules ([6d51f18](https://github.com/mParticle/mparticle-android-sdk/commit/6d51f18d27cd13d1cb3131c39821cc1c293262c4))

## [5.49.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.48.4...v5.49.0) (2023-01-05)

### Features

- Adding method to change update interval after initialization ([#301](https://github.com/mParticle/mparticle-android-sdk/issues/301)) ([e23ad37](https://github.com/mParticle/mparticle-android-sdk/commit/e23ad37a70e175ad574dc1391377478e0a5a9408))
- Adding WrapperSdk, WrapperSdkVersion - adding this values to MParticleOptions and MParticle ([#295](https://github.com/mParticle/mparticle-android-sdk/issues/295)) ([fe27e48](https://github.com/mParticle/mparticle-android-sdk/commit/fe27e4872adca4ff4766e1a2372a9259a8ed0b3c))

### Updates & Maintenance

- Add semgrep, mobsf static analysis ([#289](https://github.com/mParticle/mparticle-android-sdk/issues/289)) ([aab45d0](https://github.com/mParticle/mparticle-android-sdk/commit/aab45d0c33f8c47324f4d472d2aad16b917611fc))
- Update PULL_REQUEST_TEMPLATE.md ([#293](https://github.com/mParticle/mparticle-android-sdk/issues/293)) ([b54c6bd](https://github.com/mParticle/mparticle-android-sdk/commit/b54c6bd5e466063515187a73c8c16a95efc0a11c))
- Update submodules ([f682db7](https://github.com/mParticle/mparticle-android-sdk/commit/f682db7377a6f1ff117748f48c0979a930c669f9))

## [5.48.4](https://github.com/mParticle/mparticle-android-sdk/compare/v5.48.3...v5.48.4) (2022-12-08)

### Updates & Maintenance

- Update submodules ([28cbb35](https://github.com/mParticle/mparticle-android-sdk/commit/28cbb350b2df8d4e04592e1f3997ab83b5078d8a))

## [5.48.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.48.2...v5.48.3) (2022-12-02)

### Bug Fixes

- Error handle null user attribute better and add use case to test file ([#290](https://github.com/mParticle/mparticle-android-sdk/issues/290)) ([8412478](https://github.com/mParticle/mparticle-android-sdk/commit/8412478cd8d701c8056ad7f39b346534e6da4dc2))
- Error handle null user attribute value ([#288](https://github.com/mParticle/mparticle-android-sdk/issues/288)) ([73872df](https://github.com/mParticle/mparticle-android-sdk/commit/73872dff61c6994d233ce40cb362af1c7a049c7a))

### Updates & Maintenance

- Add in ktlintCheck to daily cron job ([#284](https://github.com/mParticle/mparticle-android-sdk/issues/284)) ([1d23a5f](https://github.com/mParticle/mparticle-android-sdk/commit/1d23a5fa75a1aa8410260faf9f1cb9b6d6041f57))
- Update submodules ([375b0d3](https://github.com/mParticle/mparticle-android-sdk/commit/375b0d364d3b739b22d0ce1dd0d3322f9b5e0fcd))

## [5.48.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.48.1...v5.48.2) (2022-11-18)

### Updates & Maintenance

- Update submodules ([bc03c8e](https://github.com/mParticle/mparticle-android-sdk/commit/bc03c8e656973404ebe353e9bbdc2de57309dd10))

## [5.48.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.48.0...v5.48.1) (2022-11-10)

### Updates & Maintenance

- Fix sonarcloud job for forked repos ([#268](https://github.com/mParticle/mparticle-android-sdk/issues/268)) ([cf79eb7](https://github.com/mParticle/mparticle-android-sdk/commit/cf79eb7592c289ab724135b130b70157295cda7f))
- Update submodules ([1eff17c](https://github.com/mParticle/mparticle-android-sdk/commit/1eff17c3940aeabb28e51d67493069267db9d978))

## [5.48.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.47.4...v5.48.0) (2022-11-03)

### Features

- Investigate dependabot automerge Mockito library upgrade. ([#264](https://github.com/mParticle/mparticle-android-sdk/issues/264)) ([982bf29](https://github.com/mParticle/mparticle-android-sdk/commit/982bf299283608f5c7987bea28d5b9da2844d1d5))

### Bug Fixes

- mParticle crashing on push notifications for android 12 and above ([#266](https://github.com/mParticle/mparticle-android-sdk/issues/266)) ([88ddb94](https://github.com/mParticle/mparticle-android-sdk/commit/88ddb9415d5f240482540c0c0b3e26b818838d96))

### Updates & Maintenance

- Update submodules ([4ffafcf](https://github.com/mParticle/mparticle-android-sdk/commit/4ffafcf4fa1c94811fd4f498bb3c0237363f61a8))

## [5.47.4](https://github.com/mParticle/mparticle-android-sdk/compare/v5.47.3...v5.47.4) (2022-11-02)

### Updates & Maintenance

- Update submodules ([268e611](https://github.com/mParticle/mparticle-android-sdk/commit/268e611eaa1f8648617a6495bc385d52ff8db7b3))

## [5.47.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.47.2...v5.47.3) (2022-10-26)

### Updates & Maintenance

- Update submodules ([5dffb61](https://github.com/mParticle/mparticle-android-sdk/commit/5dffb613a4e690fbd7f649c075c7f49c8fc77641))

## [5.47.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.47.1...v5.47.2) (2022-10-24)

### Updates & Maintenance

- Update submodules ([9b98f0b](https://github.com/mParticle/mparticle-android-sdk/commit/9b98f0b93224e624bfe8df773cf19b9a2914f76f))

## [5.47.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.47.0...v5.47.1) (2022-10-19)

### Updates & Maintenance

- add security-hardcoded-secrets job ([#260](https://github.com/mParticle/mparticle-android-sdk/issues/260)) ([c8ec3fe](https://github.com/mParticle/mparticle-android-sdk/commit/c8ec3fe2deeed99ddc09d3e2dfdd041b93c5965b))

## [5.47.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.46.0...v5.47.0) (2022-10-18)

### Features

- Port android core module java instrumented and unit tests to kotlin (phase 3) ([#257](https://github.com/mParticle/mparticle-android-sdk/issues/257)) ([e8cb3db](https://github.com/mParticle/mparticle-android-sdk/commit/e8cb3db906b3b38c52a9533eecd6b20c3672fd2c))

### Updates & Maintenance

- Update github actions that are deprecated ([#258](https://github.com/mParticle/mparticle-android-sdk/issues/258)) ([db13ae0](https://github.com/mParticle/mparticle-android-sdk/commit/db13ae02dbbd971c781cc1a40cdaba06486e3799))
- Update submodules ([9f0524f](https://github.com/mParticle/mparticle-android-sdk/commit/9f0524f988674c4b781c9b0f80d04d2f129ee1be))

## [5.46.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.45.2...v5.46.0) (2022-10-14)

### Features

- Bump up compile SDK to 33 and ktlint version ([#245](https://github.com/mParticle/mparticle-android-sdk/issues/245)) ([67dc378](https://github.com/mParticle/mparticle-android-sdk/commit/67dc378ae98a97a6b9c8cf5545125c14ceffcdb5))
- Port android core module java instrumented and unit tests to kotlin - phase1 ([#249](https://github.com/mParticle/mparticle-android-sdk/issues/249)) ([62e4254](https://github.com/mParticle/mparticle-android-sdk/commit/62e42545d73ae2c9b8e50d54f3dbedfd9dd1b431))
- Port android core module java instrumented and unit tests to kotlin (p2) ([#250](https://github.com/mParticle/mparticle-android-sdk/issues/250)) ([23434d2](https://github.com/mParticle/mparticle-android-sdk/commit/23434d2a4918ef58a7872401f8602c84b177610d))
- Ported Android Kit Base tests to Kotlin ([#253](https://github.com/mParticle/mparticle-android-sdk/issues/253)) ([c21dd71](https://github.com/mParticle/mparticle-android-sdk/commit/c21dd71405e56ff48ac6db3455899588243133c6))
- update isLimitAdTracking logic for Android 13 ([#233](https://github.com/mParticle/mparticle-android-sdk/issues/233)) ([f7b9284](https://github.com/mParticle/mparticle-android-sdk/commit/f7b92845dd0eebe236d1aa836d50161f8bce82f8))

### Bug Fixes

- Convert MParticleTest.java file to kotlin and fix failing test ([#251](https://github.com/mParticle/mparticle-android-sdk/issues/251)) ([604c1b9](https://github.com/mParticle/mparticle-android-sdk/commit/604c1b976e753a282bf0173b559f0427c144fe47))

### Documentation

- Update copy in readme for android 13 ([#255](https://github.com/mParticle/mparticle-android-sdk/issues/255)) ([c9a648d](https://github.com/mParticle/mparticle-android-sdk/commit/c9a648d87eb5b6586a6693b75ffa54fe711b02f2))

### Updates & Maintenance

- add in missing inherit in rebase job ([2197610](https://github.com/mParticle/mparticle-android-sdk/commit/2197610fe1381d941f3f6b5f99afc64965decc52))
- Update submodules ([7bdaf63](https://github.com/mParticle/mparticle-android-sdk/commit/7bdaf63c9444c78ed1063b7039179cfdd645a506))
- Update to kotlin 1.7.20 ([#247](https://github.com/mParticle/mparticle-android-sdk/issues/247)) ([c9e1729](https://github.com/mParticle/mparticle-android-sdk/commit/c9e1729b6ab8817e4c7b0661ae25b3ffb6df4404))

## [5.45.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.45.1...v5.45.2) (2022-09-26)

### Updates & Maintenance

- add in missing GPG step for updating submodules ([#238](https://github.com/mParticle/mparticle-android-sdk/issues/238)) ([ac9ee19](https://github.com/mParticle/mparticle-android-sdk/commit/ac9ee19a1f29a56f974ecce060a189be3a8f1d2e))
- Update submodules ([cf4d2e0](https://github.com/mParticle/mparticle-android-sdk/commit/cf4d2e0903445db4481f3489e8936dee933ea72c))

## [5.45.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.45.0...v5.45.1) (2022-09-14)

### Updates & Maintenance

- Update Submodules ([ad2f423](https://github.com/mParticle/mparticle-android-sdk/commit/ad2f42377a2db2b302f2d72ea6f73c7166b577bc))

## [5.45.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.44.2...v5.45.0) (2022-09-08)

### Features

- update dependencies for Android 13 (from dependabot) ([#234](https://github.com/mParticle/mparticle-android-sdk/issues/234)) ([4416a2d](https://github.com/mParticle/mparticle-android-sdk/commit/4416a2d898d06079f5553f91aae64bbbadfba158))

### Updates & Maintenance

- Update Submodules ([690f555](https://github.com/mParticle/mparticle-android-sdk/commit/690f555a0e8c0e332a62cdfd7b2987308f165fa8))

## [5.44.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.44.1...v5.44.2) (2022-08-19)

### Updates & Maintenance

- Update Submodules ([187bdc0](https://github.com/mParticle/mparticle-android-sdk/commit/187bdc01d0e9446e7c1eecc49dc951000a7c8602))

## [5.44.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.44.0...v5.44.1) (2022-08-10)

### Bug Fixes

- add needs statement and upgrade VMs ([#214](https://github.com/mParticle/mparticle-android-sdk/issues/214)) ([4c0c0db](https://github.com/mParticle/mparticle-android-sdk/commit/4c0c0db401e0dba40e04e99222fdd23e5fe64d1d))

### Updates & Maintenance

- Update Submodules ([765a711](https://github.com/mParticle/mparticle-android-sdk/commit/765a7112d92ff122f29666a36e62a96dd7b120c1))

## [5.44.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.43.0...v5.44.0) (2022-08-01)

### Features

- update sonarcloud check to new format ([#209](https://github.com/mParticle/mparticle-android-sdk/issues/209)) ([821d61e](https://github.com/mParticle/mparticle-android-sdk/commit/821d61e9be81d1645a044ba9c0c63da070643104))

### Bug Fixes

- reset logic, fixing orchestrator ([#213](https://github.com/mParticle/mparticle-android-sdk/issues/213)) ([f9379e9](https://github.com/mParticle/mparticle-android-sdk/commit/f9379e9597b0dc0ff5fc570f066c293675b511c6))

### Updates & Maintenance

- Update Submodules ([7c9be34](https://github.com/mParticle/mparticle-android-sdk/commit/7c9be34f702f5ab96685fa2fc34454bcb0bac8db))
- update visibility for crossplatform testing ([#211](https://github.com/mParticle/mparticle-android-sdk/issues/211)) ([b03f210](https://github.com/mParticle/mparticle-android-sdk/commit/b03f210c81f6b38a1b8cc3999d180d38b54857cd))

## [5.43.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.42.0...v5.43.0) (2022-07-21)

### Features

- update MParticleUser.incrementUserAttribute to accept Number ([#188](https://github.com/mParticle/mparticle-android-sdk/issues/188)) ([670bdd6](https://github.com/mParticle/mparticle-android-sdk/commit/670bdd60084b7b1fa2652d4bdb4f492f928f91a9))

## [5.42.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.41.3...v5.42.0) (2022-07-18)

### Features

- upgrade sonarqube to 3.4 and kotlin to 1.7.10 ([#203](https://github.com/mParticle/mparticle-android-sdk/issues/203)) ([699ae9e](https://github.com/mParticle/mparticle-android-sdk/commit/699ae9e310ce9b033fc9bee0f1583d083ab60e40))

### Updates & Maintenance

- Update Submodules ([27a68d1](https://github.com/mParticle/mparticle-android-sdk/commit/27a68d18f80d83a7a975a021585a47959aa552b8))

## [5.41.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.41.2...v5.41.3) (2022-07-01)

### Bug Fixes

- config migration logic causes kits to deinit on re-upgrade ([#196](https://github.com/mParticle/mparticle-android-sdk/issues/196)) ([ae210c4](https://github.com/mParticle/mparticle-android-sdk/commit/ae210c48cae363fc1d5c3ee2a4e132795e3b333c))
- modify() call throws an exception when user is not present ([#195](https://github.com/mParticle/mparticle-android-sdk/issues/195)) ([72731d5](https://github.com/mParticle/mparticle-android-sdk/commit/72731d5da3597a3298d113a5ecc427cd773f51cd))

### Updates & Maintenance

- Update Submodules ([99fed27](https://github.com/mParticle/mparticle-android-sdk/commit/99fed275ce272535a8891e179996c305c6999dc2))

## [5.41.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.41.1...v5.41.2) (2022-06-27)

### Bug Fixes

- clean up dependabot step ([#186](https://github.com/mParticle/mparticle-android-sdk/issues/186)) ([e9d5c30](https://github.com/mParticle/mparticle-android-sdk/commit/e9d5c30a4ef4f383c603bf05ceab8bafb6f3dd6e))
- retain the original attribute value type when forwarded to kits ([#189](https://github.com/mParticle/mparticle-android-sdk/issues/189)) ([acb6ec4](https://github.com/mParticle/mparticle-android-sdk/commit/acb6ec48b03f1bb8630d23b4473376877d6eb17e))
- update dependabot token for pull_request ([#181](https://github.com/mParticle/mparticle-android-sdk/issues/181)) ([96b76b5](https://github.com/mParticle/mparticle-android-sdk/commit/96b76b5bc3e7a69360e4949a1f211259c7964e90))

### Documentation

- Create onboarding.md file in android sdk repo ([#180](https://github.com/mParticle/mparticle-android-sdk/issues/180)) ([1a6f715](https://github.com/mParticle/mparticle-android-sdk/commit/1a6f715f076603c75f30f45c5792ab4613715672))

### Updates & Maintenance

- Update Submodules ([874f6ee](https://github.com/mParticle/mparticle-android-sdk/commit/874f6ee0eec33e41a33bb7cb9ce2c53134f04345))

## [5.41.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.41.0...v5.41.1) (2022-06-13)

### Bug Fixes

- forward foreground push messages to kit ([#178](https://github.com/mParticle/mparticle-android-sdk/issues/178)) ([b0bebe7](https://github.com/mParticle/mparticle-android-sdk/commit/b0bebe79f4cee67da1b258a740ca4a20b8f3bb9d))

### Updates & Maintenance

- Update Submodules ([d279ef3](https://github.com/mParticle/mparticle-android-sdk/commit/d279ef3e16984f9e835f08dc889518a23cd26adf))

## [5.41.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.40.4...v5.41.0) (2022-06-06)

### Features

- update dependabot job ([#172](https://github.com/mParticle/mparticle-android-sdk/issues/172)) ([fbe44b2](https://github.com/mParticle/mparticle-android-sdk/commit/fbe44b2fcec1716238273d33b1a088401def5bd0))

### Updates & Maintenance

- Update Submodules ([d42983c](https://github.com/mParticle/mparticle-android-sdk/commit/d42983cb469e76c37960367d103c481e118da96c))

## [5.40.4](https://github.com/mParticle/mparticle-android-sdk/compare/v5.40.3...v5.40.4) (2022-06-02)

### Updates & Maintenance

- Update Submodules ([f516c2a](https://github.com/mParticle/mparticle-android-sdk/commit/f516c2a4784da5f4d21cfd9d2847eb6ca928008a))

### [5.40.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.40.2...v5.40.3) (2022-05-26)

### Updates & Maintenance

- update lint dependencies, add version field ([#146](https://github.com/mParticle/mparticle-android-sdk/issues/146)) ([f5009b0](https://github.com/mParticle/mparticle-android-sdk/commit/f5009b03c4b94c21bc1a5525cd6ec5095657f324))
- Update Submodules ([f334a97](https://github.com/mParticle/mparticle-android-sdk/commit/f334a97b468fe75ba68b49a8295066c2d1dcba5c))

### [5.40.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.40.1...v5.40.2) (2022-05-20)

### Bug Fixes

- change default batch creation error logic ([#145](https://github.com/mParticle/mparticle-android-sdk/issues/145)) ([d0cf645](https://github.com/mParticle/mparticle-android-sdk/commit/d0cf6458fc1b296beb5289f4d3a3c91505f77adc))

### [5.40.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.40.0...v5.40.1) (2022-05-20)

### Bug Fixes

- rollback removal of MPEvent's info() methods ([#144](https://github.com/mParticle/mparticle-android-sdk/issues/144)) ([854b3a0](https://github.com/mParticle/mparticle-android-sdk/commit/854b3a021142e4bb9a96635ec14928f20f1f5d83))

## [5.40.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.39.0...v5.40.0) (2022-05-19)

### Features

- add client side rules ([#141](https://github.com/mParticle/mparticle-android-sdk/issues/141)) ([033ec68](https://github.com/mParticle/mparticle-android-sdk/commit/033ec689ede873f4686af940f7bdd69d58ff3efc))

### Updates & Maintenance

- add BatchCreationListener integration tests ([#143](https://github.com/mParticle/mparticle-android-sdk/issues/143)) ([7642acc](https://github.com/mParticle/mparticle-android-sdk/commit/7642accebf3340afffe11edf43736f07a73afd2d))
- Update Submodules ([94dd501](https://github.com/mParticle/mparticle-android-sdk/commit/94dd5016d4997579d83cca671737bd8a8a7d0ff5))

## [5.39.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.38.2...v5.39.0) (2022-05-17)

### Features

- update customAttributes to accept Object/Any ([#134](https://github.com/mParticle/mparticle-android-sdk/issues/134)) ([44e7c4c](https://github.com/mParticle/mparticle-android-sdk/commit/44e7c4c8bcae20062dd6e74368a17a14496bd371))

### Bug Fixes

- update semantic release job in daily check ([#139](https://github.com/mParticle/mparticle-android-sdk/issues/139)) ([01921c4](https://github.com/mParticle/mparticle-android-sdk/commit/01921c41d7139ce31816b757a042d50caf4048f3))

### Updates & Maintenance

- add in release notes generator updates ([#138](https://github.com/mParticle/mparticle-android-sdk/issues/138)) ([127f0a5](https://github.com/mParticle/mparticle-android-sdk/commit/127f0a53208f89824f48900ea306e29095cae3da))
- Update Submodules ([1e8c6e3](https://github.com/mParticle/mparticle-android-sdk/commit/1e8c6e3f7e0f077b74270478e226cc68687187a6))

## [5.38.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.38.1...v5.38.2) (2022-05-13)

### Bug Fixes

- add in environment token in daily job ([#135](https://github.com/mParticle/mparticle-android-sdk/issues/135)) ([8c60184](https://github.com/mParticle/mparticle-android-sdk/commit/8c60184bbd663a30dd28e19fb278eccb85254f93))
- add value for api in custom lint IssueRegistry ([#129](https://github.com/mParticle/mparticle-android-sdk/issues/129)) ([5b9c520](https://github.com/mParticle/mparticle-android-sdk/commit/5b9c520a43d4aa85675eb8fa1af7032dd05364bf))
- change dependence from stable tag to branch ([#133](https://github.com/mParticle/mparticle-android-sdk/issues/133)) ([9a99b1d](https://github.com/mParticle/mparticle-android-sdk/commit/9a99b1dde404d0fba1e94ea4ff3d40805dceccfd))
- dry run param ([#137](https://github.com/mParticle/mparticle-android-sdk/issues/137)) ([e308449](https://github.com/mParticle/mparticle-android-sdk/commit/e308449d0c52fcb06761de143e61dfdc6d46334a))
- pass in secret to release regression job ([#136](https://github.com/mParticle/mparticle-android-sdk/issues/136)) ([92cccea](https://github.com/mParticle/mparticle-android-sdk/commit/92cccea2b52f244ac11df1d8c689106282140c9f))

## [5.38.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.38.0...v5.38.1) (2022-05-02)

### Bug Fixes

- include stopped kits in active-kits header ([#126](https://github.com/mParticle/mparticle-android-sdk/issues/126)) ([4aaa619](https://github.com/mParticle/mparticle-android-sdk/commit/4aaa619900dd077a7f5cd1adeb0a1b9e83d060a9))

# [5.38.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.37.0...v5.38.0) (2022-04-19)

### Bug Fixes

- add in missing project fields ([#122](https://github.com/mParticle/mparticle-android-sdk/issues/122)) ([db8dd19](https://github.com/mParticle/mparticle-android-sdk/commit/db8dd1913f06d3134f1caf74db509d219ab05f80))
- update test kit command in release.yml ([#123](https://github.com/mParticle/mparticle-android-sdk/issues/123)) ([e33663e](https://github.com/mParticle/mparticle-android-sdk/commit/e33663e0a3d1bd3682f90a47ec161553c2889351))

### Features

- add gpg signing to mparticle-automation commits ([#120](https://github.com/mParticle/mparticle-android-sdk/issues/120)) ([1b146d7](https://github.com/mParticle/mparticle-android-sdk/commit/1b146d7e8e2ecbf59e758dd703cc31d1219ee0e5))
- update Target SDK, Kotlin version, and AGP ([#121](https://github.com/mParticle/mparticle-android-sdk/issues/121)) ([bc7b377](https://github.com/mParticle/mparticle-android-sdk/commit/bc7b37751cca7bec2346cde806d7f1e45116afae))

# [5.37.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.36.2...v5.37.0) (2022-03-24)

### Bug Fixes

- Proguard keeps KitsLoadedCallback ([#119](https://github.com/mParticle/mparticle-android-sdk/issues/119)) ([e8cfd97](https://github.com/mParticle/mparticle-android-sdk/commit/e8cfd973145649cdff617e6d72e94948fd807426))

### Features

- improve kit loading performance ([#118](https://github.com/mParticle/mparticle-android-sdk/issues/118)) ([cb9e321](https://github.com/mParticle/mparticle-android-sdk/commit/cb9e32119aff42862caa7419c0ed3e42874c9f37))

## [5.36.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.36.1...v5.36.2) (2022-03-09)

### Bug Fixes

- add etag to batch upload payload ([#114](https://github.com/mParticle/mparticle-android-sdk/issues/114)) ([6ce43aa](https://github.com/mParticle/mparticle-android-sdk/commit/6ce43aa3a791c246bf9aae2973e6533618f56281))

## [5.36.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.36.0...v5.36.1) (2022-03-08)

### Bug Fixes

- typo in GA4 kit name ([#112](https://github.com/mParticle/mparticle-android-sdk/issues/112)) ([45f9770](https://github.com/mParticle/mparticle-android-sdk/commit/45f97707b3abbf2082354f0fb647de4ff363490d))
- update with proper kit configuration ([#113](https://github.com/mParticle/mparticle-android-sdk/issues/113)) ([7496077](https://github.com/mParticle/mparticle-android-sdk/commit/7496077b198f26ea0799fcd2a35b230fdab6cdf8))

# [5.36.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.35.4...v5.36.0) (2022-03-03)

### Bug Fixes

- downgrade error log to debug ([#102](https://github.com/mParticle/mparticle-android-sdk/issues/102)) ([293ce35](https://github.com/mParticle/mparticle-android-sdk/commit/293ce35f9364dd96e3082934ea48500eb4c70963))
- keep package names in proguard to prevent collisions ([#109](https://github.com/mParticle/mparticle-android-sdk/issues/109)) ([a8df4fe](https://github.com/mParticle/mparticle-android-sdk/commit/a8df4fe7de883c48312da1a3e09407aaa867a9ae))

### Features

- add in ktlintcheck ([#108](https://github.com/mParticle/mparticle-android-sdk/issues/108)) ([f75c5b6](https://github.com/mParticle/mparticle-android-sdk/commit/f75c5b63374e270979a80df0038b2e1977372633))
- remove deprecated methods, AppConfig ([#100](https://github.com/mParticle/mparticle-android-sdk/issues/100)) ([a5a934a](https://github.com/mParticle/mparticle-android-sdk/commit/a5a934adec9ca931a15e53c54233cfe3b1d52b3f))
- split configuration into core and kits ([#103](https://github.com/mParticle/mparticle-android-sdk/issues/103)) ([766e0d3](https://github.com/mParticle/mparticle-android-sdk/commit/766e0d3f8743e1077f797b9417181cdf30ac6df7))

## [5.35.4](https://github.com/mParticle/mparticle-android-sdk/compare/v5.35.3...v5.35.4) (2022-02-18)

## [5.35.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.35.2...v5.35.3) (2022-02-09)

## [5.35.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.35.1...v5.35.2) (2022-01-31)

## [5.35.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.35.0...v5.35.1) (2022-01-20)

### Bug Fixes

- update java docs syntax after gradle upgrade ([#98](https://github.com/mParticle/mparticle-android-sdk/issues/98)) ([9a8e22e](https://github.com/mParticle/mparticle-android-sdk/commit/9a8e22e2f43e801c7f9594122e7996e0b9b81c65))

# [5.35.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.34.3...v5.35.0) (2022-01-13)

### Bug Fixes

- Fix cross platforms for Android forked PRs when checking out code ([#97](https://github.com/mParticle/mparticle-android-sdk/issues/97)) ([90b2760](https://github.com/mParticle/mparticle-android-sdk/commit/90b276009b05575a7b339dbce7631687fa26a0af))

### Features

- Android id disabled default true ([#89](https://github.com/mParticle/mparticle-android-sdk/issues/89)) ([7fc0217](https://github.com/mParticle/mparticle-android-sdk/commit/7fc02173f2fe81b55817d1f502e30b1d0c5026f0))

## [5.34.3](https://github.com/mParticle/mparticle-android-sdk/compare/v5.34.2...v5.34.3) (2022-01-11)

### Bug Fixes

- add dry run to fix daily cron health check job ([#95](https://github.com/mParticle/mparticle-android-sdk/issues/95)) ([92c443f](https://github.com/mParticle/mparticle-android-sdk/commit/92c443f0c9913860a25d474dfb57e70c4e549847))

## [5.34.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.34.1...v5.34.2) (2022-01-07)

## [5.34.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.34.0...v5.34.1) (2022-01-07)

# [5.34.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.33.2...v5.34.0) (2022-01-06)

### Bug Fixes

- Add additional checks for AndroidId ([#87](https://github.com/mParticle/mparticle-android-sdk/issues/87)) ([1eceea3](https://github.com/mParticle/mparticle-android-sdk/commit/1eceea3c80d54648916d6d2d1170a7afc97c7c2f))
- Change configMaxAge type from Long to int ([#91](https://github.com/mParticle/mparticle-android-sdk/issues/91)) ([14ad4b5](https://github.com/mParticle/mparticle-android-sdk/commit/14ad4b5cd93573287866554c2ec3b3df9d33b94a))

### Features

- Add configMaxAge to MParticleOptions ([#85](https://github.com/mParticle/mparticle-android-sdk/issues/85)) ([eaadccd](https://github.com/mParticle/mparticle-android-sdk/commit/eaadccd25c9fec33178aa214fbb6525335797def))

## [5.33.2](https://github.com/mParticle/mparticle-android-sdk/compare/v5.33.1...v5.33.2) (2022-01-04)

### Bug Fixes

- remove bintray url from kits ([323d57d](https://github.com/mParticle/mparticle-android-sdk/commit/323d57d2d12e65cb539f6a9c90dc8870d56fb7c0))
- Remove broken Sonatype plugin dependency ([41e86a1](https://github.com/mParticle/mparticle-android-sdk/commit/41e86a1ca36ba0a37740200129672da2ba1e9ed5))
- Transitive dependency, remove version range for localbroadcastmanager ([5f94984](https://github.com/mParticle/mparticle-android-sdk/commit/5f94984632ce5020916129eb03e1e1c835620081))

## [5.33.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.33.0...v5.33.1) (2021-11-18)

### Bug Fixes

- bad formatting in release.config.js ([#75](https://github.com/mParticle/mparticle-android-sdk/issues/75)) ([253c9a3](https://github.com/mParticle/mparticle-android-sdk/commit/253c9a32aea894bfa1c975c546965a3c75aa900a))
- typo in release.config.js ([#76](https://github.com/mParticle/mparticle-android-sdk/issues/76)) ([cf30ab8](https://github.com/mParticle/mparticle-android-sdk/commit/cf30ab85326448bb2f4c84b797f3b5a4adae2ed1))

# [5.33.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.32.0...v5.33.0) (2021-11-18)

### Features

- Update Submodules ([b634d90](https://github.com/mParticle/mparticle-android-sdk/commit/b634d905d9b8c614ecba7d1f0d6f0eafcaee30d6))

# [5.32.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.31.0...v5.32.0) (2021-11-01)

### Features

- Update Submodules ([eb4573f](https://github.com/mParticle/mparticle-android-sdk/commit/eb4573fc76f6ce271b83288140a611c05c84b3b0))

# [5.31.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.30.0...v5.31.0) (2021-10-27)

### Bug Fixes

- remove Appsee submodule ([8a172b4](https://github.com/mParticle/mparticle-android-sdk/commit/8a172b4a1784260d65149ef5af2bda5dfa2b27cd))

### Features

- add upload bypass support to logscreen ([177a5d5](https://github.com/mParticle/mparticle-android-sdk/commit/177a5d5ca0cc2df8482db232c2dee35e3b7dee2d))
- Update Submodules ([45bfd95](https://github.com/mParticle/mparticle-android-sdk/commit/45bfd954d81762919a581b43f93b5fd1289e78e3))

# [5.30.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.29.0...v5.30.0) (2021-10-14)

### Features

- Update Submodules ([9aa5077](https://github.com/mParticle/mparticle-android-sdk/commit/9aa5077374643eb819cd61575aa429c8de744f21))
- upgrade to AGP 7.X ([267bf36](https://github.com/mParticle/mparticle-android-sdk/commit/267bf3648eed988c7e171d3dbab2bda46f89b989))

# [5.29.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.28.0...v5.29.0) (2021-10-14)

### Features

- Update Submodules ([d584a3b](https://github.com/mParticle/mparticle-android-sdk/commit/d584a3b0c86dcf9f0d5ea7aec85c81e30e5c2dbb))

# [5.28.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.27.0...v5.28.0) (2021-10-05)

### Features

- Update Submodules ([055c896](https://github.com/mParticle/mparticle-android-sdk/commit/055c89634175d1606208ea851fdcaf8d3f3b8d8f))

# [5.27.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.26.0...v5.27.0) (2021-09-23)

### Bug Fixes

- bugfix some lint issues ([3177500](https://github.com/mParticle/mparticle-android-sdk/commit/31775003a9f91c6999993d346933bf348c8d02a4))

### Features

- Update Submodules ([6b2d6be](https://github.com/mParticle/mparticle-android-sdk/commit/6b2d6bede58a01319ae85e1c18d371f78fd65518))

# [5.26.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.25.0...v5.26.0) (2021-09-17)

### Features

- add in lint error check for kits ([81307ae](https://github.com/mParticle/mparticle-android-sdk/commit/81307aea6bd88dcca22a3f74e229da9670147bf9))

# [5.25.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.24.0...v5.25.0) (2021-09-13)

### Features

- switch crossplatform tests to run on target repo due to token permission scope ([b7e946a](https://github.com/mParticle/mparticle-android-sdk/commit/b7e946a669cdba632b221e29d8cb4b1ca94c9169))
- turn on lint errors ([9c98535](https://github.com/mParticle/mparticle-android-sdk/commit/9c98535c22492ad637ca25f3bb86d3674085a41f))
- Update Submodules ([ed75216](https://github.com/mParticle/mparticle-android-sdk/commit/ed75216de72f71eea75ded8186e41abb4ba4d521))

### Reverts

- Rollback Kotlin upgrade ([7deee2e](https://github.com/mParticle/mparticle-android-sdk/commit/7deee2eaa36a7cb3899dd17572fb5817037abffc))

# [5.24.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.23.0...v5.24.0) (2021-09-01)

### Features

- Update Submodules ([216c775](https://github.com/mParticle/mparticle-android-sdk/commit/216c775cbbe0b55f2b797d9776be92815ce44f0f))

# [5.23.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.22.0...v5.23.0) (2021-08-26)

### Features

- Update Submodules ([1826382](https://github.com/mParticle/mparticle-android-sdk/commit/18263821373de1c2ccfc066a2f51108fbf2b2e53))

# [5.22.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.21.0...v5.22.0) (2021-08-18)

### Features

- Update Submodules ([1cf5869](https://github.com/mParticle/mparticle-android-sdk/commit/1cf5869300f1a6490c91d8aca07a3a3c6491afb2))

# [5.21.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.20.0...v5.21.0) (2021-08-05)

### Features

- Implement event upload bypass option ([3d8a967](https://github.com/mParticle/mparticle-android-sdk/commit/3d8a9670f4b7f710c2759ab186d2f90abe3990bb))
- Update Submodules ([e46a282](https://github.com/mParticle/mparticle-android-sdk/commit/e46a282d8b4e9406d9a17a9db77baafa1120bac1))

# [5.20.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.19.0...v5.20.0) (2021-07-22)

### Features

- Update Submodules ([4a34f66](https://github.com/mParticle/mparticle-android-sdk/commit/4a34f663dbeb30ef36df8d76d72f31615e15719d))

# [5.19.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.18.1...v5.19.0) (2021-07-19)

### Features

- add support for firebase messaging v22.0.0 ([0facc42](https://github.com/mParticle/mparticle-android-sdk/commit/0facc42d4adb9ccae254185de3f3056a020a6a75))
- Update Submodules ([4918847](https://github.com/mParticle/mparticle-android-sdk/commit/491884767f0d23e199c0c8881242d7038cc7c96c))

## [5.18.1](https://github.com/mParticle/mparticle-android-sdk/compare/v5.18.0...v5.18.1) (2021-07-01)

### Bug Fixes

- post new release versions to github ([707c9ec](https://github.com/mParticle/mparticle-android-sdk/commit/707c9ec15f005707d3ecc8a472e090689ec42282))
- Treat duplicate Push tokens as background tokens if no current Session ([63eb698](https://github.com/mParticle/mparticle-android-sdk/commit/63eb698576a8305f697a851a23b2efafffcb620f))

# [5.18.0](https://github.com/mParticle/mparticle-android-sdk/compare/v5.17.2...v5.18.0) (2021-06-30)

### Bug Fixes

- Hardcode macos version for Github Actions ([de1f552](https://github.com/mParticle/mparticle-android-sdk/commit/de1f5523b4b74609870b774fa601f47f8e35fa9d))

### Features

- add in semantic release work ([8e26f79](https://github.com/mParticle/mparticle-android-sdk/commit/8e26f79e4c3b401b087bb64d1c84b8a9bf6bd9e3))
- add in sonatype work ([6e73455](https://github.com/mParticle/mparticle-android-sdk/commit/6e73455d6ccdb72f7182a986fc39afff42c4e7ef))
