# whisper.cpp (Spracherkennung des Begleiters) per FetchContent – gebaut wird nur src/whisper.cpp als statische Bibliothek
# gegen das ggml, das SwbhLlama.cmake schon als DLL baut.
#
# Warum kein add_subdirectory von whisper.cpp: Dessen CMakeLists bringt ein eigenes ggml mit. Zwei ggml.dll in einem
# Prozess teilen sich keinen Geräte-Registry – whisper sähe die von accel::Runtime geladenen Kerne (Vulkan, CUDA) nicht,
# und Symbole gleichen Namens aus zwei DLLs sind eine Fehlerquelle für sich. Deshalb der Commit mit denselben
# ggml-Headern wie llama.cpp (seit 2026-12-07 master-Commit 140136ef ↔ b13046, deps.lock.json).
#
# Wie llama.cpp als C++17, /utf-8, keine eigenen Warnstufen (Fremdcode).

include_guard(GLOBAL)
include(FetchContent)

string(JSON SWBH_WHISPER_REPO GET "${SWBH_LOCK_JSON}" fetchcontent whisper.cpp repository)
string(JSON SWBH_WHISPER_COMMIT GET "${SWBH_LOCK_JSON}" fetchcontent whisper.cpp commit)

FetchContent_Declare(whisper
    GIT_REPOSITORY "${SWBH_WHISPER_REPO}"
    GIT_TAG "${SWBH_WHISPER_COMMIT}"
    GIT_SHALLOW FALSE
    SOURCE_SUBDIR cs-nur-holen)
FetchContent_MakeAvailable(whisper)

# ggml-Gleichstand prüfen: whisper.cpp wird gegen DIE ggml-Header von llama.cpp übersetzt, dessen DLL zur Laufzeit
# antwortet. Vorher (bis 2026-12-07) verglich die Prüfung nur GGML_VERSION_MAJOR/MINOR/PATCH – zwei Stände mit
# derselben Nummer, aber anderen Strukturen oder Aufzählungen kämen durch und fielen erst als Absturz zur Laufzeit
# auf. Jetzt muss jede Datei in ggml/include auf beiden Seiten byte-gleich sein. Wer llama.cpp hebt, hebt whisper.cpp
# auf einen Commit mit gleichen Headern (GitHub-API: Git-Baum ggml/include vergleichen).
file(GLOB _swbh_lh RELATIVE "${llama_SOURCE_DIR}/ggml/include" "${llama_SOURCE_DIR}/ggml/include/*.h")
file(GLOB _swbh_wh RELATIVE "${whisper_SOURCE_DIR}/ggml/include" "${whisper_SOURCE_DIR}/ggml/include/*.h")
list(SORT _swbh_lh)
list(SORT _swbh_wh)
if(NOT _swbh_lh STREQUAL _swbh_wh)
    message(FATAL_ERROR "ggml-Header in whisper.cpp (${_swbh_wh}) ≠ in llama.cpp (${_swbh_lh}) – beide auf denselben Stand heben.")
endif()
foreach(_swbh_h IN LISTS _swbh_lh)
    file(SHA256 "${llama_SOURCE_DIR}/ggml/include/${_swbh_h}" _swbh_a)
    file(SHA256 "${whisper_SOURCE_DIR}/ggml/include/${_swbh_h}" _swbh_b)
    if(NOT _swbh_a STREQUAL _swbh_b)
        message(FATAL_ERROR "ggml/include/${_swbh_h} unterscheidet sich zwischen whisper.cpp und llama.cpp – beide auf denselben Stand heben.")
    endif()
endforeach()
# Version für WHISPER_VERSION (sonst aus whisper.cpps eigenem CMake): der Tag aus deps.lock.json.
string(JSON _swbh_wv GET "${SWBH_LOCK_JSON}" fetchcontent whisper.cpp tag)
message(STATUS "whisper.cpp ${_swbh_wv} (${SWBH_WHISPER_COMMIT}), ggml geteilt mit llama.cpp")

# Quellen wie das Ziel „whisper“ in whisper.cpps src/CMakeLists.txt. Seit dem master-Stand 140136ef ruft whisper.cpp
# whisper_aneforge_* unbedingt auf; außerhalb von Apple Silicon ist whisper-aneforge.cpp ein leerer Stub (gemessen
# 2026-12-07: ohne ihn LNK2019 in swbh_test_voice). Wer das Ziel hier ändert, gleicht es mit der Liste dort ab.
add_library(swbh_whisper_lib STATIC
    "${whisper_SOURCE_DIR}/src/whisper.cpp"
    "${whisper_SOURCE_DIR}/src/aneforge/whisper-aneforge.cpp"
    "${whisper_SOURCE_DIR}/include/whisper.h")
target_include_directories(swbh_whisper_lib
    PUBLIC "${whisper_SOURCE_DIR}/include"
    PRIVATE "${whisper_SOURCE_DIR}/src")
target_link_libraries(swbh_whisper_lib PUBLIC ggml ggml-base)
set_target_properties(swbh_whisper_lib PROPERTIES CXX_STANDARD 17 CXX_STANDARD_REQUIRED ON FOLDER "third_party")
target_compile_options(swbh_whisper_lib PRIVATE "$<$<COMPILE_LANGUAGE:C,CXX>:/utf-8>")
# WHISPER_VERSION setzt sonst whisper.cpps eigenes CMake (src/CMakeLists.txt), das hier nicht läuft.
target_compile_definitions(swbh_whisper_lib PRIVATE WHISPER_VERSION="${_swbh_wv}" _CRT_SECURE_NO_WARNINGS)
