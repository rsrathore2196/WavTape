# WavTape Security Policy

WavTape takes the security and privacy of its users seriously. This policy explains which parts of WavTape are covered, how to report a vulnerability responsibly, and what security researchers can expect from the maintainers.

## Supported versions

Security fixes are provided for the latest stable release of WavTape. Please update to the latest stable version before reporting an issue, where possible.

| Version | Security support |
|---|---|
| Latest stable release | Supported |
| Earlier stable releases | Not supported; upgrade to the latest release |
| Beta, preview, and development builds | Best effort |

Reports affecting older versions are still welcome, particularly when the issue also affects the latest stable release. Security fixes are not guaranteed to be backported.

## Reporting a vulnerability

**Do not report security vulnerabilities through public GitHub issues, discussions, pull requests, social media, or public community channels.** Public disclosure before a fix is available can put users at risk.

Please submit a private report through the **Security** tab of the relevant official WavTape GitHub repository using **Report a vulnerability**, when that option is available. If private vulnerability reporting is not enabled, contact the maintainers privately through a contact method published on an official WavTape property. Do not post exploit details publicly to request a contact.

Include as much of the following information as you safely can:

- A clear description of the vulnerability and its potential security impact.
- The affected component: Android app, WavTape Jam client or service, official website, integration, or build/release process.
- The WavTape version, build, affected backend or website endpoint, and relevant device/Android version, where applicable.
- Reproduction steps and a minimal proof of concept, preferably using accounts and data you control.
- Any relevant sanitized logs, screenshots, or network traces. Remove passwords, API keys, access tokens, session cookies, personal information, and other secrets before sharing.
- Any suggested mitigation or fix, if known.

Please do not include real users' personal data, credentials, or live secret values in a report. Do not continue testing after you have confirmed that an issue may expose another person's data or affect service availability; report what you observed and allow the maintainers to investigate.

## Response and disclosure

WavTape is maintained as an independent, community-driven project. The maintainers aim to:

- Acknowledge a valid report within **7 calendar days**.
- Provide an initial assessment within **14 calendar days**.
- Keep the reporter informed about triage and remediation when reasonably possible.
- Coordinate a disclosure timeline with the reporter after the issue has been understood and a fix or mitigation is available.

These are target timeframes, not guaranteed service-level commitments. Complex issues, limited maintainer availability, or dependency on third-party providers may affect the timeline.

With the reporter's permission, we may acknowledge their contribution in a release note or security advisory. We will respect requests to remain anonymous. WavTape does not promise a monetary reward for vulnerability reports.

## Scope

The following WavTape-controlled components are in scope when they are part of an official release or service operated by the WavTape maintainers:

- **WavTape for Android:** the official application and release builds, including security-relevant handling of account connections, authentication tokens, API keys, network requests, local databases and caches, downloaded content, local-file access, imports/exports, and backup/restore functionality.
- **Connected services and credentials:** WavTape's implementation of integrations such as YouTube Music, Spotify, Last.fm, and WavTape AI/Gemini, including how WavTape requests, stores, processes, and transmits credentials, tokens, and user-authorized data.
- **WavTape Jam:** the official Listen Together client and the backend/service operated for WavTape, including room creation and joining, room codes, participant authorization and isolation, synchronization, real-time connections, and service-side application logic.
- **Official website:** the WavTape website at <https://wavtape.pages.dev/> and WavTape-controlled website source code, configuration, and deployment settings.
- **Build and release process:** WavTape-controlled build configuration, CI/CD workflows, signing and release procedures, and official application artifacts published by the project.

A report is in scope when it demonstrates a security weakness in WavTape code, configuration, or a WavTape-operated service. Merely interacting with a third-party provider, or identifying a weakness in that provider's own systems, is not a WavTape vulnerability.

## Out of scope

The following are generally outside this policy:

- Vulnerabilities in third-party services or platforms, including Google, Gemini, YouTube/YouTube Music, Spotify, Last.fm, GitHub, Cloudflare, Vercel, or Upstash, unless the report demonstrates a separate vulnerability in WavTape's own integration or configuration. Report provider-side issues to the relevant provider.
- Forks, unofficial builds, modified APKs, mirrors, third-party distribution channels, or self-hosted/modified WavTape Jam deployments that are not operated by the WavTape maintainers.
- Attacks that require an already-compromised, rooted, or otherwise fully controlled device, or physical access to a device that is already unlocked. A vulnerability that allows an attacker to gain such access on a normally supported device may still be in scope.
- Denial of service caused solely by traffic flooding, load testing, resource exhaustion, or intentional disruption of the public WavTape Jam service. Do not stress-test or attempt to overwhelm production services.
- Automated or high-volume scanning that causes service degradation, spam, or excessive load.
- Social engineering, phishing, impersonation, or attacks against users, maintainers, or third-party services.
- Outdated dependency reports without a demonstrated, exploitable impact on WavTape.
- Bugs that do not create a security impact, feature requests, general support questions, and ordinary service outages or provider rate limits.

The out-of-scope list does not exclude a demonstrable vulnerability in WavTape itself merely because it involves an integration or dependency.

## Safe harbor

WavTape supports good-faith security research carried out in accordance with this policy. For testing to qualify:

- Test only official WavTape assets and accounts, devices, and data that you own or are explicitly authorized to use.
- Make a reasonable effort to avoid accessing, modifying, deleting, or exposing another person's data.
- Do not disrupt services, degrade availability, conduct load tests, or perform destructive testing.
- Do not use a vulnerability to access data beyond what is necessary to verify the issue. Stop testing and report the finding as soon as another user's data or service integrity may be affected.
- Keep vulnerability details confidential while the maintainers investigate and work toward a coordinated disclosure.

When research is conducted in good faith and follows this policy, the WavTape maintainers will not initiate or support legal action against the researcher for that research. This safe harbor applies only to actions within the maintainers' authority and does not authorize violations of third-party policies or applicable law.

Thank you for helping keep WavTape and its users safe.
