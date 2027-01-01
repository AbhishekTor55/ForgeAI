# Security policy

Forge can handle microphone and camera input, API credentials, accessibility actions, shell commands, SSH, and desktop control. Please report security issues privately and do not publish exploit details or real credentials in a public issue.

When GitHub private vulnerability reporting is enabled for the repository, use **Security → Report a vulnerability**. Otherwise, contact the repository owner through the private contact method on their GitHub profile. Include the affected version, impact, and safe reproduction details. Redact API keys, tokens, hostnames, IP addresses, and personal data.

Only the latest public release is intended to receive fixes. This policy may change as the project gains maintainers.

## If a secret was exposed

Revoke or rotate the credential with its provider immediately. Removing it in a later commit does not remove it from Git history or existing clones. Contact the repository owner privately so the exposure can be handled.
