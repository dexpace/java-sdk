# Release Automation

Status: **approach decided; release workflow proposed, not implemented.** This is the decision
record for #75: how the dexpace Java SDK is released to Maven Central, and the gates and controls a
release depends on. No release workflow exists yet. Adding `.github/workflows/release.yml` and
putting the [required controls](#required-controls) in place is the #75 follow-up.

## Decision

Releases are **tag-driven through GitHub Actions** and published to the Sonatype Central Portal as
**one bundle**:

1. A maintainer pushes an annotated `vX.Y.Z` tag on the merge commit of an approved release pull
   request on `main`. The tag triggers the proposed `release.yml`, whose job runs in a protected
   `release` environment and cannot read any credential until a second maintainer approves it.
2. The job runs the full `./gradlew build`, then `./gradlew publishAllPublicationsToLocalRepository`
   to write the signed publications of every published module into the convention plugin's
   existing `local` staging repository (`build/staging-repo`).
3. It zips that repository into a single bundle, uploads it to the Central Portal Publisher API
   with `publishingType=AUTOMATIC`, and polls the deployment until it is `PUBLISHED` or `FAILED`.

Version bumps and the changelog stay manual: the version is a one-line edit to `gradle.properties`
in the release pull request, and `gh release create --generate-notes` builds release notes from the
pull requests merged since the previous release.

**Alternatives not chosen:**

- **release-please / semantic-release:** releases will be rare before 1.0 and the build version is
  one edit, so a release manifest costs more than it saves; the trigger and upload do not need it.
- **JReleaser or another release host:** #75 asks for "upstream actions only — no third-party
  release host", and the upload is one HTTPS call to Sonatype's own API.
- **A third-party Central Portal Gradle plugin** (e.g. `com.vanniktech.maven.publish`): it would
  move publication and signing out of the convention plugin, which already does both.
- **`maven-publish` to the OSSRH Staging API compatibility service:** uploads reach the Portal only
  after a separate `POST /manual/upload/defaultRepository/<namespace>` from the same IP address;
  without it the Gradle task succeeds and nothing is published.
- **One upload per module:** one independent deployment per published module (each module applying
  `dexpace.published-module`), so a failure partway through leaves a partial release that can never
  be removed.
- **`USER_MANAGED` plus a manual publish in the Portal:** the environment approval is already the
  human gate; an out-of-band second step adds no check and can strand a validated release.
- **Publishing from a workstation:** long-lived credentials on personal machines, and no
  reproducible build or audit trail.

## Why it fits the existing build

- `build-logic/src/main/kotlin/dexpace.published-module.gradle.kts` already configures the
  `library` publication (`java` component for Kotlin modules) and the `bom` publication
  (`javaPlatform` component for `sdk-bom`), the shared POM, the `local` repository, and signing.
  Every published module (`sdk-core`, `sdk-io-okio3`, `sdk-async-coroutines`, `sdk-async-reactor`,
  `sdk-async-netty`, `sdk-transport-okhttp`, `sdk-transport-jdkhttp`, `sdk-serde-jackson`,
  `sdk-plugin-testing`, and `sdk-bom`) applies it; the unpublished modules
  (`sdk-instrumentation-otel`, `sdk-consumer-test`, `sdk-shrink-test`, `sdk-example`, and
  `sdk-benchmarks`) do not. No module build script changes.
- The root `build.gradle.kts` adds `withSourcesJar()` / `withJavadocJar()`, makes archives
  reproducible (NFR-12), and stamps `Implementation-Version` so `SdkInfo.sdkVersion` reports the
  released version (NFR-15). `group` and `version` come only from `gradle.properties` (NFR-14).
- Signing is required when `CI` is `"true"`, which GitHub Actions sets on every run, and uses
  `useInMemoryPgpKeys` with `SIGNING_KEY` / `SIGNING_PASSWORD` when both are non-blank. A missing
  key therefore fails the signing task instead of producing an unsigned bundle (NFR-16).

## Central Portal facts relied on

OSSRH was shut down on 30 June 2025; Maven Central publishing goes through the Central Publisher
Portal. From Sonatype's documentation (see [References](#references)):

| Item | Value |
|---|---|
| Upload | `POST https://central.sonatype.com/api/v1/publisher/upload`, `multipart/form-data` with one part named `bundle`; optional query parameters `name` and `publishingType`. Returns `201` and the deployment id as plain text. |
| Authentication | `Authorization: Bearer <base64 of "token-username:token-password">`, from a Portal **user token**, not the account login. |
| `publishingType` | `USER_MANAGED` (default) validates, then waits for someone to publish or drop. `AUTOMATIC` publishes if validation passes. |
| Status | `POST .../api/v1/publisher/status?id=<id>` returns JSON with `deploymentState`, and `errors` on failure. |
| States | `PENDING` → `VALIDATING` → `PUBLISHING` → `PUBLISHED`, or `FAILED`; `VALIDATED` (awaiting a manual publish) only under `USER_MANAGED`. |
| Drop | `DELETE .../api/v1/publisher/deployment/<id>` removes a `VALIDATED` or `FAILED` deployment. |
| Immutability | Central never modifies or removes a public component; a defect needs a new version. |

**Bundle contents.** One zip in the Maven repository layout (it may hold several components, up to
1 GB). Each library module contributes `org/dexpace/<module>/<version>/` with its jar,
`-sources.jar`, `-javadoc.jar`, `.pom`, and `.module`. `sdk-bom` (`java-platform`) contributes
only `.pom` and `.module` (no `.jar`, `-sources.jar`, or `-javadoc.jar`). Central requires an
`.asc` signature plus `.md5` and `.sha1` checksums for each of these files (signatures need no
checksums of their own); the plugin's `signing` and `maven-publish` setup writes all of them. The
repository-level `maven-metadata.xml` files are left out: they belong to no component, and Central
generates its own. The javadoc jars are placeholders (pure Kotlin, no Dokka), which Central
explicitly accepts. Because the Portal cannot tell that a module is missing, the workflow must
check that every module applying `dexpace.published-module` has exactly one `<version>` directory
in the bundle.

## Release gates

A release may publish only when all of these hold:

1. **An approved release pull request is merged to `main`.** The bump is reviewed and merged like
   any other change, never pushed to `main` directly.
2. **The version is bumped:** `version=X.Y.Z` in `gradle.properties`, with the documentation
   copies updated (step 1 of the [checklist](#operator-checklist)).
3. **CI is green on that exact commit:** the `ci.yml` push run on the merge commit concluded
   `success`. The release job also runs the full build, so the blocking gates apply (NFR-17).
4. **The tag is on that commit:** `vX.Y.Z` points at the release pull request's merge commit, and
   its name matches that commit's `gradle.properties` version.
5. **The namespace is verified:** the Portal account whose token the release uses lists
   `org.dexpace` as verified under **View Namespaces**. Verification is a DNS TXT record on
   `dexpace.org` holding the Portal's key; confirm only after it has propagated, since a failed
   lookup is cached.

No SDK artifact has been published yet and Central is immutable, so before the **first upload that
can publish** (alpha versions included) the signing key's public half must be on a keyserver
Central checks (`keyserver.ubuntu.com`, `keys.openpgp.org`, or `pgp.mit.edu`) and not expired.
(The published dependency-metadata and BOM gates are already met: `sdk-consumer-test` verifies
every published module's `api` surface in CI, `docs/support-matrix.md` records the support policy,
and `sdk-bom` publishes through `dexpace.published-module` into the same bundle.)

## Required controls

Target-state requirements; the follow-up puts all of them in place before the
[rehearsal](#rehearsal) or the first tag.

1. **Credentials live only in a protected `release` environment.** The publishing and signing
   credentials are secrets of the `release` environment, never repository-level or
   organization-level secrets, which environment protection rules cannot gate; no such secret
   visible to this repository may hold them. Only a job that declares `environment: release`
   receives them, and only after the rules below pass. They are
   `SONATYPE_USERNAME` / `SONATYPE_PASSWORD`, the halves of a Central Portal user token (generated
   at `https://central.sonatype.com/usertoken`), and `SIGNING_KEY` / `SIGNING_PASSWORD`, an
   ASCII-armored PGP private key and its passphrase.

   A Portal token is shown once and expires on the date chosen when it is generated. Rotate it
   before then, and make sure the previous token stops working (revoke it in the Portal, or ask
   Central Support). Generate the key as below; before it lapses, extend it with
   `gpg --edit-key <KEY_ID>` (`expire`, `save`), re-send it, and update `SIGNING_KEY`.

   ```bash
   gpg --quick-generate-key "Your Name <you@example.org>" rsa4096 sign 2y
   gpg --armor --export-secret-keys <KEY_ID>                  # value of SIGNING_KEY
   gpg --keyserver keyserver.ubuntu.com --send-keys <KEY_ID>  # so Central can verify signatures
   ```

2. **The environment requires another maintainer's approval.** Required reviewers are the
   maintainers, *Prevent self-review* is enabled so whoever started a run cannot approve it, and
   *Allow administrators to bypass configured protection rules* is deselected (GitHub enables it
   by default). Deployment branches and tags are limited to the tag pattern `v*` and the branch
   `main` (the latter for the rehearsal).
3. **A tag ruleset restricts `v*` tags to maintainers.** A ruleset on `refs/tags/v*` enables
   *Restrict creations*, *Restrict updates*, *Restrict deletions*, and *Block force pushes*, and
   its bypass list holds only the maintainers who cut releases.
4. **The workflow verifies the tagged commit.** The job fails unless the checked-out commit is on
   `main` and the tag is `v` plus that commit's `gradle.properties` version. These checks catch
   mistakes; the human gate is control 2, approved only after the
   [approver checks](#operator-checklist).

## Proposed workflow outline

A sketch of the follow-up's `release.yml`, not a committed workflow:

1. **Triggers and settings.** `push: tags: ['v*']` (release) and `workflow_dispatch` with no inputs
   (rehearsal). The job sets `environment: release` and `permissions: contents: read` (it pushes
   nothing and creates no GitHub Release), and runs on `ubuntu-latest`. Concurrency group `release`
   with `cancel-in-progress: false` and `queue: max`, so an upload is never cancelled and a pending
   run is not replaced. Every action is pinned to a full commit SHA, with its version tag in a
   comment.
2. **Check out** with `fetch-depth: 0` and `submodules: recursive`, then guard:
   `git merge-base --is-ancestor HEAD origin/main || exit 1`.
3. **Set up** Corretto JDK 21 (`actions/setup-java`, as `ci.yml` does) and
   `gradle/actions/setup-gradle` with `cache-read-only: true`, so a run holding credentials never
   writes the shared Gradle cache.
4. **Choose the mode and check the tag.** Only a tag push publishes: on `push` of a tag the job
   fails unless `GITHUB_REF_NAME` is `v` plus the `version` in `gradle.properties`, and uses
   `publishingType=AUTOMATIC`. Every other event, in practice the rehearsal dispatch, is fixed to
   `USER_MANAGED`, and no input can change that. Export both values through `$GITHUB_ENV`.
5. **Build** with `./gradlew build` (`timeout-minutes: 20`, as in `ci.yml`), then **stage** with
   `./gradlew publishAllPublicationsToLocalRepository`, exporting `SIGNING_KEY` and
   `SIGNING_PASSWORD` from the environment.
6. **Check completeness and zip:**

   ```bash
   expected="$(grep -l 'id("dexpace.published-module")' */build.gradle.kts | wc -l)"
   actual="$(find build/staging-repo/org/dexpace -mindepth 2 -maxdepth 2 -type d -name "$version" | wc -l)"
   [ "$expected" -eq "$actual" ] || { echo "bundle has $actual of $expected modules"; exit 1; }
   (cd build/staging-repo && zip -qr ../central-bundle.zip org -x '*maven-metadata.xml*')
   ```

7. **Upload once** and log the returned deployment id. The derived token is masked, since GitHub
   masks only the secrets themselves:

   ```bash
   token="$(printf '%s:%s' "$SONATYPE_USERNAME" "$SONATYPE_PASSWORD" | base64 -w0)"; echo "::add-mask::${token}"
   id="$(curl --fail-with-body -sS -H "Authorization: Bearer ${token}" -F bundle=@build/central-bundle.zip \
     "https://central.sonatype.com/api/v1/publisher/upload?publishingType=${publishing_type}&name=dexpace-java-sdk-${version}")" \
     || { echo "upload failed: ${id}"; exit 1; }
   echo "Central deployment id: ${id}"
   ```

8. **Poll** the status endpoint every 30 seconds for up to about an hour. A release succeeds at
   `PUBLISHED`. A rehearsal succeeds at `VALIDATED` and then drops the deployment with `DELETE`, so
   nothing is published. `FAILED` fails the job and prints `errors`; a timeout fails it with the
   deployment id for follow-up in the Portal.

## Failure handling

- **Before the upload** (guard, tag check, build, signing, completeness), **approval rejected**, or
  **run cancelled before it started:** nothing reached Central. Re-run a transient failure or a
  cancelled run. A fix that changes the commit goes through a new release pull request; delete the
  tag (`git tag -d vX.Y.Z`, `git push --delete origin vX.Y.Z`) and re-tag the new merge commit.
- **Upload returned no deployment id:** the Portal may still have the bundle. Re-run only if its
  Deployments list shows no `dexpace-java-sdk-<version>`, or shows it `FAILED`.
- **`FAILED`:** nothing was published. Read `errors`, fix, and re-run or re-tag as above. Keep the
  deployment if Sonatype support may need it; otherwise drop it.
- **Polling error or timeout:** not a failed release. Check the logged deployment id in the Portal,
  and never re-upload a version that has reached `PUBLISHING`.
- **Rehearsal left in `VALIDATED`** (e.g. the drop failed): drop it in the Portal.
- **Defect after `PUBLISHED`:** the release cannot be changed or removed; bump and release again.

## Rehearsal

Dispatch the workflow on `main` (`gh workflow run release.yml --ref main`); another maintainer
approves it after the dispatch checks below. It builds and signs exactly as a release does, with
the stored secrets, uploads with `USER_MANAGED`, waits for `VALIDATED`, and drops the deployment:
this proves the credentials, namespace rights, signatures, and bundle layout without publishing.
The version on `main` must not already be on Central, so rehearse before the first release or
between a release pull request's merge and its tag.

## Operator checklist

Before the first release: the [required controls](#required-controls) are in place, `release.yml`
is merged, a rehearsal ended "validated and dropped", and the [release gates](#release-gates) that
can be checked in advance hold. Then, for each release:

1. On a branch from `origin/main`, set `version` in `gradle.properties` and update every other copy
   of the old version that `git grep -nF '<old version>'` finds (`README.md`, `CLAUDE.md`, and the
   unpublished `sdk-example` / `sdk-shrink-test` build scripts until #437); historical design notes
   stay as they are. The README's "Published to Maven Central" holds only from the first release.
2. Open the release pull request, get it approved, and merge it. Confirm `ci.yml` succeeded on the
   merge commit; if a later merge to `main` cancelled that run, re-run it first.
3. Tag that exact commit (a maintainer on the tag ruleset's bypass list):

   ```bash
   sha="$(gh pr view <release-pr> --json mergeCommit -q .mergeCommit.oid)"
   git fetch origin
   git merge-base --is-ancestor "$sha" origin/main \
     && git show "${sha}:gradle.properties" | grep -qx 'version=X.Y.Z' \
     && git tag -a vX.Y.Z -m "Release X.Y.Z" "$sha" && git push origin vX.Y.Z
   ```

4. A second maintainer runs the approver checks below and approves the `release` deployment only
   if all hold; otherwise they reject it and the tag is deleted.
5. Watch the run until `PUBLISHED`, then confirm the artifacts under
   `https://repo1.maven.org/maven2/org/dexpace/` (syncing can lag).
6. `gh release create vX.Y.Z --verify-tag --generate-notes`.

Approver checks, where `<run-id>` ends the run's URL and `<sha>` is the commit the run builds. For
a tag run they must print, in order: `.github/workflows/release.yml`, `push`, `vX.Y.Z`, `<sha>`; the
release pull request's number; `APPROVED`, `<sha>`; `success`; and only commits that are merge
commits of approved pull requests (omit `<prev-tag>..` for the first release):

```bash
gh api repos/dexpace/java-sdk/actions/runs/<run-id> -q '.path, .event, .head_branch, .head_sha'
gh api repos/dexpace/java-sdk/commits/<sha>/pulls -q '.[] | select(.merged_at) | .number'
gh pr view <number> --json reviewDecision,mergeCommit -q '.reviewDecision, .mergeCommit.oid'
gh run list --workflow ci.yml --branch main --event push --commit <sha> --json conclusion -q '.[0].conclusion'
git fetch origin --tags && git log --format=%H <prev-tag>..<sha> -- .github/workflows/release.yml
```

For a rehearsal, the first command prints `.github/workflows/release.yml`, `workflow_dispatch`,
`main`, and the last check must hold; the pull request and CI checks do not apply.

## References

Sonatype: [Publisher API](https://central.sonatype.org/publish/publish-portal-api/) ·
[bundle upload](https://central.sonatype.org/publish/publish-portal-upload/) ·
[requirements](https://central.sonatype.org/publish/requirements/) ·
[immutability](https://central.sonatype.org/publish/requirements/immutability/) ·
[keyservers](https://central.sonatype.org/publish/requirements/gpg/) ·
[namespace verification](https://central.sonatype.org/register/namespace/) ·
[user tokens](https://central.sonatype.org/publish/generate-portal-token/) ·
[OSSRH Staging API](https://central.sonatype.org/publish/publish-portal-ossrh-staging-api/) ·
[OSSRH end of life](https://central.sonatype.org/pages/ossrh-eol/).

GitHub:
[managing environments](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments) ·
[deployments and environments](https://docs.github.com/en/actions/reference/workflows-and-actions/deployments-and-environments) ·
[reviewing deployments](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/review-deployments) ·
[rules for rulesets](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/available-rules-for-rulesets) ·
[concurrency](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/control-workflow-concurrency) ·
[secure use (SHA pinning)](https://docs.github.com/en/actions/reference/security/secure-use).
