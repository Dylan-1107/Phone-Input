package app.phoneinput.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import app.phoneinput.desktop.share.ViewerGrant
import app.phoneinput.ui.theme.PhoneInputTheme
import app.phoneinput.ui.theme.PmColors
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class TrustedViewersTest {
    @Test fun longPhoneNameLeavesRevokeVisibleAndTargetsCorrectDevice() {
        val grants = mapOf("a" to ViewerGrant("Phone", false, 0), "b" to ViewerGrant("Studio Phone ".repeat(4), true, 0))
        var removed: String? = null
        val scene = ImageComposeScene(280, 144) {
            PhoneInputTheme {
                Column(Modifier.fillMaxSize().background(PmColors.Bg).padding(horizontal = 14.dp)) {
                    TrustedViewers(grants) { removed = it }
                }
            }
        }
        try {
            scene.render().use { image ->
                val screenshot = File("build/reports/trusted-viewers.png")
                screenshot.parentFile.mkdirs()
                requireNotNull(image.encodeToData()).use { screenshot.writeBytes(it.bytes) }
            }
            val actions = mutableListOf<SemanticsNode>()
            fun collect(node: SemanticsNode) {
                if (node.config.getOrNull(SemanticsActions.OnClick) != null) actions.add(node)
                node.children.forEach(::collect)
            }
            collect(scene.semanticsOwners.single().rootSemanticsNode)
            assertEquals(2, actions.size)
            val button = actions.last()
            val box = button.boundsInRoot
            assertTrue(box.width > 48 && box.right <= 280 && box.bottom <= 144 && box.height > 0)
            assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals("b", removed)
        } finally {
            scene.close()
        }
    }
}
