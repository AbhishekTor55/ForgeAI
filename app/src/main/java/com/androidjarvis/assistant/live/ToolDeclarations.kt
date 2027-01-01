package com.androidjarvis.assistant.live

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * Builds Gemini Live functionDeclarations for all 16 screen and direct phone-control tools.
 */
object ToolDeclarations {

    fun buildFunctionDeclarations(): JsonArray {
        return JsonArray().apply {
            add(decl("inspect_screen", "Inspect labeled interactive elements on the current screen."))

            add(
                decl(
                    "tap",
                    "Tap or long-press an element from the latest inspect_screen list.",
                    props = mapOf(
                        "number" to prop("integer", "1-based element number from inspect_screen"),
                        "label" to prop("string", "Exact element label from inspect_screen"),
                        "mode" to prop("string", "tap or long_press", listOf("tap", "long_press")),
                        "user_confirmed" to prop("boolean", "True only after user confirms a risky action")
                    ),
                    required = listOf("number", "label")
                )
            )

            add(
                decl(
                    "type_text",
                    "Type text into an editable field from the latest inspect_screen list.",
                    props = mapOf(
                        "number" to prop("integer", "1-based element number"),
                        "label" to prop("string", "Exact element label"),
                        "text" to prop("string", "Text to type"),
                        "submit" to prop("boolean", "Whether to submit/enter after typing"),
                        "clear_first" to prop("boolean", "Whether to clear existing text first")
                    ),
                    required = listOf("number", "label", "text")
                )
            )

            add(
                decl(
                    "scroll",
                    "Scroll the current screen.",
                    props = mapOf(
                        "direction" to prop("string", "Scroll direction", listOf("down", "up", "left", "right")),
                        "amount" to prop("string", "step or page", listOf("step", "page"))
                    ),
                    required = listOf("direction")
                )
            )

            add(
                decl(
                    "press_key",
                    "Press a global navigation or IME key.",
                    props = mapOf(
                        "key" to prop("string", "Key name", listOf("back", "home", "recents", "notifications", "enter"))
                    ),
                    required = listOf("key")
                )
            )

            add(
                decl(
                    "wait",
                    "Wait briefly for a loading screen to settle and inspect it again.",
                    props = mapOf(
                        "ms" to prop("integer", "Milliseconds to wait (200..2500)")
                    ),
                    required = listOf("ms")
                )
            )

            add(
                decl(
                    "open_app",
                    "Launch an installed app by name.",
                    props = mapOf("app_name" to prop("string", "Display name of the app")),
                    required = listOf("app_name")
                )
            )

            add(
                decl(
                    "open_url",
                    "Open a web URL directly in the browser or target app.",
                    props = mapOf("url" to prop("string", "HTTP or HTTPS URL")),
                    required = listOf("url")
                )
            )

            add(
                decl(
                    "media_control",
                    "Control active media playback.",
                    props = mapOf(
                        "action" to prop(
                            "string",
                            "Media action",
                            listOf("play", "pause", "play_pause", "next", "previous", "stop")
                        )
                    ),
                    required = listOf("action")
                )
            )

            add(
                decl(
                    "set_volume",
                    "Set or adjust media volume.",
                    props = mapOf(
                        "percent" to prop("integer", "Target volume 0..100"),
                        "direction" to prop("string", "up, down, mute, or unmute")
                    )
                )
            )

            add(
                decl(
                    "set_flashlight",
                    "Turn the device flashlight on or off.",
                    props = mapOf("on" to prop("boolean", "True for on, false for off")),
                    required = listOf("on")
                )
            )

            add(
                decl(
                    "set_alarm",
                    "Set an alarm using the clock app.",
                    props = mapOf(
                        "hour" to prop("integer", "Hour 0..23"),
                        "minute" to prop("integer", "Minute 0..59"),
                        "label" to prop("string", "Optional alarm label")
                    ),
                    required = listOf("hour", "minute")
                )
            )

            add(
                decl(
                    "set_timer",
                    "Start a countdown timer.",
                    props = mapOf(
                        "seconds" to prop("integer", "Duration in seconds"),
                        "label" to prop("string", "Optional timer label")
                    ),
                    required = listOf("seconds")
                )
            )

            add(
                decl(
                    "call_contact",
                    "Call a contact by name or phone number.",
                    props = mapOf(
                        "name" to prop("string", "Contact name or phone number"),
                        "user_confirmed" to prop("boolean", "True after user confirms an uncalled contact")
                    ),
                    required = listOf("name")
                )
            )

            add(
                decl(
                    "get_local_time",
                    "Return the exact current date, local time, time zone, UTC offset, and epoch timestamp from the Android device clock. Always use this tool for a question about the current time or date; never estimate it from conversation context.",
                    props = emptyMap()
                )
            )

            add(
                decl(
                    "set_voice",
                    "Switch Forge's voice to one of the 8 built-in voices.",
                    props = mapOf(
                        "name" to prop(
                            "string",
                            "Voice name",
                            listOf("Aoede", "Charon", "Kore", "Fenrir", "Puck", "Leda", "Orus", "Zephyr")
                        )
                    ),
                    required = listOf("name")
                )
            )

            add(
                decl(
                    "task_done",
                    "Mark the multi-step phone task complete and reset the step budget.",
                    props = mapOf("summary" to prop("string", "Short plain-English summary")),
                    required = listOf("summary")
                )
            )

            add(
                decl(
                    "termux_run_command",
                    "Run a shell command in the user's installed Termux environment. If working_directory is omitted, continue in Forge's remembered current Termux directory (Termux home on first use). Forge must show the exact command and working directory and get user approval before every call. The user can use any command installed in Termux.",
                    props = mapOf(
                        "command" to prop("string", "Exact shell command to run in Termux"),
                        "working_directory" to prop("string", "Optional Termux working directory; omit to continue in Forge's remembered current directory")
                    ),
                    required = listOf("command")
                )
            )

            add(decl("linux_desktop_status", "Check the paired Ubuntu desktop connection, logged-in user, home, and current working directory."))
            add(decl("linux_desktop_screenshot", "Capture the approved Ubuntu Wayland screen and send the image to the live model. Use this before deciding where to click."))
            add(
                decl(
                    "linux_desktop_click",
                    "Click a location on the latest Ubuntu screenshot. Coordinates are pixels from that screenshot; take another screenshot after each screen-changing action.",
                    props = mapOf(
                        "x" to prop("integer", "Horizontal screenshot pixel coordinate"),
                        "y" to prop("integer", "Vertical screenshot pixel coordinate"),
                        "button" to prop("string", "Mouse button", listOf("left", "right", "middle"))
                    ),
                    required = listOf("x", "y")
                )
            )
            add(
                decl(
                    "linux_desktop_type",
                    "Type text into the focused Ubuntu desktop field. Use only when the user asked for this text to be entered.",
                    props = mapOf("text" to prop("string", "Text to type (maximum 2,000 characters)")),
                    required = listOf("text")
                )
            )
            add(
                decl(
                    "linux_desktop_key",
                    "Press a supported key or shortcut on Ubuntu, for example Enter, Escape, Tab, Ctrl+C, or Alt+F4.",
                    props = mapOf("key" to prop("string", "Key name or shortcut")),
                    required = listOf("key")
                )
            )
            add(
                decl(
                    "linux_desktop_scroll",
                    "Scroll the Ubuntu desktop view vertically.",
                    props = mapOf(
                        "direction" to prop("string", "Scroll direction", listOf("up", "down")),
                        "amount" to prop("integer", "Scroll distance in pixels (100..1,200)")
                    ),
                    required = listOf("direction")
                )
            )
            add(
                decl(
                    "linux_desktop_run_command",
                    "Run the exact shell command on the paired Ubuntu desktop as the logged-in user. Explain its expected effect, show the exact command and working directory, and get explicit user approval first. Never add sudo or unrequested commands. The user can stop it from Forge's Stop control.",
                    props = mapOf(
                        "command" to prop("string", "Exact command to execute"),
                        "working_directory" to prop("string", "Absolute Ubuntu working directory; omit to use the remembered directory"),
                        "expected_effect" to prop("string", "Short explanation of what this exact command is expected to do")
                    ),
                    required = listOf("command", "expected_effect")
                )
            )

            add(
                decl(
                    "ssh_run_command",
                    "Run one exact command on the SSH-paired PC as the configured Linux account. Use this for terminal work when the user asks to operate the PC CLI. Explain the exact command, working directory, target host and expected effect, then wait for explicit approval before every command. Never add sudo or unrequested commands. Forge remembers the remote working directory, returns stdout, stderr and exit code, and can interrupt the active SSH channel.",
                    props = mapOf(
                        "command" to prop("string", "Exact shell command to execute (maximum 8,000 characters)"),
                        "working_directory" to prop("string", "Optional remote absolute working directory; omit to continue from Forge's remembered SSH directory"),
                        "expected_effect" to prop("string", "Short explanation of what this exact command is expected to do")
                    ),
                    required = listOf("command", "expected_effect")
                )
            )

            add(
                decl(
                    "remember_fact",
                    "Immediately save a durable user fact, preference, or decision when the user asks you to remember it or clearly states a lasting personal preference. Do not save passwords, PINs, API keys, tokens, or other secrets.",
                    props = mapOf("fact" to prop("string", "One concise user fact or preference to remember")),
                    required = listOf("fact")
                )
            )

            add(
                decl(
                    "recall_memory",
                    "Search saved long-term facts and past conversation memory before saying you do not know a remembered user preference or fact.",
                    props = mapOf("query" to prop("string", "Short keywords or question describing the fact to find")),
                    required = listOf("query")
                )
            )
        }
    }

    private fun decl(
        name: String,
        description: String,
        props: Map<String, JsonObject> = emptyMap(),
        required: List<String> = emptyList()
    ): JsonObject {
        return JsonObject().apply {
            addProperty("name", name)
            addProperty("description", description)
            if (props.isNotEmpty()) {
                val params = JsonObject().apply {
                    addProperty("type", "object")
                    val propObj = JsonObject()
                    for ((k, v) in props) propObj.add(k, v)
                    add("properties", propObj)
                    if (required.isNotEmpty()) {
                        val reqArr = JsonArray()
                        required.forEach { reqArr.add(it) }
                        add("required", reqArr)
                    }
                }
                add("parameters", params)
            }
        }
    }

    private fun prop(
        type: String,
        description: String,
        enumValues: List<String>? = null
    ): JsonObject {
        return JsonObject().apply {
            addProperty("type", type)
            addProperty("description", description)
            if (!enumValues.isNullOrEmpty()) {
                val arr = JsonArray()
                enumValues.forEach { arr.add(it) }
                add("enum", arr)
            }
        }
    }

}
