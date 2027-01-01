#!/usr/bin/env bash
# Run as the owner on your own trusted machine. Never run from CI.
set -euo pipefail
umask 077
repo=abukaiser/AKAcam
for cmd in gh keytool openssl base64; do
  command -v "$cmd" >/dev/null || { echo "Missing required command: $cmd" >&2; exit 1; }
done
gh auth status
existing=$(gh secret list --repo "$repo")
if printf '%s\n' "$existing" | grep -Eq '^AKACAM_(KEYSTORE_BASE64|KEYSTORE_PASSWORD|CERT_SHA256)[[:space:]]'; then
  echo "Signing secrets already exist. Stop: do not replace the permanent key. If setup was interrupted, use your original key and finish the missing secrets manually." >&2
  exit 1
fi
backup="$HOME/.akacam-signing"
mkdir -p "$backup"
chmod 700 "$backup"
key="$backup/akacam-release.p12"
if [[ -e "$key" ]]; then
  echo "Existing local key found. To avoid accidental replacement, follow the manual setup using that key." >&2
  exit 1
fi
read -r -s -p 'Enter a strong signing-key password (save it to your password manager first): ' PASS </dev/tty
echo
read -r -s -p 'Confirm password: ' CONFIRM </dev/tty
echo
if [[ "${#PASS}" -lt 16 || "$PASS" != "$CONFIRM" ]]; then
  echo "Passwords must match and be at least 16 characters." >&2
  exit 1
fi
unset CONFIRM
export AKACAM_SETUP_PASSWORD="$PASS"
trap 'unset PASS AKACAM_SETUP_PASSWORD' EXIT
keytool -genkeypair -storetype PKCS12 -keystore "$key" -alias akacam -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=AKAcam, O=AKAcam" -storepass:env AKACAM_SETUP_PASSWORD
chmod 600 "$key"
fingerprint=$(keytool -exportcert -storetype PKCS12 -keystore "$key" -alias akacam -storepass:env AKACAM_SETUP_PASSWORD | openssl dgst -sha256 -r | cut -d' ' -f1)
[[ "$fingerprint" =~ ^[a-f0-9]{64}$ ]]
echo "Encrypted key backup created at: $key"
echo "Keep it in secure offline storage, and keep the password separately. If using a Codespace, download the encrypted key before deleting the Codespace."
read -r -p 'Upload the signing key and password to GitHub Actions Secrets for abukaiser/AKAcam? Type YES: ' answer </dev/tty
[[ "$answer" == YES ]] || { echo "No secrets uploaded. Keep the original key and follow the manual instructions."; exit 0; }
base64 < "$key" | tr -d '\r\n' | gh secret set AKACAM_KEYSTORE_BASE64 --repo "$repo"
printf '%s' "$PASS" | gh secret set AKACAM_KEYSTORE_PASSWORD --repo "$repo"
printf '%s' "$fingerprint" | gh secret set AKACAM_CERT_SHA256 --repo "$repo"
echo "Signing secrets configured. Run Android APK on the main branch from GitHub Actions."
