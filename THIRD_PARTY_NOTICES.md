# Third-party notices

This project depends on the following third-party components. Their licenses
apply to those components independently of the MIT license of this repository.

| Component | Version | License | Notes |
|---|---|---|---|
| AndroidX Core / Activity / Lifecycle | as pinned in `app/build.gradle` | Apache-2.0 | https://developer.android.com/jetpack |
| Jetpack Compose (UI, Material3, runtime) | BOM 2024.09.00 | Apache-2.0 | https://developer.android.com/jetpack/compose |
| Kotlin standard library / compose compiler plugin | 2.2.10 | Apache-2.0 | https://kotlinlang.org/ |
| Guava ListenableFuture | 1.0 | Apache-2.0 | https://github.com/google/guava |
| libadb-android (`libs-repo/.../libadb-android-3.1.1.aar`) | 3.1.1 | Apache-2.0 | https://github.com/MuntashirAkon/libadb — **locally modified**; see `tools/libadb-patch/` |
| spake2-android (`libs-repo/.../spake2-android-2.2.1.aar`) | 2.2.1 | LGPL-3.0 | https://github.com/MuntashirAkon/spake2-java |
| Bouncy Castle bcprov-jdk15to18 (`libs-repo/.../bcprov-jdk15to18-1.81.jar`) | 1.81 | Bouncy Castle Licence (MIT-style) | https://www.bouncycastle.org/ |
| TensorFlow Lite (`org.tensorflow:tensorflow-lite`) | 2.17.0 | Apache-2.0 | https://www.tensorflow.org/lite — used for on-device photo classification (`app/src/main/assets/lock_model.tflite`) |

Notes:

- The AAR/POM files under `libs-repo/` are redistributed unmodified except for
  libadb-android, whose `PairingConnectionCtx` / `AdbStream` classes were patched
  for Android 16 compatibility. The patches and their rationale are in
  `tools/libadb-patch/`.
- LGPL-3.0 requires that recipients be able to relink with a modified version of
  the library. The full source of the upstream spake2-java project is available
  at the link above. If you redistribute binaries of this app, review your
  LGPL-3.0 obligations with the upstream license text.
- Android, Google Play, Jetpack, Kotlin are trademarks of their respective owners.
- `app/src/main/assets/lock_model.tflite` is a small image-classification model distributed with this project for on-device inference only; it is not a third-party model and contains no embedded photos.

If you believe any material in this repository infringes your rights, please
open an issue and it will be reviewed promptly.
