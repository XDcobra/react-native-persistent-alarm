# Releasing

Releases are published by GitHub Actions with [npm trusted publishing](https://docs.npmjs.com/trusted-publishers) and [staged publishing](https://docs.npmjs.com/staged-publishing). There is no npm token, every version carries a provenance attestation, and nothing goes live without a maintainer's approval with 2FA.

## First release only

npm can only attach a trusted publisher to a package that exists. Staging a new package once creates it with an empty placeholder version (`0.0.0-stage`).

1. Create the public GitHub repository `XDcobra/react-native-persistent-alarm` and push `main`. Provenance requires a public repository.
2. On your machine, in a clean checkout of `main`:
   ```sh
   npm login
   npm stage publish
   ```
3. On npmjs.com, open **Staged Packages** and **reject** this version. It was built on a laptop and has no provenance.
4. Open the settings of the package, section **Trusted Publisher**, choose **GitHub Actions** and enter:
   - Organization or user: `XDcobra`
   - Repository: `react-native-persistent-alarm`
   - Workflow filename: `publish.yml`
   - Allowed actions: only `npm stage publish`
5. Within 2 days, make the first release as described below. A new trusted publisher expires if it is not used in that time.
6. After that, set **Publishing access** to require 2FA and disallow tokens.

## Every release

1. Move the entries under `Unreleased` in `CHANGELOG.md` to the new version and set the same version in `package.json`.
2. Commit, tag and push:
   ```sh
   git commit -am "chore: release 1.0.0"
   git tag v1.0.0
   git push origin main v1.0.0
   ```
3. The `Publish` workflow runs all checks, stages the version on npm and creates the GitHub release.
4. On npmjs.com, open **Staged Packages**, check the version and approve it with 2FA.
5. Check the result: `npm view react-native-persistent-alarm dist.attestations`
