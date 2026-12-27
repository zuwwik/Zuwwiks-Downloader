import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Layouts

Rectangle {
    id: card
    required property var job
    required property var colors
    required property var backend
    property bool compact: false
    signal filesRequested(real jobId)
    signal deleteRequested(real jobId, string path)
    property bool active: ["queued", "downloading", "processing", "pausing", "cancelling"].includes(job.status)
    property real fraction: job.status === "completed" ? 1 : job.progress.total > 0 ? Math.min(1, job.progress.bytes / job.progress.total) : 0
    implicitHeight: column.implicitHeight + 28
    radius: 25
    color: colors.surface_container_low

    function statusText() {
        switch (job.status) {
        case "queued": return qsTr("В очереди")
        case "downloading":
            if (job.progress.message === "Downloading FFmpeg") return qsTr("Загрузка FFmpeg")
            return job.progress.speed > 0 ? qsTr("%1/с").arg(backend.bytes(job.progress.speed)) : qsTr("Загрузка")
        case "processing": return qsTr("Обработка")
        case "pausing": return qsTr("Приостановка")
        case "paused": return qsTr("На паузе")
        case "cancelling": return qsTr("Отмена")
        case "cancelled": return qsTr("Отменено")
        case "failed": return qsTr("Ошибка")
        case "completed": return qsTr("Готово")
        default: return job.status
        }
    }
    function action(name) {
        backend.invoke({op: "control", id: job.id, action: name})
    }

    ColumnLayout {
        id: column
        anchors.fill: parent
        anchors.margins: 14
        spacing: 12
        RowLayout {
            spacing: 12
            Rectangle {
                Layout.preferredWidth: compact ? 48 : 66
                Layout.preferredHeight: compact ? 48 : 66
                radius: 16
                color: colors.secondary_container
                clip: true
                Text {
                    anchors.centerIn: parent
                    text: job.options.mode === "audio" ? "\uE405" : job.options.mode === "image" ? "\uE3F4" : "\uE037"
                    font.family: "Material Symbols Rounded"
                    color: colors.on_secondary_container
                    font.pixelSize: 24
                }
                Image {
                    anchors.fill: parent
                    source: job.media.thumbnail || ""
                    asynchronous: true
                    sourceSize.width: 192
                    fillMode: Image.PreserveAspectCrop
                    visible: status === Image.Ready
                }
            }
            ColumnLayout {
                Layout.fillWidth: true
                spacing: 5
                Label {
                    text: job.media.title
                    color: colors.on_surface
                    font.pixelSize: compact ? 14 : 16
                    font.weight: Font.DemiBold
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                    maximumLineCount: 1
                }
                Label {
                    text: job.media.source + " · " + statusText()
                    color: job.status === "failed" ? colors.error : colors.on_surface_variant
                    font.pixelSize: 12
                    elide: Text.ElideRight
                    Layout.fillWidth: true
                }
            }
            Label {
                visible: active && !compact && (job.progress.total > 0 || job.progress.count > 1)
                text: job.progress.count > 1 ? job.progress.index + "/" + job.progress.count : Math.round(fraction * 100) + "%"
                color: colors.primary
                font.pixelSize: 15
                font.weight: Font.DemiBold
            }
        }
        Rectangle {
            visible: active || job.status === "paused"
            Layout.fillWidth: true
            Layout.preferredHeight: 9
            radius: 5
            color: colors.surface_container_highest
            Rectangle {
                width: Math.max(0, parent.width * fraction)
                height: parent.height
                radius: 5
                color: colors.primary
                Behavior on width {
                    enabled: card.visible && card.active
                    NumberAnimation { duration: 180; easing.type: Easing.OutCubic }
                }
            }
        }
        Label {
            visible: job.error.length > 0 && job.status === "failed"
            text: job.error
            color: colors.error
            Layout.fillWidth: true
            wrapMode: Text.Wrap
            maximumLineCount: compact ? 2 : 5
            elide: Text.ElideRight
            font.pixelSize: 12
        }
        Label {
            visible: !!job.warning
            text: job.warning ? qsTr("Некоторые элементы плейлиста не удалось скачать") : ""
            color: colors.on_surface_variant
            Layout.fillWidth: true
            wrapMode: Text.Wrap
            font.pixelSize: 12
        }
        Flow {
            Layout.fillWidth: true
            spacing: 6
            MButton {
                colors: card.colors
                visible: ["queued", "downloading", "processing"].includes(job.status)
                text: qsTr("Пауза")
                tone: "tonal"
                implicitHeight: 36
                onClicked: action("pause")
            }
            MButton {
                colors: card.colors
                visible: ["paused", "failed"].includes(job.status)
                text: job.status === "failed" ? qsTr("Повторить") : qsTr("Продолжить")
                tone: "tonal"
                implicitHeight: 36
                onClicked: action("resume")
            }
            MButton {
                colors: card.colors
                visible: active || job.status === "paused"
                enabled: job.status !== "cancelling"
                text: qsTr("Отменить")
                tone: "text"
                implicitHeight: 36
                onClicked: action("cancel")
            }
            MButton {
                colors: card.colors
                visible: job.status === "completed" && job.files.length > 0
                text: qsTr("Файлы") + (job.files.length > 1 ? " · " + job.files.length : "")
                tone: "tonal"
                implicitHeight: 36
                onClicked: card.filesRequested(job.id)
            }
            MButton {
                colors: card.colors
                visible: !compact && job.status === "completed" && job.files.length === 1
                text: qsTr("Показать файл")
                tone: "text"
                implicitHeight: 36
                onClicked: backend.showFile(job.files[0].path)
            }
            MButton {
                colors: card.colors
                visible: !compact && job.status === "completed" && job.files.length === 1
                text: qsTr("Удалить файл")
                tone: "text"
                implicitHeight: 36
                onClicked: card.deleteRequested(job.id, job.files[0].path)
            }
            MButton {
                colors: card.colors
                visible: !compact && !active
                text: qsTr("Копировать ссылку")
                tone: "text"
                implicitHeight: 36
                onClicked: backend.copyLink(job.media.url)
            }
            MButton {
                colors: card.colors
                visible: !active && ["completed", "failed", "cancelled"].includes(job.status)
                text: qsTr("Удалить из списка")
                tone: "text"
                implicitHeight: 36
                onClicked: action("remove")
            }
        }
    }
}
