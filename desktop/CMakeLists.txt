cmake_minimum_required(VERSION 3.24)
project(ZuwwiksDownloader VERSION 0.3.6 LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
option(ZUWWIKS_BUNDLE_QT "Install Qt libraries and QML modules with the application" OFF)
option(ZUWWIKS_STATIC_QT "Link against an installed static Qt SDK" OFF)
if(ZUWWIKS_BUNDLE_QT)
    find_program(QT_DEPLOY_PATCHELF_EXECUTABLE patchelf REQUIRED)
    set(QT_DEPLOY_USE_PATCHELF ON)
    set(QT_MIN_VERSION 6.10)
else()
    set(QT_MIN_VERSION 6.8)
endif()
find_package(Qt6 ${QT_MIN_VERSION} REQUIRED COMPONENTS Quick QuickControls2 Gui DBus)
qt_standard_project_setup(REQUIRES 6.8)
if(ZUWWIKS_STATIC_QT)
    get_target_property(QT_CORE_TYPE Qt6::Core TYPE)
    if(NOT QT_CORE_TYPE STREQUAL "STATIC_LIBRARY")
        message(FATAL_ERROR "ZUWWIKS_STATIC_QT requires a static Qt SDK. Set CMAKE_PREFIX_PATH to its installation.")
    endif()
    find_package(Qt6 REQUIRED COMPONENTS WaylandClient)
    if(NOT TARGET Qt6::QWaylandIntegrationPlugin OR NOT TARGET Qt6::QWaylandXdgShellIntegrationPlugin)
        message(FATAL_ERROR "The static Qt SDK must include Wayland and xdg-shell platform plugins.")
    endif()
endif()

get_filename_component(ROOT "${CMAKE_CURRENT_SOURCE_DIR}/.." ABSOLUTE)
set(RUST_TARGET_DIR "${CMAKE_BINARY_DIR}/rust" CACHE PATH "Cargo target directory")
find_program(CARGO_EXECUTABLE cargo REQUIRED)
file(GLOB_RECURSE RUST_SOURCES CONFIGURE_DEPENDS "${ROOT}/core/src/*.rs")
set(RUST_LIBRARY "${RUST_TARGET_DIR}/release/libzuwwiks_core.a")
add_custom_command(OUTPUT "${RUST_LIBRARY}"
    COMMAND "${CMAKE_COMMAND}" -E env "CARGO_TARGET_DIR=${RUST_TARGET_DIR}" "${CARGO_EXECUTABLE}" build --release --locked -p zuwwiks-core
    WORKING_DIRECTORY "${ROOT}"
    DEPENDS ${RUST_SOURCES} "${ROOT}/core/Cargo.toml" "${ROOT}/Cargo.toml" "${ROOT}/Cargo.lock"
        "${ROOT}/engines/ffmpeg-builds.json"
    VERBATIM)
add_custom_target(rust_core DEPENDS "${RUST_LIBRARY}")
qt_add_executable(zuwwiks-downloader main.cpp backend.cpp backend.h)
# Use GOT references for Qt data symbols across distro Qt builds.
target_compile_options(zuwwiks-downloader PRIVATE -fPIC)
add_dependencies(zuwwiks-downloader rust_core)
target_link_libraries(zuwwiks-downloader PRIVATE Qt6::Quick Qt6::QuickControls2 Qt6::Gui Qt6::DBus "${RUST_LIBRARY}" dl pthread m)
if(ZUWWIKS_STATIC_QT)
    qt_import_plugins(zuwwiks-downloader INCLUDE Qt6::QWaylandIntegrationPlugin Qt6::QWaylandXdgShellIntegrationPlugin)
endif()
target_compile_definitions(zuwwiks-downloader PRIVATE ZUWWIKS_SOURCE_DIR="${ROOT}" ZUWWIKS_VERSION="${PROJECT_VERSION}")
set_source_files_properties(../assets/icon.svg PROPERTIES QT_RESOURCE_ALIAS assets/icon.svg)
set_source_files_properties(../assets/material-symbols-rounded.ttf PROPERTIES QT_RESOURCE_ALIAS assets/material-symbols-rounded.ttf)
set_source_files_properties(../locales/en.json PROPERTIES QT_RESOURCE_ALIAS locales/en.json)
set_source_files_properties(../locales/uk.json PROPERTIES QT_RESOURCE_ALIAS locales/uk.json)
qt_add_qml_module(zuwwiks-downloader
    URI Zuwwiks
    VERSION 1.0
    QML_FILES
        qml/Main.qml
        qml/MButton.qml
        qml/MChoice.qml
        qml/JobCard.qml
        qml/JobList.qml
        qml/SettingsPage.qml
        qml/LogsPage.qml
    SOURCES joblistmodel.cpp joblistmodel.h
    RESOURCES ../assets/icon.svg ../assets/material-symbols-rounded.ttf ../locales/en.json ../locales/uk.json
)
install(TARGETS zuwwiks-downloader RUNTIME DESTINATION bin)
if(ZUWWIKS_BUNDLE_QT AND NOT ZUWWIKS_STATIC_QT)
    qt_generate_deploy_qml_app_script(
        TARGET zuwwiks-downloader OUTPUT_SCRIPT qt_deploy_script NO_TRANSLATIONS
        EXCLUDE_PLUGIN_TYPES generic imageformats networkinformation platformthemes printsupport qmltooling sqldrivers
        INCLUDE_PLUGINS qwayland qxcb qoffscreen qgif qjpeg qsvg qwebp
        POST_EXCLUDE_REGEXES /ld-linux[^/]*$ /libc[.]so[.] /libm[.]so[.] /libmvec[.]so[.]
            /libpthread[.]so[.] /libdl[.]so[.] /librt[.]so[.] /libresolv[.]so[.] /libutil[.]so[.] /libanl[.]so[.]
            /libglib-2[.]0[.]so[.] /libgobject-2[.]0[.]so[.] /libgmodule-2[.]0[.]so[.] /libgio-2[.]0[.]so[.]
            /libgthread-2[.]0[.]so[.])
    install(SCRIPT "${qt_deploy_script}")
    install(CODE "
        file(GLOB libraries LIST_DIRECTORIES FALSE \"\$ENV{DESTDIR}\${CMAKE_INSTALL_PREFIX}/${CMAKE_INSTALL_LIBDIR}/*.so.*\")
        foreach(library IN LISTS libraries)
            if(NOT IS_SYMLINK \"\${library}\")
                execute_process(COMMAND \"${QT_DEPLOY_PATCHELF_EXECUTABLE}\" --set-rpath \"\$ORIGIN\" \"\${library}\"
                    COMMAND_ERROR_IS_FATAL ANY)
            endif()
        endforeach()")
endif()
install(FILES "${ROOT}/assets/com.zuwwiks.downloader.desktop" DESTINATION share/applications)
install(FILES "${ROOT}/assets/icon.svg" DESTINATION share/icons/hicolor/scalable/apps RENAME com.zuwwiks.downloader.svg)
install(FILES "${ROOT}/engines/worker.py" DESTINATION share/zuwwiks-downloader)
install(DIRECTORY "${ROOT}/.engines/modules/" DESTINATION share/zuwwiks-downloader/modules OPTIONAL)

install(PROGRAMS "${ROOT}/.engines/qjs" DESTINATION share/zuwwiks-downloader OPTIONAL)
install(FILES "${ROOT}/assets/material-symbols-license.txt" DESTINATION share/zuwwiks-downloader)

if(ZUWWIKS_BUNDLE_QT OR ZUWWIKS_STATIC_QT)
    install(DIRECTORY "${ROOT}/.engines/ffmpeg/" DESTINATION share/zuwwiks-downloader/ffmpeg USE_SOURCE_PERMISSIONS)
    install(DIRECTORY "${ROOT}/.engines/python/" DESTINATION share/zuwwiks-downloader/python USE_SOURCE_PERMISSIONS)
endif()
