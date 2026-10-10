# GitHub releases

The [Release workflow](../.github/workflows/release.yml) runs unit tests and lint,
builds signed APKs, verifies the application identity, release certificate,
packaged assets and native ABIs when present, then publishes a GitHub release.
The selected source tag is authoritative. Published releases are never overwritten.

Configure repository Actions secrets `GOLOS_RELEASE_KEYSTORE_BASE64`,
`GOLOS_RELEASE_STORE_PASSWORD`, `GOLOS_RELEASE_KEY_ALIAS` and
`GOLOS_RELEASE_KEY_PASSWORD`. Use the existing Golos PKCS12 signing key.
The public certificate SHA-256 is pinned in the controller and workflow.
Private signing files remain outside Git and are removed after the build.
Local release settings use `.signing/release.properties`; the private
`.signing/` directory is excluded by the repository's `.gitignore`.

Run **Actions → Release → Run workflow** with a version tag, or push that tag.
The controller reads build flavors, SDK and speech-model support from the selected
source. Historical sources can also be selected from `scripts/release-history.json`;
prior releases are pinned to full commit IDs. The current release is identified
by the exact controller/source checkout until it has a tag.

Release artifacts include signed APKs, R8 mappings, signature reports, source ZIP,
build provenance, lint XML reports and SHA256SUMS. Model APKs are preserved
separately under `app/build/outputs/releases/`. Actions retains build artifacts
for 30 days and verification reports for 14 days. Alpha/beta/RC are prereleases.

## Inherited lint findings

This source includes `app/lint-baseline.xml` for 54 inherited upstream findings:
9 notification permission checks, 5 legacy Back overrides, 29 cursor column
checks, 1 PendingIntent flag check and 10 plural-string checks. The baseline
records known findings and does not fix application behavior. It is versioned
with the source and included with release artifacts. New lint errors remain fatal.
