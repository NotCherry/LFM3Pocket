cmake_minimum_required(VERSION 3.22)
project(lfm3pocket LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Append -O3 for Debug and Release so ggml-cpu (and other llama.cpp targets)
# get it too — not only lfm3pocket. Clang's last -O wins over NDK Debug -O0.
# No CACHE FORCE (keeps other NDK flags) and no Debug -DNDEBUG (keeps asserts).
# See docs/adr/0001-arm64-dotprod-and-kv-residency.md and ADR 0048.
if(CMAKE_CXX_COMPILER_ID MATCHES "Clang|GNU")
    add_compile_options(
        -ffunction-sections
        -fdata-sections
        "$<$<CONFIG:Debug>:-O3>"
        "$<$<CONFIG:Release>:-O3>"
        "$<$<CONFIG:RelWithDebInfo>:-O3>")
    # Apply 16 KB ELF PT_LOAD alignment globally so every shared library (ggml-base,
    # ggml, llama, mtmd, ggml-cpu variants, lfm3pocket) satisfies Android 15-17 (ADR 0026).
    add_link_options(-Wl,-z,max-page-size=16384)
endif()

# Opt-in experimental Vulkan GPU backend (ADR 0051, extends spike #164).
# Built only for arm64-v8a when HANAMI_GGML_VULKAN=ON (requires Khronos Vulkan C++ headers,
# SPIRV-Headers, and glslc); runtime remains strictly opt-in (off by default in Advanced Settings)
# with lazy libggml-vulkan.so load and automatic CPU fallback. x86_64 smoke stays CPU-only.
option(HANAMI_GGML_VULKAN "Enable opt-in experimental ggml Vulkan backend on arm64-v8a (ADR 0051)" OFF)
set(HANAMI_VULKAN_INCLUDE_DIR "" CACHE PATH "Optional host directory containing vulkan/vulkan.hpp")
set(HANAMI_SPIRV_INCLUDE_DIR "" CACHE PATH "Optional host directory containing spirv/unified1/spirv.hpp")
set(_hanami_vulkan_enabled OFF)
if(ANDROID_ABI STREQUAL "arm64-v8a" AND (HANAMI_GGML_VULKAN OR GGML_VULKAN))
    set(_hanami_vulkan_enabled ON)
    set(GGML_VULKAN ON CACHE BOOL "" FORCE)

    # Locate glslc (prefer Android NDK bundled shader-tools glslc, fallback to host PATH).
    if(NOT DEFINED Vulkan_GLSLC_EXECUTABLE OR NOT EXISTS "${Vulkan_GLSLC_EXECUTABLE}")
        set(_hanami_ndk_glslc "")
        if(DEFINED ANDROID_NDK AND EXISTS "${ANDROID_NDK}/shader-tools/linux-x86_64/glslc")
            set(_hanami_ndk_glslc "${ANDROID_NDK}/shader-tools/linux-x86_64/glslc")
        endif()
        if(NOT _hanami_ndk_glslc STREQUAL "")
            set(Vulkan_GLSLC_EXECUTABLE "${_hanami_ndk_glslc}" CACHE FILEPATH "" FORCE)
        else()
            find_program(_hanami_host_glslc NAMES glslc NO_CMAKE_FIND_ROOT_PATH)
            if(_hanami_host_glslc)
                set(Vulkan_GLSLC_EXECUTABLE "${_hanami_host_glslc}" CACHE FILEPATH "" FORCE)
            else()
                message(FATAL_ERROR "HANAMI_GGML_VULKAN=ON but glslc was not found in NDK shader-tools or host PATH")
            endif()
        endif()
    endif()

    # Isolate Khronos Vulkan C++ headers (vulkan/vulkan.hpp is not shipped in NDK sysroot)
    # Prefer SHA-256 pinned headers fetched by scripts/fetch-vulkan-headers.sh into third_party/.
    # Only fall back to host /usr/include in local dev builds when HANAMI_REQUIRE_PINNED_VULKAN_HEADERS=OFF
    # (and copy only vulkan/ + vk_video/ into an isolated build subdir so host /usr/include never pollutes bionic).
    option(HANAMI_REQUIRE_PINNED_VULKAN_HEADERS "Fail if pinned third_party Vulkan/SPIRV headers are missing" OFF)
    get_filename_component(_hanami_vk_pinned "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/vulkan-headers/include" ABSOLUTE)
    get_filename_component(_hanami_spirv_pinned "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/spirv-headers/include" ABSOLUTE)

    set(_hanami_vk_hdr_src "")
    if(NOT HANAMI_VULKAN_INCLUDE_DIR STREQUAL "" AND EXISTS "${HANAMI_VULKAN_INCLUDE_DIR}/vulkan/vulkan.hpp")
        set(_hanami_vk_hdr_src "${HANAMI_VULKAN_INCLUDE_DIR}")
    elseif(EXISTS "${_hanami_vk_pinned}/vulkan/vulkan.hpp" AND EXISTS "${_hanami_vk_pinned}/vulkan/vulkan.h")
        set(_hanami_vk_hdr_src "${_hanami_vk_pinned}")
    elseif(NOT HANAMI_REQUIRE_PINNED_VULKAN_HEADERS)
        foreach(_cand IN ITEMS "$ENV{VULKAN_SDK}/include" "/usr/include" "/usr/local/include" "/opt/homebrew/include")
            if(NOT _cand STREQUAL "" AND EXISTS "${_cand}/vulkan/vulkan.hpp")
                set(_hanami_vk_hdr_src "${_cand}")
                break()
            endif()
        endforeach()
    endif()
    if(_hanami_vk_hdr_src STREQUAL "")
        message(FATAL_ERROR "HANAMI_GGML_VULKAN=ON requires pinned Vulkan headers (run scripts/fetch-vulkan-headers.sh or set HANAMI_VULKAN_INCLUDE_DIR)")
    endif()
    if(_hanami_vk_hdr_src STREQUAL _hanami_vk_pinned)
        set(Vulkan_INCLUDE_DIR "${_hanami_vk_pinned}" CACHE PATH "" FORCE)
    else()
        set(_hanami_vk_isolated "${CMAKE_CURRENT_BINARY_DIR}/vulkan-headers-isolated")
        file(MAKE_DIRECTORY "${_hanami_vk_isolated}")
        file(COPY "${_hanami_vk_hdr_src}/vulkan" DESTINATION "${_hanami_vk_isolated}")
        if(EXISTS "${_hanami_vk_hdr_src}/vk_video")
            file(COPY "${_hanami_vk_hdr_src}/vk_video" DESTINATION "${_hanami_vk_isolated}")
        endif()
        set(Vulkan_INCLUDE_DIR "${_hanami_vk_isolated}" CACHE PATH "" FORCE)
    endif()

    # Link libggml-vulkan.so against Android NDK bionic libvulkan.so. ggml-vulkan calls Vulkan 1.1
    # core functions (vkGetPhysicalDeviceFeatures2), exported by NDK libvulkan.so from API 29+
    # (Android 10). Because libggml-vulkan.so is loaded strictly lazily via dlopen() (ADR 0051) and
    # liblfm3pocket.so has zero DT_NEEDED on libvulkan.so, linking the plugin against the API 29
    # stub keeps the app minSdk 26-compatible and falls back cleanly to CPU on Android 8-9.
    find_library(_hanami_ndk_vulkan_lib vulkan)
    if(NOT _hanami_ndk_vulkan_lib)
        message(FATAL_ERROR "HANAMI_GGML_VULKAN=ON but NDK libvulkan.so was not found in sysroot")
    endif()
    get_filename_component(_hanami_vk_api_dir "${_hanami_ndk_vulkan_lib}" DIRECTORY)
    get_filename_component(_hanami_vk_arch_dir "${_hanami_vk_api_dir}" DIRECTORY)
    if(DEFINED ANDROID_PLATFORM_LEVEL AND ANDROID_PLATFORM_LEVEL LESS 29
            AND EXISTS "${_hanami_vk_arch_dir}/29/libvulkan.so")
        set(_hanami_ndk_vulkan_lib "${_hanami_vk_arch_dir}/29/libvulkan.so")
    endif()
    set(Vulkan_LIBRARY "${_hanami_ndk_vulkan_lib}" CACHE FILEPATH "" FORCE)

    # Resolve pinned SPIRV-Headers and generate a minimal SPIRV-HeadersConfig.cmake inside the build tree
    # so find_package(SPIRV-Headers CONFIG REQUIRED) works under Android's FIND_ROOT_PATH_MODE_PACKAGE=ONLY.
    set(_hanami_spirv_hdr_src "")
    if(NOT HANAMI_SPIRV_INCLUDE_DIR STREQUAL "" AND EXISTS "${HANAMI_SPIRV_INCLUDE_DIR}/spirv/unified1/spirv.hpp")
        set(_hanami_spirv_hdr_src "${HANAMI_SPIRV_INCLUDE_DIR}")
    elseif(EXISTS "${_hanami_spirv_pinned}/spirv/unified1/spirv.hpp")
        set(_hanami_spirv_hdr_src "${_hanami_spirv_pinned}")
    elseif(NOT HANAMI_REQUIRE_PINNED_VULKAN_HEADERS)
        foreach(_cand IN ITEMS "$ENV{VULKAN_SDK}/include" "/usr/include" "/usr/local/include" "/opt/homebrew/include")
            if(NOT _cand STREQUAL "" AND EXISTS "${_cand}/spirv/unified1/spirv.hpp")
                set(_hanami_spirv_hdr_src "${_cand}")
                break()
            endif()
        endforeach()
    endif()
    if(_hanami_spirv_hdr_src STREQUAL "")
        message(FATAL_ERROR "HANAMI_GGML_VULKAN=ON requires pinned SPIRV-Headers (run scripts/fetch-vulkan-headers.sh or set HANAMI_SPIRV_INCLUDE_DIR)")
    endif()
    if(_hanami_spirv_hdr_src STREQUAL _hanami_spirv_pinned)
        set(_hanami_spirv_isolated "${_hanami_spirv_pinned}")
    else()
        set(_hanami_spirv_isolated "${CMAKE_CURRENT_BINARY_DIR}/spirv-headers-isolated")
        file(MAKE_DIRECTORY "${_hanami_spirv_isolated}")
        file(COPY "${_hanami_spirv_hdr_src}/spirv" DESTINATION "${_hanami_spirv_isolated}")
    endif()
    set(_hanami_spirv_cmake_dir "${CMAKE_CURRENT_BINARY_DIR}/spirv-headers-cmake")
    file(MAKE_DIRECTORY "${_hanami_spirv_cmake_dir}")
    file(WRITE "${_hanami_spirv_cmake_dir}/SPIRV-HeadersConfig.cmake"
        "if(NOT TARGET SPIRV-Headers::SPIRV-Headers)\n"
        "    add_library(SPIRV-Headers::SPIRV-Headers INTERFACE IMPORTED)\n"
        "    set_target_properties(SPIRV-Headers::SPIRV-Headers PROPERTIES\n"
        "        INTERFACE_INCLUDE_DIRECTORIES \"${_hanami_spirv_isolated}\")\n"
        "endif()\n")
    set(SPIRV-Headers_DIR "${_hanami_spirv_cmake_dir}" CACHE PATH "" FORCE)
    set(GGML_VULKAN_SPIRV_INCLUDE_DIR "${_hanami_spirv_isolated}" CACHE PATH "" FORCE)
    list(APPEND CMAKE_FIND_ROOT_PATH "${_hanami_spirv_cmake_dir}")

    # Generate host toolchain file for vulkan-shaders-gen ExternalProject_Add so nested Ninja
    # (including CMakeTestCCompiler try_compile sub-invocations) inherits the Ninja executable
    # and compiles with the host C/C++ compiler.
    if(CMAKE_CROSSCOMPILING AND NOT GGML_VULKAN_SHADERS_GEN_TOOLCHAIN)
        find_program(_hanami_host_cc NAMES gcc clang NO_CMAKE_FIND_ROOT_PATH)
        find_program(_hanami_host_cxx NAMES g++ clang++ NO_CMAKE_FIND_ROOT_PATH)
        if(NOT _hanami_host_cc OR NOT _hanami_host_cxx)
            message(FATAL_ERROR "HANAMI_GGML_VULKAN=ON requires host gcc/g++ or clang/clang++ for vulkan-shaders-gen")
        endif()
        set(_hanami_host_ninja "${CMAKE_MAKE_PROGRAM}")
        if(NOT _hanami_host_ninja OR NOT EXISTS "${_hanami_host_ninja}")
            get_filename_component(_hanami_cmake_bin_dir "${CMAKE_COMMAND}" DIRECTORY)
            find_program(_hanami_host_ninja NAMES ninja PATHS "${_hanami_cmake_bin_dir}" NO_CMAKE_FIND_ROOT_PATH)
        endif()
        if(NOT _hanami_host_ninja)
            message(FATAL_ERROR "HANAMI_GGML_VULKAN=ON requires ninja for vulkan-shaders-gen host build")
        endif()
        set(_hanami_vk_host_tc "${CMAKE_CURRENT_BINARY_DIR}/hanami-vk-host-toolchain.cmake")
        file(WRITE "${_hanami_vk_host_tc}"
            "set(CMAKE_BUILD_TYPE Release)\n"
            "set(CMAKE_C_FLAGS -O2)\n"
            "set(CMAKE_CXX_FLAGS -O2)\n"
            "set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)\n"
            "set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY NEVER)\n"
            "set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE NEVER)\n"
            "set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE NEVER)\n"
            "set(CMAKE_C_COMPILER \"${_hanami_host_cc}\" CACHE FILEPATH \"Host C compiler\" FORCE)\n"
            "set(CMAKE_CXX_COMPILER \"${_hanami_host_cxx}\" CACHE FILEPATH \"Host CXX compiler\" FORCE)\n"
            "set(CMAKE_MAKE_PROGRAM \"${_hanami_host_ninja}\" CACHE FILEPATH \"Ninja\" FORCE)\n")
        set(GGML_VULKAN_SHADERS_GEN_TOOLCHAIN "${_hanami_vk_host_tc}" CACHE FILEPATH "" FORCE)
    endif()
    message(STATUS "Hanami: arm64-v8a Vulkan backend enabled (glslc=${Vulkan_GLSLC_EXECUTABLE}, lib=${Vulkan_LIBRARY})")
else()
    set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
endif()

# Opt-in experimental Qualcomm Adreno OpenCL backend plugin (arm64-v8a only; ADR 0052).
# Uses SHA-256 pinned Khronos OpenCL-Headers + OpenCL-ICD-Loader (build-time link stub ONLY;
# libOpenCL.so is redirected outside AGP jniLibs so it never shadows /vendor/lib64/libOpenCL.so).
# Proprietary Qualcomm binary kernels stay strictly OFF for F-Droid/FOSS parity.
option(HANAMI_GGML_OPENCL "Build opt-in dynamic libggml-opencl.so plugin on arm64-v8a" OFF)
option(HANAMI_REQUIRE_PINNED_OPENCL "Fail if pinned third_party OpenCL headers/ICD-loader are missing" OFF)
set(_hanami_opencl_enabled OFF)
if(HANAMI_GGML_OPENCL AND ANDROID_ABI STREQUAL "arm64-v8a")
    get_filename_component(_hanami_ocl_hdr_dir "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/opencl-headers" ABSOLUTE)
    get_filename_component(_hanami_ocl_icd_dir "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/opencl-icd-loader" ABSOLUTE)
    if(EXISTS "${_hanami_ocl_hdr_dir}/CL/cl.h" AND EXISTS "${_hanami_ocl_icd_dir}/CMakeLists.txt")
        find_program(_hanami_host_python3 NAMES python3 python NO_CMAKE_FIND_ROOT_PATH)
        if(NOT _hanami_host_python3)
            message(FATAL_ERROR "HANAMI_GGML_OPENCL=ON requires host python3 to embed OpenCL kernels")
        endif()
        set(Python3_EXECUTABLE "${_hanami_host_python3}" CACHE FILEPATH "" FORCE)

        set(OPENCL_ICD_LOADER_BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
        set(ENABLE_OPENCL_LAYERS OFF CACHE BOOL "" FORCE)
        set(ENABLE_OPENCL_LAYERINFO OFF CACHE BOOL "" FORCE)
        set(OPENCL_ICD_LOADER_BUILD_TESTING OFF CACHE BOOL "" FORCE)
        set(OPENCL_ICD_LOADER_HEADERS_DIR "${_hanami_ocl_hdr_dir}" CACHE PATH "" FORCE)
        set(_hanami_saved_build_testing_defined FALSE)
        if(DEFINED BUILD_TESTING)
            set(_hanami_saved_build_testing_defined TRUE)
            set(_hanami_saved_build_testing "${BUILD_TESTING}")
        endif()
        set(BUILD_TESTING OFF)
        add_subdirectory("${_hanami_ocl_icd_dir}" "${CMAKE_CURRENT_BINARY_DIR}/opencl-icd-build" EXCLUDE_FROM_ALL)
        if(_hanami_saved_build_testing_defined)
            set(BUILD_TESTING "${_hanami_saved_build_testing}")
        else()
            unset(BUILD_TESTING)
        endif()
        # Keep the stub unversioned (DT_SONAME: libOpenCL.so, no Linux symbol version script) and
        # outside CMAKE_LIBRARY_OUTPUT_DIRECTORY so AGP never packages libOpenCL.so into the APK.
        set_target_properties(OpenCL PROPERTIES
            VERSION ""
            SOVERSION ""
            LINK_FLAGS ""
            LIBRARY_OUTPUT_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}/opencl-stub"
            RUNTIME_OUTPUT_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}/opencl-stub")

        set(_hanami_ocl_cmake_dir "${CMAKE_CURRENT_BINARY_DIR}/opencl-cmake")
        file(MAKE_DIRECTORY "${_hanami_ocl_cmake_dir}")
        file(WRITE "${_hanami_ocl_cmake_dir}/FindOpenCL.cmake"
            "set(OpenCL_FOUND TRUE)\n"
            "set(OpenCL_INCLUDE_DIRS \"${_hanami_ocl_hdr_dir}\")\n"
            "set(OpenCL_INCLUDE_DIR \"${_hanami_ocl_hdr_dir}\")\n"
            "set(OpenCL_LIBRARIES OpenCL)\n")
        file(WRITE "${_hanami_ocl_cmake_dir}/FindPython3.cmake"
            "set(Python3_FOUND TRUE)\n"
            "set(Python3_Interpreter_FOUND TRUE)\n"
            "set(Python3_EXECUTABLE \"${_hanami_host_python3}\")\n")

        set(GGML_OPENCL ON CACHE BOOL "" FORCE)
        set(GGML_OPENCL_EMBED_KERNELS ON CACHE BOOL "" FORCE)
        set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)
        set(GGML_OPENCL_USE_ADRENO_BIN_KERNELS OFF CACHE BOOL "" FORCE)
        set(GGML_OPENCL_ADRENO_BIN_KERNELS_FETCH OFF CACHE BOOL "" FORCE)
        set(_hanami_opencl_enabled ON)
        message(STATUS "Hanami: arm64-v8a Adreno OpenCL backend enabled (headers=${_hanami_ocl_hdr_dir}, bin_kernels=OFF)")
    else()
        set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
        if(HANAMI_REQUIRE_PINNED_OPENCL)
            message(FATAL_ERROR
                "HANAMI_REQUIRE_PINNED_OPENCL=ON but third_party/opencl-headers or opencl-icd-loader is missing. "
                "Run scripts/fetch-opencl.sh before assembling the phone APK.")
        endif()
    endif()
