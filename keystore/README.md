# Signing material (not in version control)

This directory holds the **release keystore** and its password file. Both are
excluded by `.gitignore` — do not commit them, do not paste them into issues.

Files expected at build time:

```
keystore/
├── trident-release.jks          # the keystore itself
└── keystore.properties          # storeFile / storePassword / keyAlias / keyPassword
```

`app/build.gradle.kts` reads `keystore.properties` if it exists and configures
the `release` signing config; when the file is absent the release build is
simply unsigned, so a fresh clone can still build and test debug variants.

## Creating your own release key

```bash
keytool -genkeypair -v \
  -keystore keystore/trident-release.jks \
  -alias trident \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -dname "CN=TRIDENT Measurement, OU=Field Ops, O=TRIDENT, L=Xian, ST=Shaanxi, C=CN"
```

Then copy `keystore.properties.example` to `keystore.properties` and fill in
the values. Keep an offline backup of the keystore: losing it means no future
upgrade can carry the same signature.

The release key of the published builds uses APK Signature Scheme v3 only
(`enableV1Signing = false`, `enableV3Signing = true`). v1/v2 are deliberately
off: `minSdk` is 28 and all supported devices accept v3.
