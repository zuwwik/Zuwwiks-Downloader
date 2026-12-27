import QtQuick
import QtQuick.Controls.Basic

ComboBox {
    id: control
    required property var colors
    implicitHeight: 47
    leftPadding: 15
    rightPadding: 36
    font.pixelSize: 14
    background: Rectangle {
        color: control.colors.surface_container_high
        radius: 16
        border.color: control.activeFocus ? control.colors.primary : "transparent"
        border.width: 1
    }
    contentItem: Text {
        text: control.displayText
        color: control.colors.on_surface
        font: control.font
        verticalAlignment: Text.AlignVCenter
        elide: Text.ElideRight
    }
    indicator: Text {
        text: "\uE5CF"
        font.family: "Material Symbols Rounded"
        color: control.colors.on_surface_variant
        font.pixelSize: 20
        x: control.width - width - 12
        y: (control.height - height) / 2 - 2
    }
    delegate: ItemDelegate {
        required property int index
        required property var modelData
        width: control.width
        height: 44
        highlighted: control.highlightedIndex === index
        contentItem: Text {
            text: modelData
            color: control.colors.on_surface
            font: control.font
            verticalAlignment: Text.AlignVCenter
            elide: Text.ElideRight
        }
        background: Rectangle {
            color: parent.highlighted ? control.colors.secondary_container : "transparent"
            radius: 12
        }
    }
    popup: Popup {
        y: control.height + 4
        width: control.width
        padding: 5
        implicitHeight: Math.min(contentItem.implicitHeight + 10, 320)
        contentItem: ListView {
            clip: true
            implicitHeight: contentHeight
            model: control.popup.visible ? control.delegateModel : null
            currentIndex: control.highlightedIndex
            ScrollIndicator.vertical: ScrollIndicator {}
        }
        background: Rectangle {
            color: control.colors.surface_container_high
            radius: 20
            border.color: control.colors.outline_variant
        }
    }
}