else()
    set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
endif()

set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(LLAMA_SUBPROCESS OFF CACHE BOOL "" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
set(GGML_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)

# Optional offline Arm KleidiAI micro-kernels for arm64-v8a (Q4_0 / Q8_0 / Q6_K / Q4_K).
# Uses FETCHCONTENT_SOURCE_DIR_KLEIDIAI so CMake never performs network downloads.
option(HANAMI_REQUIRE_KLEIDIAI "Fail the build when arm64-v8a KleidiAI sources are missing" OFF)
set(KLEIDIAI_SOURCE_DIR "" CACHE PATH "Directory containing offline KleidiAI sources (CMakeLists.txt)")
set(_hanami_kleidiai_enabled OFF)

# Phone arm64-v8a uses dynamic CPU backend variants (GGML_BACKEND_DL + curated
# android_armv8.6_1 i8mm, android_armv8.2_2 fp16+dotprod, android_armv8.0_1 NEON)
# while excluding android_armv9.0_1 SVE2 (llama.cpp#29884). See ADR 0048.
# x86_64 smoke emulator stays static single-lib for fast CI.
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
    set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
    unset(GGML_CPU_ARM_ARCH CACHE)
    if(DEFINED CMAKE_LIBRARY_OUTPUT_DIRECTORY AND NOT CMAKE_LIBRARY_OUTPUT_DIRECTORY STREQUAL "")
        # ggml_add_backend_library writes DL MODULE libraries to CMAKE_RUNTIME_OUTPUT_DIRECTORY.
        set(CMAKE_RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
    endif()

    set(_hanami_kleidiai_dir "${KLEIDIAI_SOURCE_DIR}")
    if(_hanami_kleidiai_dir STREQUAL "")
        get_filename_component(_hanami_kleidiai_default
            "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/kleidiai" ABSOLUTE)
        if(EXISTS "${_hanami_kleidiai_default}/CMakeLists.txt")
            set(_hanami_kleidiai_dir "${_hanami_kleidiai_default}")
        endif()
    endif()
    if(NOT _hanami_kleidiai_dir STREQUAL "" AND EXISTS "${_hanami_kleidiai_dir}/CMakeLists.txt")
        set(FETCHCONTENT_SOURCE_DIR_KLEIDIAI "${_hanami_kleidiai_dir}" CACHE PATH "" FORCE)
        set(FETCHCONTENT_UPDATES_DISCONNECTED_KLEIDIAI ON CACHE BOOL "" FORCE)
        set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
        set(_hanami_kleidiai_enabled ON)
        message(STATUS "Hanami: enabling offline Arm KleidiAI from ${_hanami_kleidiai_dir}")
    else()
        unset(FETCHCONTENT_SOURCE_DIR_KLEIDIAI CACHE)
        unset(FETCHCONTENT_UPDATES_DISCONNECTED_KLEIDIAI CACHE)
        set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
        if(HANAMI_REQUIRE_KLEIDIAI)
            message(FATAL_ERROR
                "HANAMI_REQUIRE_KLEIDIAI=ON but third_party/kleidiai/CMakeLists.txt was not found. "
                "Run scripts/fetch-kleidiai.sh (pinned in vendor/KLEIDIAI_TAG) before assembling the phone APK.")
        endif()
    endif()
    message(STATUS "Hanami: arm64-v8a dynamic CPU variants enabled (GGML_BACKEND_DL=ON, KLEIDIAI=${_hanami_kleidiai_enabled}, VULKAN=${_hanami_vulkan_enabled}, OPENCL=${_hanami_opencl_enabled}, see ADR 0048/0051/0052)")
else()
    set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
    set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
    set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
endif()

get_filename_component(LLAMA_DIR "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp" ABSOLUTE)
if(NOT EXISTS "${LLAMA_DIR}/CMakeLists.txt")
    message(FATAL_ERROR "Missing llama.cpp in third_party/llama.cpp: see README")
endif()
set(_hanami_saved_module_path "${CMAKE_MODULE_PATH}")
if(_hanami_opencl_enabled)
    list(PREPEND CMAKE_MODULE_PATH "${_hanami_ocl_cmake_dir}")
endif()
add_subdirectory("${LLAMA_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/llama-build" EXCLUDE_FROM_ALL)
set(CMAKE_MODULE_PATH "${_hanami_saved_module_path}")

if(ANDROID_ABI STREQUAL "arm64-v8a" AND GGML_BACKEND_DL)
    # Android bionic + AGP require unversioned lib*.so filenames and DT_SONAME/DT_NEEDED.
    set(_hanami_shared_targets ggml-base ggml llama mtmd ${GGML_AVAILABLE_BACKENDS})
    foreach(_hanami_so_target IN LISTS _hanami_shared_targets)
        if(TARGET "${_hanami_so_target}")
            set_target_properties("${_hanami_so_target}" PROPERTIES
                VERSION ""
                SOVERSION "")
        endif()
    endforeach()

    # Curated variants packaged into lib/arm64-v8a/ (ADR 0048).
    set(_hanami_curated_cpu_variants
        ggml-cpu-android_armv8.0_1
        ggml-cpu-android_armv8.2_2
        ggml-cpu-android_armv8.6_1)
    foreach(_hanami_variant IN LISTS _hanami_curated_cpu_variants)
        if(NOT TARGET "${_hanami_variant}")
            message(FATAL_ERROR "Expected llama.cpp CPU backend variant target '${_hanami_variant}' was not defined")
        endif()
        if(DEFINED CMAKE_LIBRARY_OUTPUT_DIRECTORY AND NOT CMAKE_LIBRARY_OUTPUT_DIRECTORY STREQUAL "")
            set_target_properties("${_hanami_variant}" PROPERTIES
                LIBRARY_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
        endif()
    endforeach()

    # Redirect excluded/regressive variants out of AGP's jniLibs staging dir so they are never
    # packaged: android_armv9.0_1 (SVE2 #29884), android_armv9.2_1/9.2_2 (zero native ggml-cpu
    # SME kernels outside KleidiAI; compile +sve — hypothesized SVE overhead on 128-bit cores),
    # and redundant android_armv8.2_1.
    set(_hanami_excluded_cpu_variants
        ggml-cpu-android_armv8.2_1
        ggml-cpu-android_armv9.0_1
        ggml-cpu-android_armv9.2_1
        ggml-cpu-android_armv9.2_2)
    foreach(_hanami_variant IN LISTS _hanami_excluded_cpu_variants)
        if(TARGET "${_hanami_variant}")
            set_target_properties("${_hanami_variant}" PROPERTIES
                LIBRARY_OUTPUT_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}/excluded-backends")
        endif()
    endforeach()

    if(GGML_VULKAN AND TARGET ggml-vulkan
            AND DEFINED CMAKE_LIBRARY_OUTPUT_DIRECTORY AND NOT CMAKE_LIBRARY_OUTPUT_DIRECTORY STREQUAL "")
        set_target_properties(ggml-vulkan PROPERTIES
            LIBRARY_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
    endif()
    if(GGML_OPENCL AND TARGET ggml-opencl
            AND DEFINED CMAKE_LIBRARY_OUTPUT_DIRECTORY AND NOT CMAKE_LIBRARY_OUTPUT_DIRECTORY STREQUAL "")
        set_target_properties(ggml-opencl PROPERTIES
            LIBRARY_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
    endif()
endif()

# Self-contained header-only Adaptive Suffix + DSpark/DFlash/Draft-Simple speculative engines
# avoid building all ~55+ translation units in llama-common (Jinja, parsers, httplib, CLI args).
# Keep lfm3pocket at baseline arm64-v8a (ARMv8.0-A) so older ARMv8.0 devices load cleanly
# without SIGILL; optimized ISA kernels live in libggml-cpu-android_*.so (ADR 0048).
add_library(lfm3pocket SHARED
    native.cpp
    speculative_decode.cpp
    cactus_whistle_jni.cpp
    cactus_mirage_jni.cpp
    tstt_jni.cpp
)
target_compile_options(lfm3pocket PRIVATE "$<$<CONFIG:Debug>:-O3>" "$<$<CONFIG:Release>:-O3>")
if(CMAKE_CXX_COMPILER_ID MATCHES "Clang|GNU")
    target_link_options(lfm3pocket PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
endif()
set(_hanami_llama_rev "unknown")
set(_hanami_llama_pin_file "${CMAKE_CURRENT_LIST_DIR}/../../../../vendor/LLAMA_CPP_COMMIT")
if(EXISTS "${_hanami_llama_pin_file}")
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${_hanami_llama_pin_file}")
    file(STRINGS "${_hanami_llama_pin_file}" _hanami_llama_pin_lines LIMIT_COUNT 1)
    if(_hanami_llama_pin_lines)
        list(GET _hanami_llama_pin_lines 0 _hanami_llama_pin_raw)
        string(STRIP "${_hanami_llama_pin_raw}" _hanami_llama_pin_raw)
        string(LENGTH "${_hanami_llama_pin_raw}" _hanami_llama_pin_len)
        if(_hanami_llama_pin_len GREATER 10)
            string(SUBSTRING "${_hanami_llama_pin_raw}" 0 10 _hanami_llama_rev)
        elseif(_hanami_llama_pin_len GREATER 0)
            set(_hanami_llama_rev "${_hanami_llama_pin_raw}")
        endif()
    endif()
endif()
target_compile_definitions(lfm3pocket PRIVATE HANAMI_LLAMA_CPP_REV="${_hanami_llama_rev}")
if(GGML_BACKEND_DL)
    target_compile_definitions(lfm3pocket PRIVATE HANAMI_GGML_BACKEND_DL=1)
endif()
if(_hanami_kleidiai_enabled)
    target_compile_definitions(lfm3pocket PRIVATE HANAMI_GGML_CPU_KLEIDIAI=1)
endif()
if(GGML_VULKAN)
    target_compile_definitions(lfm3pocket PRIVATE HANAMI_ENABLE_VULKAN_OFFLOAD=1)
    message(STATUS "Hanami: experimental GGML_VULKAN enabled (ADR 0051); runtime will attempt GPU offload with CPU fallback")
endif()
if(GGML_OPENCL)
    target_compile_definitions(lfm3pocket PRIVATE HANAMI_ENABLE_OPENCL_OFFLOAD=1)
    # Headers only (lfm3pocket probes libOpenCL.so lazily via dlopen/dlsym and never links OpenCL).
    target_include_directories(lfm3pocket PRIVATE "${_hanami_ocl_hdr_dir}")
    message(STATUS "Hanami: experimental GGML_OPENCL enabled (ADR 0052); runtime strictly gated to verified Adreno GPUs")
endif()
target_include_directories(lfm3pocket PRIVATE
    "${LLAMA_DIR}/common"
    "${LLAMA_DIR}/include"
)

# Optional: Cactus Whistle STT runtime (Android native artifacts from Cactus release).
# Provide headers/lib at third_party/cactus/<abi>/cactus.h and libcactus.a (or set CACTUS_WHISTLE_DIR).
# Upstream HF layout uses android-arm64 for ANDROID_ABI=arm64-v8a; scripts/fetch-cactus.sh
# installs into third_party/cactus/arm64-v8a/. Phone release / ARM64 CI require the artifacts.
option(HANAMI_REQUIRE_CACTUS "Fail the build when arm64-v8a Cactus runtime artifacts are missing" OFF)
set(CACTUS_WHISTLE_DIR "" CACHE PATH "Directory containing cactus.h and libcactus.a for the target ABI")
if(CACTUS_WHISTLE_DIR STREQUAL "" AND DEFINED ANDROID_ABI)
    set(_hanami_cactus_candidates
        "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/cactus/${ANDROID_ABI}"
        "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/cactus/android-${ANDROID_ABI}")
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        list(APPEND _hanami_cactus_candidates
            "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/cactus/android-arm64")
    endif()
    foreach(_hanami_cactus_dir IN LISTS _hanami_cactus_candidates)
        if(EXISTS "${_hanami_cactus_dir}/cactus.h" AND EXISTS "${_hanami_cactus_dir}/libcactus.a")
            get_filename_component(CACTUS_WHISTLE_DIR "${_hanami_cactus_dir}" ABSOLUTE)
            break()
        endif()
    endforeach()
endif()
set(_hanami_cactus_enabled OFF)
if(NOT CACTUS_WHISTLE_DIR STREQUAL "" AND EXISTS "${CACTUS_WHISTLE_DIR}/cactus.h" AND EXISTS "${CACTUS_WHISTLE_DIR}/libcactus.a")
    message(STATUS "Hanami: enabling Cactus Whistle STT + Mirage vision runtime from ${CACTUS_WHISTLE_DIR}")
    target_compile_definitions(lfm3pocket PRIVATE HANAMI_CACTUS_WHISTLE=1 HANAMI_CACTUS_MIRAGE=1)
    # Prefer the fetched ABI header (cactus.h) over the local stub under cactus_whistle/.
    target_include_directories(lfm3pocket PRIVATE "${CACTUS_WHISTLE_DIR}")
    target_link_libraries(lfm3pocket PRIVATE "${CACTUS_WHISTLE_DIR}/libcactus.a" m)
    set(_hanami_cactus_enabled ON)
endif()
if(HANAMI_REQUIRE_CACTUS AND ANDROID_ABI STREQUAL "arm64-v8a" AND NOT _hanami_cactus_enabled)
    message(FATAL_ERROR
        "HANAMI_REQUIRE_CACTUS=ON but cactus.h/libcactus.a were not found for arm64-v8a. "
        "Run scripts/fetch-cactus.sh (pinned in vendor/CACTUS_RELEASE) before assembling the phone APK.")
endif()

# Optional: spelabs-ai/tstt C99 STT runtime (runtime-dispatched NEON/sdot/FP16 on arm64-v8a,
# baseline/AVX2/AVX-VNNI on x86_64). Run scripts/fetch-tstt.sh to populate third_party/tstt/.
option(HANAMI_REQUIRE_TSTT "Fail the build when third_party/tstt sources are missing" OFF)
set(TSTT_SOURCE_DIR "" CACHE PATH "Directory containing third_party/tstt (src/tstt.h)")
if(TSTT_SOURCE_DIR STREQUAL "")
    get_filename_component(_hanami_tstt_default
        "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/tstt" ABSOLUTE)
    if(EXISTS "${_hanami_tstt_default}/src/tstt.h")
        set(TSTT_SOURCE_DIR "${_hanami_tstt_default}")
    endif()
endif()
set(_hanami_tstt_enabled OFF)
if(NOT TSTT_SOURCE_DIR STREQUAL "" AND EXISTS "${TSTT_SOURCE_DIR}/src/tstt.h")
    message(STATUS "Hanami: enabling tstt C99 STT runtime from ${TSTT_SOURCE_DIR} (ABI=${ANDROID_ABI})")
    set(_hanami_tstt_common_srcs
        "${TSTT_SOURCE_DIR}/src/frontend.c"
        "${TSTT_SOURCE_DIR}/src/model.c"
        "${TSTT_SOURCE_DIR}/src/wav.c"
        "${TSTT_SOURCE_DIR}/src/dispatch.c"
        "${TSTT_SOURCE_DIR}/src/threads.c")
    add_library(tstt_common OBJECT ${_hanami_tstt_common_srcs})
    set_target_properties(tstt_common PROPERTIES C_STANDARD 99 C_STANDARD_REQUIRED ON POSITION_INDEPENDENT_CODE ON)
    target_include_directories(tstt_common PRIVATE "${TSTT_SOURCE_DIR}/src")
    target_compile_options(tstt_common PRIVATE -O3 -Wno-unused-function)

    set(_hanami_tstt_objs $<TARGET_OBJECTS:tstt_common>)
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        target_compile_options(tstt_common PRIVATE -march=armv8-a)
        target_compile_definitions(tstt_common PRIVATE TSTT_DISPATCH_ARM64)

        add_library(tstt_k_neon OBJECT "${TSTT_SOURCE_DIR}/src/kernels.c")
        set_target_properties(tstt_k_neon PROPERTIES C_STANDARD 99 C_STANDARD_REQUIRED ON POSITION_INDEPENDENT_CODE ON)
        target_include_directories(tstt_k_neon PRIVATE "${TSTT_SOURCE_DIR}/src")
        target_compile_options(tstt_k_neon PRIVATE -O3 -Wno-unused-function -march=armv8-a)
        target_compile_definitions(tstt_k_neon PRIVATE TSTT_NO_DOTPROD TSTT_EMIT_ARM64_TABLES TSTT_KNAME=tstt_kernels_neon)

        add_library(tstt_k_dotprod OBJECT "${TSTT_SOURCE_DIR}/src/kernels_arm64_sdot.c")
        set_target_properties(tstt_k_dotprod PROPERTIES C_STANDARD 99 C_STANDARD_REQUIRED ON POSITION_INDEPENDENT_CODE ON)
        target_include_directories(tstt_k_dotprod PRIVATE "${TSTT_SOURCE_DIR}/src")
        target_compile_options(tstt_k_dotprod PRIVATE -O3 -Wno-unused-function -march=armv8.2-a+dotprod)
        target_compile_definitions(tstt_k_dotprod PRIVATE TSTT_KNAME=tstt_kernels_dotprod)

        add_library(tstt_k_fp16 OBJECT "${TSTT_SOURCE_DIR}/src/kernels_arm64_fp16.c")
        set_target_properties(tstt_k_fp16 PROPERTIES C_STANDARD 99 C_STANDARD_REQUIRED ON POSITION_INDEPENDENT_CODE ON)
        target_include_directories(tstt_k_fp16 PRIVATE "${TSTT_SOURCE_DIR}/src")
        target_compile_options(tstt_k_fp16 PRIVATE -O3 -Wno-unused-function -march=armv8.2-a+dotprod+fp16)
        target_compile_definitions(tstt_k_fp16 PRIVATE TSTT_KNAME=tstt_kernels_fp16)

        list(APPEND _hanami_tstt_objs
            $<TARGET_OBJECTS:tstt_k_neon>
            $<TARGET_OBJECTS:tstt_k_dotprod>
            $<TARGET_OBJECTS:tstt_k_fp16>)
    elseif(ANDROID_ABI STREQUAL "x86_64")
        target_compile_definitions(tstt_common PRIVATE TSTT_DISPATCH_X86)

        add_library(tstt_k_base OBJECT "${TSTT_SOURCE_DIR}/src/kernels.c")
        set_target_properties(tstt_k_base PROPERTIES C_STANDARD 99 C_STANDARD_REQUIRED ON POSITION_INDEPENDENT_CODE ON)
        target_include_directories(tstt_k_base PRIVATE "${TSTT_SOURCE_DIR}/src")
        target_compile_options(tstt_k_base PRIVATE -O3 -Wno-unused-function)
        target_compile_definitions(tstt_k_base PRIVATE TSTT_KNAME=tstt_kernels_base)

        add_library(tstt_k_avx2 OBJECT "${TSTT_SOURCE_DIR}/src/kernels.c")
        set_target_properties(tstt_k_avx2 PROPERTIES C_STANDARD 99 C_STANDARD_REQUIRED ON POSITION_INDEPENDENT_CODE ON)
        target_include_directories(tstt_k_avx2 PRIVATE "${TSTT_SOURCE_DIR}/src")
        target_compile_options(tstt_k_avx2 PRIVATE -O3 -Wno-unused-function -mavx2 -mfma)
        target_compile_definitions(tstt_k_avx2 PRIVATE TSTT_EMIT_X86_VNNI_TABLE TSTT_KNAME=tstt_kernels_avx2)

        add_library(tstt_k_vnni OBJECT "${TSTT_SOURCE_DIR}/src/kernels_x86_vnni.c")
        set_target_properties(tstt_k_vnni PROPERTIES C_STANDARD 99 C_STANDARD_REQUIRED ON POSITION_INDEPENDENT_CODE ON)
        target_include_directories(tstt_k_vnni PRIVATE "${TSTT_SOURCE_DIR}/src")
        target_compile_options(tstt_k_vnni PRIVATE -O3 -Wno-unused-function -mavx2 -mfma -mavxvnni)
        target_compile_definitions(tstt_k_vnni PRIVATE TSTT_KNAME=tstt_kernels_vnni)

        list(APPEND _hanami_tstt_objs
            $<TARGET_OBJECTS:tstt_k_base>
            $<TARGET_OBJECTS:tstt_k_avx2>
            $<TARGET_OBJECTS:tstt_k_vnni>)
    else()
        add_library(tstt_k_default OBJECT "${TSTT_SOURCE_DIR}/src/kernels.c")
        set_target_properties(tstt_k_default PROPERTIES C_STANDARD 99 C_STANDARD_REQUIRED ON POSITION_INDEPENDENT_CODE ON)
        target_include_directories(tstt_k_default PRIVATE "${TSTT_SOURCE_DIR}/src")
        target_compile_options(tstt_k_default PRIVATE -O3 -Wno-unused-function)
        list(APPEND _hanami_tstt_objs $<TARGET_OBJECTS:tstt_k_default>)
    endif()

    add_library(tstt_core STATIC ${_hanami_tstt_objs})
    target_compile_definitions(lfm3pocket PRIVATE HANAMI_TSTT=1)
    target_include_directories(lfm3pocket PRIVATE "${TSTT_SOURCE_DIR}/src")
    target_link_libraries(lfm3pocket PRIVATE tstt_core m)
    set(_hanami_tstt_enabled ON)
endif()
if(HANAMI_REQUIRE_TSTT AND NOT _hanami_tstt_enabled)
    message(FATAL_ERROR
        "HANAMI_REQUIRE_TSTT=ON but third_party/tstt/src/tstt.h was not found. "
        "Run scripts/fetch-tstt.sh (pinned in vendor/TSTT_TAG) before assembling the APK.")
endif()

target_link_libraries(lfm3pocket PRIVATE llama mtmd ggml android log dl)
