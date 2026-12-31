get_filename_component(ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
set(PREPARE "${ROOT}/tools/tinyasr/prepare.py")
set(RUNTIME "${CMAKE_CURRENT_BINARY_DIR}/libtinyasr.a")
set(HEADER "${CMAKE_CURRENT_BINARY_DIR}/tinyasr.h")
set(LID_HEADER "${CMAKE_CURRENT_BINARY_DIR}/tinylid.h")

# Only the selected Android ABI is compiled. Cargo shares its cache across build types.
add_custom_command(OUTPUT "${RUNTIME}" "${HEADER}" "${LID_HEADER}"
    COMMAND python3 -B "${PREPARE}" native "${CMAKE_CURRENT_BINARY_DIR}" "${ANDROID_ABI}"
    DEPENDS "${PREPARE}"
    VERBATIM)
add_library(golos_tinyasr SHARED tinyasr_jni.c "${HEADER}" "${LID_HEADER}")
target_include_directories(golos_tinyasr PRIVATE "${CMAKE_CURRENT_BINARY_DIR}")
target_compile_options(golos_tinyasr PRIVATE -std=c11 -O2 -Wall -Wextra -Werror)
target_link_libraries(golos_tinyasr PRIVATE "${RUNTIME}" m dl log)
target_link_options(golos_tinyasr PRIVATE "-Wl,-z,defs,-z,max-page-size=16384,--exclude-libs,ALL,--gc-sections")
