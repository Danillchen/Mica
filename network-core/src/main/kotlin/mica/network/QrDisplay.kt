package mica.network

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.awt.GraphicsEnvironment
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import javax.swing.ImageIcon
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.SwingUtilities
import javax.swing.WindowConstants

internal object LocalQr {
    fun image(payload: String): BufferedImage {
        require(payload.isNotEmpty() && payload.length <= 2048) { "QR payload size is unsupported" }
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 432, 432, mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 4
        ))
        return BufferedImage(matrix.width, matrix.height, BufferedImage.TYPE_BYTE_BINARY).apply {
            for (y in 0 until matrix.height) {
                for (x in 0 until matrix.width) setRGB(x, y, if (matrix[x, y]) 0xff000000.toInt() else -1)
            }
        }
    }
}

/** Dedicated in-memory window: the QR payload and rendered pixels are never printed or written to disk. */
internal class QrWindow : AutoCloseable {
    private var frame: JFrame? = null
    private var label: JLabel? = null

    fun show(presentation: QrPresentation, cancel: () -> Unit) {
        val image = LocalQr.image(presentation.displayPayload)
        if (GraphicsEnvironment.isHeadless()) {
            image.flush()
            println("QR generated locally. A graphical desktop is required to display it.")
            return
        }
        onEdt {
            val content = JLabel(ImageIcon(image))
            label = content
            frame = JFrame("${MicaApplication.NAME} · QR").apply {
                defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
                addWindowListener(object : WindowAdapter() {
                    override fun windowClosing(event: WindowEvent) {
                        cancel()
                        this@QrWindow.close()
                    }
                })
                add(content)
                pack()
                isResizable = false
                setLocationRelativeTo(null)
                isVisible = true
            }
        }
    }

    override fun close() {
        if (GraphicsEnvironment.isHeadless()) return
        onEdt {
            // Drop our references and remove the QR from the screen.
            (label?.icon as? ImageIcon)?.image?.flush()
            label?.icon = null
            label = null
            frame?.dispose()
            frame = null
        }
    }

    private fun onEdt(action: () -> Unit) {
        if (SwingUtilities.isEventDispatchThread()) action()
        else SwingUtilities.invokeAndWait(action)
    }
}
