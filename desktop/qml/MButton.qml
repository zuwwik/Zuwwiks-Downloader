import QtQuick
import QtQuick.Controls.Basic

Button {
    id: control
    required property var colors
    property string tone: "primary"
    property string glyph: ""
    property bool selected: false
    implicitHeight: 46
    implicitWidth: Math.max(48, contentItem.implicitWidth + 32)
    leftPadding: 16
    rightPadding: 16
    font.pixelSize: 14
    font.weight: Font.DemiBold

    background: Rectangle {
        radius: control.down ? 16 : 25
        color: !control.enabled ? control.colors.surface_container
             : control.selected ? control.colors.secondary_container
             : control.tone === "primary" ? control.colors.primary
             : control.tone === "tonal" ? control.colors.secondary_container
             : control.tone === "danger" ? control.colors.error_container
             : "transparent"
        border.color: control.tone === "outline" ? control.colors.outline_variant : "transparent"
        border.width: control.tone === "outline" ? 1 : 0
        Behavior on radius { NumberAnimation { duration: 150; easing.type: Easing.OutBack } }
        Rectangle {
            anchors.fill: parent
            radius: parent.radius
            color: control.tone === "primary" ? control.colors.on_primary : control.colors.on_surface
            opacity: control.down ? 0.13 : control.hovered ? 0.07 : 0
            Behavior on opacity { NumberAnimation { duration: 120 } }
        }
    }
    contentItem: Row {
        spacing: 9
        anchors.centerIn: parent
        Text {
            visible: control.glyph.length > 0
            text: ({add: "\uE145", download: "\uF090", home: "\uE9B2", history: "\uE8B3",
                    settings: "\uE8B8", copy: "\uE14D", forward: "\uE5C8"})[control.glyph] || ""
            font.family: "Material Symbols Rounded"
            font.pixelSize: 22
            font.weight: Font.Medium
            color: label.color
            anchors.verticalCenter: parent.verticalCenter
        }
        Text {
            id: label
            text: control.text
            font: control.font
            color: !control.enabled ? control.colors.on_surface_variant
                 : control.tone === "primary" ? control.colors.on_primary
                 : control.tone === "danger" ? control.colors.on_error_container
                 : control.tone === "tonal" || control.selected ? control.colors.on_secondary_container
                 : control.colors.on_surface
            anchors.verticalCenter: parent.verticalCenter
        }
    }
}
