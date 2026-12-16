package app.phoneinput.android.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Modifier
import app.phoneinput.android.AppSettings
import app.phoneinput.android.Host
import app.phoneinput.android.stream.LinkState
import app.phoneinput.android.stream.StreamUiState
import app.phoneinput.protocol.HostOs
import app.phoneinput.protocol.InputAccess
import app.phoneinput.protocol.PhoneInputProtocol
import app.phoneinput.ui.theme.PhoneInputTheme

class SuixinUiPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val configuration = resources.configuration
        val tabletLandscape = configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
            configuration.smallestScreenWidthDp >= 600
        val fakeStream = StreamUiState(
            link = LinkState.Live,
            host = Host("预览电脑", "127.0.0.1", PhoneInputProtocol.AUDIO_PORT, HostOs.Windows),
            rttMs = 42,
            inputAccess = InputAccess.Allowed,
        )
        val settings = AppSettings.get(this)
        setContent {
            PhoneInputTheme {
                Box(Modifier.fillMaxSize().then(if (tabletLandscape) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing))) {
                    SuixinScreen(fakeStream, settings, switching = false, onBack = ::finish, onSwitch = {})
                }
            }
        }
    }
}
