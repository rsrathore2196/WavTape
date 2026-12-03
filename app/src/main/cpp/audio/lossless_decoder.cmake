include(ExternalProject)
find_program(WAVTAPE_MAKE NAMES gmake make
    HINTS
        "${CMAKE_ANDROID_NDK}/prebuilt/${ANDROID_HOST_TAG}/bin"
        "${ANDROID_NDK}/prebuilt/${ANDROID_HOST_TAG}/bin"
    NO_CMAKE_FIND_ROOT_PATH
    REQUIRED)

set(lossless_cross)
if(ANDROID)
    # The NDK's API-suffixed targets select the same libc and instruction
    # set as the app. FFmpeg uses its own Makefiles.
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(lossless_arch aarch64)
        set(lossless_target aarch64-linux-android)
    elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
        set(lossless_arch arm)
        set(lossless_target armv7a-linux-androideabi)
    elseif(ANDROID_ABI STREQUAL "x86")
        set(lossless_arch x86)
        set(lossless_target i686-linux-android)
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(lossless_arch x86_64)
        set(lossless_target x86_64-linux-android)
    else()
        message(FATAL_ERROR "No lossless decoder target for ${ANDROID_ABI}")
    endif()
    list(APPEND lossless_cross --enable-cross-compile --target-os=android --arch=${lossless_arch}
        --extra-cflags=--target=${lossless_target}${ANDROID_PLATFORM_LEVEL}
        --extra-ldflags=--target=${lossless_target}${ANDROID_PLATFORM_LEVEL}
        --host-cc=${CMAKE_C_COMPILER}
        --host-cflags=--target=${lossless_target}${ANDROID_PLATFORM_LEVEL}
        --host-ldflags=--target=${lossless_target}${ANDROID_PLATFORM_LEVEL}
        --ar=${CMAKE_AR} --ranlib=${CMAKE_RANLIB} --nm=${CMAKE_NM} --strip=${CMAKE_STRIP})
endif()

set(decoder_build "${CMAKE_CURRENT_BINARY_DIR}/lossless")
ExternalProject_Add(wavtape_lossless_source
    URL https://ffmpeg.org/releases/ffmpeg-8.0.2.tar.xz
    URL_HASH SHA256=5d16962332603c427b3d0887fc12b9166d6ee2cb1108b1865dd2d5eb06a09505
    BINARY_DIR "${decoder_build}"
    CONFIGURE_COMMAND <SOURCE_DIR>/configure
        --cc=${CMAKE_C_COMPILER} ${lossless_cross}
        --disable-all --disable-autodetect --disable-asm --disable-network --disable-doc
        --disable-programs --disable-gpl --disable-nonfree --disable-debug --enable-pic
        --enable-avcodec --enable-avutil --enable-decoder=flac,alac
    BUILD_COMMAND "${WAVTAPE_MAKE}" -j2 libavcodec/libavcodec.a libavutil/libavutil.a
    BUILD_BYPRODUCTS "${decoder_build}/libavcodec/libavcodec.a" "${decoder_build}/libavutil/libavutil.a"
    INSTALL_COMMAND "")
ExternalProject_Get_Property(wavtape_lossless_source SOURCE_DIR)
add_library(wavtape_lossless SHARED lossless_decoder_jni.cpp)
add_dependencies(wavtape_lossless wavtape_lossless_source)
target_include_directories(wavtape_lossless PRIVATE "${SOURCE_DIR}" "${decoder_build}")
target_compile_options(wavtape_lossless PRIVATE -Wall -Wextra -fvisibility=hidden)
target_link_libraries(wavtape_lossless PRIVATE
    "${decoder_build}/libavcodec/libavcodec.a" "${decoder_build}/libavutil/libavutil.a" m)
target_link_options(wavtape_lossless PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--exclude-libs,ALL")
