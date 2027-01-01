# Contributing to ForgeAI

Thanks for helping improve Forge. Keep changes focused and explain how they affect Android permissions, data sent to Gemini, and command execution.

## Before you start

- Use JDK 17 and Android SDK Platform 35.
- Read the root README and the setup document for any integration you change.
- Open an issue first for large changes to app identity, permissions, tool execution, or network access.
- Do not add real API keys, passwords, SSH keys, pairing tokens, release keystores, or user data to commits.

## Development flow

1. Fork the repository and create a topic branch.
2. Make a focused change and keep the existing `applicationId` stable unless a migration is explicitly planned.
3. Build the Android app with `./gradlew :app:assembleDebug`.
4. Describe behavior changes, manual verification, and any limitations in the pull request.

The repository does not yet have an automated device test suite. A successful Gradle build does not prove that microphone, permissions, Gemini connectivity, Termux, SSH, or desktop portals work on every device.

## Security and UX expectations

- Ask for only the permissions required for a feature and explain the user-visible purpose.
- Do not bypass Android, Termux, SSH, or Ubuntu consent controls.
- Keep secrets out of logs and error messages. Store credentials only through the established encrypted preference or OS credential paths.
- Show the exact command and working directory before execution and preserve confirmation and cancellation behavior.
- Bound network, shell, and file operations; return clear failures instead of claiming success.
- Do not silently broaden command access, network exposure, or file access.

## Pull requests

Include a concise summary, the user-visible change, build result, device/OS checked, and any permissions or setup steps. Use screenshots only when they contain no personal or secret information.
