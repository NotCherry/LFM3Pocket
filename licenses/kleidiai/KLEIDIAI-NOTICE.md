# Arm KleidiAI license notice

Phone ARM64 builds of Hanami statically link pinned Arm KleidiAI micro-kernels
into `libggml-cpu-android_*.so` (`GGML_CPU_KLEIDIAI=ON`) via offline-vendored
sources (`scripts/fetch-kleidiai.sh`, `FETCHCONTENT_SOURCE_DIR_KLEIDIAI`).

| Artifact | Upstream | License |
| --- | --- | --- |
| Arm KleidiAI source archive (pinned tag in `vendor/KLEIDIAI_TAG`) | [ARM-software/kleidiai](https://github.com/ARM-software/kleidiai) | Apache-2.0 (`KLEIDIAI-Apache-2.0.txt` in this directory) |

The application source license remains MIT (`LICENSE`). This notice does not
change that license.
