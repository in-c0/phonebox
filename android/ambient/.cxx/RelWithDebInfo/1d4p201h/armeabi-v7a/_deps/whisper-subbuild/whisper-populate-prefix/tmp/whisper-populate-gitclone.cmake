
if(NOT "/home/claude/phonebox/android/ambient/.cxx/RelWithDebInfo/1d4p201h/armeabi-v7a/_deps/whisper-subbuild/whisper-populate-prefix/src/whisper-populate-stamp/whisper-populate-gitinfo.txt" IS_NEWER_THAN "/home/claude/phonebox/android/ambient/.cxx/RelWithDebInfo/1d4p201h/armeabi-v7a/_deps/whisper-subbuild/whisper-populate-prefix/src/whisper-populate-stamp/whisper-populate-gitclone-lastrun.txt")
  message(STATUS "Avoiding repeated git clone, stamp file is up to date: '/home/claude/phonebox/android/ambient/.cxx/RelWithDebInfo/1d4p201h/armeabi-v7a/_deps/whisper-subbuild/whisper-populate-prefix/src/whisper-populate-stamp/whisper-populate-gitclone-lastrun.txt'")
  return()
endif()

execute_process(
  COMMAND ${CMAKE_COMMAND} -E rm -rf "/home/claude/phonebox/android/ambient/.cxx/RelWithDebInfo/1d4p201h/armeabi-v7a/_deps/whisper-src"
  RESULT_VARIABLE error_code
  )
if(error_code)
  message(FATAL_ERROR "Failed to remove directory: '/home/claude/phonebox/android/ambient/.cxx/RelWithDebInfo/1d4p201h/armeabi-v7a/_deps/whisper-src'")
endif()

# try the clone 3 times in case there is an odd git clone issue
set(error_code 1)
set(number_of_tries 0)
while(error_code AND number_of_tries LESS 3)
  execute_process(
    COMMAND "/usr/bin/git"  clone --no-checkout --config "advice.detachedHead=false" "https://github.com/ggml-org/whisper.cpp" "whisper-src"
    WORKING_DIRECTORY "/home/claude/phonebox/android/ambient/.cxx/RelWithDebInfo/1d4p201h/armeabi-v7a/_deps"
    RESULT_VARIABLE error_code
    )
  math(EXPR number_of_tries "${number_of_tries} + 1")
endwhile()
if(number_of_tries GREATER 1)
  message(STATUS "Had to git clone more than once:
          ${number_of_tries} times.")
endif()
if(error_code)
  message(FATAL_ERROR "Failed to clone repository: 'https://github.com/ggml-org/whisper.cpp'")
endif()

execute_process(
  COMMAND "/usr/bin/git"  checkout 197887742188b0ca0368e350b6815e57a80e1375 --
  WORKING_DIRECTORY "/home/claude/phonebox/android/ambient/.cxx/RelWithDebInfo/1d4p201h/armeabi-v7a/_deps/whisper-src"
  RESULT_VARIABLE error_code
  )
if(error_code)
  message(FATAL_ERROR "Failed to checkout tag: '197887742188b0ca0368e350b6815e57a80e1375'")
endif()

set(init_submodules TRUE)
if(init_submodules)
  execute_process(
    COMMAND "/usr/bin/git"  submodule update --recursive --init 
    WORKING_DIRECTORY "/home/claude/phonebox/android/ambient/.cxx/RelWithDebInfo/1d4p201h/armeabi-v7a/_deps/whisper-src"
    RESULT_VARIABLE error_code
    )
endif()
if(error_code)
  message(FATAL_ERROR "Failed to update submodules in: '/home/claude/phonebox/android/ambient/.cxx/RelWithDebInfo/1d4p201h/armeabi-v7a/_deps/whisper-src'")
endif()

# Complete success, update the script-last-run stamp file:
#
execute_process(
  COMMAND ${CMAKE_COMMAND} -E copy
    "/home/claude/phonebox/android/ambient/.cxx/RelWithDebInfo/1d4p201h/armeabi-v7a/_deps/whisper-subbuild/whisper-populate-prefix/src/whisper-populate-stamp/whisper-populate-gitinfo.txt"
    "/home/claude/phonebox/android/ambient/.cxx/RelWithDebInfo/1d4p201h/armeabi-v7a/_deps/whisper-subbuild/whisper-populate-prefix/src/whisper-populate-stamp/whisper-populate-gitclone-lastrun.txt"
  RESULT_VARIABLE error_code
  )
if(error_code)
  message(FATAL_ERROR "Failed to copy script-last-run stamp file: '/home/claude/phonebox/android/ambient/.cxx/RelWithDebInfo/1d4p201h/armeabi-v7a/_deps/whisper-subbuild/whisper-populate-prefix/src/whisper-populate-stamp/whisper-populate-gitclone-lastrun.txt'")
endif()

