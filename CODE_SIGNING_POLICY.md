# Code signing policy

Free code signing provided by [SignPath.io](https://about.signpath.io/), certificate by
[SignPath Foundation](https://signpath.org/).

> Status: application to SignPath Foundation pending. Until it is approved, Windows installers are
> unsigned and Windows SmartScreen warns before running them.

## What is signed

Only the Windows installer (`ReChord-<version>-windows-x64-setup.exe`) built by
[`.github/workflows/desktop-windows-release.yml`](.github/workflows/desktop-windows-release.yml) on
GitHub Actions from this repository's source. Nothing built on a personal machine is signed.

## Team roles

| Role | Members |
|---|---|
| Committers and reviewers | [Chips07](https://github.com/Chips07) |
| Approvers | [Chips07](https://github.com/Chips07) |

Every member uses multi-factor authentication on GitHub and on SignPath. Each signing request is
approved by an approver before the certificate is used.

## Privacy policy

This program will not transfer any information to other networked systems unless specifically
requested by the user or the person installing or operating it.

The app connects to the music services the user chooses (for example YouTube Music and, when signed
in, Last.fm) and checks ReChord's GitHub releases for updates.
