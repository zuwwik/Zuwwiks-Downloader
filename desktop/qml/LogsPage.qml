import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Layouts

ColumnLayout {
    id: root
    required property var backend
    required property var colors
    property var entries: []
    readonly property real logRevision: backend.state.log_revision || 0
    spacing: 12

    function reload() {
        entries = backend.invoke({op: "logs"}).value || []
    }
    function summary(entry) {
        const level = entry.level === "error" ? qsTr("Ошибка")
                    : entry.level === "warning" ? qsTr("Предупреждение") : qsTr("Информация")
        const time = new Date(entry.time).toLocaleString(Qt.locale(backend.language), Locale.ShortFormat)
        return [time, level, entry.source, entry.job ? "#" + entry.job : ""].filter(Boolean).join(" · ")
    }
    function details(entry) {
        switch (entry.message) {
        case "Analyzing link": return qsTr("Анализ ссылки")
        case "Link analyzed": return qsTr("Ссылка обработана")
        case "Starting": return qsTr("Запуск загрузки")
        case "Completed": return qsTr("Завершено")
        case "Paused": return qsTr("На паузе")
        case "Cancelled": return qsTr("Отменено")
        case "Interrupted": return qsTr("Загрузка прервана")
        case "SoundCloud only offers a preview for this track.": return qsTr("SoundCloud предоставляет только отрывок этого трека.")
        default: return entry.message
        }
    }

    onLogRevisionChanged: if (visible) reload()
    onVisibleChanged: if (visible) reload()

    Flow {
        Layout.fillWidth: true
        spacing: 8
        MButton {
            colors: root.colors
            glyph: "copy"
            text: qsTr("Скопировать логи")
            tone: "tonal"
            enabled: root.entries.length > 0
            onClicked: backend.copyLink(root.entries.map(entry => root.summary(entry) + "\n" + root.details(entry)).join("\n\n"))
        }
        MButton {
            colors: root.colors
            text: qsTr("Очистить")
            tone: "text"
            enabled: root.entries.length > 0
            onClicked: backend.invoke({op: "clear_logs"})
        }
    }
    ListView {
        id: list
        Layout.fillWidth: true
        Layout.fillHeight: true
        clip: true
        spacing: 8
        model: root.entries
        ScrollBar.vertical: ScrollBar {}
        delegate: Rectangle {
            required property var modelData
            width: ListView.view.width - 12
            height: content.implicitHeight + 24
            color: colors.surface_container_low
            radius: 16
            ColumnLayout {
                id: content
                anchors.fill: parent
                anchors.margins: 12
                Label {
                    text: root.summary(modelData)
                    textFormat: Text.PlainText
                    color: modelData.level === "error" ? colors.error : colors.on_surface_variant
                    wrapMode: Text.Wrap
                    Layout.fillWidth: true
                }
                Label {
                    text: root.details(modelData)
                    textFormat: Text.PlainText
                    color: colors.on_surface
                    wrapMode: Text.Wrap
                    Layout.fillWidth: true
                }
            }
        }
        Label {
            anchors.centerIn: parent
            width: parent.width - 24
            horizontalAlignment: Text.AlignHCenter
            wrapMode: Text.Wrap
            visible: list.count === 0
            text: qsTr("Пока нет записей за этот сеанс")
            color: colors.on_surface_variant
        }
    }
}
