# Releasing ForgeAI

GitHub Actions builds the debug APK on pushes and pull requests. A signed APK and a versioned ZIP of the Ubuntu desktop agent are attached to a GitHub Release when a `v*` tag is pushed. The APK, agent ZIP, and SHA-256 checksum files are release assets; generated binaries are not committed to Git. Configure signing secrets before creating a release tag.

## Create and protect the signing key

Create a release keystore once and store at least two secure backups. Losing it prevents future APKs from updating existing installations. Never commit the keystore or print its passwords in logs.

```sh
keytool -genkeypair -v -keystore forgeai-release.jks -alias forgeai -keyalg RSA -keysize 4096 -validity 10000
```

Convert the keystore to one Base64 line and add the following repository **Actions secrets** in GitHub (**Settings → Secrets and variables → Actions**):

- `ANDROID_KEYSTORE_BASE64`: Base64 encoding of the keystore file.
- `ANDROID_KEYSTORE_PASSWORD`: store password.
- `ANDROID_KEY_ALIAS`: `forgeai` (or the alias you chose).
- `ANDROID_KEY_PASSWORD`: key password.

Linux example:

```sh
base64 -w 0 forgeai-release.jks
```

The Base64 output is still a private signing key. Paste it only into the GitHub secret form and never into chat, an issue, or a commit.

## Publish a release

1. Update `versionName` and increment `versionCode` in `app/build.gradle.kts`.
2. Update `CHANGELOG.md` and confirm the license and third-party notices are ready.
3. Push the commit to the GitHub repository and wait for the Android build workflow to pass.
4. Create and push a tag that matches the app version, for example `v1.5`:

   ```sh
   git tag v1.5
   git push origin v1.5
   ```

5. The release workflow builds a signed APK, packages the tracked `linux-desktop-agent/` source as a versioned ZIP, calculates SHA-256 checksums for both, and creates a GitHub Release containing all four assets.

If the tag already exists and its Release page has only GitHub's automatic source archives, add all four signing secrets first. Then open **Actions → Signed Android release → Run workflow**, select the `main` branch, enter the existing tag (for example `v1.5`), and run it. The workflow uploads the generated assets to the existing Release.

Keep using the same signing key for all updates. The first release signed with a new key cannot be installed as an in-place update over a debug APK or an APK signed with another key; Android will require the old app to be removed first. Removing an app can remove its local data, so export anything important before switching signing keys.
