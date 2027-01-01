[Русский](README_RU.md)

# Golos for F-Droid

The main F-Droid repository receives the **Parakeet edition only**, with
application ID `io.github.kosatchev.golos`. It is a distinct fork identity from
Audio Recorder and installs separately from ordinary Golos GitHub APKs. Its
private library is separate; there is no automatic migration between these
installations. The source namespace and upstream attribution stay unchanged.

F-Droid builds an unsigned APK and signs it with its own key. Do not send the
developer's key. Ordinary Golos releases keep their existing package and key.

## Inputs and signing-free build

- [Recipe](metadata/io.github.kosatchev.golos.yml): public `v3.0.0`, source SHA
  `6b21984c8076c9a73cccba964392f47118d5ff5a`, versionCode 958.
- JDK 21, Gradle 9.9.3, AGP 9.5.3, SDK 37.1, build-tools 36.0.0,
  NDK 28.2.13676358 and CMake 3.22.1. Native libraries compile from vendored
  sources; the release includes all four supported ABIs.
- New sources support `-Pfdroid=true -PunsignedRelease=true`; this selects only
  Parakeet release, its distinct ID and matching recording shortcut. Unsigned
  mode does not load developer signing properties or environment values.
- The existing 3.0.0 tag predates these switches. Its recipe overrides the public
  `app.applicationId`, fixes the static shortcut, removes the extra signing
  preflight and disables AGP dependency metadata. F-Droid removes signing
  assignments. After selecting a new tag with the switches, remove the three
  `build.gradle.kts` compatibility edits and `app.applicationId` override.
- The settings edit disables Foojay automatic JDK downloads. The disposable
  F-Droid build server installs Debian OpenJDK 21 explicitly. Never run the
  recipe's `sudo` commands on a shared development host.

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle -Pfdroid=true -PunsignedRelease=true :app:assembleParakeetRelease
```

Unsigned output: `app/build/outputs/apk/parakeet/release/app-parakeet-release-unsigned.apk`.
See [build instructions](../../docs/BUILDING.md) for installed tools and memory
limits. Shared-host tools must already exist; the preparation does not upgrade them.

## Dependencies, model and artwork

The app is Apache-2.0 and retains Audio Recorder / Dmytro Ponomarenko attribution.
[The license manifest](../../licenses/manifest.json) records Maven coordinates,
licenses, source links and retained notice hashes. Build/test tooling is separated
from runtime scope. See [third-party notices](../../THIRD_PARTY_NOTICES.md).

The CPU and ARM64 Vulkan runtimes are compiled from the pinned
`third_party/transcribe.cpp`, ggml, Vulkan and SPIR-V sources. Their provenance
and local changes are retained; no prebuilt JNI library is exempted from scanning.

Parakeet Ultra Q8_0 is bundled model data, not an executable. The prebuild step
downloads its public pinned revision and verifies size and SHA-256 before source
scanning. Gradle reuses that verified file. There is no model download at runtime
and the main manifest does not request Internet access.

| Input | Provenance |
| --- | --- |
| Model | [handy-computer/parakeet-ultra-gguf](https://huggingface.co/handy-computer/parakeet-ultra-gguf/tree/a1539be1b849ea7463b88343e5277b373d0c4ea9) |
| Revision | `a1539be1b849ea7463b88343e5277b373d0c4ea9` |
| File | `parakeet-ultra-Q8_0.gguf`, 740363168 bytes |
| SHA-256 | `007a59761e9258779f189df396b50d12b83bb5b79e66df4b955c230d2f2a0a59` |
| License | CC BY 4.0; full text and attribution in APK assets |
| Source model | [Moondream Parakeet Ultra](https://huggingface.co/moondream/Parakeet-Ultra), based on NVIDIA Parakeet TDT 0.6B v3 |
| Conversion/runtime source | [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp), upstream revision `cfa237c2551a4b2d3a56ff8fe5461e3c67c51772` |

No `scanignore` or `scandelete` is needed for the model. Reviewers still decide
whether all model/source inputs satisfy current inclusion requirements.

Listings are in `fastlane/metadata/android/{en-US,ru-RU}/`. The icon is a PNG
export of `docs/images/golos.svg`; screenshots are unchanged copies of the
approved `player.png`, `library.png` and `editor.png`. They show English UI and
LibriVox sample recordings; attribution is included in both descriptions.

## Copy into fdroiddata and verify

Fork and clone [fdroiddata](https://gitlab.com/fdroid/fdroiddata). The commands
below assume that checkout is the sibling `../fdroiddata`.

The pinned old tag does not contain these complete listing assets, and its
descriptions still describe interchangeable GitHub model APKs. Therefore copy
the prepared EN/RU metadata into fdroiddata for this source revision:

```sh
cp tools/fdroid/metadata/io.github.kosatchev.golos.yml ../fdroiddata/metadata/
for locale in en-US ru-RU; do
    source_dir="fastlane/metadata/android/$locale"
    target_dir="../fdroiddata/metadata/io.github.kosatchev.golos/$locale"
    mkdir -p "$target_dir/images"
    cp "$source_dir/title.txt" "$source_dir/short_description.txt" "$source_dir/full_description.txt" "$target_dir/"
    cp -a "$source_dir/changelogs" "$target_dir/"
    cp "$source_dir/images/icon.png" "$target_dir/images/"
    cp -a "$source_dir/images/phoneScreenshots" "$target_dir/images/"
done
```

After selecting a new public tag containing these listings, rely on upstream
Fastlane discovery and remove the external locale copies to avoid overrides.
Do not submit ignored local artwork or legacy upstream listings.

```sh
cd ../fdroiddata
fdroid lint --format io.github.kosatchev.golos
fdroid checkupdates --allow-dirty io.github.kosatchev.golos
fdroid build --server --test --scan-binary io.github.kosatchev.golos:958
```

`--server` requires a configured disposable F-Droid VM; a local Gradle build
does not verify its Debian/toolchain provisioning. Without a server, `fdroid
build --test --scan-binary ...` can check a correctly configured local checkout.
The VM `sudo` section is not a local setup script.

Submit the reviewed recipe as a merge request to fdroiddata. Follow the
[submission guide](https://f-droid.org/en/docs/Submitting_to_F-Droid_Quick_Start_Guide/)
and [inclusion policy](https://f-droid.org/en/docs/Inclusion_Policy/): maintainers
check unique fork identity, licenses, source availability, buildability and
public maturity (normally at least six months of active public development, with the
documented exceptions). Git author dates alone do not establish public maturity.

Preparing or pushing this repository does not submit the app or start an
official F-Droid build. GitHub CI/Release retain their own build/signing flow.
