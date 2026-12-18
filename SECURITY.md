# Security policy

## Report a vulnerability privately

The security contact is James Maes, the [KofTwentyTwo maintainer](https://git.kof22.com/KofTwentyTwo/standards/src/branch/main/MAINTAINERS.md). Use [private vulnerability reporting](https://github.com/QRun-IO/qbit-quick-search/security/advisories/new) if enabled on the mirror. Otherwise email **security@qrun.io** with the subject `[security] qbit-quick-search`. Keep reports out of public issues, discussions and pull requests. Request an encryption key before transmitting sensitive material.

Include the affected search operation, the expected access, the observed result category and synthetic record identifiers. Exclude customer documents, queries containing private text, index dumps, credentials and search logs.

## Response times

The [KofTwentyTwo security program](https://git.kof22.com/KofTwentyTwo/standards/src/branch/main/policies/security-program.md) calls for acknowledgment within 7 days and an initial assessment within 14 days. Target remediation within 7 days for critical issues, 30 days for high severity, 90 days for medium severity and the next release for low severity. Coordinate disclosure with the maintainer when a fix ships or within 90 days of the report, whichever comes first. Active exploitation can require earlier disclosure.

## Supported versions

Report issues against the latest published version or the current development branch. For older versions, include the exact artifact and platform versions so the maintainer can assess exposure and the upgrade path. Confirm any backport requirements with the maintainer.
