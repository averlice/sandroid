cmake_minimum_required(VERSION 3.22.1)
project(sandroid LANGUAGES C ASM)

set(ROOT "${CMAKE_CURRENT_LIST_DIR}/../../../..")
set(ENGINE "${ROOT}/Engine")
set(BRIDGE "${ROOT}/Shared/Bridge")

option(SANDROID_FLITE "Include the Flite (kal16) voice" ON)

file(GLOB SAM CONFIGURE_DEPENDS "${ENGINE}/sam/*.c")
file(GLOB ANNA CONFIGURE_DEPENDS "${ENGINE}/anna/*.c")
file(GLOB ONECORE CONFIGURE_DEPENDS "${ENGINE}/onecore/*.c")
file(GLOB SAPI4 CONFIGURE_DEPENDS "${ENGINE}/sapi4/src/*.c" "${ENGINE}/sapi4/lib/*.c" "${ENGINE}/sapi4/port/*.c")
file(GLOB OPENTV CONFIGURE_DEPENDS "${ENGINE}/opentv/src/engine/*.c" "${ENGINE}/opentv/src/port/*.c")
file(GLOB FLITE CONFIGURE_DEPENDS
    "${ENGINE}/flite/src/cg/*.c" "${ENGINE}/flite/src/hrg/*.c" "${ENGINE}/flite/src/lexicon/*.c"
    "${ENGINE}/flite/src/regex/*.c" "${ENGINE}/flite/src/speech/*.c" "${ENGINE}/flite/src/stats/*.c"
    "${ENGINE}/flite/src/synth/*.c" "${ENGINE}/flite/src/wavesynth/*.c"
    "${ENGINE}/flite/src/audio/*.c" "${ENGINE}/flite/src/utils/*.c"
    "${ENGINE}/flite/lang/usenglish/*.c" "${ENGINE}/flite/lang/cmulex/*.c" "${ENGINE}/flite/lang/cmu_us_kal16/*.c")
# Data fragments included by cmu_lex_entries.c / cmu_lex_data.c, not translation units of their own.
list(REMOVE_ITEM FLITE
    "${ENGINE}/flite/lang/cmulex/cmu_lex_data_raw.c"
    "${ENGINE}/flite/lang/cmulex/cmu_lex_num_bytes.c"
    "${ENGINE}/flite/lang/cmulex/cmu_lex_entries_huff_table.c"
    "${ENGINE}/flite/lang/cmulex/cmu_lex_phones_huff_table.c")

set(BRIDGES
    "${BRIDGE}/cv_bridge.c"
    "${BRIDGE}/cv_resample.c"
    "${BRIDGE}/cv4n_bridge.c"
    "${BRIDGE}/cvt_bridge.c"
    "${BRIDGE}/cva_bridge.c"
    "${BRIDGE}/cvo_bridge.c"
    "${BRIDGE}/cvn_bridge.c"
    "${BRIDGE}/cvf_bridge.c"
    "${CMAKE_CURRENT_LIST_DIR}/sandroid_jni.c")

# Track adding/removing the optional tables so a previously configured build
# switches between the real engine and placeholder without clearing its cache.
file(GLOB TRUVOICE_TABLES CONFIGURE_DEPENDS "${ROOT}/TruVoiceData/tvdata.s")
if(TRUVOICE_TABLES)
    list(APPEND BRIDGES "${TRUVOICE_TABLES}")
    set(TRUVOICE_SOURCES ${OPENTV} "${BRIDGE}/cvt_bridge.c")
else()
    message(WARNING "TruVoiceData/tvdata.s missing: building a non-speaking TruVoice placeholder. Stage it with make truvoice-data to enable TruVoice.")
    set(TRUVOICE_SOURCES "${CMAKE_CURRENT_LIST_DIR}/truvoice_stub.c")
endif()

list(REMOVE_ITEM BRIDGES "${BRIDGE}/cvt_bridge.c")
if(NOT SANDROID_FLITE)
    set(FLITE "")
    list(REMOVE_ITEM BRIDGES "${BRIDGE}/cvf_bridge.c")
endif()
add_library(sandroid SHARED ${SAM} ${ANNA} ${ONECORE} ${SAPI4} ${TRUVOICE_SOURCES} ${FLITE} ${BRIDGES})
target_include_directories(sandroid PRIVATE
    "${ENGINE}/sam" "${ENGINE}/anna" "${ENGINE}/onecore"
    "${ENGINE}/sapi4/src" "${ENGINE}/sapi4/lib" "${ENGINE}/sapi4/port"
    "${ENGINE}/opentv/src" "${ENGINE}/opentv/include" "${ENGINE}/opentv/generated"
    "${ENGINE}/flite/include" "${ENGINE}/flite/lang/usenglish" "${ENGINE}/flite/lang/cmulex"
    "${ENGINE}/flite/lang/cmu_us_kal16" "${ENGINE}/flite/src/synth"
    "${BRIDGE}")
target_compile_definitions(sandroid PRIVATE CV_NO_DEBUG_ENV=1 $<$<BOOL:${SANDROID_FLITE}>:SANDROID_FLITE=1>)
set_source_files_properties(${SAPI4} PROPERTIES COMPILE_OPTIONS "-fno-builtin")
# Flite exports lex_lookup, the same name the SAPI 4 engine does; keep Flite's inside the library.
if(FLITE)
    set_source_files_properties(${FLITE} PROPERTIES COMPILE_DEFINITIONS "lex_lookup=flite_lex_lookup")
endif()
target_compile_options(sandroid PRIVATE
    $<$<COMPILE_LANGUAGE:C>:-O2>
    $<$<COMPILE_LANGUAGE:C>:-fno-fast-math>
    $<$<COMPILE_LANGUAGE:C>:-ffp-contract=off>
    $<$<COMPILE_LANGUAGE:C>:-fwrapv>
    $<$<COMPILE_LANGUAGE:C>:-fno-strict-aliasing>
    $<$<COMPILE_LANGUAGE:C>:-Wno-unused-parameter>)
target_link_options(sandroid PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(sandroid log m dl)
