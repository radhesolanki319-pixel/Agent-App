# Agent App (com.termai)

A minimal Android terminal app with a real Termux-compatible (bionic)
environment inside, so CLI agents such as Claude Code and Antigravity can
later be installed and run in it — the same way they run in Termux.

Build 1 scope: the app extracts its embedded bootstrap on first launch and
opens a working bash terminal. Nothing more, yet.

## Facts of the build

- **Package `com.termai`** — exactly the same length as `com.termux`, which
  is required for the binary-safe bootstrap path rewrite below.
- **targetSdk 28** — Android 10+ (targetSdk 29+) forbids executing binaries
  from the app's private data dir; a Termux-style environment needs 28.
- **Bootstrap**: official Termux `bootstrap-2025.03.28-r1+apt-android-7`
  (aarch64, sha256-pinned in `scripts/customize-bootstrap.sh`). CI rewrites
  every compiled-in `com.termux` path to `com.termai` and enforces hard
  gates: pristine entry count 3,490, zero files retaining the old string,
  file count unchanged, `bin/bash` RUNPATH pointing at the new prefix.
- **dpkg fix baked in from day one**: upstream .deb payloads contain
  literal `/data/data/com.termux/...` paths that stock dpkg extracts
  verbatim, which fails inside any other app's sandbox. `bin/dpkg` in the
  custom bootstrap is therefore a wrapper (stock binary kept as
  `bin/dpkg-real`) that rewrites each .deb before dpkg sees it, with a
  restore guard (`profile.d` + dpkg.cfg post-invoke) and a dpkg hold
  against self-upgrade clobbering. See `ci/bootstrap-extras/`.
- **Terminal**: official termux-app v0.119.0-beta.3 `terminal-emulator` and
  `terminal-view` library modules, vendored unmodified (build files
  modernized for AGP 8.x). All app-level code is new and minimal.
- **Signing**: every build is signed with the committed keystore
  `keystore/agent-debug.keystore` (alias `androiddebugkey`), so updates
  always share one signer.
- **Toolchain**: AGP 8.5.2, Gradle 8.7, JDK 17, compileSdk 34, minSdk 24,
  arm64-v8a only. Built by GitHub Actions (see
  `.github/workflows/build.yml`; the same content is kept at
  `ci/build.yml.txt`).

## Layout

- `app/` — the Android app (MainActivity + BootstrapInstaller)
- `terminal-emulator/`, `terminal-view/` — vendored official libraries
- `scripts/customize-bootstrap.sh` — bootstrap download/rewrite/gates
- `ci/bootstrap-extras/` — files baked into the custom bootstrap
- `keystore/` — committed signing keystore
