cmake_minimum_required(VERSION 3.22.1)
project(wavtape_audio LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
include(FetchContent)

set(OBOE_DISABLE_CONVERSION ON CACHE BOOL "Disable PCM conversion in the native stream" FORCE)
FetchContent_Declare(oboe
    URL https://codeload.github.com/google/oboe/tar.gz/refs/tags/1.11.0
    URL_HASH SHA256=0ccf2110640a2b4489f1c93a404f2978656b434d8c5dc9cb6258f9cc95c79b15)
FetchContent_Declare(libusb
    URL https://codeload.github.com/libusb/libusb/tar.gz/refs/tags/v1.0.29
    URL_HASH SHA256=7c2dd39c0b2589236e48c93247c986ae272e27570942b4163cb00a060fcf1b74)
FetchContent_MakeAvailable(oboe libusb)

# Build the unmodified Android libusb sources as a replaceable shared library.
add_library(wavtape_libusb SHARED
    ${libusb_SOURCE_DIR}/libusb/core.c
    ${libusb_SOURCE_DIR}/libusb/descriptor.c
    ${libusb_SOURCE_DIR}/libusb/hotplug.c
    ${libusb_SOURCE_DIR}/libusb/io.c
    ${libusb_SOURCE_DIR}/libusb/strerror.c
    ${libusb_SOURCE_DIR}/libusb/sync.c
    ${libusb_SOURCE_DIR}/libusb/os/events_posix.c
    ${libusb_SOURCE_DIR}/libusb/os/linux_netlink.c
    ${libusb_SOURCE_DIR}/libusb/os/linux_usbfs.c
    ${libusb_SOURCE_DIR}/libusb/os/threads_posix.c)
target_include_directories(wavtape_libusb
    PUBLIC ${libusb_SOURCE_DIR}/libusb
    PRIVATE ${libusb_SOURCE_DIR}/android ${libusb_SOURCE_DIR}/libusb/os)
target_link_libraries(wavtape_libusb PRIVATE log)
target_link_options(wavtape_libusb PRIVATE "-Wl,-z,max-page-size=16384")

add_library(wavtape_audio SHARED exclusive_pcm.cpp usb_pcm.cpp dsd_decimator_jni.cpp)
target_compile_options(wavtape_audio PRIVATE -Wall -Wextra -fvisibility=hidden)
target_link_libraries(wavtape_audio PRIVATE oboe wavtape_libusb log)
target_link_options(wavtape_audio PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--exclude-libs,ALL")

# The LGPL DST derivative is independently replaceable. Its corresponding
# source and build instructions ship with the application repository.
add_library(wavtape_dst SHARED dst_frame.cpp dst_jni.cpp)
target_compile_options(wavtape_dst PRIVATE -Wall -Wextra -fvisibility=hidden)
target_link_options(wavtape_dst PRIVATE "-Wl,-z,max-page-size=16384")

include(lossless_decoder.cmake)
