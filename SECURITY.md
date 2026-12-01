# Security Policy

## Security Posture

Millibar is designed as a 100% on-device Android application with:
* Zero backend infrastructure and zero telemetry
* Zero location or storage runtime permissions (`INTERNET` and `ACCESS_NETWORK_STATE` only)
* Cleartext HTTP disabled (`android:usesCleartextTraffic="false"`)
* Android Cloud Auto-Backup and device-to-device extraction disabled (`android:allowBackup="false"`)
* Optional personal API keys encrypted in hardware-backed Android Keystore (`AES-256-GCM`), sent exclusively via HTTP headers, and excluded from OkHttp disk caching (`Cache-Control: no-store`)
* Manual backups encrypted with `PBKDF2-HMAC-SHA256` (210,000 iterations) + `AES-256-GCM` (`MBAR1` envelope)
* External XML feeds parsed with XXE-hardened streaming SAX parsers

For full cryptographic and threat-model details, see [`docs/SECURITY_AND_PRIVACY.md`](docs/SECURITY_AND_PRIVACY.md).

---

## Reporting a Vulnerability

If you discover a security vulnerability (such as API key leakage, backup cryptographic weakness, XML/JSON parsing vulnerability, or insecure network behavior):

1. **Do not** disclose it in a public GitHub issue before a fix is available.
2. Use GitHub's **Private Vulnerability Reporting** ("Security → Advisories → Report a vulnerability") once the repository is hosted on GitHub, or contact the repository maintainer privately.
3. Include a clear description, affected file(s), reproduction steps, and potential impact.

Please never commit personal API keys, `.jks`/`.keystore` signing files, or `.mbar` backup files to Git history.
