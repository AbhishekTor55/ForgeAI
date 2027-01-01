# Third-party notices

ForgeAI uses AndroidX Compose and CameraX, Kotlin Coroutines, OkHttp, JSch, Gson, Vosk, and JNA. Their source and license terms remain with their respective upstream projects; see the exact pinned versions in [`app/build.gradle.kts`](app/build.gradle.kts) and the upstream project documentation before redistributing a modified build.

## Bundled Vosk model

`app/src/main/assets/model-en-us` includes an English Vosk model. Its bundled README identifies Alpha Cephei Inc. and copyright 2020. The upstream Vosk model catalog lists `vosk-model-small-en-us-0.15` under Apache License 2.0; the bundled files have the same English model description and reported accuracy. Preserve the bundled attribution when redistributing. See the [Vosk model catalog](https://github.com/alphacep/vosk-space/blob/master/models.md) and [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0).

This notice is a starting point, not a complete generated software bill of materials. Review each dependency's license and any transitive dependency notices before commercial redistribution.
