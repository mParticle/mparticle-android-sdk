# Integration tests

End-to-end checks of what the SDK puts on the wire. Each test drives the public API from a fresh
install, then compares every request the SDK sent to a local [WireMock](https://wiremock.org)
with a committed baseline in `src/androidTest/assets/baselines/`. A changed field, a new or
missing field, a changed type, or a different number of requests fails the test with a
path-by-path diff.

This exists so internal rewrites, in particular moving `android-core` from Java to Kotlin, can be
shown not to change any payload. The tests are written in Java on purpose, so they also prove the
public API is still callable from Java unchanged.

## Running

### On an emulator

Needs a running emulator (WireMock is reached through the emulator's `10.0.2.2` host alias).

```sh
./gradlew -Pintegration.tests=true :integration-tests:connectedDebugAndroidTest
```

### On the JVM (Robolectric, no emulator)

Runs the same payload baseline scenarios on standard Linux/macOS JVM agents using Robolectric
(API 28 or 35) against the same local WireMock over `127.0.0.1` with test-local TLS:

```sh
./gradlew -Pintegration.tests=true -Probolectric=28 :integration-tests:testDebugUnitTest
./gradlew -Pintegration.tests=true -Probolectric=35 :integration-tests:testDebugUnitTest
```

The module is only included with `-Pintegration.tests=true`, so normal `test`, `lint` and
`ktlintCheck` sweeps skip it. The build starts WireMock (a Gradle dependency, bound to
`127.0.0.1:18080` and `:18443`) before the tests and stops it afterwards. CI runs the emulator
command in the `instrumented-integration` job.

## How it works

- **No real backend, no real credentials.** Responses are stubbed in `wiremock/mappings/`, the API
  key is fake, and the identity stubs return fixed MPIDs.
- **TLS.** The SDK always uses HTTPS. The build generates a throwaway CA and server certificate
  (`generateWireMockCerts`; nothing private is committed). On an emulator,
  `res/xml/network_security_config.xml` trusts that CA for `10.0.2.2` only. On the JVM under
  Robolectric, `WireMockAdmin` installs a test-local `SSLContext` trusting that generated CA for
  the duration of each test and restores the previous default in teardown. Pinning is disabled
  through `NetworkOptions` in the test app only. Nothing in the shipped SDK changes.
- **Isolation.** On an emulator, the orchestrator clears app data between tests; on the JVM,
  `BaselineTest` resets the `MParticle` singleton before and after each test so every scenario
  starts from a first launch. Uploads happen only when the test calls `upload()`, which keeps
  batching deterministic.
- **Normalisation** (`RequestNormalizer`). Values that differ from run to run or device to device
  (timestamps, device info, memory and battery state, the SDK version) become `<ignored>`, but
  their keys are kept. Generated IDs become `<id:N>`, numbered by first appearance, so the
  baseline still asserts which IDs must be equal (for example, each message's `sid` is the
  session-start `id`). Rules are scoped by JSON path, not by key name.

### JVM comparison exceptions

Key preservation applies in full on an emulator (`connectedDebugAndroidTest`). On the JVM under
Robolectric, `RequestNormalizer.normalizeForJvmComparison` applies three additional exceptions to
both expected and actual requests before diffing, so the JVM runner cannot detect changes in those
areas:

- Transport headers that differ between OpenJDK's `HttpURLConnection` and Android's OkHttp-backed
  implementation (`accept`, `accept-encoding`, `connection`) are removed.
- `Application`-context-only `body.di` keys (`duid`, `anid`, `ouid`, `dbe`, `dbv`, `dsnfc`, `dst`,
  `jb`, `dsh`, `dsw`, `dpi`, `dc`, `dlc`, `dll`, `tzn`, `tz`, `nca`, `nc`, `mcc`, `mnc`, `it`,
  `idst`) are removed; core static `di` keys, push registration keys (`to`, `tot`), and any other
  `di` keys remain asserted.
- Trailing `--gzip` suffixes on `body.mpcv` (appended by Jetty when the client requests gzip) are
  stripped, while non-suffix config-version differences still fail the comparison.

## Updating baselines

Only re-record for an intentional payload change, and review the baseline diff like code. Baseline
recording runs on an Android emulator only (JVM Robolectric runs verify against the emulator
baselines and refuse `-Pintegration.tests.record=true`):

```sh
./gradlew -Pintegration.tests=true -Pintegration.tests.record=true :integration-tests:connectedDebugAndroidTest
git diff integration-tests/src/androidTest/assets/baselines
```

A new scenario fails until its baseline is recorded. If a value is genuinely nondeterministic,
add its path to `IGNORED_PATHS` or `ID_PATHS` in `RequestNormalizer` rather than editing the
baseline by hand.
