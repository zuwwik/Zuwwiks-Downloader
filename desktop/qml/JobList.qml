import QtQuick
import QtQuick.Controls.Basic

ListView {
    id: list
    required property int jobSection
    required property var colors
    required property var backend
    property bool compact: false
    property string emptyText: ""
    property string historyQuery: ""
    signal filesRequested(real jobId)
    signal deleteRequested(real jobId, string path)

    clip: true
    reuseItems: true
    spacing: compact ? 10 : 12
    model: JobListModel { id: rows }
    function refresh() { rows.reload(backend, jobSection, historyQuery) }
    onHistoryQueryChanged: refresh()
    Component.onCompleted: refresh()
    Connections {
        target: list.backend
        function onJobsChanged() { list.refresh() }
    }
    ScrollBar.vertical: ScrollBar {}

    delegate: JobCard {
        required property var record
        width: ListView.view.width
        job: record
        colors: list.colors
        backend: list.backend
        compact: list.compact
        onFilesRequested: jobId => list.filesRequested(jobId)
        onDeleteRequested: (jobId, path) => list.deleteRequested(jobId, path)
    }
    Label {
        anchors.centerIn: parent
        visible: list.count === 0
        text: list.emptyText
        width: Math.max(0, parent.width - 20)
        horizontalAlignment: Text.AlignHCenter
        wrapMode: Text.Wrap
        font.pixelSize: list.compact ? 13 : 21
        color: list.colors.on_surface_variant
    }
}
