# Releasing

Releases are published by GitHub Actions with [npm trusted publishing](https://docs.npmjs.com/trusted-publishers) and [staged publishing](https://docs.npmjs.com/staged-publishing). There is no npm token, every version carries a provenance attestation, and nothing goes live without a maintainer's approval with 2FA.

## First release only

npm can only attach a trusted publisher to a package that exists. Staging a new package once creates it with an empty placeholder version (`0.0.0-stage`).

1. On your machine, in a clean checkout of `main`, while `package.json` still has a version **below** the first release:
   ```sh
   npm login
   npx npm@11 stage publish
   ```
   npm does not document whether a rejected version number can be used again. That is why this step must not use the number of the first release.
   The name is taken from now on. Do not approve this version: it was built on a laptop and has no provenance. **Do not reject it yet either.** As long as it is the only version, rejecting it removes the whole package, and npm blocks the name for 24 hours.
2. On the day of the first release, open the settings of the package on npmjs.com, section **Trusted Publisher**, choose **GitHub Actions** and enter:
   - Organization or user: `XDcobra`
   - Repository: `react-native-persistent-alarm`
   - Workflow filename: `publish.yml`
   - Environment name: `npm`
   - Allowed actions: only `npm stage publish`
3. Make the first release as described below **and approve it within 2 days**. A new trusted publisher expires when nothing was published with it by then. Do not rename or move the repository in the meantime.
4. Only when the first release is live, open **Staged Packages** and **reject** the version from your machine.
5. After that, set **Publishing access** to "Require two-factor authentication and disallow tokens".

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
5. Check the result: `npm view react-native-persistent-alarm dist.attestations` shows the provenance, and the package page has a green check mark next to the version.
