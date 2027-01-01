# ForgeAI to Termux setup

ForgeAI calls the installed Termux app directly through Termux's `RUN_COMMAND` interface. There is no MCP server to start.

## One-time setup

1. Install Termux 0.109 or newer from F-Droid or GitHub. Install Termux add-ons from the same source as Termux.
2. Open Termux and let its initial package setup finish.
3. In Termux, edit `~/.termux/termux.properties` and set:

   ```properties
   allow-external-apps=true
   ```

   Create the `.termux` directory first if it does not exist, then fully close and reopen Termux.
4. In Android Settings, open **Apps → ForgeAI → Permissions → Additional permissions** and allow **Run commands in Termux environment**.
5. In ForgeAI, open **Settings → Termux shell** to check whether Termux is detected and review setup status.

When ForgeAI needs a shell command, it sends the exact script as a quoted argument to Termux's `bash -l -c` through the app-shell runner. On first use it starts in Termux home (`~/`); later calls continue from the last directory returned by a command. It returns stdout, stderr, exit code, current directory, and Termux home without opening a terminal window. ForgeAI displays the exact command and asks for approval before each run. Commands have a 55-second result wait and output is capped before it is sent back to Gemini.

Commands run with Termux's normal app permissions. They do not gain root or Android system access. Termux may need its own storage permission for commands that access shared storage.

The setup follows the official [Termux RUN_COMMAND instructions](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent).
