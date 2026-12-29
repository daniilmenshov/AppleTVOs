package dev.kinotv.launcher.integration

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverMediaType
import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.GlassPlate
import dev.kinotv.launcher.ui.widgets.SidePanel
import dev.kinotv.launcher.ui.widgets.TileView

/**
 * S14 Receiver idle/status & mode picker + S15 pairing & S16 streaming views matching M4.3 contract:
 * S14: panel [1180,56,678,968], rows [1230,238+94i,578,78], state [1230,640,570,64].
 * S15: plate [410,188,1100,704], code [500,480,920,150], cancel [716,716,488,90].
 * S16: surface [0,0,1920,1080], plate [96,854,1728,160], stop [1396,890,380,88].
 */
class ReceiverStatus(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String
) {
    private val title = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 60f }
    private val screenTile = TileView(context).apply {
        cornerRadiusVirtual = 42f
        textSizeVirtual = 66f
        bgColor = Theme.OCEAN
        drawStrokeWhenUnfocused = true
    }
    private val deviceLabel = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 56f }
    private val panel = SidePanel(context, stage, maxRows = 3)
    private val s14Spinner = dev.kinotv.launcher.ui.widgets.AppleSpinnerView(context)
    private val stateLabel = ClockView.LabelView(context).apply { fontWeight = 400; textSizeVirtual = 32f }

    // S15 Pairing dialog
    private val pairScrim = View(context).apply { setBackgroundColor(Theme.MODAL_SCRIM) }
    private val pairPlate = GlassPlate(context).apply { cornerRadiusVirtual = 50f }
    private val pairTitle = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 60f }
    private val pairHint = ClockView.LabelView(context).apply { fontWeight = 400; textSizeVirtual = 38f }
    private val pairCode = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 110f; centered = true }
    private val s15Spinner = dev.kinotv.launcher.ui.widgets.AppleSpinnerView(context)
    private val pairCancel = TileView(context).apply { isButton = true; cornerRadiusVirtual = 26f; textSizeVirtual = 32f }

    // S16 Streaming bar
    private val streamSurface = TileView(context).apply {
        cornerRadiusVirtual = 0f
        textSizeVirtual = 66f
        bgColor = Theme.NIGHT
        drawStrokeWhenUnfocused = false
    }
    private val streamPlate = GlassPlate(context).apply { cornerRadiusVirtual = 50f }
    private val streamSender = ClockView.LabelView(context).apply { fontWeight = 400; textSizeVirtual = 38f }
    private val streamStop = TileView(context).apply { isButton = true; cornerRadiusVirtual = 26f; textSizeVirtual = 32f }

    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        // S14
        stage.addNode(title, "title", 96, 76, 1650, 84, zOrder = 2f)
        stage.addNode(screenTile, "screen", 154, 306, 620, 348, zOrder = 3f)
        stage.addNode(deviceLabel, "device", 152, 700, 700, 90, zOrder = 3f)
        panel.attach(withScrim = false)
        stage.addNode(s14Spinner, "stateSpinner", 1230, 648, 44, 44, zOrder = 6.3f)
        stage.addNode(stateLabel, "state", 1230, 640, 570, 64, zOrder = 6.3f)

        // S15
        stage.addNode(pairScrim, "", 0, 0, 1920, 1080, zOrder = 6.8f, fullBleed = true)
        stage.addNode(pairPlate, "plate", 410, 188, 1100, 704, zOrder = 7f)
        stage.addNode(pairTitle, "title", 490, 270, 920, 84, zOrder = 7.2f)
        stage.addNode(pairHint, "hint", 490, 400, 934, 60, zOrder = 7.2f)
        stage.addNode(pairCode, "code", 500, 480, 920, 150, zOrder = 7.2f)
        stage.addNode(s15Spinner, "pairSpinner", 930, 628, 60, 60, zOrder = 7.2f)
        stage.addNode(pairCancel, "cancel", 716, 716, 488, 90, zOrder = 7.2f)

        // S16
        stage.addNode(streamSurface, "surface", 0, 0, 1920, 1080, zOrder = 5.9f, fullBleed = true)
        stage.addNode(streamPlate, "plate", 96, 854, 1728, 160, zOrder = 6.2f)
        stage.addNode(streamSender, "sender", 156, 897, 950, 76, zOrder = 6.4f)
        stage.addNode(streamStop, "stop", 1396, 890, 380, 88, zOrder = 6.4f)
    }

    fun setVisible(visible: Boolean) {
        setS14Visible(visible)
        setS15Visible(visible)
        setS16Visible(visible)
    }

    fun stopSpinners() {
        s14Spinner.stop()
        s15Spinner.stop()
    }

    private fun setS14Visible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        title.visibility = v
        screenTile.visibility = v
        deviceLabel.visibility = v
        panel.setVisible(visible)
        if (!visible) {
            s14Spinner.stop()
            s14Spinner.visibility = View.GONE
        }
        stateLabel.visibility = v
    }

    private fun setS15Visible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        pairScrim.visibility = v
        pairPlate.visibility = v
        pairTitle.visibility = v
        pairHint.visibility = v
        pairCode.visibility = v
        if (!visible) {
            s15Spinner.stop()
            s15Spinner.visibility = View.GONE
        }
        pairCancel.visibility = v
    }

    private fun setS16Visible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        streamSurface.visibility = v
        streamPlate.visibility = v
        streamSender.visibility = v
        streamStop.visibility = v
    }

    private fun modeLabel(mode: ReceiverMode): String = when (mode) {
        ReceiverMode.OFF -> str("receiver_mode_off")
        ReceiverMode.VISIBLE -> str("receiver_mode_visible")
        ReceiverMode.ALWAYS -> str("receiver_mode_always")
    }

    fun bind(state: UiState, appearance: Appearance, scale: Float, heroBitmap: Bitmap?) {
        setVisible(false)
        when (state.top.id) {
            RouteId.S14 -> {
                setS14Visible(true)
                title.text = str("receiver_title")
                title.stageScale = scale
                screenTile.title = str("receiver_screen_label")
                screenTile.stageScale = scale
                screenTile.bgColor = Theme.OCEAN
                deviceLabel.text = state.receiverStatus.advertisedName ?: str("receiver_device_name")
                deviceLabel.stageScale = scale

                val focusIdx = FocusGraph.rowIndex(state.top.focus.node) ?: 0
                val rowLabels = if (state.s14ModePickerOpen) {
                    listOf(
                        str("receiver_mode_off"),
                        str("receiver_mode_visible"),
                        if (ReceiverMode.ALWAYS in state.receiverStatus.supportedModes) {
                            str("receiver_mode_always")
                        } else {
                            "${str("receiver_mode_always")} (${str("receiver_state_off")})"
                        }
                    )
                } else {
                    listOf(
                        "${str("receiver_mode_row")}: ${modeLabel(state.desiredReceiverMode)}",
                        str("receiver_howto"),
                        str("receiver_recheck")
                    )
                }
                panel.bind(
                    titleText = if (state.s14ModePickerOpen) str("receiver_mode_picker_title") else str("receiver_side_title"),
                    rowLabels = rowLabels,
                    focusedRow = focusIdx,
                    badgeLabel = null,
                    appearance = appearance,
                    scale = scale,
                    heroBitmap = heroBitmap,
                    showScrim = false
                )

                // Honest status only — NEVER claim ADVERTISED/STREAMING without confirmed registration/IPC
                val snap = state.receiverStatus
                val showS14Spinner = snap.state == ReceiverConnectionState.STARTING ||
                    snap.state == ReceiverConnectionState.PAIRING ||
                    snap.state == ReceiverConnectionState.CONNECTING
                s14Spinner.visibility = if (showS14Spinner) View.VISIBLE else View.GONE
                s14Spinner.reduceMotion = appearance.reduceMotion
                s14Spinner.systemAnimatorScale = state.capabilities.systemAnimatorScale
                if (showS14Spinner) {
                    s14Spinner.spinnerColor = Theme.TEXT_SECONDARY
                    s14Spinner.start()
                    stage.updateNodeRect(stateLabel, 1286, 640, 514, 64, zOrder = 6.3f)
                } else {
                    s14Spinner.stop()
                    stage.updateNodeRect(stateLabel, 1230, 640, 570, 64, zOrder = 6.3f)
                }
                stateLabel.text = when {
                    snap.state == ReceiverConnectionState.MISSING -> str("receiver_state_missing")
                    snap.state == ReceiverConnectionState.STOPPING -> str("receiver_state_stopping")
                    snap.state == ReceiverConnectionState.ERROR && snap.lastErrorCode != null -> str("receiver_state_error")
                    !state.layout.features.receiver -> str("receiver_state_off")
                    !state.capabilities.receiverIpcAvailable && !snap.installed && !state.capabilities.airshowInstalled ->
                        str("receiver_state_missing")
                    snap.state == ReceiverConnectionState.STARTING -> str("receiver_state_starting")
                    snap.state == ReceiverConnectionState.ADVERTISED && snap.registered && state.capabilities.receiverIpcAvailable ->
                        str("receiver_state_advertised")
                    snap.state == ReceiverConnectionState.PAIRING -> str("receiver_state_pairing")
                    snap.state == ReceiverConnectionState.CONNECTING -> str("receiver_state_connecting")
                    snap.state == ReceiverConnectionState.STREAMING -> str("receiver_state_streaming")
                    snap.state == ReceiverConnectionState.ERROR -> str("receiver_state_error")
                    else -> str("receiver_state_unknown")
                }
                stateLabel.stageScale = scale
                stateLabel.color = Theme.TEXT_SECONDARY
            }
            RouteId.S15 -> {
                setS15Visible(true)
                pairPlate.stageScale = scale
                pairPlate.reduceTransparency = appearance.reduceTransparency
                pairPlate.highContrast = appearance.highContrast
                pairPlate.updateBackdrop(heroBitmap, 410, 188, 1100, 704)
                pairTitle.text = str("receiver_pair_title")
                pairTitle.stageScale = scale
                pairHint.text = str("receiver_pair_hint")
                pairHint.stageScale = scale
                pairHint.color = Theme.TEXT_SECONDARY
                // Never invent a synthetic PIN in non-debug builds; real PIN is rendered solely by the receiver owner window
                pairCode.text = if (state.capabilities.isDebugBuild) {
                    state.receiverStatus.pinDisplay ?: "• • • •"
                } else {
                    "• • • •"
                }
                pairCode.stageScale = scale
                val showS15Spinner = state.receiverStatus.state == ReceiverConnectionState.PAIRING ||
                    state.receiverStatus.state == ReceiverConnectionState.CONNECTING
                s15Spinner.visibility = if (showS15Spinner) View.VISIBLE else View.GONE
                s15Spinner.reduceMotion = appearance.reduceMotion
                s15Spinner.systemAnimatorScale = state.capabilities.systemAnimatorScale
                if (showS15Spinner) {
                    s15Spinner.spinnerColor = Theme.TEXT_SECONDARY
                    s15Spinner.start()
                } else {
                    s15Spinner.stop()
                }
                pairCancel.title = str("receiver_pair_cancel")
                pairCancel.bgColor = Theme.BUTTON
                pairCancel.tileFocused = true
                pairCancel.stageScale = scale
                pairCancel.highContrast = appearance.highContrast
                pairCancel.reduceTransparency = appearance.reduceTransparency
                pairCancel.reduceMotion = appearance.reduceMotion
            }
            RouteId.S16 -> {
                setS16Visible(true)
                val isAudio = state.receiverStatus.mediaType == ReceiverMediaType.AUDIO
                streamSurface.title = if (isAudio) str("receiver_audio_only_title") else str("receiver_stream_surface")
                streamSurface.bgColor = if (isAudio) Theme.OCEAN else Theme.NIGHT
                streamSurface.stageScale = scale

                val barVis = if (state.s16ControlsVisible) View.VISIBLE else View.GONE
                streamPlate.visibility = barVis
                streamSender.visibility = barVis
                streamStop.visibility = barVis
                if (state.s16ControlsVisible) {
                    streamPlate.stageScale = scale
                    streamPlate.reduceTransparency = appearance.reduceTransparency
                    streamPlate.highContrast = appearance.highContrast
                    streamPlate.updateBackdrop(heroBitmap, 96, 854, 1728, 160)
                    streamSender.text = state.receiverStatus.senderName ?: "MacBook"
                    streamSender.stageScale = scale
                    streamStop.title = str("receiver_stream_stop")
                    streamStop.bgColor = Theme.BUTTON
                    streamStop.tileFocused = true
                    streamStop.stageScale = scale
                    streamStop.highContrast = appearance.highContrast
                    streamStop.reduceTransparency = appearance.reduceTransparency
                    streamStop.reduceMotion = appearance.reduceMotion
                }
            }
        }
    }
}
