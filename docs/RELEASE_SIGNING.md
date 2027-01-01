# AKAcam permanent release signing

The 0.4.1 preview keeps the same Android package (`com.abukaiser.akacam`) and changes to an owner-controlled PKCS#12 signing key. Keep the same key for every release; increase `versionCode` for new versions.

## One-time owner setup (no Android Studio required)

On a trusted computer with Java JDK 17+ and GitHub CLI installed and authenticated as the repository owner, run the included setup script from the cloned repository:
```bash
bash scripts/setup-release-signing.sh
```
Use a strong unique password from your password manager. The script creates the encrypted private key outside the repository, prompts for its password without displaying it, and uploads the three required secrets directly to GitHub. Keep a secure offline backup of the encrypted key file and keep the password separately in your password manager. **Never commit or share the private key or password, including in chat.** Do not run the script again with a new key once a release has shipped.

Bash is available on macOS/Linux, Git Bash on Windows, or an owner-controlled GitHub Codespace. If using a Codespace, download the encrypted key to secure storage before deleting the Codespace. Authenticate GitHub CLI as the owner (not merely a limited repository token).

## Alternative: add repository secrets manually

1. Generate the key privately:
   ```sh
   keytool -genkeypair -storetype PKCS12 -keystore akacam-release.p12 -alias akacam -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=AKAcam, O=AKAcam"
   ```
   Do this outside the source repository. Use a strong password and keep it securely.
2. Open [Actions secrets](https://github.com/abukaiser/AKAcam/settings/secrets/actions) while signed into the owner account. Add these repository secrets:

| Name | Value |
| --- | --- |
| `AKACAM_KEYSTORE_BASE64` | Base64 encoding of the entire encrypted PKCS#12 file, without line breaks |
| `AKACAM_KEYSTORE_PASSWORD` | The password used when generating the keystore |
| `AKACAM_CERT_SHA256` | SHA-256 fingerprint of the public certificate for alias `akacam` (with or without colons) |

On PowerShell, copy the base64 encoding to your clipboard with `[Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path 'akacam-release.p12'))) | Set-Clipboard`. Paste only into the corresponding secret field, then clear your clipboard. Get the public fingerprint with `keytool -list -v -storetype PKCS12 -keystore akacam-release.p12 -alias akacam` and copy the SHA256 value.

3. Open [Actions](https://github.com/abukaiser/AKAcam/actions), select **Android APK**, and run the workflow on main. A successful run verifies the signature and publishes `AKAcam-release.apk` to [Releases](https://github.com/abukaiser/AKAcam/releases). The signing job deliberately fails if any required secret is missing or the certificate does not match.

## Installing the signed preview

Back up your AKAcam pictures, videos and any important settings. Uninstall earlier debug-signed copies once if Android reports a package conflict. Install the new `AKAcam-release.apk`; test a later signed update in place before wider distribution. Android won't install an APK over an existing app with a different signing certificate. Future release updates should use the same package, signing key and increasing version code. Debug APKs remain CI-only and should not be used for upgrades.

Never put signing material in source, workflow output, release assets, or artifacts. Only the signed APK is published. The public certificate fingerprint can be shared; the private key and password cannot.
