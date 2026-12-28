import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Layouts
import QtQuick.Window

ApplicationWindow {
    id: window
    required property var backend
    width: Math.min(1160, Screen.width || 1160, Screen.desktopAvailableWidth || 1160)
    height: Math.min(790, Screen.height || 790, Screen.desktopAvailableHeight || 790)
    minimumWidth: 480
    minimumHeight: 400
    visible: true
    title: "Zuwwiks Downloader"
    property var colors: backend.colors.primary ? backend.colors : ({
        primary: "#6750a4", on_primary: "#ffffff", primary_container: "#eaddff",
        on_primary_container: "#21005d", secondary_container: "#e8def8",
        on_secondary_container: "#1d192b", secondary: "#625b71", tertiary: "#7d5260",
        surface: "#faf8ff", surface_container_low: "#f3eff7", surface_container: "#eee9f1",
        surface_container_high: "#e8e3eb", surface_container_highest: "#e2dce5",
        on_surface: "#1d1b20", on_surface_variant: "#49454f", outline: "#79747e",
        outline_variant: "#cac4d0", error: "#ba1a1a", error_container: "#ffdad6",
        on_error_container: "#410002"
    })
    property int page: 0
    property real fileJobId: 0
    property var fileJob: null
    property string pendingDelete: ""
    property string fileQuery: ""
    property var probe: backend.state.probe || {}
    property var media: probe.media || null
    property bool useAccount: false
    property string selectedMode: "video"
    property string lastUrl: ""
    property string message: ""
    readonly property bool wide: width >= 900
    readonly property bool showRecent: width >= 1050
    readonly property bool shortWindow: height < 530
    readonly property var pageTitles: [qsTr("Главная"), qsTr("Загрузки"), qsTr("История"), qsTr("Настройки"), qsTr("Логи")]
    color: colors.surface
    font.family: "Inter"
    palette.window: colors.surface
    palette.windowText: colors.on_surface
    palette.text: colors.on_surface
    palette.base: colors.surface_container
    palette.button: colors.surface_container_high
    palette.buttonText: colors.on_surface
    palette.highlight: colors.primary
    palette.highlightedText: colors.on_primary

    function showFiles(id) {
        fileJobId = id
        fileJob = backend.job(id)
        fileQuery = ""
        fileDialog.open()
    }
    function confirmDelete(jobId, path) { fileJobId = jobId; pendingDelete = path; deleteFileDialog.open() }
    function thumbnailAvailable() {
        return media && media.kind !== "image" && media.kind !== "spotify"
            && (media.thumbnail || media.count > 1 || media.kind === "playlist")
    }
    function fileType(file) {
        switch (file.kind) {
        case "video": return qsTr("Видео")
        case "audio": return qsTr("Аудио")
        case "image": return qsTr("Фото")
        case "thumbnail": return qsTr("Обложка")
        case "subtitle": return qsTr("Субтитры")
        default: return qsTr("Файл")
        }
    }
    function coverSupported() { return media && !media.gallery_video && !["aac", "wav", "webm"].includes(formatChoices()[formatChoice.currentIndex]) }
    function analyze() {
        if (urlField.text.trim().length === 0) return
        backend.invoke({op: "probe", url: urlField.text, auth: useAccount})
    }
    function addDownload(previewOnly) {
        var formats = formatChoices()
        const response = backend.invoke({
            op: "enqueue", url: media.url,
            options: {
                mode: previewOnly ? "thumbnail" : selectedMode,
                format: previewOnly ? "original" : formats[Math.max(0, formatChoice.currentIndex)],
                height: selectedMode === "video" ? resolutions()[Math.max(0, qualityChoice.currentIndex)] : 0,
                image_width: selectedMode === "image" ? [0, 2048, 1080, 720, 480][imageWidthChoice.currentIndex] : 0,
                fps: selectedMode === "video" ? [0, 30, 60][fpsChoice.currentIndex] : 0,
                codec: selectedMode === "video" ? ["auto", "h264", "hevc", "av1", "vp9"][codecChoice.currentIndex] : "auto",
                bitrate: selectedMode === "audio" ? [0, 96, 128, 192, 256, 320][bitrateChoice.currentIndex] : 0,
                subtitles: subtitles.checked, metadata: tags.checked, cover: cover.checked && coverSupported(), separate_cover: separateCover.checked,
                playlist: collection.checked, auth: useAccount
            }
        })
        if (response.ok) {
            message = qsTr("Загрузка добавлена в очередь")
            snackTimer.restart()
            page = 1
        }
    }
    function formatChoices() {
        if (selectedMode === "audio") return ["original", "mp3", "m4a", "opus", "flac", "aac", "wav"]
        if (selectedMode === "image") return ["original", "jpeg", "png", "webp"]
        return ["original", "mp4", "mkv", "webm"]
    }
    function resolutions() {
        if (media && media.formats && media.formats.length) {
            var values = media.formats.map(f => f.height).filter(h => h > 0)
            values = [...new Set(values)].sort((a,b) => b-a)
            return [0].concat(values)
        }
        return [0, 4320, 2160, 1440, 1080, 720, 480, 360, 240, 144]
    }
    function showError(text) {
        message = text
        snackTimer.restart()
    }
    Connections {
        target: backend
        function onPasted(text) { urlField.text = text; window.page = 0; analyze() }
        function onOperationError(text) { showError(text) }
        function onJobsChanged() {
            if (!fileDialog.visible) return
            const updated = backend.job(fileJobId)
            if (updated.version !== fileJob?.version) fileJob = updated
        }
        function onStateChanged() {
            if (!backend.state.connected) useAccount = false
            if (probe.state === "ready" && media && media.url !== lastUrl) {
                lastUrl = media.url
                selectedMode = media.kind === "audio" ? "audio" : media.kind === "image" ? "image" : "video"
                formatChoice.currentIndex = 0
                qualityChoice.currentIndex = 0
                cover.checked = selectedMode === "audio"
                separateCover.checked = false
            }
        }
    }
    Shortcut { sequence: "Ctrl+L"; onActivated: { page = 0; urlField.forceActiveFocus(); urlField.selectAll() } }
    Shortcut { sequence: "Ctrl+Shift+V"; onActivated: backend.pasteLink() }
    Timer { id: snackTimer; interval: 6500; onTriggered: message = "" }

    RowLayout {
        anchors.fill: parent
        spacing: 0
        Rectangle {
            Layout.preferredWidth: wide ? Math.max(232, Math.ceil(navContent.implicitWidth + navScroll.leftPadding + navScroll.rightPadding)) : 96
            Layout.fillHeight: true
            color: colors.surface_container_low
            ScrollView {
                id: navScroll
                anchors.fill: parent
                padding: wide ? 16 : 10
                clip: true
                contentWidth: availableWidth
                ScrollBar.horizontal.policy: ScrollBar.AlwaysOff
                ColumnLayout {
                    id: navContent
                    width: navScroll.availableWidth
                    spacing: shortWindow ? 4 : 8
                    RowLayout {
                        Layout.alignment: Qt.AlignHCenter
                        Layout.topMargin: shortWindow ? 8 : 12
                        Layout.bottomMargin: shortWindow ? 10 : 23
                        spacing: 12
                        Image {
                            source: "qrc:/qt/qml/Zuwwiks/assets/icon.svg"
                            Layout.preferredWidth: shortWindow ? 38 : 46
                            Layout.preferredHeight: shortWindow ? 38 : 46
                        }
                        ColumnLayout {
                            visible: wide
                            spacing: 2
                            Label { text: "Zuwwiks"; color: colors.on_surface; font.pixelSize: 19; font.weight: Font.Bold }
                            Label { text: "Downloader"; color: colors.on_surface_variant; font.pixelSize: 12 }
                        }
                    }
                    MButton {
                        colors: window.colors
                        text: wide ? qsTr("Новая ссылка") : ""
                        Accessible.name: qsTr("Новая ссылка")
                        glyph: "add"
                        leadingGlyph: wide
                        Layout.fillWidth: true
                        implicitHeight: shortWindow ? 44 : 55
                        onClicked: { page = 0; urlField.text = ""; backend.invoke({op:"clear_probe"}); urlField.forceActiveFocus() }
                    }
                    Item { Layout.preferredHeight: shortWindow ? 3 : 12 }
                    Repeater {
                        model: window.pageTitles
                        MButton {
                            required property int index
                            required property string modelData
                            colors: window.colors
                            glyph: ["home", "download", "history", "settings", "logs"][index]
                            leadingGlyph: wide
                            text: wide ? modelData : ""
                            Accessible.name: modelData
                            tone: "text"
                            selected: page === index
                            Layout.fillWidth: true
                            implicitHeight: shortWindow ? 42 : 54
                            ToolTip.visible: !wide && hovered
                            ToolTip.text: modelData
                            onClicked: page = index
                        }
                    }
                }
            }
        }

        ColumnLayout {
            Layout.fillWidth: true
            Layout.minimumWidth: 0
            Layout.fillHeight: true
            Layout.margins: wide ? 30 : 20
            spacing: 20

            RowLayout {
                Layout.fillWidth: true
                Label {
                    Layout.fillWidth: true
                    Layout.minimumWidth: 0
                    text: pageTitles[page]
                    wrapMode: Text.Wrap
                    color: colors.on_surface
                    font.pixelSize: 34
                    font.weight: Font.DemiBold
                }
                MButton {
                    colors: window.colors
                    glyph: "download"
                    text: backend.activeCount.toString()
                    tone: "tonal"
                    onClicked: page = 1
                    ToolTip.visible: hovered
                    ToolTip.text: qsTr("Активные загрузки")
                }
            }

            Item {
                id: pageViewport
                Layout.fillWidth: true
                Layout.fillHeight: true
                clip: true
                property int previousPage: 0

                Connections {
                    target: window
                    function onPageChanged() {
                        pageSlide.stop()
                        const direction = window.page > pageViewport.previousPage ? 1 : -1
                        pageViewport.previousPage = window.page
                        pageSlide.from = Math.min(52, pageViewport.height * 0.12) * direction
                        pageLayer.y = pageSlide.from
                        pageSlide.start()
                    }
                }
                YAnimator {
                    id: pageSlide
                    target: pageLayer
                    to: 0
                    duration: 160
                    easing.type: Easing.OutCubic
                }
                Item {
                    id: pageLayer
                    width: parent.width
                    height: parent.height

                    StackLayout {
                        anchors.fill: parent
                        currentIndex: page
                        RowLayout {
                            spacing: 18
                            ScrollView {
                                id: homeScroll
                                Layout.fillHeight: true
                                Layout.fillWidth: true
                                Layout.minimumWidth: 0
                                clip: true
                                contentWidth: availableWidth
                                ColumnLayout {
                                    width: homeScroll.availableWidth
                                    spacing: 18
                                    Rectangle {
                                        Layout.fillWidth: true
                                        implicitHeight: hero.implicitHeight + 48
                                        radius: 32
                                        color: colors.primary_container
                                        ColumnLayout {
                                            id: hero
                                            anchors.fill: parent
                                            anchors.margins: 24
                                            spacing: 15
                                            Label {
                                                text: qsTr("Медиа по ссылке")
                                                color: colors.on_primary_container
                                                font.pixelSize: 29
                                                font.weight: Font.DemiBold
                                                Layout.fillWidth: true
                                                wrapMode: Text.Wrap
                                            }
                                            Label {
                                                text: qsTr("Видео, музыка и фотографии из любимых сервисов")
                                                color: colors.on_primary_container
                                                font.pixelSize: 14
                                                Layout.fillWidth: true
                                                wrapMode: Text.Wrap
                                            }
                                            RowLayout {
                                                spacing: 8
                                                TextField {
                                                    id: urlField
                                                    Layout.fillWidth: true
                                                    Layout.preferredHeight: 54
                                                    placeholderText: "https://..."
                                                    font.pixelSize: 15
                                                    color: colors.on_surface
                                                    placeholderTextColor: colors.on_surface_variant
                                                    leftPadding: 17
                                                    rightPadding: 17
                                                    background: Rectangle { color: colors.surface; radius: 18; border.color: urlField.activeFocus ? colors.primary : "transparent"; border.width: 2 }
                                                    onAccepted: analyze()
                                                    onTextEdited: {
                                                        if (probe.state && probe.state !== "idle")
                                                            backend.invoke({op:"clear_probe"})
                                                    }
                                                }
                                                MButton { colors: window.colors; glyph: "copy"; tone: "tonal"; implicitHeight: 54; onClicked: backend.pasteLink(); ToolTip.visible: hovered; ToolTip.text: qsTr("Вставить") }
                                            }
                                            Flow {
                                                Layout.fillWidth: true
                                                spacing: 8
                                                CheckBox {
                                                    id: accountCheck
                                                    visible: backend.state.connected === true
                                                    text: qsTr("С аккаунтом")
                                                    checked: useAccount
                                                    onToggled: useAccount = checked
                                                    palette.windowText: colors.on_primary_container
                                                }
                                                MButton {
                                                    colors: window.colors
                                                    glyph: "forward"
                                                    text: probe.state === "loading" ? qsTr("Анализ…") : qsTr("Анализировать")
                                                    enabled: urlField.text.trim().length > 0 && probe.state !== "loading"
                                                    onClicked: analyze()
                                                }
                                            }
                                        }
                                    }
                                    Rectangle {
                                        visible: probe.state === "loading"
                                        Layout.fillWidth: true
                                        implicitHeight: 100
                                        radius: 28
                                        color: colors.surface_container_low
                                        RowLayout {
                                            anchors.fill: parent
                                            anchors.margins: 22
                                            BusyIndicator { running: parent.parent.visible; Layout.preferredWidth: 44; Layout.preferredHeight: 44 }
                                            Label { text: qsTr("Получаем информацию о медиа…"); color: colors.on_surface; Layout.fillWidth: true; wrapMode: Text.Wrap }
                                            MButton { colors: window.colors; text: qsTr("Отмена"); tone: "text"; onClicked: backend.invoke({op:"clear_probe"}) }
                                        }
                                    }
                                    Rectangle {
                                        visible: probe.state === "error" || backend.startupError.length > 0
                                        Layout.fillWidth: true
                                        implicitHeight: errorLabel.implicitHeight + 36
                                        radius: 24
                                        color: colors.error_container
                                        Label {
                                            id: errorLabel
                                            anchors.fill: parent
                                            anchors.margins: 18
                                            text: backend.startupError || probe.error || ""
                                            color: colors.on_error_container
                                            wrapMode: Text.Wrap
                                        }
                                    }
                                    Rectangle {
                                        visible: probe.state === "ready" && media !== null
                                        Layout.fillWidth: true
                                        implicitHeight: preview.implicitHeight + 40
                                        radius: 28
                                        color: colors.surface_container_low
                                        ColumnLayout {
                                            id: preview
                                            anchors.fill: parent
                                            anchors.margins: 20
                                            spacing: 16
                                            RowLayout {
                                                spacing: 15
                                                Rectangle {
                                                    Layout.preferredWidth: preview.width < 410 ? 80 : 124
                                                    Layout.preferredHeight: 88
                                                    color: colors.secondary_container
                                                    radius: 18
                                                    clip: true
                                                    Text { anchors.centerIn: parent; text: selectedMode === "audio" ? "\uE405" : selectedMode === "image" ? "\uE3F4" : "\uE037"; font.family: "Material Symbols Rounded"; font.pixelSize: 34; color: colors.on_secondary_container }
                                                    Image { anchors.fill: parent; source: media ? media.thumbnail : ""; visible: status === Image.Ready; asynchronous: true; sourceSize.width: 384; fillMode: Image.PreserveAspectCrop }
                                                }
                                                ColumnLayout {
                                                    Layout.fillWidth: true
                                                    Label { text: media ? media.source : ""; font.pixelSize: 12; color: colors.primary; font.weight: Font.DemiBold }
                                                    Label { text: media ? media.title : ""; color: colors.on_surface; font.pixelSize: 19; font.weight: Font.DemiBold; Layout.fillWidth: true; wrapMode: Text.Wrap; maximumLineCount: 3; elide: Text.ElideRight }
                                                    Label { text: media ? [media.author, media.duration > 0 ? backend.duration(media.duration) : "", media.count > 1 ? qsTr("%1 элементов").arg(media.count) : ""].filter(x => x).join(" · ") : ""; color: colors.on_surface_variant; font.pixelSize: 12; Layout.fillWidth: true; elide: Text.ElideRight }
                                                }
                                            }
                                            ColumnLayout {
                                                visible: media && media.kind === "spotify"
                                                Layout.fillWidth: true
                                                Label { text: qsTr("Офлайн-прослушивание музыки доступно в приложении Spotify с Premium."); Layout.fillWidth: true; wrapMode: Text.Wrap; color: colors.on_surface_variant }
                                                MButton { colors: window.colors; text: qsTr("Открыть Spotify"); onClicked: backend.openPath(media.url) }
                                            }
                                            ColumnLayout {
                                                visible: media?.audio_preview_only === true
                                                Layout.fillWidth: true
                                                Label {
                                                    text: qsTr("SoundCloud предоставляет только отрывок этого трека.")
                                                    color: colors.on_surface_variant
                                                    Layout.fillWidth: true
                                                    wrapMode: Text.Wrap
                                                }
                                                MButton {
                                                    colors: window.colors
                                                    visible: thumbnailAvailable()
                                                    text: qsTr("Скачать только обложку")
                                                    tone: "tonal"
                                                    Layout.fillWidth: true
                                                    onClicked: addDownload(true)
                                                }
                                            }
                                            ColumnLayout {
                                                visible: media && media.kind !== "spotify" && !media.audio_preview_only
                                                Layout.fillWidth: true
                                                spacing: 13
                                                RowLayout {
                                                    Layout.fillWidth: true
                                                    Repeater {
                                                        model: media && media.kind === "image" ? [qsTr("Фото")] : media && media.kind === "audio" ? [qsTr("Аудио")] : [qsTr("Видео"), qsTr("Аудио")]
                                                        MButton {
                                                            required property int index
                                                            required property string modelData
                                                            property string typeName: media && media.kind === "image" ? "image" : media && media.kind === "audio" ? "audio" : index === 0 ? "video" : "audio"
                                                            colors: window.colors
                                                            text: modelData
                                                            tone: "outline"
                                                            selected: selectedMode === typeName
                                                            Layout.fillWidth: true
                                                            onClicked: { selectedMode = typeName; formatChoice.currentIndex = 0; cover.checked = typeName === "audio" }
                                                        }
                                                    }
                                                }
                                                GridLayout {
                                                    Layout.fillWidth: true
                                                    columns: 2
                                                    columnSpacing: 12
                                                    rowSpacing: 7
                                                    Label { text: qsTr("Формат"); color: colors.on_surface_variant; Layout.fillWidth: true; font.pixelSize: 12 }
                                                    Label { text: selectedMode === "video" ? qsTr("Разрешение") : selectedMode === "audio" ? qsTr("Битрейт") : qsTr("Ширина"); color: colors.on_surface_variant; Layout.fillWidth: true; font.pixelSize: 12 }
                                                    MChoice {
                                                        id: formatChoice
                                                        colors: window.colors
                                                        Layout.fillWidth: true
                                                        model: formatChoices().map(x => x === "original" ? qsTr("Оригинал") : x.toUpperCase())
                                                        currentIndex: 0
                                                        onActivated: bitrateChoice.currentIndex = 0
                                                    }
                                                    MChoice { id: qualityChoice; visible: selectedMode === "video"; colors: window.colors; Layout.fillWidth: true; model: resolutions().map(x => x === 0 ? qsTr("Лучшее") : x + "p"); currentIndex: 0 }
                                                    MChoice { id: bitrateChoice; visible: selectedMode === "audio"; colors: window.colors; Layout.fillWidth: true; model: ["original", "flac", "wav"].includes(formatChoices()[formatChoice.currentIndex]) ? [qsTr("Исходный")] : [qsTr("Исходный"), "96 kbps", "128 kbps", "192 kbps", "256 kbps", "320 kbps"]; currentIndex: 0 }
                                                    MChoice { id: imageWidthChoice; visible: selectedMode === "image"; colors: window.colors; Layout.fillWidth: true; model: [qsTr("Оригинал"), "2048 px", "1080 px", "720 px", "480 px"]; currentIndex: 0 }
                                                    Label { visible: selectedMode === "video"; text: qsTr("Кодек"); color: colors.on_surface_variant; font.pixelSize: 12 }
                                                    Label { visible: selectedMode === "video"; text: qsTr("Частота кадров"); color: colors.on_surface_variant; font.pixelSize: 12 }
                                                    MChoice { id: codecChoice; visible: selectedMode === "video"; colors: window.colors; Layout.fillWidth: true; model: [qsTr("Авто"), "H.264", "H.265", "AV1", "VP9"]; currentIndex: 0 }
                                                    MChoice { id: fpsChoice; visible: selectedMode === "video"; colors: window.colors; Layout.fillWidth: true; model: [qsTr("Авто"), "30 FPS", "60 FPS"]; currentIndex: 0 }
                                                }
                                                Flow {
                                                    Layout.fillWidth: true
                                                    spacing: 9
                                                    CheckBox { id: subtitles; text: qsTr("Субтитры"); visible: selectedMode === "video" }
                                                    CheckBox { id: tags; text: qsTr("Метаданные"); checked: true; visible: selectedMode !== "image" }
                                                    CheckBox { id: cover; text: qsTr("Встроить обложку"); visible: selectedMode !== "image"; enabled: coverSupported() }
                                                    CheckBox { id: separateCover; text: qsTr("Сохранить обложку отдельно"); visible: thumbnailAvailable() }
                                                    CheckBox { id: collection; text: qsTr("Весь плейлист / коллекция"); checked: true; visible: media && (media.count > 1 || media.kind === "playlist") }
                                                }
                                                MButton {
                                                    colors: window.colors
                                                    glyph: "download"
                                                    text: qsTr("Скачать")
                                                    Layout.fillWidth: true
                                                    implicitHeight: 52
                                                    onClicked: addDownload(false)
                                                }
                                                MButton {
                                                    colors: window.colors
                                                    visible: thumbnailAvailable()
                                                    text: qsTr("Скачать только обложку")
                                                    tone: "tonal"
                                                    Layout.fillWidth: true
                                                    onClicked: addDownload(true)
                                                }
                                            }
                                        }
                                    }

                                }
                            }
                            Rectangle {
                                visible: window.showRecent
                                Layout.preferredWidth: 310
                                Layout.fillHeight: true
                                color: colors.surface_container
                                radius: 30
                                ColumnLayout {
                                    anchors.fill: parent
                                    anchors.margins: 16
                                    spacing: 13
                                    RowLayout {
                                        Label { text: qsTr("Недавние"); font.pixelSize: 21; font.weight: Font.DemiBold; color: colors.on_surface; Layout.fillWidth: true }
                                        MButton { colors: window.colors; text: qsTr("Очистить"); tone: "text"; visible: recentJobs.count > 0; onClicked: backend.invoke({op:"clear_recent"}) }
                                    }
                                    JobList {
                                        id: recentJobs
                                        Layout.fillWidth: true
                                        Layout.fillHeight: true
                                        jobSection: JobListModel.Recent
                                        emptyText: qsTr("Загрузки появятся здесь")
                                        colors: window.colors
                                        backend: window.backend
                                        compact: true
                                        onFilesRequested: jobId => showFiles(jobId)
                                        onDeleteRequested: (jobId, path) => confirmDelete(jobId, path)
                                    }
                                }
                            }
                        }

                        ColumnLayout {
                            spacing: 12
                            Label {
                                text: qsTr("Текущие и приостановленные загрузки")
                                color: colors.on_surface_variant
                                font.pixelSize: 14
                            }
                            JobList {
                                Layout.fillWidth: true
                                Layout.fillHeight: true
                                jobSection: JobListModel.Downloads
                                emptyText: qsTr("Нет активных загрузок")
                                colors: window.colors
                                backend: window.backend
                                onFilesRequested: jobId => showFiles(jobId)
                                onDeleteRequested: (jobId, path) => confirmDelete(jobId, path)
                            }
                        }
                        ColumnLayout {
                            spacing: 12
                            TextField {
                                id: search
                                Layout.fillWidth: true
                                placeholderText: qsTr("Поиск по истории")
                                implicitHeight: 49
                                leftPadding: 16
                                background: Rectangle { color: colors.surface_container_high; radius: 22 }
                            }
                            JobList {
                                Layout.fillWidth: true
                                Layout.fillHeight: true
                                jobSection: JobListModel.History
                                historyQuery: search.text
                                emptyText: qsTr("История пуста")
                                colors: window.colors
                                backend: window.backend
                                onFilesRequested: jobId => showFiles(jobId)
                                onDeleteRequested: (jobId, path) => confirmDelete(jobId, path)
                            }
                        }
                        Loader {
                            id: settingsLoader
                            active: false
                            asynchronous: true
                            sourceComponent: SettingsPage { backend: window.backend; colors: window.colors }
                            Connections {
                                target: window
                                function onPageChanged() {
                                    if (window.page === 3) settingsLoader.active = true
                                }
                            }
                        }
                        LogsPage { backend: window.backend; colors: window.colors }
                    }
                }
            }
        }
    }
    Dialog {
        id: fileDialog
        anchors.centerIn: parent
        width: Math.min(window.width - 40, 680)
        modal: true
        title: qsTr("Файлы загрузки")
        standardButtons: Dialog.Close
        onClosed: window.fileJob = null
        contentItem: ColumnLayout {
            implicitHeight: 440
            TextField {
                Layout.fillWidth: true
                text: window.fileQuery
                placeholderText: qsTr("Поиск по файлам")
                onTextEdited: window.fileQuery = text
            }
            ListView {
                id: outputList
                Layout.fillWidth: true
                Layout.fillHeight: true
                clip: true
                reuseItems: true
                model: window.fileJob?.files?.filter(file =>
                    file.name.toLowerCase().includes(window.fileQuery.toLowerCase())) || []
                spacing: 8
                ScrollBar.vertical: ScrollBar {}
                delegate: Rectangle {
                    required property var modelData
                    width: ListView.view.width
                    height: fileRow.implicitHeight + 20
                    color: window.colors.surface_container_low
                    radius: 18
                    ColumnLayout {
                        id: fileRow
                        anchors.fill: parent
                        anchors.margins: 10
                        spacing: 6
                        Label { text: modelData.name; Layout.fillWidth: true; elide: Text.ElideMiddle; color: window.colors.on_surface }
                        Label { text: window.fileType(modelData) + " · " + backend.bytes(modelData.size); color: window.colors.on_surface_variant; font.pixelSize: 12 }
                        Flow {
                            Layout.fillWidth: true
                            spacing: 5
                            MButton { colors: window.colors; tone: "tonal"; text: qsTr("Открыть"); implicitHeight: 33; onClicked: backend.openPath(modelData.path) }
                            MButton { colors: window.colors; tone: "text"; text: qsTr("Показать файл"); implicitHeight: 33; onClicked: backend.showFile(modelData.path) }
                            MButton { colors: window.colors; tone: "text"; text: qsTr("Копировать путь"); implicitHeight: 33; onClicked: backend.copyLink(modelData.path) }
                            MButton {
                                colors: window.colors; tone: "text"; text: qsTr("Удалить файл"); implicitHeight: 33
                                onClicked: confirmDelete(fileJobId, modelData.path)
                            }
                        }
                    }
                }
                Label { anchors.centerIn: parent; visible: outputList.count === 0; text: qsTr("Файлы не найдены"); color: window.colors.on_surface_variant }
            }
        }
    }
    Dialog {
        id: deleteFileDialog
        anchors.centerIn: parent
        modal: true
        title: qsTr("Переместить файл в корзину?")
        standardButtons: Dialog.Yes | Dialog.Cancel
        onAccepted: backend.trashFile(window.fileJobId, window.pendingDelete)
    }
    Rectangle {
        visible: message.length > 0
        anchors.horizontalCenter: parent.horizontalCenter
        anchors.bottom: parent.bottom
        anchors.bottomMargin: 26
        width: Math.min(window.width - 48, Math.max(280, snackbarText.implicitWidth + 40))
        implicitHeight: snackbarText.implicitHeight + 28
        color: colors.inverse_surface || colors.on_surface
        radius: 18
        z: 10
        Label {
            id: snackbarText
            anchors.fill: parent
            anchors.margins: 14
            text: message
            color: colors.inverse_on_surface || colors.surface
            wrapMode: Text.Wrap
        }
    }
}
