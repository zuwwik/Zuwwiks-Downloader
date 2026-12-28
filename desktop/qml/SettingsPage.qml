import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Layouts
import QtQuick.Dialogs

ScrollView {
    id: root
    required property var backend
    required property var colors
    property var settings: backend.state.settings || {}
    property var sources: backend.state.sources || []
    property var accounts: backend.state.accounts || []
    property var selectedAccount: accounts[accountChoice.currentIndex]
    property string folderKey: {
        const source = sourceChoice.currentIndex > 0 ? sources[sourceChoice.currentIndex - 1]?.[0] : ""
        const kind = ["", "video", "audio", "image"][kindChoice.currentIndex] || ""
        return source ? "source/" + source + (kind ? "/" + kind : "") : kind ? "kind/" + kind : "default"
    }
    property var browsers: ["firefox", "chromium", "chrome", "brave", "vivaldi", "edge"]
    clip: true
    contentWidth: availableWidth
    function update(values) { backend.invoke({op: "settings", values: values}) }

    FolderDialog {
        id: folderDialog
        title: qsTr("Папка загрузки")
        onAccepted: backend.invoke({op:"folder", key:root.folderKey, path:backend.localPath(selectedFolder)})
    }
    FileDialog {
        id: cookieDialog
        title: qsTr("Импорт сессии")
        nameFilters: [qsTr("Файлы cookies (*.txt)"), qsTr("Все файлы (*)")]
        onAccepted: backend.invoke({op: "import_cookies", source: root.selectedAccount.id, path: backend.localPath(selectedFile)})
    }
    FileDialog {
        id: wallpaperDialog
        title: qsTr("Выберите обои")
        nameFilters: [qsTr("Изображения (*.png *.jpg *.jpeg *.webp *.bmp)")]
        onAccepted: backend.chooseWallpaper(selectedFile)
    }
    ColorDialog {
        id: colorDialog
        title: qsTr("Акцентный цвет")
        onAccepted: root.update({accent: selectedColor.toString()})
    }

    GridLayout {
        id: settingsGrid
        width: root.availableWidth
        columns: width >= 820 ? 2 : 1
        columnSpacing: 18
        rowSpacing: 18

        ColumnLayout {
            Layout.fillWidth: true
            Layout.preferredWidth: 1
            Layout.minimumWidth: 0
            Layout.alignment: Qt.AlignTop
            spacing: 12
            Label { text: qsTr("Внешний вид"); font.pixelSize: 22; font.weight: Font.DemiBold; color: colors.on_surface; Layout.fillWidth: true; wrapMode: Text.Wrap }
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: appearance.implicitHeight + 40
                color: colors.surface_container_low
                radius: 28
                ColumnLayout {
                    id: appearance
                    anchors.fill: parent
                    anchors.margins: 20
                    spacing: 14
                    Label { text: qsTr("Тема"); color: colors.on_surface; font.pixelSize: 15; font.weight: Font.Medium }
                    Flow {
                        Layout.fillWidth: true
                        spacing: 8
                        Repeater {
                            model: [qsTr("Система"), qsTr("Светлая"), qsTr("Тёмная")]
                            MButton {
                                required property int index
                                required property string modelData
                                colors: root.colors
                                text: modelData
                                tone: "outline"
                                selected: settings.theme === ["system", "light", "dark"][index]
                                onClicked: root.update({theme: ["system", "light", "dark"][index]})
                            }
                        }
                    }
                    Label { text: qsTr("Язык приложения"); color: colors.on_surface; font.pixelSize: 15; font.weight: Font.Medium }
                    MChoice {
                        colors: root.colors
                        Layout.fillWidth: true
                        model: [qsTr("Системный"), "English", "Русский", "Українська"]
                        currentIndex: ["system", "en", "ru", "uk"].indexOf(settings.language || "system")
                        onActivated: root.update({language: ["system", "en", "ru", "uk"][currentIndex]})
                    }
                    Label { text: qsTr("Monet · цветовая палитра"); color: colors.on_surface; font.pixelSize: 15; font.weight: Font.Medium }
                    Flow {
                        Layout.fillWidth: true
                        spacing: 8
                        MButton { colors: root.colors; text: qsTr("Системный"); tone: "tonal"; selected: settings.accent === "system"; onClicked: root.update({accent: "system"}) }
                        MButton { colors: root.colors; text: qsTr("Из обоев"); tone: "outline"; onClicked: wallpaperDialog.open() }
                        MButton { colors: root.colors; text: qsTr("Свой цвет"); tone: "outline"; onClicked: colorDialog.open() }
                    }
                    RowLayout {
                        spacing: 7
                        Repeater {
                            model: [colors.primary, colors.secondary, colors.tertiary, colors.primary_container, colors.surface_container_highest]
                            Rectangle { required property color modelData; color: modelData; implicitWidth: 44; implicitHeight: 44; radius: 18 }
                        }
                    }
                }
            }
        }

        ColumnLayout {
            Layout.fillWidth: true
            Layout.preferredWidth: 1
            Layout.minimumWidth: 0
            Layout.alignment: Qt.AlignTop
            spacing: 12
            Label { text: qsTr("Загрузки"); font.pixelSize: 22; font.weight: Font.DemiBold; color: colors.on_surface; Layout.fillWidth: true; wrapMode: Text.Wrap }
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: downloadOptions.implicitHeight + 40
                color: colors.surface_container_low
                radius: 28
                ColumnLayout {
                    id: downloadOptions
                    anchors.fill: parent
                    anchors.margins: 20
                    spacing: 14
                    Label { text: qsTr("Папки сохранения"); color: colors.on_surface; font.pixelSize: 17; font.weight: Font.DemiBold }
                    RowLayout {
                        Layout.fillWidth: true
                        MChoice {
                            id: sourceChoice
                            colors: root.colors
                            Layout.fillWidth: true
                            model: [qsTr("Все источники")].concat(sources.map(source => source[1]))
                            currentIndex: 0
                        }
                        MChoice {
                            id: kindChoice
                            colors: root.colors
                            Layout.fillWidth: true
                            model: [qsTr("Все типы"), qsTr("Видео"), qsTr("Аудио"), qsTr("Фото")]
                            currentIndex: 0
                        }
                    }
                    Label {
                        text: settings.folders?.[root.folderKey] || (root.folderKey === "default" ? settings.output || "" : qsTr("По общему правилу"))
                        color: colors.on_surface_variant; elide: Text.ElideMiddle; Layout.fillWidth: true
                        Layout.minimumWidth: 0
                    }
                    Flow {
                        Layout.fillWidth: true
                        spacing: 8
                        MButton { colors: root.colors; text: qsTr("Выбрать папку"); tone: "tonal"; onClicked: folderDialog.open() }
                        MButton {
                            colors: root.colors
                            visible: !!settings.folders?.[root.folderKey]
                            text: qsTr("Сбросить")
                            tone: "text"
                            onClicked: backend.invoke({op:"folder", key:root.folderKey, path:""})
                        }
                    }
                    Label {
                        text: qsTr("Приоритет папок: источник и тип, источник, тип, общая папка.")
                        color: colors.on_surface_variant; Layout.fillWidth: true; wrapMode: Text.Wrap
                        font.pixelSize: 12
                    }
                    RowLayout {
                        Label { text: qsTr("Параллельные загрузки"); color: colors.on_surface; Layout.fillWidth: true; wrapMode: Text.Wrap }
                        MChoice {
                            colors: root.colors
                            Layout.preferredWidth: 100
                            model: ["1", "2", "3"]
                            currentIndex: (settings.parallel || 2) - 1
                            onActivated: root.update({parallel: currentIndex + 1})
                        }
                    }
                    RowLayout {
                        Label { text: qsTr("Ограничение скорости (КБ/с)"); color: colors.on_surface; Layout.fillWidth: true; wrapMode: Text.Wrap }
                        SpinBox {
                            from: 0
                            to: 100000
                            stepSize: 512
                            editable: true
                            value: settings.rate || 0
                            onValueModified: root.update({rate: value})
                        }
                    }
                    Label { text: qsTr("0 — без ограничения"); color: colors.on_surface_variant; font.pixelSize: 12 }
                }
            }
        }

        ColumnLayout {
            Layout.fillWidth: true
            Layout.preferredWidth: 1
            Layout.minimumWidth: 0
            Layout.alignment: Qt.AlignTop
            spacing: 12
            Label { text: qsTr("Аккаунты"); font.pixelSize: 22; font.weight: Font.DemiBold; color: colors.on_surface; Layout.fillWidth: true; wrapMode: Text.Wrap }
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: account.implicitHeight + 40
                color: colors.surface_container_low
                radius: 28
                ColumnLayout {
                    id: account
                    anchors.fill: parent
                    anchors.margins: 20
                    spacing: 14
                    MChoice {
                        id: accountChoice
                        colors: root.colors
                        Layout.fillWidth: true
                        model: root.accounts.map(account => account.label)
                    }
                    Label { text: root.selectedAccount?.connected ? qsTr("Сессия добавлена") : qsTr("Без аккаунта"); color: colors.on_surface; font.pixelSize: 17; font.weight: Font.DemiBold }
                    Label {
                        text: qsTr("Войдите на сайте и импортируйте cookies.txt выбранного сервиса.")
                        color: colors.on_surface_variant
                        Layout.fillWidth: true
                        wrapMode: Text.Wrap
                    }
                    Flow {
                        Layout.fillWidth: true
                        spacing: 8
                        MButton { colors: root.colors; text: qsTr("Открыть сайт"); tone: "outline"; enabled: !!root.selectedAccount; onClicked: backend.openPath(root.selectedAccount.url) }
                        MButton { colors: root.colors; text: qsTr("Импорт cookies"); tone: "tonal"; enabled: !!root.selectedAccount; onClicked: cookieDialog.open() }
                        MButton {
                            colors: root.colors
                            text: qsTr("Отключить")
                            tone: "text"
                            visible: root.selectedAccount?.connected === true
                            onClicked: backend.invoke({op: "remove_cookies", source: root.selectedAccount.id})
                        }
                    }
                    MButton { colors: root.colors; text: qsTr("Как экспортировать cookies"); tone: "text"; onClicked: backend.openPath("https://github.com/yt-dlp/yt-dlp/wiki/Extractors#exporting-youtube-cookies") }
                    Label { text: qsTr("Импорт напрямую из браузера"); color: colors.on_surface_variant; font.pixelSize: 13 }
                    GridLayout {
                        Layout.fillWidth: true
                        columns: width >= 400 ? 2 : 1
                        MChoice {
                            id: browserChoice
                            colors: root.colors
                            Layout.fillWidth: true
                            model: ["Firefox", "Chromium", "Chrome", "Brave", "Vivaldi", "Edge"]
                        }
                        MButton {
                            colors: root.colors
                            text: backend.state.account_importing ? qsTr("Импорт…") : qsTr("Подключить из браузера")
                            tone: "tonal"
                            enabled: !!root.selectedAccount && !backend.state.account_importing
                            onClicked: backend.invoke({op:"import_browser", source:root.selectedAccount.id, browser:browsers[browserChoice.currentIndex]})
                        }
                    }
                    Label {
                        visible: (backend.state.account_error || "").length > 0
                        text: backend.state.account_error || ""
                        color: colors.error; Layout.fillWidth: true; wrapMode: Text.Wrap
                    }

                }
            }
        }

        ColumnLayout {
            Layout.fillWidth: true
            Layout.preferredWidth: 1
            Layout.minimumWidth: 0
            Layout.alignment: Qt.AlignTop
            spacing: 12
            Label { text: qsTr("Поддерживаемые источники"); font.pixelSize: 22; font.weight: Font.DemiBold; color: colors.on_surface; Layout.fillWidth: true; wrapMode: Text.Wrap }
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: sourceChips.implicitHeight + 40
                radius: 28
                color: colors.surface_container_low
                Flow {
                    id: sourceChips
                    anchors.fill: parent
                    anchors.margins: 20
                    spacing: 8
                    Repeater {
                        model: sources
                        Rectangle {
                            required property var modelData
                            color: colors.surface_container_high
                            radius: 16
                            width: sourceLabel.implicitWidth + 26
                            height: 36
                            Label { id: sourceLabel; anchors.centerIn: parent; text: modelData[1]; color: colors.on_surface_variant }
                        }
                    }
                }
            }
        }
        Label { text: "Zuwwiks Downloader  •  " + Qt.application.version; color: colors.on_surface_variant; font.pixelSize: 12; Layout.topMargin: 10; Layout.columnSpan: settingsGrid.columns }
    }
}
