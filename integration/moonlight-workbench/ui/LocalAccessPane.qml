pragma ComponentBehavior: Bound

import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Layouts
import JavaRemoteLocal 1.0

ColumnLayout {
    id: pane
    required property WorkbenchTheme theme
    required property LocalAccess access
    required property WorkbenchTray startupTray
    property bool active: false
    signal done()
    spacing: 0
    onActiveChanged: {
        if (!active) { logoutConfirm.close(); revokeConfirm.close(); screenSetup.close() }
        else if (startupTray) startupTray.refreshSignIn()
    }
    // Keep the delegates and keyboard focus when only network statistics change.
    readonly property string pairedSnapshot: active ? JSON.stringify(access.state.paired || []) : "[]"
    readonly property var pairedClients: JSON.parse(pairedSnapshot)

    component Note: Text {
        color: pane.theme.secondaryLabel
        font.pixelSize: pane.theme.bodySize
        wrapMode: Text.Wrap
        textFormat: Text.PlainText
    }
    component Rule: Rectangle {
        Layout.fillWidth: true
        implicitHeight: 1
        color: pane.theme.separator
    }

    RowLayout {
        Layout.fillWidth: true
        Layout.bottomMargin: pane.theme.space16
        spacing: pane.theme.space12
        JRIcon {
            theme: pane.theme
            source: "qrc:/jrc/icons/circle-user-round.svg"
            color: pane.theme.accentLabel
            size: pane.theme.deviceIconSize
        }
        ColumnLayout {
            Layout.fillWidth: true
            spacing: pane.theme.space4
            Note {
                Layout.fillWidth: true
                text: pane.access.state.username || "账号与设备"
                color: pane.theme.label
                font.pixelSize: pane.theme.titleSize
                font.weight: Font.DemiBold
                Accessible.role: Accessible.Heading
            }
            RowLayout {
                spacing: pane.theme.space8
                JRStatusIndicator { theme: pane.theme; online: !!pane.access.state.online }
                Note {
                    Layout.fillWidth: true
                    text: pane.access.state.online ? "本机可被连接" : pane.access.state.outgoing ? "可连接其他设备，本机暂不可被控"
                          : pane.access.state.helperUnavailable ? "本机服务暂不可用"
                          : pane.access.state.starting ? "正在检查网络" : "等待 Tailscale 连接"
                }
            }
        }
    }

    JRButton {
        objectName: "retryLocalService"
        theme: pane.theme
        text: "重试本机服务"
        visible: !!pane.access.state.helperUnavailable
        enabled: !pane.access.busy
        Layout.bottomMargin: pane.theme.space12
        onClicked: pane.access.retryNow()
    }
    Rule {}
    JRSettingsRow {
        theme: pane.theme
        title: "Tailscale"
        Note {
            Layout.maximumWidth: pane.width * 0.7
            text: pane.access.state.network || "正在检测"
        }
    }
    Note {
        Layout.fillWidth: true
        text: "内置网络随 giantsRemote 启动，仅连接同一 Tailscale 用户的设备。"
    }
    Rule {}
    JRSettingsRow {
        theme: pane.theme
        title: "登录 Windows 后启动"
        JRSwitch {
            objectName: "startGiantsAtSignIn"
            theme: pane.theme
            checked: pane.startupTray.startsAtSignIn
            enabled: pane.startupTray.signInAvailable && !!pane.access.state.loggedIn
            Accessible.name: "登录 Windows 后将 giantsRemote 启动到托盘"
            onClicked: pane.startupTray.setStartAtSignIn(checked)
        }
    }
    Note {
        Layout.fillWidth: true
        Layout.bottomMargin: pane.theme.space12
        text: pane.startupTray.signInMessage
    }
    Rule {}
    JRSettingsRow {
        theme: pane.theme
        title: "本机访问地址"
        visible: !!pane.access.state.address
        TextEdit {
            text: (pane.access.state.address || "") + (pane.access.state.port ? ":" + pane.access.state.port : "")
            readOnly: true
            selectByMouse: true
            textFormat: TextEdit.PlainText
            font.pixelSize: pane.theme.bodySize
            color: pane.theme.secondaryLabel
            selectionColor: pane.theme.primaryFill
            selectedTextColor: pane.theme.onPrimary
            Accessible.name: "本机访问地址"
        }
    }
    readonly property var screenState: pane.access.state.superScreen || ({})
    readonly property bool screenBusy: pane.access.busy || !!screenState.busy
    Rule { visible: !!pane.access.state.address }
    JRSettingsRow {
        theme: pane.theme
        title: "超级屏"
        description: pane.screenState.message || "创建独立的虚拟显示器，保留实体屏布局"
        JRButton {
            theme: pane.theme
            text: pane.screenState.busy ? "处理中…" : pane.screenState.active ? "关闭" : "设置"
            enabled: !pane.screenBusy && (!!pane.screenState.active || !!pane.access.state.online)
            Accessible.name: pane.screenState.active ? "关闭超级屏" : "设置超级屏"
            onClicked: screenSetup.open()
        }
    }
    JRDialog {
        id: screenSetup
        objectName: "superScreenSetup"
        theme: pane.theme
        title: pane.screenState.active ? "关闭超级屏？" : "超级屏"
        contentItem: ColumnLayout {
            spacing: pane.theme.space12
            Note {
                Layout.fillWidth: true
                text: pane.screenState.active ? "将断开当前串流，并恢复原来的显示源。"
                    : "请在连接前开启。此电脑将新增一个独立的扩展桌面，实体屏保持点亮。断开约 1 分钟后自动回收，未连接时保留 10 分钟。"
            }
            JRSegmentedControl {
                id: format
                theme: pane.theme
                Layout.fillWidth: true
                visible: !pane.screenState.active
                model: ["iPad  4:3", "宽屏  16:9"]
                currentIndex: 0
                onActivated: index => currentIndex = index
                Accessible.name: "超级屏比例"
            }
            Note {
                Layout.fillWidth: true
                visible: !pane.screenState.active
                text: (format.currentIndex === 0 ? "1920 × 1440" : "2560 × 1440") + "  ·  60 Hz" + (format.currentIndex === 0 ? "。必要时临时提供 4:3 驱动配置，不覆盖已有设置。" : "")
            }
            Note {
                visible: !pane.screenState.active && !pane.screenState.ready
                Layout.fillWidth: true
                text: "应用已附带审核版 MttVDD 驱动。点击准备后会先校验，再按需由 Windows 请求管理员权限。"
            }
            Note {
                Layout.fillWidth: true
                visible: !!pane.screenState.message
                text: pane.screenState.message || ""
            }
            RowLayout {
                Layout.alignment: Qt.AlignRight
                spacing: pane.theme.space8
                JRButton {
                    theme: pane.theme
                    text: "取消"
                    onClicked: screenSetup.close()
                }
                JRButton {
                    theme: pane.theme
                    text: "准备内置驱动"
                    visible: !pane.screenState.active && !pane.screenState.ready
                    enabled: !pane.screenBusy
                    onClicked: if (pane.active && !pane.screenBusy) pane.access.request({command: "screen-driver"})
                }
                JRButton {
                    theme: pane.theme
                    text: pane.screenState.active ? "关闭超级屏" : "开启"
                    enabled: !pane.screenBusy && (!!pane.screenState.active || !!pane.screenState.ready)
                    onClicked: if (pane.access.request({command: pane.screenState.active ? "screen-off" : "screen-on",
                                 mode: format.currentIndex === 0 ? "tablet" : "wide"})) screenSetup.close()
                }
            }
        }
    }
    JRSettingsRow {
        theme: pane.theme
        visible: !!pane.access.state.privacy && !!pane.access.state.online
        title: "本机隐私屏"
        description: pane.access.state.privacy || ""
    }
    Note {
        Layout.fillWidth: true
        Layout.topMargin: pane.theme.space16
        visible: !pane.access.state.online && !pane.access.state.starting
        color: pane.theme.warning
        text: pane.access.state.message || "正在等待本机上线。"
    }
    Note {
        Layout.fillWidth: true
        Layout.topMargin: pane.theme.space16
        text: "同一账号的设备会在 Tailscale 网络内同步。如果连接失败，请检查两端应用版本和防火墙设置。"
    }
    JRSettingsRow {
        theme: pane.theme
        Layout.topMargin: pane.theme.space12
        visible: !!pane.access.state.running && !!pane.access.state.privacyAuthorized
        title: "对方可控制本机隐私屏"
        description: "紧急解除后，本次会话将无法再次开启。"
        JRButton {
            theme: pane.theme
            text: "紧急解除"
            enabled: !pane.access.busy
            onClicked: pane.access.request({ command: "privacy-off" })
        }
    }

    Rule {
        visible: pane.pairedClients.length > 0
        Layout.topMargin: pane.theme.space12
    }
    Note {
        Layout.fillWidth: true
        Layout.topMargin: pane.theme.space12
        visible: pane.pairedClients.length > 0
        text: "已获本机授权的设备"
    }
    Repeater {
        model: pane.pairedClients
        delegate: JRSettingsRow {
            id: pairedRow
            required property var modelData
            theme: pane.theme
            title: modelData.name
            description: "配对标识  " + String(modelData.id).slice(0, 8)
            JRButton {
                theme: pane.theme
                text: "撤销配对"
                flat: true
                danger: true
                enabled: !pane.access.busy && !!pane.access.state.online
                Accessible.name: "撤销与" + pairedRow.title + "的配对"
                onClicked: {
                    revokeConfirm.client = pairedRow.modelData
                    revokeConfirm.open()
                }
            }
        }
    }
    JRDialog {
        id: revokeConfirm
        property var client: ({})
        theme: pane.theme
        title: "撤销配对？"
        onOpened: keepPairing.forceActiveFocus(Qt.PopupFocusReason)
        contentItem: ColumnLayout {
            spacing: pane.theme.space16
            Note {
                Layout.fillWidth: true
                text: "撤销“" + (revokeConfirm.client.name || "") + "”在本机的配对凭据。如需阻止对方重新配对，还请在 Tailscale 中移除该设备。"
            }
            RowLayout {
                Layout.alignment: Qt.AlignRight
                spacing: pane.theme.space8
                JRButton {
                    id: keepPairing
                    theme: pane.theme
                    text: "取消"
                    onClicked: revokeConfirm.close()
                }
                JRButton {
                    theme: pane.theme
                    text: "撤销配对"
                    danger: true
                    enabled: !pane.access.busy && pane.pairedClients.some(p => p.id === revokeConfirm.client.id)
                    onClicked: if (pane.access.request({command:"revoke",id:revokeConfirm.client.id})) revokeConfirm.close()
                }
            }
        }
    }
    RowLayout {
        Layout.fillWidth: true
        Layout.topMargin: pane.theme.space24
        JRButton {
            theme: pane.theme
            text: "退出账号"
            flat: true
            danger: true
            icon.source: "qrc:/jrc/icons/log-out.svg"
            enabled: !pane.access.busy
            onClicked: logoutConfirm.open()
        }
        Item { Layout.fillWidth: true }
        JRButton {
            theme: pane.theme
            text: "完成"
            Layout.minimumWidth: pane.theme.fontSize(72)
            primary: true
            onClicked: pane.done()
        }
    }

    JRDialog {
        id: logoutConfirm
        theme: pane.theme
        title: "退出账号？"
        onOpened: staySignedIn.forceActiveFocus(Qt.PopupFocusReason)
        contentItem: ColumnLayout {
            spacing: pane.theme.space16
            Note {
                Layout.fillWidth: true
                text: "退出会停止本机访问，并撤销本机已记住的连接授权。"
            }
            RowLayout {
                Layout.alignment: Qt.AlignRight
                spacing: pane.theme.space8
                JRButton {
                    id: staySignedIn
                    theme: pane.theme
                    text: "取消"
                    onClicked: logoutConfirm.close()
                }
                JRButton {
                    theme: pane.theme
                    text: "退出账号"
                    danger: true
                    enabled: !pane.access.busy
                    onClicked: if (pane.access.request({command:"logout"})) logoutConfirm.close()
                }
            }
        }
    }
}
