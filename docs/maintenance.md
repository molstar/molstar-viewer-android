# Maintenance and releases

## Upstream Mol* updates

The vendored version is recorded in `app/src/main/assets/viewer/vendor/molstar/VERSION`. Replace it with:

```bash
bash scripts/sync-molstar-assets.sh <version>
bash scripts/verify.sh
```

The synchronization script downloads the npm release, replaces the complete prebuilt Viewer runtime, records provenance, and regenerates checksums. Do not edit vendored files by hand.

When upgrading Mol*, check `Viewer.create`, `viewer.loadFiles`, the default and dark stylesheets, the `plugin.dataFormats.extensions` registry and the `plugin.events.log` subscription. The emulator opens a PDB without a filename suffix to exercise MIME recovery.

The Android launcher uses the [Mol* asterisk](https://molstar.org/) with the [official mark geometry](https://github.com/molstar/molstar/blob/master/apps/struct-viewer/src/favicon.svg) and [blue PWA styling](https://github.com/molstar/molstar/blob/master/data/pwa/logo-144.png).

## Automation

| Workflow | Trigger | Result |
|---|---|---|
| `ci.yml` | push, pull request, manual | candidate debug artifact and emulator smoke evidence |
| `molstar-update.yml` | weekly, manual | emulator-verified upstream runtime pushed to `main` |
| `promote.yml` | manual | signed stable GitHub Release |

Workflow YAML remains thin; build, update, signing, and publication logic lives in repository scripts so it can also run locally.

Useful entry points:

```bash
bash scripts/ci/build-channel.sh candidate debug
bash scripts/ci/emulator-smoke.sh candidate debug
bash scripts/automation/prepare-molstar-update.sh latest
bash scripts/ci/simulate-actions.sh
bash scripts/release/prepare-release.sh
```

`emulator-smoke.sh` runs the same adb gate as the device scripts against any attached
emulator or device. CI runs a headless API 36 emulator with `-gpu swiftshader`.
On API 36 and 37 emulators the script temporarily selects ANGLE for the tested package
and restores the previous driver settings on exit. The default GLES translator
can leave the viewport blank even after the Viewer reports a successful file load.
Use `EMULATOR_ANGLE=0` to reproduce the default driver behavior.

The gate checks Android file associations, `ready`, file completion through a
package-scoped `VIEW` intent, Viewer errors and WebGL framebuffer failures.
Inspect `associations.txt` for chooser results and `screenshot.png` alongside
`logcat-app.txt` when diagnosing a failure. A stable release still requires
approval on a physical device.

A changed candidate tree or a concurrent push to main stops publication. Rerun the update on the new base to verify the combined changes.

Automated upstream preparation is restricted to `app/src/main/assets/viewer/vendor/molstar/**`.

The update workflow builds a signed candidate, runs the emulator gate against it, and only
then pushes the new runtime to `main`. There is no update branch and no pull request, so the
workflow holds no pull request permission. The gate has to run inside that workflow rather
than in `ci.yml`, because a push made with `GITHUB_TOKEN` does not start another workflow.

This makes the gate load-bearing: it is the only check between an upstream release and
`main`. Removing it, or letting it pass without asserting the Viewer events, would leave
unattended updates unverified. `scripts/verify-automation-contract.mjs` therefore requires
the update workflow to invoke `scripts/ci/emulator-smoke.sh`.

### Unattended safeguards

- **Pinned actions** — every `uses:` is a commit SHA with the release tag as a comment; the contract check rejects tags.
- **Updating a pin** — `gh api repos/<owner>/<action>/commits/<tag> --jq .sha`, then replace the SHA and the comment.
- **Signing key** — read only by the build step and deleted when it ends; the third-party emulator action never sees it.
- **Failures** — `notify` opens one `automation-failure` issue and comments on it for later failures; close it once a run succeeds.
- **Schedule** — `notify` re-enables the workflow on each scheduled run, as GitHub disables schedules after 60 days without activity; best effort, so check the Actions tab if weekly runs stop.

## Signing and stable releases

Stable Android updates require the same application ID and long-lived signing identity. Candidate builds use a separate application ID so they can be installed beside stable.

Configure repository signing secrets from a trusted workstation with:

```bash
bash scripts/release/configure-github-signing.sh
```

The helper manages the permanent keystore outside the repository and configures the encrypted GitHub secrets expected by the workflows.

Secrets cannot be read back: keep an encrypted offline copy of the keystore and its passwords. Losing either forces every user to reinstall.

Stable promotion is manual. The workflow accepts only the full commit SHA currently at `main`, and that exact commit must first be installed and approved on a real Android device.

```bash
gh workflow run promote.yml \
  --repo "$(gh repo view --json nameWithOwner --jq .nameWithOwner)" \
  -f approved_commit="$(git rev-parse HEAD)"
```

Release outputs include the signed APK, artifact and release manifests, release notes, checksums, and signing-certificate identity.
