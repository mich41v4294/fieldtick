# Security Policy

## Supported versions

FieldTick is in early development (0.x releases). Security fixes are made on `main` and included in the next release.

| Version | Supported |
| --- | --- |
| Latest release | Yes |
| Older releases | No |

## Reporting a vulnerability

Please report security vulnerabilities **privately**, not in a public issue, pull request or discussion. The app's "Report on GitHub" buttons open public issue forms and are for ordinary bugs only; for a vulnerability use the private advisory form below instead.

Use GitHub's private vulnerability reporting: open the repository's **Security** tab and choose **Report a vulnerability**
([direct link](https://github.com/mich41v4294/fieldtick/security/advisories/new)). The report is visible only to the
maintainers, and a fix and coordinated disclosure can be prepared in a private advisory.

Please include the affected version, reproduction steps, the potential impact, and relevant logs with personal data and
secrets removed. Do not include passwords, tokens, keystores, private coordinates, or other sensitive information.

You can expect an acknowledgement within a few days. FieldTick is maintained by volunteers, so fix times vary with severity.
We will credit you in the advisory unless you prefer to stay anonymous.

## Scope

FieldTick processes everything on the device and collects no data (see [PRIVACY.md](PRIVACY.md)). Examples of relevant
issues: leaking location or measurement data, insecure storage of the MQTT or other credentials, unauthenticated local
network exposure, unsafe handling of imported files, or build and release pipeline weaknesses. Vulnerabilities in
third-party libraries are best reported upstream; tell us if FieldTick is affected.
